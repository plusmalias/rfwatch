package com.rfwatch.app.scan

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.rfwatch.core.cs.MagFieldAnalyzer
import com.rfwatch.core.cs.MagReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Passive 3-axis magnetometer reader (`Sensor.TYPE_MAGNETIC_FIELD`, zero extra permissions)
 * backed by [MagFieldAnalyzer]. Handles devices without a magnetometer cleanly and always
 * unregisters its listener in [stop].
 */
class MagFieldScanner(context: Context) {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val magnetometer: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val lock = Any()
    private val analyzer = MagFieldAnalyzer()

    private val _reading = MutableStateFlow<MagReading?>(null)
    val reading: StateFlow<MagReading?> = _reading.asStateFlow()

    val hasSensor: Boolean get() = magnetometer != null

    @Volatile private var running = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_MAGNETIC_FIELD) return
            val x = event.values.getOrNull(0)?.toDouble() ?: return
            val y = event.values.getOrNull(1)?.toDouble() ?: return
            val z = event.values.getOrNull(2)?.toDouble() ?: return
            val nowMs = System.currentTimeMillis()
            val sample = synchronized(lock) {
                analyzer.push(x, y, z, nowMs)
            }
            _reading.value = sample
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun start() {
        val sm = sensorManager ?: return
        val sensor = magnetometer ?: return
        synchronized(lock) {
            if (running) return
            running = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!running) return
            running = false
            runCatching { sensorManager?.unregisterListener(listener) }
        }
    }

    fun resetBaseline() {
        synchronized(lock) {
            analyzer.reset()
        }
        _reading.value = null
    }
}
