package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.BleAdvertisement
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** A single BLE sighting: the neutral advertisement plus the raw [ScanResult]. */
data class BleSighting(
    val advertisement: BleAdvertisement,
    val deviceName: String?,
    val connectable: Boolean,
    val legacyAdvertisement: Boolean,
    val payloadLength: Int,
    val serviceUuids: List<String>,
    val serviceDataUuids: List<String>,
    /** Raw advertising bytes as uppercase hex; retained for local, read-only inspection. */
    val rawAdvertisingHex: String,
    /** Physical layer label ("LE 1M", "LE 2M", "LE Coded", "LE Ext"). */
    val phy: String = "LE 1M",
)

/**
 * Whether BLE scanning is actually running, for the UI. Kept to four values because the UI
 * switches on it exhaustively; the precise reason (permission, unsupported, throttled, backoff)
 * is in [BleScanner.health].
 */
enum class BleScanState { SCANNING, BLUETOOTH_OFF, FAILED, STOPPED }

/**
 * Low-latency BLE advertisement scanner with BLE 5 Extended/Coded PHY support and screen-off resilience:
 *  - enables BLE 5 Extended Advertising (`setLegacy(false)`) and `PHY_LE_ALL_SUPPORTED` (1M + 2M + Coded
 *    Long Range Remote ID / beacons) with automatic legacy fallback on controllers that reject extended scans;
 *  - switches to priority hardware `ScanFilter`s when the screen turns off (Android 8.1+ blocks unfiltered
 *    BLE scans with screen off) so police/fire/ambulance/military/drone/tracker alerts keep firing in-pocket;
 *  - follows Bluetooth on/off, restarts every [REFRESH_MS] (4 min) before chipset stalls / the 30-min
 *    opportunistic downgrade, and runs a stall watchdog (screen-on, unfiltered scans only);
 *  - every `startScan()` goes through a [ScanRateLimiter] (4 starts / 30 s, platform limit is 5) so the
 *    OS never silently throttles us, and failures back off exponentially;
 *  - checks BLUETOOTH_SCAN (+ fine location) / legacy location at runtime, waits for grants instead of
 *    failing forever, and degrades cleanly when the device has no BLE or no adapter (emulators).
 *
 * All start/stop work is serialised on one worker coroutine and a lock, so callbacks arriving on the
 * main / binder threads never race the refresher and watchdog.
 */
