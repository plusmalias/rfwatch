package com.rfwatch.core.cs

import com.rfwatch.core.math.median
import kotlin.math.abs
import kotlin.math.sqrt

enum class MagLevel { CALIBRATING, NORMAL, ELEVATED, SPIKE }

data class MagReading(
    val magnitudeUt: Double,
    val baselineUt: Double,
    val deltaUt: Double,
    /** Largest change that lasted [MagFieldAnalyzer.holdSamples] samples; one bad sample doesn't count. */
    val peakDeltaUt: Double,
    val level: MagLevel,
    val sampleCount: Int,
    val updatedAtMs: Long,
    /** How long readings have come in since the first baseline was learned. */
    val sweptMs: Long = 0,
    /** Separate places that went over the strong limit, and those that only went over the raised one. */
    val strongSpots: Int = 0,
    val raisedSpots: Int = 0,
    /** Largest change along one of the phone's axes. It stays near zero when the phone lies still. */
    val travelUt: Double = 0.0,
    /** The first baseline of the sweep; 0 until it is known. */
    val startFieldUt: Double = 0.0,
    /** How long the current baseline has been, or was, in the making. */
    val calibratingMs: Long = 0,
    /**
     * False when the phone says its own sensor readings can't be trusted. Once a baseline is learned from such
     * readings it stays false for the whole sweep, because everything after is measured against it.
     */
    val sensorReliable: Boolean = true,
    /** A baseline of this sweep, the first or a later one, was learned where the field wasn't normal for open space. */
    val learnedNearMagnet: Boolean = false,
)

/**
 * Tracks ambient magnetic field magnitude against a rolling median baseline to detect
 * nearby magnets and magnetic metal without absorbing sustained spikes into the baseline, and
 * tallies what one sweep came across.
 *
 * The baseline is learned from at least [calibrationSamples] samples over [minCalibrationMs], and only
 * when they stay within [maxCalibrationSpreadUt] of each other.
 */
