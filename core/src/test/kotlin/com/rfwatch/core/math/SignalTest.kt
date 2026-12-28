package com.rfwatch.core.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalTest {

    @Test
    fun ewmaIgnoresNonFiniteSamples() {
        // Regression: one NaN poisoned the filter forever.
        val f = TimeEwma(1000.0)
        f.update(-60.0, 0)
        f.update(Double.NaN, 500)
        f.update(Double.NEGATIVE_INFINITY, 600)
        assertEquals(-60.0, f.current, 1e-12)
        val v = f.update(-50.0, 1000)
        assertTrue(v.isFinite() && v > -60.0 && v < -50.0)
    }

    @Test
    fun ewmaOutOfOrderTimestampDoesNotRewindClock() {
        val a = TimeEwma(1000.0)
        a.update(0.0, 10_000)
        a.update(10.0, 5_000)          // late packet: dt = 0, no weight
        assertEquals(0.0, a.current, 1e-12)
        a.update(10.0, 11_000)         // dt measured from 10 000, not 5 000
        val b = TimeEwma(1000.0)
        b.update(0.0, 10_000)
        b.update(10.0, 11_000)
        assertEquals(b.current, a.current, 1e-12)
    }

    @Test(expected = IllegalArgumentException::class)
    fun ewmaRejectsZeroTau() {
        TimeEwma(0.0) // used to give 0/0 = NaN on the second sample at the same timestamp
    }

    @Test
    fun ewmaHalfLife() {
        val f = TimeEwma(1000.0)
        f.update(0.0, 0)
        val v = f.update(1.0, 1000)
        assertEquals(1.0 - Math.exp(-1.0), v, 1e-12)
    }

    @Test
    fun fitLineGuards() {
        assertNull(fitLine(doubleArrayOf(1.0, 1.0), doubleArrayOf(0.0, 1.0)))
        assertNull(fitLine(doubleArrayOf(0.0, Double.NaN, 2.0), doubleArrayOf(0.0, 1.0, 2.0)))
        val f = fitLine(doubleArrayOf(0.0, 1.0, 2.0, 3.0), doubleArrayOf(1.0, 3.0, 5.0, 7.0))!!
        assertEquals(2.0, f.slope, 1e-12); assertEquals(1.0, f.intercept, 1e-12); assertEquals(1.0, f.r2, 1e-12)
    }

    @Test
    fun medianIgnoresNaN() {
        assertEquals(2.0, median(listOf(3.0, Double.NaN, 1.0, 2.0)), 0.0)
        assertTrue(median(listOf(Double.NaN)).isNaN())
    }
}