class BleScanner(
    private val context: Context,
    private val env: ScanEnvironment = ScanEnvironment(context),
) {

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val hasBle = env.hasFeature(PackageManager.FEATURE_BLUETOOTH_LE)
    private val limiter = ScanRateLimiter(MAX_STARTS_PER_WINDOW, START_WINDOW_MS)

    private val _state = MutableStateFlow(BleScanState.STOPPED)
    val state: StateFlow<BleScanState> = _state.asStateFlow()
    private val _stallRestarts = MutableStateFlow(0)
    /** How many times the watchdog had to revive a stalled scan (diagnostics). */
    val stallRestarts: StateFlow<Int> = _stallRestarts.asStateFlow()
    private val _health = MutableStateFlow(ScanHealth())
    /** Detailed scan health (reason, missing permissions, throttle window usage) for the UI. */
    val health: StateFlow<ScanHealth> = _health.asStateFlow()

    /** True if this device can BLE-scan at all (feature + adapter present). */
    val isSupported: Boolean get() = hasBle && manager?.adapter != null

    private fun screenOffFilters(compact: Boolean = false): List<ScanFilter> {
        fun mfr(cid: Int) = ScanFilter.Builder().setManufacturerData(cid, byteArrayOf(), byteArrayOf()).build()
        fun svc16(u16: Int) = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(u16))).build()
        fun sd16(u16: Int) = ScanFilter.Builder()
            .setServiceData(ParcelUuid.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(u16)), byteArrayOf(), byteArrayOf()).build()
        val core = listOf(
            mfr(0x034D),   // Axon / TASER
            mfr(0x04EC),   // Motorola Solutions
            mfr(0x088F),   // Tait Communications
            mfr(0x01A4),   // MSA Safety SCBA
            mfr(0x04BC),   // Dräger SCBA
            mfr(0x0A5F),   // Stryker EMS
            svc16(0xFE22), // ZOLL defibrillator
            mfr(0x104F),   // Safety Lighting Research
            mfr(0x004C),   // Apple Find My / Continuity
            mfr(0x0075),   // Samsung SmartTag / Galaxy
            mfr(0x08AA),   // DJI
            svc16(0xFCB2), // DULT unwanted tracking
            sd16(0xFFFA),  // ASTM F3411 Drone Remote ID
        )
        if (compact) return core
        return core + listOf(
            svc16(0xFC81), svc16(0xFE6B), // Axon services
            svc16(0xFE23), // ZOLL secondary
            svc16(0xFC6E), // Stryker EMS
            svc16(0xFCDA), // Dräger SCBA
            mfr(0x01CA),   // Laerdal Medical
            mfr(0x0B47),   // Gentex / Ops-Core
            mfr(0x0D46),   // Thales
            mfr(0x0CCC),   // Kord Defence
            mfr(0x0E29),   // Flipper Zero
            svc16(0xFEED), // Tile
            sd16(0xFEAA),  // Google Find My / Eddystone
        )
    }

    private sealed interface Attempt {
        object Started : Attempt
        /** Blocked on an external event (permission grant, Bluetooth on); the gate poller re-requests. */
        object Blocked : Attempt
        data class Wait(val ms: Long) : Attempt
    }

    fun scan(): Flow<BleSighting> = callbackFlow {
        val lock = Any()
        var active: BluetoothLeScanner? = null // guarded by lock
        val forceLegacy = AtomicBoolean(false)
        val screenOff = AtomicBoolean(powerManager?.let { !it.isInteractive } ?: false)
        val lastResultMs = AtomicLong(System.currentTimeMillis())
        val lastStartMs = AtomicLong(0L)
        val throttled = AtomicInteger(0)
        val backoff = Backoff(RETRY_MS, MAX_BACKOFF_MS)
        val requests = Channel<Unit>(Channel.CONFLATED)
        lateinit var callback: ScanCallback

        fun requestStart() { requests.trySend(Unit) }

        fun publish(state: BleScanState, status: ScanStatus, detail: String = "", missing: List<String> = emptyList()) {
            _state.value = state
            val now = System.currentTimeMillis()
            _health.value = ScanHealth(
                status = status,
                detail = detail,
                missingPermissions = missing,
                startsInWindow = limiter.startsInWindow(now),
                throttledCount = throttled.get(),
                lastStartMs = lastStartMs.get(),
                lastResultMs = lastResultMs.get(),
                filtered = screenOff.get() && Build.VERSION.SDK_INT >= 27,
            )
        }

        @SuppressLint("MissingPermission") // permission verified via env.missing() before every call
        fun stopLocked() {
            val s = active ?: return
            active = null
            runCatching { s.stopScan(callback) } // throws if BT already off / permission revoked
        }

        @SuppressLint("MissingPermission") // permission verified via env.missing() just above
        fun attemptStart(): Attempt { return synchronized(lock) {
            if (!hasBle || manager == null) {
                stopLocked()
                publish(BleScanState.FAILED, ScanStatus.UNSUPPORTED, "This device has no Bluetooth LE")
                return Attempt.Blocked
            }
            val missing = env.missing(ScanPermissions.Operation.BLE_SCAN)
            if (missing.isNotEmpty()) {
                stopLocked()
                publish(BleScanState.FAILED, ScanStatus.PERMISSION_MISSING, "Nearby devices / location permission needed", missing)
                return Attempt.Blocked
            }
            val adapter: BluetoothAdapter? = manager.adapter
            if (adapter == null) {
                stopLocked()
                publish(BleScanState.FAILED, ScanStatus.UNSUPPORTED, "No Bluetooth adapter")
                return Attempt.Blocked
            }
            if (!adapter.isEnabled) {
                stopLocked()
                publish(BleScanState.BLUETOOTH_OFF, ScanStatus.RADIO_OFF, "Bluetooth is off")
                return Attempt.Blocked
            }
            val scanner = adapter.bluetoothLeScanner ?: run {
                stopLocked()
                publish(BleScanState.BLUETOOTH_OFF, ScanStatus.RADIO_OFF, "Bluetooth LE scanner unavailable")
                return Attempt.Blocked
            }
            // Check the throttle BEFORE stopping, so a refresh that has to wait keeps the current scan alive.
            val wait = limiter.delayUntilAllowed(System.currentTimeMillis())
            if (wait > 0) {
                throttled.incrementAndGet()
                publish(if (active != null) BleScanState.SCANNING else BleScanState.FAILED, ScanStatus.THROTTLED,
                    "Waiting ${(wait + 999) / 1000}s for a BLE scan slot (Android allows 5 starts / 30 s)")
                return Attempt.Wait(wait)
            }
            stopLocked()

            val off = screenOff.get() && Build.VERSION.SDK_INT >= 27
            val now = System.currentTimeMillis()
            lastStartMs.set(now)
            lastResultMs.set(now)
            val baseSettings = {
                ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .apply { if (off) setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE) }
            }
            var securityError = false

            if (!forceLegacy.get()) {
                val filters = if (off) screenOffFilters(compact = false) else listOf(ScanFilter.Builder().build())
                limiter.record(now)
                val ok = try {
                    val sb = baseSettings()
                    if (adapter.isLeExtendedAdvertisingSupported) sb.setLegacy(false)
                    if (adapter.isLeCodedPhySupported || adapter.isLe2MPhySupported) sb.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                    scanner.startScan(filters, sb.build(), callback)
                    true
                } catch (e: SecurityException) {
                    securityError = true; false
                } catch (e: Exception) {
                    forceLegacy.set(true); false
                }
                if (ok) {
                    active = scanner
                    val loc = if (!env.isLocationEnabled()) " · location services off: results may be withheld" else ""
                    publish(BleScanState.SCANNING, if (loc.isEmpty()) ScanStatus.OK else ScanStatus.LOCATION_OFF,
                        (if (off) "Filtered (screen off)" else "Extended scan") + loc)
                    return Attempt.Started
                }
            }
            if (securityError) {
                publish(BleScanState.FAILED, ScanStatus.PERMISSION_MISSING, "Bluetooth scan permission was refused",
                    env.missing(ScanPermissions.Operation.BLE_SCAN))
                return Attempt.Blocked
            }
            val wait2 = limiter.delayUntilAllowed(System.currentTimeMillis())
            if (wait2 > 0) {
                throttled.incrementAndGet()
                publish(BleScanState.FAILED, ScanStatus.THROTTLED, "Legacy fallback waiting for a scan slot")
                return Attempt.Wait(wait2)
            }
            limiter.record(System.currentTimeMillis())
            val fallbackFilters = if (off) screenOffFilters(compact = true) else null
            return try {
                scanner.startScan(fallbackFilters, baseSettings().build(), callback)
                active = scanner
                publish(BleScanState.SCANNING, ScanStatus.OK, if (off) "Legacy filtered (screen off)" else "Legacy scan")
                Attempt.Started
            } catch (e: SecurityException) {
                publish(BleScanState.FAILED, ScanStatus.PERMISSION_MISSING, "Bluetooth scan permission was refused",
                    env.missing(ScanPermissions.Operation.BLE_SCAN))
                Attempt.Blocked
            } catch (e: Exception) {
                val d = backoff.next()
                publish(BleScanState.FAILED, ScanStatus.BACKING_OFF, "startScan failed (${e.javaClass.simpleName}); retry in ${d / 1000}s")
                Attempt.Wait(d)
            }
        } }

        callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                lastResultMs.set(System.currentTimeMillis())
                val raw = result.scanRecord?.bytes ?: return
                val address = runCatching { result.device.address }.getOrNull() ?: return
                val adv = AdvParser.fromRawAdvBytes(
                    raw,
                    address = address,
                    rssi = result.rssi,
                    timestampMs = System.currentTimeMillis(),
                )
                val phy = when {
                    result.primaryPhy == BluetoothDevice.PHY_LE_CODED ||
                        result.secondaryPhy == BluetoothDevice.PHY_LE_CODED -> "LE Coded"
                    result.secondaryPhy == BluetoothDevice.PHY_LE_2M -> "LE 2M"
                    !result.isLegacy -> "LE Ext"
                    else -> "LE 1M"
                }
                trySend(
                    BleSighting(
                        adv,
                        result.scanRecord?.deviceName ?: adv.localName,
                        result.isConnectable,
                        result.isLegacy,
                        raw.size,
                        result.scanRecord?.serviceUuids.orEmpty().map { it.uuid.toString().uppercase() }.sorted(),
                        result.scanRecord?.serviceData?.keys.orEmpty().map { it.uuid.toString().uppercase() }.sorted(),
                        com.rfwatch.core.math.Hex.upper(raw),
                        phy,
                    )
                )
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                if (errorCode == SCAN_FAILED_ALREADY_STARTED) {
                    // Our callback is still registered — the scan is in fact running.
                    publish(BleScanState.SCANNING, ScanStatus.OK, "Scan already running")
                    return
                }
                if (errorCode == SCAN_FAILED_FEATURE_UNSUPPORTED || errorCode == SCAN_FAILED_APPLICATION_REGISTRATION_FAILED) {
                    forceLegacy.set(true)
                }
                synchronized(lock) { active = null }
                val waitMs = if (errorCode == SCAN_FAILED_TOO_FREQUENTLY) {
                    throttled.incrementAndGet(); START_WINDOW_MS
                } else backoff.next()
                publish(
                    BleScanState.FAILED,
                    if (errorCode == SCAN_FAILED_TOO_FREQUENTLY) ScanStatus.THROTTLED else ScanStatus.BACKING_OFF,
                    "BLE scan failed (${scanErrorName(errorCode)}); retry in ${waitMs / 1000}s",
                )
                launch { delay(waitMs); requestStart() }
            }
        }

        val btReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_ON -> launch { delay(ON_SETTLE_MS); backoff.reset(); requestStart() }
                        BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                            synchronized(lock) { stopLocked() }
                            publish(BleScanState.BLUETOOTH_OFF, ScanStatus.RADIO_OFF, "Bluetooth is off")
                        }
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOff.set(true)
                        if (_state.value == BleScanState.SCANNING) requestStart()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOff.set(false)
                        if (_state.value == BleScanState.SCANNING || _state.value == BleScanState.FAILED) requestStart()
                    }
                }
            }
        }
        env.registerSystemReceiver(btReceiver, IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })

        publish(BleScanState.STOPPED, ScanStatus.STARTING)
        // Single worker: every (re)start request funnels through here and the rate limiter.
        val worker = launch {
            for (r in requests) {
                while (isActive) {
                    when (val a = attemptStart()) {
                        Attempt.Started -> { backoff.reset(); break }
                        Attempt.Blocked -> break
                        is Attempt.Wait -> delay(a.ms)
                    }
                }
            }
        }
        requestStart()

        // Re-checks blocked gates (permission granted later in Settings, adapter enabled while the
        // ACTION_STATE_CHANGED broadcast was missed).
        val gatePoller = launch {
            while (isActive) {
                delay(ScanEnvironment.PERMISSION_POLL_MS)
                val h = _health.value.status
                val unblocked = when (h) {
                    ScanStatus.PERMISSION_MISSING -> env.canRun(ScanPermissions.Operation.BLE_SCAN)
                    ScanStatus.RADIO_OFF -> runCatching { manager?.adapter?.isEnabled == true }.getOrDefault(false)
                    else -> false
                }
                if (unblocked) requestStart()
            }
        }
        val refresher = launch {
            while (isActive) {
                delay(REFRESH_MS)
                if (_state.value == BleScanState.SCANNING || _state.value == BleScanState.FAILED) requestStart()
            }
        }
        val watchdog = launch {
            while (isActive) {
                delay(WATCHDOG_TICK_MS)
                val now = System.currentTimeMillis()
                _health.value = _health.value.copy(lastResultMs = lastResultMs.get(), startsInWindow = limiter.startsInWindow(now))
                // Filtered (screen-off) scans legitimately see nothing for long periods — only watch unfiltered ones.
                if (screenOff.get()) continue
                val enabled = runCatching { manager?.adapter?.isEnabled == true }.getOrDefault(false)
                if (enabled && _state.value == BleScanState.SCANNING && now - lastResultMs.get() > STALL_MS && now - lastStartMs.get() > MIN_RESTART_MS) {
                    android.util.Log.w("RFWatchBle", "scan stalled ${(now - lastResultMs.get()) / 1000}s with Bluetooth on — restarting")
                    _stallRestarts.value = _stallRestarts.value + 1
                    requestStart()
                }
            }
        }
        awaitClose {
            worker.cancel()
            gatePoller.cancel()
            watchdog.cancel()
            refresher.cancel()
            requests.close()
            env.unregister(btReceiver)
            synchronized(lock) { stopLocked() }
            _state.value = BleScanState.STOPPED
            _health.value = _health.value.copy(status = ScanStatus.STOPPED, detail = "")
        }
    }

    private fun scanErrorName(code: Int): String = when (code) {
        ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "already started"
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "registration failed"
        ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "internal error"
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "feature unsupported"
        SCAN_FAILED_OUT_OF_HW -> "out of hardware resources"
        SCAN_FAILED_TOO_FREQUENTLY -> "scanning too frequently"
        else -> "code $code"
    }

    private companion object {
        const val REFRESH_MS = 4 * 60_000L
        const val STALL_MS = 20_000L
        const val MIN_RESTART_MS = 30_000L
        const val WATCHDOG_TICK_MS = 5_000L
        const val RETRY_MS = 5_000L
        const val MAX_BACKOFF_MS = 5 * 60_000L
        const val ON_SETTLE_MS = 1_500L
        /** Platform limit is 5 startScan() per 30 s per app; keep one in reserve. */
        const val MAX_STARTS_PER_WINDOW = 4
        const val START_WINDOW_MS = 30_000L
        /** ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES (API 26). */
        const val SCAN_FAILED_OUT_OF_HW = 5
        /** ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY (constant public since API 33; value 6). */
        const val SCAN_FAILED_TOO_FREQUENTLY = 6
    }
}