class MagFieldAnalyzer(
    val baselineWindow: Int = 40,
    val holdSamples: Int = 3,
    calibrationSamples: Int = DEFAULT_CALIBRATION_SAMPLES,
    private val minCalibrationMs: Long = 0,
    private val maxCalibrationSpreadUt: Double = Double.MAX_VALUE,
) {
    private val maxWindow = baselineWindow.coerceAtLeast(1)
    private val calibrationTarget = minOf(maxWindow, calibrationSamples.coerceAtLeast(1))
    private val requiredHold = holdSamples.coerceAtLeast(1)

    private val baselineSamples = ArrayDeque<Double>(maxWindow)
    private val recentDeltas = ArrayDeque<Double>(requiredHold)
    var calibrated = false
        private set
    private var baselineUt = 0.0
    /** The baseline as first learned. Drift may follow it only so far, or a magnet approached slowly would be learned as normal. */
    private var learnedUt = 0.0
    private var sampleCount = 0
    private var elevatedStreak = 0
    private var spikeStreak = 0
    private var calibrationStartMs: Long? = null
    private var calibratingMs = 0L
    private var lastValidReading: MagReading? = null

    // Kept when the baseline is learned again part-way through a sweep.
    private var peakDeltaUt = 0.0
    private var sweptMs = 0L
    private var lastSampleMs: Long? = null
    private var strongSpots = 0
    private var raisedSpots = 0
    private var inSpot = false
    private var spotIsStrong = false
    private var startFieldUt = 0.0
    private var learnedUnreliably = false
    private var learnedNearMagnet = false
    private var reliableNow = true
    private val low = DoubleArray(3) { Double.MAX_VALUE }
    private val high = DoubleArray(3) { -Double.MAX_VALUE }

    /** Forgets everything: a new sweep. */
    fun reset() {
        rezero()
        sampleCount = 0
        peakDeltaUt = 0.0
        sweptMs = 0
        lastSampleMs = null
        strongSpots = 0
        raisedSpots = 0
        startFieldUt = 0.0
        learnedUnreliably = false
        learnedNearMagnet = false
        low.fill(Double.MAX_VALUE)
        high.fill(-Double.MAX_VALUE)
    }

    /** Learns a new baseline, but keeps what this sweep already found. */
    fun rezero() {
        baselineSamples.clear()
        recentDeltas.clear()
        calibrated = false
        baselineUt = 0.0
        learnedUt = 0.0
        elevatedStreak = 0
        spikeStreak = 0
        calibrationStartMs = null
        calibratingMs = 0
        inSpot = false
        spotIsStrong = false
        lastValidReading = null
    }

    fun push(xUt: Double, yUt: Double, zUt: Double, nowMs: Long, reliable: Boolean = true): MagReading {
        reliableNow = reliable
        val mag = if (xUt.isFinite() && yUt.isFinite() && zUt.isFinite()) {
            sqrt(xUt * xUt + yUt * yUt + zUt * zUt)
        } else {
            Double.NaN
        }

        // Ignore NaN/Inf/zero glitch samples so they do not corrupt baseline or hold streaks.
        if (!mag.isFinite() || mag <= 0.0) {
            return lastValidReading ?: reading(0.0, 0.0, MagLevel.CALIBRATING, nowMs)
        }

        sampleCount++

        if (!calibrated) {
            val startedAt = calibrationStartMs ?: nowMs.also { calibrationStartMs = it }
            calibratingMs = nowMs - startedAt
            val settled = baselineSamples.size >= calibrationTarget && calibratingMs >= minCalibrationMs &&
                baselineSamples.max() - baselineSamples.min() <= maxCalibrationSpreadUt
            if (!settled) {
                appendBaselineSample(mag)
                baselineUt = median(baselineSamples)
                return reading(mag, mag - baselineUt, MagLevel.CALIBRATING, nowMs).also { lastValidReading = it }
            }
            calibrated = true
            if (!reliable) learnedUnreliably = true
            if (!MagSweep.plausibleField(baselineUt)) learnedNearMagnet = true
            learnedUt = baselineUt
            if (startFieldUt == 0.0) startFieldUt = baselineUt
            lastSampleMs = nowMs
        }

        // A longer gap means the sensor stopped, and that time wasn't swept.
        lastSampleMs?.let { val dt = nowMs - it; if (dt in 1..MAX_GAP_MS) sweptMs += dt }
        lastSampleMs = nowMs
        doubleArrayOf(xUt, yUt, zUt).forEachIndexed { i, v -> low[i] = minOf(low[i], v); high[i] = maxOf(high[i], v) }

        val delta = mag - baselineUt
        val absDelta = abs(delta)
        recentDeltas.addLast(absDelta)
        while (recentDeltas.size > requiredHold) recentDeltas.removeFirst()
        if (recentDeltas.size == requiredHold) peakDeltaUt = maxOf(peakDeltaUt, recentDeltas.min())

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
        tally(level)

        // Slowly adapt the baseline only on calm NORMAL readings so sustained spikes are
        // never absorbed into the reference field.
        if (level == MagLevel.NORMAL && absDelta < ELEVATED_DELTA_UT) {
            appendBaselineSample(mag)
            val med = median(baselineSamples)
            baselineUt = (baselineUt + BASELINE_DRIFT_ALPHA * (med - baselineUt)).coerceIn(learnedUt - MAX_DRIFT_UT, learnedUt + MAX_DRIFT_UT)
        }

        return reading(mag, delta, level, nowMs).also { lastValidReading = it }
    }

    /** One place counts once, until the field has clearly calmed down again. */
    private fun tally(level: MagLevel) {
        if (level == MagLevel.NORMAL) {
            if (recentDeltas.max() < SPOT_END_UT) inSpot = false
            return
        }
        if (!inSpot) { inSpot = true; spotIsStrong = false; raisedSpots++ }
        if (level == MagLevel.SPIKE && !spotIsStrong) { spotIsStrong = true; raisedSpots--; strongSpots++ }
    }

    private fun reading(mag: Double, delta: Double, level: MagLevel, nowMs: Long) = MagReading(
        magnitudeUt = mag,
        baselineUt = baselineUt,
        deltaUt = delta,
        peakDeltaUt = peakDeltaUt,
        level = level,
        sampleCount = sampleCount,
        updatedAtMs = nowMs,
        sweptMs = sweptMs,
        strongSpots = strongSpots,
        raisedSpots = raisedSpots,
        travelUt = (0..2).maxOf { high[it] - low[it] }.coerceAtLeast(0.0),
        startFieldUt = startFieldUt,
        calibratingMs = calibratingMs,
        sensorReliable = !learnedUnreliably && (calibrated || reliableNow),
        learnedNearMagnet = learnedNearMagnet,
    )

    private fun appendBaselineSample(value: Double) {
        baselineSamples.addLast(value)
        while (baselineSamples.size > maxWindow) {
            baselineSamples.removeFirst()
        }
    }

    companion object {
        private const val DEFAULT_CALIBRATION_SAMPLES = 10
        const val ELEVATED_DELTA_UT = 15.0
        const val SPIKE_DELTA_UT = 35.0
        private const val SPOT_END_UT = 10.0
        private const val BASELINE_DRIFT_ALPHA = 0.1
        private const val MAX_DRIFT_UT = 8.0
        private const val MAX_GAP_MS = 1_000L
    }
}

