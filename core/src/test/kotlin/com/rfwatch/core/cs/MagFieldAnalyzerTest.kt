package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MagFieldAnalyzerTest {

    @Test
    fun calibratesThenDetectsElevatedAndSpikeAfterHold() {
        val analyzer = MagFieldAnalyzer(baselineWindow = 10, holdSamples = 3)
        var t = 0L

        // Calibrate around 45 uT (30, 30, 15 => sqrt(900+900+225)=45).
        repeat(10) {
            val r = analyzer.push(30.0, 30.0, 15.0, t)
            assertEquals(MagLevel.CALIBRATING, r.level)
            t += 100L
        }

        val normal = analyzer.push(30.0, 30.0, 15.0, t)
        assertEquals(MagLevel.NORMAL, normal.level)
        assertEquals(45.0, normal.baselineUt, 0.01)

        // Elevated (+20 uT => 65 uT) needs 3 consecutive samples.
        assertEquals(MagLevel.NORMAL, analyzer.push(65.0, 0.0, 0.0, t + 100L).level)
        assertEquals(MagLevel.NORMAL, analyzer.push(65.0, 0.0, 0.0, t + 200L).level)
        assertEquals(MagLevel.ELEVATED, analyzer.push(65.0, 0.0, 0.0, t + 300L).level)

        // Spike (+45 uT => 90 uT) needs 3 consecutive samples.
        assertEquals(MagLevel.ELEVATED, analyzer.push(90.0, 0.0, 0.0, t + 400L).level)
        assertEquals(MagLevel.ELEVATED, analyzer.push(90.0, 0.0, 0.0, t + 500L).level)
        val spike = analyzer.push(90.0, 0.0, 0.0, t + 600L)
        assertEquals(MagLevel.SPIKE, spike.level)
        assertEquals(45.0, spike.peakDeltaUt, 0.01)
    }

    @Test
    fun sustainedMagnetSpikeIsNotAbsorbedIntoBaseline() {
        val analyzer = MagFieldAnalyzer(baselineWindow = 10, holdSamples = 3)
        var t = 0L
        repeat(10) {
            analyzer.push(0.0, 0.0, 50.0, t)
            t += 100L
        }
        var last = analyzer.push(0.0, 0.0, 50.0, t)
        assertEquals(50.0, last.baselineUt, 0.01)

        // Sustain a +50 uT magnet spike for 60 samples (well past baselineWindow).
        repeat(60) {
            t += 100L
            last = analyzer.push(0.0, 0.0, 100.0, t)
        }
        assertEquals(MagLevel.SPIKE, last.level)
        assertEquals(50.0, last.baselineUt, 0.01)
        assertEquals(50.0, last.deltaUt, 0.01)
        assertEquals(50.0, last.peakDeltaUt, 0.01)
    }

    @Test
    fun guardsNanInfAndZeroGlitchSamples() {
        val analyzer = MagFieldAnalyzer(baselineWindow = 5, holdSamples = 2)
        // Before any valid sample, glitches return safe calibrating reading and don't increment count.
        val initGlitch = analyzer.push(Double.NaN, 0.0, 0.0, 100L)
        assertEquals(MagLevel.CALIBRATING, initGlitch.level)
        assertEquals(0, initGlitch.sampleCount)

        analyzer.push(Double.POSITIVE_INFINITY, 0.0, 0.0, 200L)
        val zeroGlitch = analyzer.push(0.0, 0.0, 0.0, 300L)
        assertEquals(0, zeroGlitch.sampleCount)

        repeat(5) { i ->
            analyzer.push(40.0, 0.0, 0.0, 400L + i * 100L)
        }
        val valid = analyzer.push(40.0, 0.0, 0.0, 900L)
        assertEquals(MagLevel.NORMAL, valid.level)
        assertEquals(6, valid.sampleCount)

        // Glitches after calibration must not change baseline, peak, or sample count.
        val afterNan = analyzer.push(Double.NaN, 40.0, 0.0, 1_000L)
        val afterInf = analyzer.push(1e300, 1e300, 0.0, 1_100L)
        val afterZero = analyzer.push(0.0, 0.0, 0.0, 1_200L)
        assertEquals(6, afterNan.sampleCount)
        assertEquals(6, afterInf.sampleCount)
        assertEquals(6, afterZero.sampleCount)
        assertEquals(40.0, afterZero.baselineUt, 0.01)
        assertEquals(0.0, afterZero.peakDeltaUt, 0.01)

        // Reset clears peak and state.
        analyzer.push(90.0, 0.0, 0.0, 1_300L)
        assertTrue(analyzer.push(90.0, 0.0, 0.0, 1_400L).peakDeltaUt >= 49.0)
        analyzer.reset()
        val resetReading = analyzer.push(40.0, 0.0, 0.0, 1_500L)
        assertEquals(MagLevel.CALIBRATING, resetReading.level)
        assertEquals(1, resetReading.sampleCount)
        assertEquals(0.0, resetReading.peakDeltaUt, 0.001)
    }
}
