package com.rfwatch.app.scan

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.rfwatch.core.cs.HeldBias
import com.rfwatch.core.cs.MagFieldAnalyzer
import com.rfwatch.core.cs.MagReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Passive 3-axis magnetometer reader (zero extra permissions) backed by [MagFieldAnalyzer]. Uses the
 * uncalibrated sensor with a [HeldBias] where there is one, else the calibrated one. Handles devices
 * without a magnetometer cleanly and always unregisters its listener in [stop].
 */
class MagFieldScanner(context: Context) {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val calibratedSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val rawSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)

    private val lock = Any()
    // About 2 s at the ~60 ms this asks for, and never less than 2 s on a phone that delivers faster.
    private val analyzer = MagFieldAnalyzer(calibrationSamples = 20, minCalibrationMs = 2_000, maxCalibrationSpreadUt = 8.0)
    private val bias = HeldBias()

    private val _reading = MutableStateFlow<MagReading?>(null)
    val reading: StateFlow<MagReading?> = _reading.asStateFlow()

    val hasSensor: Boolean get() = rawSensor != null || calibratedSensor != null

    @Volatile private var running = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            synchronized(lock) {
                if (!running) return
                val field = when {
                    event.sensor.type == Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED && v.size >= 6 -> bias.apply(v, hold = analyzer.calibrated)
                    v.size >= 3 -> DoubleArray(3) { v[it].toDouble() }
                    else -> return
                }
                // The sensor's own clock: nobody can set it, and it isn't delayed by a busy phone.
                _reading.value = analyzer.push(
                    field[0], field[1], field[2], event.timestamp / 1_000_000,
                    reliable = event.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE,
                )
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** Starts a new sweep from nothing. */
    fun start() {
        val sm = sensorManager ?: return
        synchronized(lock) {
            if (running) return
            analyzer.reset()
            _reading.value = null
            running = listOfNotNull(rawSensor, calibratedSensor).any { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        }
    }

    /** The last [reading] stays, so the finished sweep can be read from it. */
    fun stop() {
        synchronized(lock) {
            if (!running) return
            running = false
            runCatching { sensorManager?.unregisterListener(listener) }
        }
    }

    /** Learns a new baseline here; what the sweep already found is kept. */
    fun resetBaseline() {
        synchronized(lock) { analyzer.rezero() }
    }
}
