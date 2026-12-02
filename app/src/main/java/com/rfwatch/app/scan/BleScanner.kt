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
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.BleAdvertisement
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

/** Whether BLE scanning is actually running, for the UI. */
enum class BleScanState { SCANNING, BLUETOOTH_OFF, FAILED, STOPPED }

/**
 * Low-latency BLE advertisement scanner with BLE 5 Extended/Coded PHY support and screen-off resilience:
 *  - enables BLE 5 Extended Advertising (`setLegacy(false)`) and `PHY_LE_ALL_SUPPORTED` (1M + 2M + Coded
 *    Long Range Remote ID / beacons) with automatic legacy fallback on controllers that reject extended scans;
 *  - switches to priority hardware `ScanFilter`s when the screen turns off (Android 8.1+ blocks unfiltered
 *    BLE scans with screen off) so police/fire/ambulance/military/drone/tracker alerts keep firing in-pocket;
 *  - follows Bluetooth on/off, restarts every [REFRESH_MS] (4 min) before chipset stalls, and runs a
 *    20 s stall watchdog spaced ≥[MIN_RESTART_MS] apart.
 */
class BleScanner(private val context: Context) {

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val _state = MutableStateFlow(BleScanState.STOPPED)
    val state: StateFlow<BleScanState> = _state.asStateFlow()
    private val _stallRestarts = MutableStateFlow(0)
    /** How many times the watchdog had to revive a stalled scan (diagnostics). */
    val stallRestarts: StateFlow<Int> = _stallRestarts.asStateFlow()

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

    @SuppressLint("MissingPermission") // caller gates on BLUETOOTH_SCAN
    fun scan(): Flow<BleSighting> = callbackFlow {
        var active: BluetoothLeScanner? = null
        var forceLegacy = false
        var screenOff = powerManager?.let { !it.isInteractive } ?: false
        val lastResultMs = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val lastStartMs = java.util.concurrent.atomic.AtomicLong(0L)
        lateinit var callback: ScanCallback

        fun stop() {
            runCatching { active?.stopScan(callback) }
            active = null
        }

        fun start() {
            stop()
            val adapter = manager.adapter
            if (adapter == null || !adapter.isEnabled) { _state.value = BleScanState.BLUETOOTH_OFF; return }
            val scanner = adapter.bluetoothLeScanner ?: run { _state.value = BleScanState.BLUETOOTH_OFF; return }
            lastStartMs.set(System.currentTimeMillis())
            lastResultMs.set(lastStartMs.get())
            val filters = if (screenOff && Build.VERSION.SDK_INT >= 27) screenOffFilters(compact = false)
            else listOf(ScanFilter.Builder().build())
            val startedExt = !forceLegacy && runCatching {
                val sb = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                if (adapter.isLeExtendedAdvertisingSupported) sb.setLegacy(false)
                if (adapter.isLeCodedPhySupported || adapter.isLe2MPhySupported) sb.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                scanner.startScan(filters, sb.build(), callback)
            }.isSuccess
            if (startedExt) {
                active = scanner
                _state.value = BleScanState.SCANNING
                return
            }
            val fallbackFilters = if (screenOff && Build.VERSION.SDK_INT >= 27) screenOffFilters(compact = true) else null
            runCatching {
                scanner.startScan(fallbackFilters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            }.onSuccess { active = scanner; _state.value = BleScanState.SCANNING }
                .onFailure { _state.value = BleScanState.FAILED }
        }

        callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                lastResultMs.set(System.currentTimeMillis())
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

            override fun onScanFailed(errorCode: Int) {
                if (errorCode == SCAN_FAILED_FEATURE_UNSUPPORTED || errorCode == SCAN_FAILED_APPLICATION_REGISTRATION_FAILED) {
                    forceLegacy = true
                }
                _state.value = BleScanState.FAILED
                active = null
                launch { delay(RETRY_MS); start() }
            }
        }

        val btReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_ON -> launch { delay(ON_SETTLE_MS); start() }
                        BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> { stop(); _state.value = BleScanState.BLUETOOTH_OFF }
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOff = true
                        if (_state.value == BleScanState.SCANNING) start()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOff = false
                        if (_state.value == BleScanState.SCANNING || _state.value == BleScanState.FAILED) start()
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

        start()
        val refresher = launch {
            while (isActive) {
                delay(REFRESH_MS)
                if (_state.value == BleScanState.SCANNING || _state.value == BleScanState.FAILED) start()
            }
        }
        val watchdog = launch {
            while (isActive) {
                delay(WATCHDOG_TICK_MS)
                val now = System.currentTimeMillis()
                val enabled = manager.adapter?.isEnabled == true
                if (enabled && _state.value == BleScanState.SCANNING && now - lastResultMs.get() > STALL_MS && now - lastStartMs.get() > MIN_RESTART_MS) {
                    android.util.Log.w("RFWatchBle", "scan stalled ${(now - lastResultMs.get()) / 1000}s with Bluetooth on — restarting")
                    _stallRestarts.value = _stallRestarts.value + 1
                    start()
                }
            }
        }
        awaitClose {
            watchdog.cancel()
            refresher.cancel()
            runCatching { context.unregisterReceiver(btReceiver) }
            stop()
            _state.value = BleScanState.STOPPED
        }
    }

    private companion object {
        const val REFRESH_MS = 4 * 60_000L
        const val STALL_MS = 20_000L
        const val MIN_RESTART_MS = 30_000L
        const val WATCHDOG_TICK_MS = 5_000L
        const val RETRY_MS = 5_000L
        const val ON_SETTLE_MS = 1_500L
    }
}
