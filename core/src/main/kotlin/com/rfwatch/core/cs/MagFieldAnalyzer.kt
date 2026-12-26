package com.rfwatch.core.cs

import com.rfwatch.core.math.median
import kotlin.math.abs
import kotlin.math.sqrt

enum class MagLevel { CALIBRATING, NORMAL, ELEVATED, SPIKE }

data class MagReading(
    val magnitudeUt: Double,
    val baselineUt: Double,
    val deltaUt: Double,
    val peakDeltaUt: Double,
    val level: MagLevel,
    val sampleCount: Int,
    val updatedAtMs: Long,
)

/**
 * Tracks ambient magnetic field magnitude against a rolling median baseline to detect
 * nearby ferromagnetic or powered electronics anomalies without absorbing sustained spikes
 * into the baseline.
 */
class MagFieldAnalyzer(
    val baselineWindow: Int = 40,
    val holdSamples: Int = 3,
) {
    private val maxWindow = baselineWindow.coerceAtLeast(1)
    private val calibrationTarget = minOf(maxWindow, DEFAULT_CALIBRATION_SAMPLES)
    private val requiredHold = holdSamples.coerceAtLeast(1)

    private val baselineSamples = ArrayDeque<Double>(maxWindow)
    private var baselineUt = 0.0
    private var peakDeltaUt = 0.0
    private var sampleCount = 0
    private var elevatedStreak = 0
    private var spikeStreak = 0
    private var lastValidReading: MagReading? = null

    fun reset() {
        baselineSamples.clear()
        baselineUt = 0.0
        peakDeltaUt = 0.0
        sampleCount = 0
        elevatedStreak = 0
        spikeStreak = 0
        lastValidReading = null
    }

    fun push(xUt: Double, yUt: Double, zUt: Double, nowMs: Long): MagReading {
        val mag = if (xUt.isFinite() && yUt.isFinite() && zUt.isFinite()) {
            sqrt(xUt * xUt + yUt * yUt + zUt * zUt)
        } else {
            Double.NaN
        }

        // Ignore NaN/Inf/zero glitch samples so they do not corrupt baseline or hold streaks.
        if (!mag.isFinite() || mag <= 0.0) {
            return lastValidReading ?: MagReading(
                magnitudeUt = 0.0,
                baselineUt = baselineUt,
                deltaUt = 0.0,
                peakDeltaUt = peakDeltaUt,
                level = MagLevel.CALIBRATING,
                sampleCount = sampleCount,
                updatedAtMs = nowMs,
            )
        }

        sampleCount++

        if (sampleCount <= calibrationTarget) {
            appendBaselineSample(mag)
            baselineUt = median(baselineSamples)
            val delta = mag - baselineUt
            val reading = MagReading(
                magnitudeUt = mag,
                baselineUt = baselineUt,
                deltaUt = delta,
                peakDeltaUt = peakDeltaUt,
                level = MagLevel.CALIBRATING,
                sampleCount = sampleCount,
                updatedAtMs = nowMs,
            )
            lastValidReading = reading
            return reading
        }

        val delta = mag - baselineUt
        val absDelta = abs(delta)
        if (absDelta > peakDeltaUt) {
            peakDeltaUt = absDelta
        }

        when {
            absDelta >= SPIKE_DELTA_UT -> {
                spikeStreak++
                elevatedStreak++
            }
            absDelta >= ELEVATED_DELTA_UT -> {
                spikeStreak = 0
                elevatedStreak++
            }
            else -> {
                spikeStreak = 0
                elevatedStreak = 0
            }
        }

        val level = when {
            spikeStreak >= requiredHold -> MagLevel.SPIKE
            elevatedStreak >= requiredHold -> MagLevel.ELEVATED
            else -> MagLevel.NORMAL
        }

        // Slowly adapt the baseline only on calm NORMAL readings so sustained spikes are
        // never absorbed into the reference field.
        if (level == MagLevel.NORMAL && absDelta < ELEVATED_DELTA_UT) {
            appendBaselineSample(mag)
            val med = median(baselineSamples)
            baselineUt += BASELINE_DRIFT_ALPHA * (med - baselineUt)
        }

        val reading = MagReading(
            magnitudeUt = mag,
            baselineUt = baselineUt,
            deltaUt = delta,
            peakDeltaUt = peakDeltaUt,
            level = level,
            sampleCount = sampleCount,
            updatedAtMs = nowMs,
        )
        lastValidReading = reading
        return reading
    }

    private fun appendBaselineSample(value: Double) {
        baselineSamples.addLast(value)
        while (baselineSamples.size > maxWindow) {
            baselineSamples.removeFirst()
        }
    }

    companion object {
        private const val DEFAULT_CALIBRATION_SAMPLES = 10
        private const val ELEVATED_DELTA_UT = 15.0
        private const val SPIKE_DELTA_UT = 35.0
        private const val BASELINE_DRIFT_ALPHA = 0.1
    }
}
