package com.rfwatch.app.scan

import android.Manifest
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
import android.os.SystemClock
import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.BleAdvertisement
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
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

/** Whether BLE scanning is actually running, for the UI. */
enum class BleScanState { SCANNING, BLUETOOTH_OFF, FAILED, STOPPED }

/**
 * Low-latency BLE advertisement scanner with BLE 5 Extended/Coded PHY support and screen-off resilience:
 *  - enables BLE 5 Extended Advertising (`setLegacy(false)`) and `PHY_LE_ALL_SUPPORTED` (1M + 2M + Coded
 *    Long Range Remote ID / beacons) with automatic legacy fallback on controllers that reject extended scans;
 *  - switches to priority hardware `ScanFilter`s when the screen turns off (Android 8.1+ blocks unfiltered
 *    BLE scans with screen off) so police/fire/ambulance/military/drone/tracker alerts keep firing in-pocket;
 *  - follows Bluetooth on/off, restarts every [REFRESH_MS] (4 min) before chipset stalls, and runs a
 *    stall watchdog (20 s screen-on, 5 min screen-off hardware-filtered) spaced ≥[MIN_RESTART_MS] apart,
 *    with [ScanStartLimiter] around every start to stay under Android's 5-in-30s limit.
 */
class BleScanner(private val context: Context) {

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val _state = MutableStateFlow(BleScanState.STOPPED)
    val state: StateFlow<BleScanState> = _state.asStateFlow()
    // Android counts starts per app, so the limit must outlive one scan() (monitoring stopped and restarted).
    private val startLock = Any()
    private val limiter = ScanStartLimiter()
    private val _stallRestarts = MutableStateFlow(0)
    /** How many times the watchdog had to revive a stalled scan (diagnostics). */
    val stallRestarts: StateFlow<Int> = _stallRestarts.asStateFlow()

