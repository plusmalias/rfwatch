package com.rfwatch.core.df

import com.rfwatch.core.geo.angularDiffDeg
import com.rfwatch.core.model.Band
import com.rfwatch.core.model.GpsFix
import com.rfwatch.core.model.HeadingSource
import com.rfwatch.core.model.RadioObservation
import com.rfwatch.core.model.SensorAccuracy
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression and property tests for the sweep fit, heading fusion, radar and drive-by gating. */
class DfRegressionTest {

    private fun sweep(phi: Double, from: Double, to: Double, step: Double, sigma: Double, seed: Long, offset: Double = 0.0): SweepResult {
        val rng = Random(seed)
        val hs = ArrayList<Double>(); val rs = ArrayList<Double>()
        var t = from
        while (t < to) {
            hs.add(t + offset)
            rs.add(-60.0 + 10.0 * cos(Math.toRadians(t - phi)) + rng.nextGaussian() * sigma)
            t += step
        }
        return SweepFit.fit(hs.toDoubleArray(), rs.toDoubleArray())
    }

    @Test
    fun sweepPeakAcrossNorthWraps() {
        for (phi in listOf(355.0, 0.0, 3.0, 359.9)) {
            val r = sweep(phi, 0.0, 360.0, 2.0, 1.0, 1)
            assertNotNull(r.bearingDeg)
            assertTrue("phi $phi → ${r.bearingDeg}", angularDiffDeg(r.bearingDeg!!, phi) < 3.0)
            assertTrue(r.bearingDeg!! >= 0.0 && r.bearingDeg!! < 360.0)
        }
    }

    @Test
    fun sweepBearingIsRotationEquivariant() {
        // Rotating every heading (and the emitter) by δ rotates the bearing by δ, even when the
        // headings are given unnormalised (negative / > 360).
        val base = sweep(137.0, 0.0, 360.0, 3.0, 2.0, 5).bearingDeg!!
        for (delta in listOf(-725.0, -90.0, 33.0, 400.0)) {
            val rng = Random(5)
            val hs = ArrayList<Double>(); val rs = ArrayList<Double>()
            var t = 0.0
            while (t < 360.0) {
                hs.add(t + delta)
                rs.add(-60.0 + 10.0 * cos(Math.toRadians(t - 137.0)) + rng.nextGaussian() * 2.0)
                t += 3.0
            }
            val r = SweepFit.fit(hs.toDoubleArray(), rs.toDoubleArray()).bearingDeg!!
            // Bin boundaries move with δ, so allow a few degrees of binning difference.
            assertTrue("δ=$delta: $r vs ${base + delta}", angularDiffDeg(r, base + delta) < 3.0)
        }
    }

    @Test
    fun guidedEightStepSweepHasNoBinCentreBias() {
        // Guided mode samples exactly 0°, 45°, …; using the nominal 10° sector centres (5°, 45°,
        // 95°, …) biased the fitted bearing. Bin angles are now the mean heading of their samples.
        val hs = ArrayList<Double>(); val rs = ArrayList<Double>()
        for (k in 0 until 8) repeat(5) {
            val h = k * 45.0
            hs.add(h); rs.add(-60.0 + 10.0 * cos(Math.toRadians(h - 20.0)))
        }
        val r = SweepFit.fit(hs.toDoubleArray(), rs.toDoubleArray())
        assertEquals(20.0, r.bearingDeg!!, 1e-6)
        assertEquals(10.0, r.amplitudeDb, 1e-6)
    }

    @Test
    fun partialSweepGivesNoBearing() {
        // Regression: three adjacent sectors fit a 3-parameter cosine exactly (R² = 1), so a 30°
        // wiggle produced a confident bearing anywhere on the circle.
        val r = sweep(200.0, 0.0, 30.0, 1.0, 0.5, 2)
        assertNull("30° of turn must not yield a bearing", r.bearingDeg)
        assertEquals(0.0, r.confidence, 0.0)
        // Half a turn (largest gap 180° > 150°) is still not enough.
        assertNull(sweep(90.0, 0.0, 180.0, 2.0, 0.5, 3).bearingDeg)
    }

    @Test
    fun sweepIgnoresNonFiniteSamples() {
        val good = sweep(80.0, 0.0, 360.0, 4.0, 1.0, 4)
        val rng = Random(4)
        val hs = ArrayList<Double>(); val rs = ArrayList<Double>()
        var t = 0.0
        while (t < 360.0) {
            hs.add(t); rs.add(-60.0 + 10.0 * cos(Math.toRadians(t - 80.0)) + rng.nextGaussian())
            t += 4.0
        }
        hs.add(Double.NaN); rs.add(-20.0)
        hs.add(10.0); rs.add(Double.NaN)
        val r = SweepFit.fit(hs.toDoubleArray(), rs.toDoubleArray())
        assertEquals(good.bearingDeg!!, r.bearingDeg!!, 1e-9)
    }

