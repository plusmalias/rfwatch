package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/** One device found by Classic (BR/EDR) inquiry. */
data class ClassicFound(
    val address: String,
    val name: String?,
    val deviceClass: Int?,
    val rssi: Int,
    /** BluetoothDevice.DEVICE_TYPE_* (CLASSIC / LE / DUAL / UNKNOWN). */
    val type: Int,
)

/**
 * On-demand Classic Bluetooth discovery. Card skimmers mostly use Classic serial modules, which
 * the always-on BLE scanner cannot see. Inquiry runs in ~12 s cycles and is restarted until
 * [durationMs] elapses; it briefly competes with BLE scanning, so it is only run when asked.
 */
class ClassicScanner(
    private val context: Context,
    private val env: ScanEnvironment = ScanEnvironment(context),
) {

    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val _health = MutableStateFlow(ScanHealth())
    /** Why the last [discover] produced nothing (permission, Bluetooth off, no adapter) — for the UI. */
    val health: StateFlow<ScanHealth> = _health.asStateFlow()

    @SuppressLint("MissingPermission") // CLASSIC_DISCOVERY permissions verified via env.missing() first
    fun discover(durationMs: Long = 25_000L): Flow<ClassicFound> = callbackFlow {
        val bt = adapter
        if (bt == null) {
            _health.value = ScanHealth(ScanStatus.UNSUPPORTED, "No Bluetooth adapter")
            close(); return@callbackFlow
        }
        val missing = env.missing(ScanPermissions.Operation.CLASSIC_DISCOVERY)
        if (missing.isNotEmpty()) {
            _health.value = ScanHealth(ScanStatus.PERMISSION_MISSING, "Nearby devices / location permission needed", missing)
            close(); return@callbackFlow
        }
        if (!runCatching { bt.isEnabled }.getOrDefault(false)) {
            _health.value = ScanHealth(ScanStatus.RADIO_OFF, "Bluetooth is off")
            close(); return@callbackFlow
        }
        val running = AtomicBoolean(true)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        val device: BluetoothDevice = (if (android.os.Build.VERSION.SDK_INT >= 33)
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)) ?: return
                        val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                        val cls: BluetoothClass? = if (android.os.Build.VERSION.SDK_INT >= 33)
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS, BluetoothClass::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS)
                        val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: runCatching { device.name }.getOrNull()
                        val address = runCatching { device.address }.getOrNull() ?: return
                        trySend(
                            ClassicFound(
                                address, name, cls?.deviceClass,
                                if (rssi == Short.MIN_VALUE.toInt()) -100 else rssi,
                                runCatching { device.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN),
                            )
                        )
                    }
                    // Inquiry lasts ~12 s; keep cycling until the timer closes the flow.
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> if (running.get()) runCatching { bt.startDiscovery() }
                }
            }
        }
        env.registerSystemReceiver(receiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        })
        val started = try {
            bt.cancelDiscovery(); bt.startDiscovery()
        } catch (e: SecurityException) { false } catch (e: Exception) { false }
        _health.value = if (started) ScanHealth(ScanStatus.OK, "Classic inquiry running", lastStartMs = System.currentTimeMillis())
        else ScanHealth(ScanStatus.BACKING_OFF, "startDiscovery() was refused by the Bluetooth stack")
        if (!started) close()
        val timer = launch { delay(durationMs); close() }
        awaitClose {
            running.set(false)
            timer.cancel()
            env.unregister(receiver) // before cancelDiscovery so DISCOVERY_FINISHED cannot restart it
            runCatching { bt.cancelDiscovery() }
            if (_health.value.status == ScanStatus.OK) _health.value = _health.value.copy(status = ScanStatus.STOPPED)
        }
    }
}