    /** [step] 0 asks for everything; 1 leaves out the less urgent identifiers; 2 keeps item trackers only. */
    private fun screenOffFilters(step: Int): List<ScanFilter> {
        fun uuid(u16: Int) = ParcelUuid.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(u16))
        fun mfr(cid: Int) = ScanFilter.Builder().setManufacturerData(cid, byteArrayOf(), byteArrayOf()).build()
        fun service(u: ParcelUuid) = listOf(
            ScanFilter.Builder().setServiceData(u, byteArrayOf(), byteArrayOf()).build(),
            ScanFilter.Builder().setServiceUuid(u).build(),
        )
        val trackers = ScreenOffIds.trackerUuids.flatMap { service(uuid(it)) }
        if (step >= 2) return trackers + ScreenOffIds.trackerCompanies.map(::mfr)
        val core = trackers + ScreenOffIds.coreCompanies.map(::mfr) + ScreenOffIds.coreServices.flatMap { service(uuid(it)) }
        if (step == 1) return core
        return core + ScreenOffIds.extraServices.flatMap { service(uuid(it)) } + ScreenOffIds.extraCompanies.map(::mfr) +
            ScreenOffIds.extraServices128.flatMap { service(ParcelUuid.fromString(it)) }
    }

    /** "Nearby devices" (Android 12+); before that the scan permission is granted at install. */
    private fun mayScan(): Boolean = Build.VERSION.SDK_INT < 31 ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // caller gates on BLUETOOTH_SCAN
    fun scan(): Flow<BleSighting> = callbackFlow {
        // The scan state below is guarded by startLock.
        var active: Pair<BluetoothLeScanner, ScanCallback>? = null
        var activeFiltered = false // the active scan asked for the screen-off list, at step activeStep
        var activeStep = 0
        var closed = false
        val missingPermission = java.util.concurrent.atomic.AtomicBoolean(false) // the last start could not scan without it
        var forceLegacy = false // this controller rejects extended scans
        var legacyOnce = false // one failure that may be passing: use legacy for the next start only
        var screenOffStep = 0 // filter list this controller has not refused yet; kept until Bluetooth restarts
        var pendingStart: Job? = null
        var pendingDueMs = 0L
        // The CPU may sleep once the screen is off, and a start that is still waiting would sleep with it, leaving
        // the unfiltered scan, which hears nothing then. Held only while such a start waits, and only for a short
        // time after the screen went off (or a periodic restart), so a failing controller cannot keep the CPU awake.
        val awake = runCatching {
            powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "app:restart")?.apply { setReferenceCounted(false) }
        }.getOrNull()
        var awakeUntilMs = 0L
        fun releaseAwake() { runCatching { if (awake?.isHeld == true) awake.release() } }

        val screenOff = java.util.concurrent.atomic.AtomicBoolean(powerManager?.let { !it.isInteractive } ?: false)
        // Monotonic, so a wall-clock correction cannot blind the stall watchdog.
        val lastResultMs = java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())
        val lastStartMs = java.util.concurrent.atomic.AtomicLong(0L)
        // Set once below; start and failure handling call each other.
        lateinit var onFailed: (ScanCallback, Int) -> Unit

        /**
         * One callback per start. Android keeps a failed callback registered until it is stopped and
         * answers ALREADY_STARTED if it is reused, and a late failure of an old scan must not be
         * mistaken for a failure of the current one.
         */
        fun newCallback() = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                lastResultMs.set(SystemClock.elapsedRealtime())
                val raw = result.scanRecord?.bytes ?: return
                val adv = AdvParser.fromRawAdvBytes(
                    raw,
                    address = result.device.address,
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

            override fun onScanFailed(errorCode: Int) = onFailed(this, errorCode)
        }

        fun stopLocked() {
            active?.let { (scanner, callback) -> runCatching { scanner.stopScan(callback) } }
            active = null
        }

        fun stop() {
            synchronized(startLock) {
                pendingStart?.cancel()
                pendingStart = null
                releaseAwake()
                stopLocked()
            }
        }

        fun startLocked() {
            pendingStart?.cancel()
            pendingStart = null
            releaseAwake()
            if (closed) return
            stopLocked()
            val adapter = manager.adapter
            if (adapter == null || !adapter.isEnabled) { _state.value = BleScanState.BLUETOOTH_OFF; return }
            val scanner = adapter.bluetoothLeScanner ?: run { _state.value = BleScanState.BLUETOOTH_OFF; return }
            // Android may ignore a start without the permission instead of refusing it, which would look like scanning.
            missingPermission.set(!mayScan())
            if (missingPermission.get()) { _state.value = BleScanState.FAILED; return }
            val now = SystemClock.elapsedRealtime()
            limiter.onStart(now)
            lastStartMs.set(now)
            lastResultMs.set(now)
            val filtered = screenOff.get() && Build.VERSION.SDK_INT >= 27
            val filters = if (filtered) screenOffFilters(screenOffStep) else listOf(ScanFilter.Builder().build())
            val extCallback = newCallback()
            val startedExt = !forceLegacy && !legacyOnce && !(filtered && screenOffStep > 0) && runCatching {
                val sb = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                if (adapter.isLeExtendedAdvertisingSupported) sb.setLegacy(false)
                if (adapter.isLeCodedPhySupported || adapter.isLe2MPhySupported) sb.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                scanner.startScan(filters, sb.build(), extCallback)
            }.isSuccess
            legacyOnce = false
            activeFiltered = filtered
            activeStep = if (startedExt) screenOffStep else maxOf(screenOffStep, 1)
            if (startedExt) {
                active = scanner to extCallback
                _state.value = BleScanState.SCANNING
                return
            }
            val fallbackFilters = if (filtered) screenOffFilters(maxOf(screenOffStep, 1)) else null
            val callback = newCallback()
            runCatching {
                scanner.startScan(fallbackFilters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            }.onSuccess { active = scanner to callback; _state.value = BleScanState.SCANNING }
                .onFailure { _state.value = BleScanState.FAILED }
        }

        /**
         * Starts now, or as soon as Android's start limit allows; the current scan runs until then. With the
         * screen off it does not wait for the usual gap: until it runs, nothing may be heard at all.
         */
        fun scheduleStart() {
            synchronized(startLock) {
                val now = SystemClock.elapsedRealtime()
                val urgent = screenOff.get()
                val wait = limiter.delayMs(now, urgent)
                if (wait == 0L) {
                    startLocked()
                    return
                }
                if (urgent && now < awakeUntilMs) runCatching { awake?.acquire(wait + AWAKE_MARGIN_MS) }
                if (pendingStart?.isActive == true && pendingDueMs <= now + wait) return // it reads the screen state when it runs
                pendingStart?.cancel()
                pendingDueMs = now + wait
                pendingStart = launch {
                    delay(wait)
                    synchronized(startLock) {
                        if (!isActive) return@launch
                        pendingStart = null
                        startLocked()
                    }
                }
            }
        }

        onFailed = { callback, errorCode ->
            synchronized(startLock) {
                if (active?.second === callback) {
                    when (errorCode) {
                        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> forceLegacy = true
                        // Also how a controller refuses a filter list it has no room for: ask for less from now on.
                        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED,
                        ScanCallback.SCAN_FAILED_INTERNAL_ERROR,
                        ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES ->
                            if (activeFiltered) screenOffStep = minOf(activeStep + 1, LAST_STEP) else legacyOnce = true
                    }
                    stopLocked()
                    _state.value = BleScanState.FAILED
                    scheduleStart()
                }
            }
        }

        fun allowAwake() = synchronized(startLock) { awakeUntilMs = SystemClock.elapsedRealtime() + AWAKE_WINDOW_MS }

        val btReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_ON -> { synchronized(startLock) { screenOffStep = 0 }; launch { delay(ON_SETTLE_MS); scheduleStart() } }
                        BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> { stop(); _state.value = BleScanState.BLUETOOTH_OFF }
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOff.set(true)
                        allowAwake()
                        if (_state.value == BleScanState.SCANNING || _state.value == BleScanState.FAILED) scheduleStart()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOff.set(false)
                        synchronized(startLock) { releaseAwake() }
                        if (_state.value == BleScanState.SCANNING || _state.value == BleScanState.FAILED) scheduleStart()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(btReceiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") context.registerReceiver(btReceiver, filter)

        scheduleStart()
        val refresher = launch {
            while (isActive) {
                delay(REFRESH_MS)
                allowAwake()
                scheduleStart() // with Bluetooth off this only refreshes the state
            }
        }
        val watchdog = launch {
            while (isActive) {
                delay(WATCHDOG_TICK_MS)
                if (manager.adapter?.isEnabled != true) continue
                if (missingPermission.get()) {
                    if (mayScan()) scheduleStart() // granted in system settings while monitoring runs
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastStartMs.get() <= MIN_RESTART_MS) continue
                if (_state.value != BleScanState.SCANNING) {
                    // Failed, or marked off although Bluetooth is on (its scanner was not ready yet).
                    scheduleStart()
                    continue
                }
                val isScreenOff = screenOff.get()
                val stallMs = if (isScreenOff) SCREEN_OFF_STALL_MS else STALL_MS
                if (now - lastResultMs.get() > stallMs) {
                    android.util.Log.w("RFWatchBle", "scan stalled ${(now - lastResultMs.get()) / 1000}s (screenOff=$isScreenOff) with Bluetooth on — restarting")
                    _stallRestarts.value = _stallRestarts.value + 1
                    scheduleStart()
                }
            }
        }
        awaitClose {
            watchdog.cancel()
            refresher.cancel()
            runCatching { context.unregisterReceiver(btReceiver) }
            synchronized(startLock) { closed = true }
            stop()
            _state.value = BleScanState.STOPPED
        }
    }.buffer(SIGHTING_BUFFER)

    private companion object {
        const val REFRESH_MS = 4 * 60_000L
        const val STALL_MS = 20_000L
        const val SCREEN_OFF_STALL_MS = 5 * 60_000L
        const val MIN_RESTART_MS = 30_000L
        const val WATCHDOG_TICK_MS = 5_000L
        const val LAST_STEP = 2
        /** Covers one full start-limit window (31 s) after the screen goes off. */
        const val AWAKE_WINDOW_MS = 40_000L
        const val AWAKE_MARGIN_MS = 2_000L
        const val ON_SETTLE_MS = 1_500L
        /** Adverts held while a database flush occupies the collector; the default 64 is under a second in a crowd. */
        const val SIGHTING_BUFFER = 1_024
    }
}
