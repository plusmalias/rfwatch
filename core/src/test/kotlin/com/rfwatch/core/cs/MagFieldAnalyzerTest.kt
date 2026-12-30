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

    /** Feeds samples 60 ms apart, like the phone. */
    private class Sweep(val analyzer: MagFieldAnalyzer = MagFieldAnalyzer(calibrationSamples = 20, minCalibrationMs = 2_000, maxCalibrationSpreadUt = 8.0)) {
        var t = 1_000L
        lateinit var last: MagReading
        fun push(x: Double, y: Double = 0.0, n: Int = 1) = apply { repeat(n) { last = analyzer.push(x, y, 0.0, t); t += 60 } }
    }

    @Test
    fun oneBadSampleIsNotAPeakOrASpot() {
        val s = Sweep().push(48.0, n = 60).push(400.0).push(48.0, n = 20)
        assertEquals(0.0, s.last.peakDeltaUt, 0.01)
        assertEquals(0, s.last.strongSpots + s.last.raisedSpots)
    }

    @Test
    fun aStartThatKeepsChangingIsNotLearned() {
        val s = Sweep()
        repeat(200) { s.push(if (it % 2 == 0) 40.0 else 60.0) }
        assertEquals(MagLevel.CALIBRATING, s.last.level)
        assertEquals(0L, s.last.sweptMs)
        assertTrue(MagSweep.problem(s.last)!!.contains("never settled"))
        s.push(48.0, n = 45)
        assertEquals(MagLevel.NORMAL, s.last.level)
        assertEquals(48.0, s.last.startFieldUt, 0.01)
    }

    @Test
    fun learningTakesTwoSecondsEvenOnAFastSensor() {
        val a = MagFieldAnalyzer(calibrationSamples = 20, minCalibrationMs = 2_000, maxCalibrationSpreadUt = 8.0)
        for (ms in 0L until 2_000L step 5) assertEquals(MagLevel.CALIBRATING, a.push(48.0, 0.0, 0.0, ms).level)
        assertEquals(MagLevel.NORMAL, a.push(48.0, 0.0, 0.0, 2_000).level)
    }

    @Test
    fun eachPlaceIsCountedOnceAndKeptWhenTheBaselineIsSetAgain() {
        val s = Sweep().push(48.0, n = 60)
        s.push(70.0, n = 5).push(100.0, n = 10).push(70.0, n = 5).push(48.0, n = 10) // one magnet, in and out
        s.push(66.0, n = 6).push(61.0, n = 2).push(66.0, n = 6).push(48.0, n = 10) // one weak place, wavering
        assertEquals(1, s.last.strongSpots)
        assertEquals(1, s.last.raisedSpots)
        s.analyzer.rezero()
        s.push(50.0, n = 60)
        assertEquals(1, s.last.strongSpots)
        assertEquals(52.0, s.last.peakDeltaUt, 0.01)
        assertEquals(48.0, s.last.startFieldUt, 0.01)
        s.analyzer.reset()
        s.push(50.0, n = 60)
        assertEquals(0, s.last.strongSpots + s.last.raisedSpots)
        assertEquals(0.0, s.last.peakDeltaUt, 0.01)
    }

    @Test
    fun aMagnetApproachedSlowlyIsNotLearnedAsNormal() {
        val s = Sweep().push(48.0, n = 60)
        var x = 48.0
        while (x < 75.0) { s.push(x); x += 0.03 } // half a µT a second
        s.push(75.0, n = 100)
        assertEquals(1, s.last.strongSpots + s.last.raisedSpots)
    }

    @Test
    fun aSweepNeedsTimeMovementAndReadings() {
        assertTrue(MagSweep.problem(null) != null)
        val still = Sweep().push(48.0, n = 300)
        assertTrue(MagSweep.problem(still.last)!!.contains("hardly moved"))
        val short = Sweep().push(48.0, n = 60).push(0.0, 48.0, n = 20)
        assertTrue(MagSweep.problem(short.last)!!.contains("too short"))
        val good = Sweep().push(48.0, n = 150).push(0.0, 48.0, n = 150)
        assertEquals(null, MagSweep.problem(good.last))
        // Time the sensor was silent isn't time swept.
        val gap = Sweep().push(48.0, n = 60)
        gap.t += 60_000
        gap.push(0.0, 48.0, n = 5)
        assertTrue(gap.last.sweptMs < 5_000)
    }

    @Test
    fun aNewStartingPointThatNeverSettlesIsNotAResult() {
        val s = Sweep().push(48.0, n = 150).push(0.0, 48.0, n = 150)
        assertEquals(null, MagSweep.problem(s.last))
        s.analyzer.rezero()
        repeat(100) { s.push(if (it % 2 == 0) 40.0 else 60.0) }
        assertTrue(MagSweep.problem(s.last)!!.contains("new starting reading never settled"))
        assertTrue(MagSweep.PARTLY in MagSweep.line(s.last, true))
        s.push(48.0, n = 60)
        assertEquals(null, MagSweep.problem(s.last))
        assertTrue(MagSweep.PARTLY !in MagSweep.line(s.last, true))
    }

    @Test
    fun aNewStartingPointTakenOnAMagnetIsRemembered() {
        val s = Sweep().push(48.0, n = 60)
        assertTrue(!MagSweep.beganNearMagnet(s.last))
        s.analyzer.rezero()
        s.push(180.0, n = 60)
        assertEquals(48.0, s.last.startFieldUt, 0.01)
        assertTrue(MagSweep.beganNearMagnet(s.last))
        assertTrue(MagSweep.BEGAN_NEAR in MagSweep.line(s.last, true))
        s.analyzer.rezero()
        s.push(48.0, n = 60)
        assertTrue("part of the sweep was still measured against it", MagSweep.beganNearMagnet(s.last))
        s.analyzer.reset()
        s.push(48.0, n = 60)
        assertTrue(!MagSweep.beganNearMagnet(s.last))
    }

    @Test
    fun theBiasIsHeldOnceTheBaselineIsLearned() {
        val b = HeldBias()
        assertEquals(48.0, b.apply(floatArrayOf(148f, 0f, 0f, 100f, 0f, 0f), hold = false)[0], 0.01)
        // The phone "learns" a magnet: its bias moves by 40, which must not hide the magnet.
        assertEquals(88.0, b.apply(floatArrayOf(188f, 0f, 0f, 140f, 0f, 0f), hold = true)[0], 0.01)
        assertEquals(48.0, b.apply(floatArrayOf(188f, 0f, 0f, 140f, 0f, 0f), hold = false)[0], 0.01)
    }

    @Test
    fun aBaselineLearnedFromAnUnreliableSensorTaintsTheWholeSweep() {
        val a = MagFieldAnalyzer()
        repeat(10) { a.push(48.0, 0.0, 0.0, it * 60L, reliable = false) }
        assertTrue(!a.push(48.0, 0.0, 0.0, 600, reliable = false).sensorReliable)
        assertTrue("recovering later doesn't mend it", !a.push(48.0, 0.0, 0.0, 660, reliable = true).sensorReliable)
        a.reset()
        assertTrue(!a.push(48.0, 0.0, 0.0, 700, reliable = false).sensorReliable)
        repeat(10) { a.push(48.0, 0.0, 0.0, 760 + it * 60L, reliable = true) }
        assertTrue(a.push(48.0, 0.0, 0.0, 1_400, reliable = true).sensorReliable)
    }
}
