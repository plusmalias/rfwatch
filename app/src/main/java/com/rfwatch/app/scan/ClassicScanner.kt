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
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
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
    /** This phone is paired with it. */
    val paired: Boolean = false,
)

/** Why a [ClassicScanner.discover] run ended. Only [COMPLETED] means "nothing found" is a real result;
 * [REFUSED] also covers a scan Android would not let continue part-way, or let run for less than half its time. */
enum class ClassicScanEnd { COMPLETED, BLUETOOTH_OFF, REFUSED }

/** Whether discovery ran for enough of a check for "nothing found" to mean something. */
internal fun listenedEnough(ranMs: Long, durationMs: Long): Boolean = ranMs >= durationMs / 2

/**
 * On-demand Bluetooth discovery. The skimmers found with Bluetooth mostly used Classic serial modules,
 * which the always-on BLE scanner cannot see; Android's discovery also lists some BLE devices. Inquiry runs in ~12 s cycles and is restarted until
 * its time is up; it briefly competes with BLE scanning, so it is only run when asked.
 */
class ClassicScanner(private val context: Context) {

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    /** [onEnd] is told why the run ended, just before the flow completes; not called if the caller cancels. */
    @SuppressLint("MissingPermission") // caller gates on BLUETOOTH_SCAN / CONNECT
    fun discover(durationMs: Long = 25_000L, onEnd: (ClassicScanEnd) -> Unit = {}): Flow<ClassicFound> = callbackFlow {
        val bt = adapter
        if (bt == null || !bt.isEnabled) { onEnd(ClassicScanEnd.BLUETOOTH_OFF); close(); return@callbackFlow }
        val listening = AtomicBoolean(false)
        var retry: Job? = null // main thread only, like the receiver
        val ended = AtomicBoolean(false)
        val last = HashMap<String, ClassicFound>() // main thread only
        fun startDiscovery() = listening.set(runCatching { bt.startDiscovery() || bt.isDiscovering }.getOrDefault(false))
        fun end(reason: ClassicScanEnd) { if (ended.compareAndSet(false, true)) { onEnd(reason); close() } }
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
                        val found = ClassicFound(
                            device.address, name, cls?.let { it.deviceClass or (it.majorDeviceClass) },
                            if (rssi == Short.MIN_VALUE.toInt()) -100 else rssi,
                            runCatching { device.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN),
                            runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false),
                        )
                        last[found.address] = found
                        trySend(found)
                    }
                    // A device's name can arrive after the device itself.
                    BluetoothDevice.ACTION_NAME_CHANGED -> {
                        val device: BluetoothDevice = (if (android.os.Build.VERSION.SDK_INT >= 33)
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)) ?: return
                        val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: return
                        val named = last[device.address]?.takeIf { it.name != name }?.copy(name = name) ?: return
                        last[device.address] = named
                        trySend(named)
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        startDiscovery()
                        if (!listening.get() && retry?.isActive != true) retry = launch {
                            while (!listening.get()) { delay(RETRY_MS); startDiscovery() }
                        }
                    }
                    BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> end(ClassicScanEnd.BLUETOOTH_OFF)
                    }
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        })
        runCatching { bt.cancelDiscovery() }
        startDiscovery()
        val timer = launch {
            // [listening] only says that the last start was accepted, so ask Android whether discovery is really running.
            val until = SystemClock.elapsedRealtime() + durationMs
            var ranMs = 0L
            while (SystemClock.elapsedRealtime() < until) {
                delay(TICK_MS)
                if (runCatching { bt.isDiscovering }.getOrDefault(false)) ranMs += TICK_MS
            }
            end(if (listening.get() && listenedEnough(ranMs, durationMs)) ClassicScanEnd.COMPLETED else ClassicScanEnd.REFUSED)
        }
        awaitClose {
            timer.cancel()
            retry?.cancel()
            // First: cancelling announces "finished", which the receiver answers by starting again.
            runCatching { context.unregisterReceiver(receiver) }
            runCatching { bt.cancelDiscovery() }
        }
    }

    private companion object {
        const val RETRY_MS = 1_000L
        const val TICK_MS = 250L
    }
}
