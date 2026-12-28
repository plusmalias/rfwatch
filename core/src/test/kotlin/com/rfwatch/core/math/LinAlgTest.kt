package com.rfwatch.core.math

import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinAlgTest {

    private fun residual(a: Array<DoubleArray>, x: DoubleArray, b: DoubleArray): Double {
        val ax = LinAlg.matVec(a, x)
        return ax.indices.maxOf { abs(ax[it] - b[it]) }
    }

    @Test
    fun zeroLeadingPivotNeedsRowSwap() {
        val a = arrayOf(doubleArrayOf(0.0, 1.0), doubleArrayOf(1.0, 0.0))
        val x = LinAlg.solve(a, doubleArrayOf(3.0, 7.0))!!
        assertEquals(7.0, x[0], 1e-12); assertEquals(3.0, x[1], 1e-12)
    }

    @Test
    fun singularAndNonFiniteReturnNull() {
        val sing = arrayOf(doubleArrayOf(1.0, 2.0), doubleArrayOf(2.0, 4.0))
        assertNull(LinAlg.solve(sing, doubleArrayOf(1.0, 2.0)))
        assertNull(LinAlg.inverse(sing))
        val nan = arrayOf(doubleArrayOf(Double.NaN, 0.0), doubleArrayOf(0.0, 1.0))
        assertNull(LinAlg.solve(nan, doubleArrayOf(1.0, 1.0)))
        assertNull(LinAlg.inverse(nan))
        assertNull(LinAlg.solve(arrayOf(doubleArrayOf(1.0)), doubleArrayOf(Double.POSITIVE_INFINITY)))
        assertNull(LinAlg.inverse(arrayOf(doubleArrayOf(0.0))))
    }

    @Test
    fun singularityTestIsScaleInvariant() {
        // Regression: the absolute 1e-12 pivot cut-off rejected this perfectly conditioned (κ = 2)
        // matrix purely because its entries are small…
        val tiny = arrayOf(doubleArrayOf(2e-13, 0.0), doubleArrayOf(0.0, 1e-13))
        val x = LinAlg.solve(tiny, doubleArrayOf(2e-13, 3e-13))
        assertNotNull("well-conditioned small-scale matrix must solve", x)
        assertEquals(1.0, x!![0], 1e-9); assertEquals(3.0, x[1], 1e-9)
        assertNotNull(LinAlg.inverse(tiny))
        // …and accepted this numerically singular one (κ ≈ 4e13: rows differ by 1e-13 relative)
        // because its entries are large.
        val big = arrayOf(doubleArrayOf(1e6, 1e6), doubleArrayOf(1e6, 1e6 + 1e-7))
        assertNull(LinAlg.solve(big, doubleArrayOf(1.0, 2.0)))
    }

    @Test
    fun randomSystemsSolveAndInvertAccurately() {
        val rng = Random(17)
        repeat(300) {
            val n = 1 + rng.nextInt(4)
            val a = Array(n) { DoubleArray(n) { rng.nextGaussian() } }
            for (i in 0 until n) a[i][i] += 3.0 // keep conditioning sane
            val scale = Math.pow(10.0, rng.nextInt(17) - 8.0)
            for (r in a) for (j in r.indices) r[j] *= scale
            val b = DoubleArray(n) { rng.nextGaussian() * scale }
            val x = LinAlg.solve(a, b)!!
            assertTrue(residual(a, x, b) <= 1e-9 * scale)
            val inv = LinAlg.inverse(a)!!
            val id = LinAlg.matMul(a, inv)
            for (i in 0 until n) for (j in 0 until n) assertEquals(if (i == j) 1.0 else 0.0, id[i][j], 1e-9)
        }
    }

    @Test
    fun symEig2ReconstructsMatrix() {
        val rng = Random(23)
        repeat(1000) {
            val a = rng.nextGaussian() * 10; val c = rng.nextGaussian() * 10
            val b = if (it % 10 == 0) 0.0 else rng.nextGaussian() * 10
            val (l1, l2, th) = LinAlg.symEig2(a, b, c)
            assertTrue(l1 >= l2)
            assertTrue(th > -Math.PI / 2 - 1e-12 && th <= Math.PI / 2 + 1e-12)
            val cs = cos(th); val sn = sin(th)
            // R·diag(l1,l2)·Rᵀ
            val ra = l1 * cs * cs + l2 * sn * sn
            val rb = (l1 - l2) * cs * sn
            val rc = l1 * sn * sn + l2 * cs * cs
            assertEquals(a, ra, 1e-9); assertEquals(b, rb, 1e-9); assertEquals(c, rc, 1e-9)
        }
        // Nearly equal eigenvalues: the tr²/4 − det form went negative from cancellation here.
        val (l1, l2, _) = LinAlg.symEig2(1e8, 1e-4, 1e8)
        assertTrue(l1 >= l2 && l2 > 0)
    }
}
