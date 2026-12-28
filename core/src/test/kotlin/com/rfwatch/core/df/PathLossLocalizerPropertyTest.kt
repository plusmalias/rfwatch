package com.rfwatch.core.df

import com.rfwatch.core.geo.angularDiffDeg
import com.rfwatch.core.math.LinAlg
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PathLossLocalizerPropertyTest {

    /** L-shaped drive: 10 samples east along y = −70, then 10 north along x = 150. */
    private fun lPath(): List<Pair<Double, Double>> =
        (0 until 10).map { -150.0 + it * (300.0 / 9) to -70.0 } +
            (0 until 10).map { 150.0 to -70.0 + it * (190.0 / 9) }

    private fun simulate(
        path: List<Pair<Double, Double>>, ex: Double, en: Double, p0: Double, n: Double, sigma: Double, rng: Random,
    ) = path.map { (e, nth) ->
        val d = hypot(e - ex, nth - en).coerceAtLeast(1.0)
        EnuSample(e, nth, p0 - 10.0 * n * log10(d) + rng.nextGaussian() * sigma)
    }

    private fun mahalanobis2(fit: LocalizationFit, ex: Double, en: Double): Double {
        val inv = LinAlg.inverse(fit.covXY)!!
        val dx = ex - fit.east; val dy = en - fit.north
        return dx * (inv[0][0] * dx + inv[0][1] * dy) + dy * (inv[1][0] * dx + inv[1][1] * dy)
    }

    @Test
    fun recoversRandomTransmittersInsideTheDriveWithinTolerance() {
        val rng = Random(2024)
        var worst = 0.0
        repeat(40) {
            val ex = rng.nextDouble() * 200 - 100
            val en = rng.nextDouble() * 120 - 50
            val p0 = -45.0 + rng.nextGaussian() * 5
            val n = 2.2 + rng.nextDouble() * 1.2
            val fit = PathLossLocalizer.locate(simulate(lPath(), ex, en, p0, n, 2.0, rng))
            val err = hypot(fit.east - ex, fit.north - en)
            worst = maxOf(worst, err)
            assertFalse("fallback for ($ex,$en)", fit.usedFallback)
            assertTrue("error $err m for emitter at ($ex,$en)", err < 60.0)
            assertTrue(fit.n in PathLossLocalizer.N_MIN..PathLossLocalizer.N_MAX)
        }
    }

    @Test
    fun noiseFreeDataConvergesExactly() {
        // Regression: a perfect fit drove the cost to ~0, every later step was "rejected", λ blew
        // up and the fit reported converged = false (halving the user-facing confidence).
        val fit = PathLossLocalizer.locate(simulate(lPath(), 20.0, 10.0, -42.0, 2.6, 0.0, Random(1)))
        assertTrue("converged", fit.converged)
        assertFalse(fit.usedFallback)
        assertEquals(20.0, fit.east, 0.5); assertEquals(10.0, fit.north, 0.5)
        assertEquals(2.6, fit.n, 0.02)
        assertTrue(fit.rmsResidualDb < 0.05)
    }

    @Test
    fun estimateIsEquivariantUnderRotationAndTranslation() {
        val rng = Random(77)
        val base = simulate(lPath(), 30.0, 0.0, -40.0, 2.7, 3.0, rng)
        val f0 = PathLossLocalizer.locate(base)
        for (deg in listOf(37.0, 90.0, 181.0, 300.0)) {
            val r = Math.toRadians(deg)
            val tx = 1234.0; val ty = -987.0
            fun rot(e: Double, n: Double) = (e * cos(r) - n * sin(r) + tx) to (e * sin(r) + n * cos(r) + ty)
            val moved = base.map { s -> val (e, n) = rot(s.east, s.north); s.copy(east = e, north = n) }
            val f1 = PathLossLocalizer.locate(moved)
            val (ee, en) = rot(f0.east, f0.north)
            assertEquals("east after $deg°", ee, f1.east, 0.5)
            assertEquals("north after $deg°", en, f1.north, 0.5)
            assertEquals(f0.n, f1.n, 1e-3)
            assertEquals(f0.ellipse.semiMajorM, f1.ellipse.semiMajorM, 0.05 * f0.ellipse.semiMajorM)
            // Ellipse axis turns by −deg in compass terms (math-plane CCW rotation = compass CCW).
            val expected = ((f0.ellipse.orientationDeg - deg) % 180.0 + 180.0) % 180.0
            val d = angularDiffDeg(f1.ellipse.orientationDeg * 2, expected * 2) / 2
            assertTrue("orientation ${f1.ellipse.orientationDeg} vs $expected", d < 2.0)
        }
    }

    @Test
    fun ellipseCoverageMatchesStated95Percent() {
        // Monte-Carlo: the truth should fall inside the ellipse ≈95 % of the time. Allow slack for
        // the non-linearity of the model and the small number of trials.
        val rng = Random(31337)
        val trials = 150
        var inside = 0
        repeat(trials) {
            val fit = PathLossLocalizer.locate(simulate(lPath(), 0.0, 0.0, -40.0, 2.7, 4.0, rng))
            if (mahalanobis2(fit, 0.0, 0.0) <= PathLossLocalizer.ELLIPSE_K * PathLossLocalizer.ELLIPSE_K) inside++
        }
        val frac = inside.toDouble() / trials
        assertTrue("coverage $frac should be near 0.95", frac >= 0.85)
    }

    @Test
    fun ellipseFromKnownCovariance() {
        val k = PathLossLocalizer.ELLIPSE_K
        assertEquals(2.4477, k, 1e-4)
        // σ_east = 10, σ_north = 5 → major axis points east (bearing 90).
        val e1 = PathLossLocalizer.ellipseFrom(arrayOf(doubleArrayOf(100.0, 0.0), doubleArrayOf(0.0, 25.0)))
        assertEquals(10 * k, e1.semiMajorM, 1e-9); assertEquals(5 * k, e1.semiMinorM, 1e-9)
        assertEquals(90.0, e1.orientationDeg, 1e-9)
        // Major north.
        assertEquals(0.0, PathLossLocalizer.ellipseFrom(arrayOf(doubleArrayOf(25.0, 0.0), doubleArrayOf(0.0, 100.0))).orientationDeg, 1e-9)
        // Positive correlation east↔north → NE/SW axis (45°); negative → NW/SE (135°).
        assertEquals(45.0, PathLossLocalizer.ellipseFrom(arrayOf(doubleArrayOf(50.0, 40.0), doubleArrayOf(40.0, 50.0))).orientationDeg, 1e-9)
        assertEquals(135.0, PathLossLocalizer.ellipseFrom(arrayOf(doubleArrayOf(50.0, -40.0), doubleArrayOf(-40.0, 50.0))).orientationDeg, 1e-9)
        // Rounding-negative / non-finite input never produces NaN.
        val neg = PathLossLocalizer.ellipseFrom(arrayOf(doubleArrayOf(1.0, 1.0), doubleArrayOf(1.0, 1.0 - 1e-17)))
        assertFalse(neg.semiMinorM.isNaN())
        val inf = PathLossLocalizer.ellipseFrom(arrayOf(doubleArrayOf(Double.NaN, 0.0), doubleArrayOf(0.0, 1.0)))
        assertFalse(inf.semiMajorM.isNaN())
    }

    @Test
    fun nonFiniteSamplesAreIgnored() {
        val rng = Random(4)
        val clean = simulate(lPath(), 10.0, 5.0, -40.0, 2.7, 2.0, rng)
        val dirty = clean + listOf(
            EnuSample(Double.NaN, 0.0, -60.0),
            EnuSample(0.0, 0.0, Double.NEGATIVE_INFINITY),
            EnuSample(0.0, 0.0, -60.0, rttDistanceM = Double.NaN),
        )
        val a = PathLossLocalizer.locate(clean)
        val b = PathLossLocalizer.locate(dirty.filterIndexed { i, _ -> i != dirty.lastIndex } )
        assertEquals(a.east, b.east, 1e-9); assertEquals(a.north, b.north, 1e-9)
        val c = PathLossLocalizer.locate(dirty)
        assertTrue(c.east.isFinite() && c.north.isFinite() && c.ellipse.semiMajorM.isFinite())
    }

    @Test
    fun collinearDriveIsFlaggedAndEllipseCoversMirror() {
        // One straight road: the emitter 60 m north and its mirror 60 m south fit equally well.
        val path = (0 until 20).map { -200.0 + it * 20.0 to 0.0 }
        val fit = PathLossLocalizer.locate(simulate(path, 30.0, 60.0, -40.0, 2.7, 1.0, Random(8)))
        assertTrue("mirror ambiguity must be reported", fit.mirrorAmbiguous)
        assertFalse("solver must leave the road (saddle) and converge", fit.usedFallback)
        assertEquals(60.0, kotlin.math.abs(fit.north), 15.0)
        // Both the truth and its mirror image lie within the reported ellipse.
        val k2 = PathLossLocalizer.ELLIPSE_K * PathLossLocalizer.ELLIPSE_K
        assertTrue(mahalanobis2(fit, 30.0, 60.0) <= k2)
        assertTrue(mahalanobis2(fit, 30.0, -60.0) <= k2)
    }

    @Test
    fun wellSpreadDriveIsNotFlaggedCollinear() {
        val fit = PathLossLocalizer.locate(simulate(lPath(), 0.0, 0.0, -40.0, 2.7, 2.0, Random(3)))
        assertFalse(fit.mirrorAmbiguous)
    }

    @Test
    fun weightedCentroidSurvivesVeryWeakSignals() {
        // Regression: 10^(−400/10) underflowed to 0 and the centroid fell back to a plain mean.
        val c = PathLossLocalizer.weightedCentroid(listOf(EnuSample(0.0, 0.0, -400.0), EnuSample(100.0, 0.0, -410.0)))
        assertEquals(100.0 / 11.0, c.first, 1e-6)
    }
}