/**
 * Takes the phone's own correction out of an uncalibrated magnetometer sample, holding that correction fixed
 * once the baseline is learned. Android keeps adjusting it, which makes calibrated readings jump and can
 * teach the phone to ignore a magnet it is held against.
 */
class HeldBias {
    private val held = DoubleArray(3)

    /** [values] are a TYPE_MAGNETIC_FIELD_UNCALIBRATED event: raw x, y, z and then the estimated bias of each. */
    fun apply(values: FloatArray, hold: Boolean): DoubleArray {
        if (!hold) for (i in 0..2) held[i] = values[i + 3].toDouble()
        return DoubleArray(3) { values[it] - held[it] }
    }
}

/** Decides what a sweep may claim, and writes the line saved in the event log. */
object MagSweep {
    const val MIN_SWEEP_MS = 10_000L
    private const val MIN_TRAVEL_UT = 5.0

    /** Parts of a saved line that are read back. Never reword one. */
    const val PARTLY = "only partly checked"
    const val BEGAN_NEAR = "began close to something magnetic"
    const val SENSOR_OFF = "sensor needed calibrating"

    /** Earth's field is about 25 to 65 µT; outside this range something else is adding to it. */
    fun plausibleField(ut: Double): Boolean = ut in 20.0..70.0

    /** Whether the sweep was measured against a field that something magnetic was already adding to. */
    fun beganNearMagnet(r: MagReading): Boolean = r.learnedNearMagnet || !plausibleField(r.startFieldUt)

    /** Why a sweep doesn't say enough, or null when it does. */
    fun problem(r: MagReading?): String? = when {
        r == null -> "the sensor sent no readings"
        r.startFieldUt == 0.0 -> "the starting reading never settled. Hold the phone still, away from metal, until the sweep begins"
        r.level == MagLevel.CALIBRATING -> "the new starting reading never settled, so nothing you passed after that was checked. Hold the phone still, away from metal, until it is learned"
        r.sweptMs < MIN_SWEEP_MS -> "the sweep was too short. Sweep for at least ${MIN_SWEEP_MS / 1000} seconds"
        r.travelUt < MIN_TRAVEL_UT -> "the phone hardly moved. Pass it slowly over the places you want to check"
        else -> null
    }

    fun line(r: MagReading, finished: Boolean): String = buildString {
        append("Magnetic sweep: ").append(if (finished) "finished" else "stopped early")
        append(", ${r.sweptMs / 1000} s, ${r.strongSpots} strong, ${r.raisedSpots} raised, ")
        append("largest change ${Math.round(r.peakDeltaUt)} µT, starting field ${Math.round(r.startFieldUt)} µT")
        if (problem(r) != null) append(" · $PARTLY")
        if (beganNearMagnet(r)) append(" · $BEGAN_NEAR")
        if (!r.sensorReliable) append(" · $SENSOR_OFF")
    }
}