    @Test
    fun headingFusionDeclinationSignAndWrap() {
        // East declination (+) adds: magnetic 355° + 11.6° = 6.6° true.
        val h = HeadingFusion.fuse(355.0, 11.6, SensorAccuracy.HIGH, 50.0, null)
        assertEquals(HeadingSource.COMPASS, h.source)
        assertEquals(6.6, h.deg!!, 1e-9)
        // West declination (−) subtracts across north: 5° − 12° = 353°.
        assertEquals(353.0, HeadingFusion.fuse(5.0, -12.0, SensorAccuracy.HIGH, 50.0, null).deg!!, 1e-9)
    }

    @Test
    fun headingFusionTreatsNaNAsMissing() {
        val gps = GpsFix(0.0, 0.0, 5.0, 0, bearingDeg = 90.0, speedMps = 0.5)
        val h = HeadingFusion.fuse(Double.NaN, 11.0, SensorAccuracy.HIGH, 50.0, gps)
        assertEquals(HeadingSource.GPS_BEARING, h.source)
        assertEquals(90.0, h.deg!!, 1e-9)
        val none = HeadingFusion.fuse(10.0, Double.NaN, SensorAccuracy.HIGH, 50.0, null)
        assertNull(none.deg)
        assertEquals(HeadingSource.NONE, none.source)
        // NaN field magnitude = disturbed, NaN GPS bearing = no bearing.
        val nanGps = GpsFix(0.0, 0.0, 5.0, 0, bearingDeg = Double.NaN, speedMps = 10.0)
        assertNull(HeadingFusion.fuse(10.0, 0.0, SensorAccuracy.HIGH, Double.NaN, nanGps).deg)
    }

    @Test
    fun radarIgnoresNaNHeadings() {
        val r = RadarTracker()
        r.observe("a", -60, Double.NaN, 0)
        r.observeHeading(Double.NaN, 0)
        assertEquals("NaN must not mark the north bin as swept", 0, r.turnCoverageMask(0))
    }

    @Test
    fun radarBearingWrapsAcrossNorth() {
        val r = RadarTracker()
        var t = 0L
        for (k in 0 until 72) {
            val h = k * 5.0
            val rssi = (-60 + 12 * cos(Math.toRadians(h - 358.0))).toInt()
            r.observe("a", rssi, h, t); t += 300
        }
        val b = r.bearing("a", t)!!
        assertTrue("bearing ${b.deg}", angularDiffDeg(b.deg, 358.0) < 10.0)
    }

    private fun obs(lat: Double, lon: Double, rssi: Int, t: Long, acc: Double = 5.0) =
        RadioObservation("d", Band.BLE, rssi, t, fix = GpsFix(lat, lon, acc, t))

    @Test
    fun driveByAcrossAntimeridianIsNotRejectedOrMisframed() {
        // Regression: the lat/lon bounding box of a drive across ±180° was ~40 000 km "wide" and the
        // frame was anchored at lon ≈ 0 (the arithmetic mean of 179.99 and −179.99).
        val rng = Random(6)
        val lat0 = -16.8
        val mPerDegLon = 111_195.0 * cos(Math.toRadians(lat0))
        val emitterE = 20.0; val emitterN = 40.0
        val path = (0 until 10).map { -150.0 + it * 30.0 to -70.0 } + (0 until 10).map { 150.0 to -70.0 + it * 20.0 }
        val observations = path.mapIndexed { i, (e, n) ->
            val d = hypot(e - emitterE, n - emitterN).coerceAtLeast(1.0)
            val rssi = (-40.0 - 27.0 * log10(d) + rng.nextGaussian()).toInt()
            var lon = 180.0 + e / mPerDegLon
            if (lon >= 180.0) lon -= 360.0
            obs(lat0 + n / 111_195.0, lon, rssi, i * 1000L)
        }
        val est = DriveByEstimator.estimate(observations, null, 20_000L)
        assertEquals(est.reason, EstimateStatus.LOCATED, est.status)
        val eLon = est.lon!!
        val dE = com.rfwatch.core.geo.wrapLonDeltaDeg(eLon - 180.0) * mPerDegLon
        val dN = (est.lat!! - lat0) * 111_195.0
        assertTrue("estimate ($dE,$dN) should be near ($emitterE,$emitterN)", hypot(dE - emitterE, dN - emitterN) < 40.0)
    }

    @Test
    fun centroidAcrossAntimeridianStaysLocal() {
        val obsList = listOf(
            obs(-16.8, 179.9999, -50, 0), obs(-16.8, -179.9999, -52, 1000), obs(-16.8001, 179.9998, -55, 2000),
        )
        val est = RssiCentroidLocator.estimate(obsList)!!
        assertTrue("lon ${est.lon} must be near ±180", kotlin.math.abs(kotlin.math.abs(est.lon) - 180.0) < 0.001)
        assertTrue("radius ${est.radiusM} must be local", est.radiusM < 200.0)
    }
}
