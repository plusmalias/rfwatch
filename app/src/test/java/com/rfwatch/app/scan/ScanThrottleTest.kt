package com.rfwatch.app.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanThrottleTest {

    @Test fun bleLimiterAllowsFourStartsPer30s() {
        val l = ScanRateLimiter(4, 30_000)
        repeat(4) { i -> assertTrue("start $i", l.tryAcquire(i * 1_000L)) }
        assertFalse(l.tryAcquire(4_000))
        // Oldest start (t=0) leaves the window at t=30 000.
        assertEquals(26_000L, l.delayUntilAllowed(4_000))
        assertEquals(1L, l.delayUntilAllowed(29_999))
        assertEquals(0L, l.delayUntilAllowed(30_000))
        assertTrue(l.tryAcquire(30_000))
        assertEquals(4, l.startsInWindow(30_000))
        assertEquals(1, l.startsInWindow(59_000))
    }

    @Test fun backoffDoublesAndCaps() {
        val b = Backoff(5_000, 60_000)
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), List(6) { b.next() })
        b.reset()
        assertEquals(5_000L, b.next())
    }

    @Test fun wifiForegroundFourPerTwoMinutes() {
        val s = WifiScanScheduler(minIntervalMs = 30_000)
        var t = 0L
        repeat(4) {
            assertEquals(0L, s.delayUntilAllowed(t, foreground = true, throttleEnabled = true))
            s.record(t); t += 30_000
        }
        // 5th scan at t=120 000 would be the 5th inside 2 min (+5 s guard): must wait until 125 000.
        assertEquals(5_000L, s.delayUntilAllowed(120_000, foreground = true, throttleEnabled = true))
        assertEquals(0L, s.delayUntilAllowed(125_000, foreground = true, throttleEnabled = true))
    }

    @Test fun wifiBackgroundOnePerThirtyMinutes() {
        val s = WifiScanScheduler(minIntervalMs = 30_000)
        assertEquals(0L, s.delayUntilAllowed(0, foreground = false, throttleEnabled = true))
        s.record(0)
        assertEquals(30 * 60_000L - 60_000L, s.delayUntilAllowed(60_000, foreground = false, throttleEnabled = true))
        assertEquals(0L, s.delayUntilAllowed(30 * 60_000L, foreground = false, throttleEnabled = true))
    }

    @Test fun wifiThrottleDisabledOnlyRespectsMinInterval() {
        val s = WifiScanScheduler(minIntervalMs = 30_000)
        repeat(10) { i -> s.record(i * 30_000L) }
        assertEquals(0L, s.delayUntilAllowed(300_000, foreground = false, throttleEnabled = false))
        assertEquals(20_000L, s.delayUntilAllowed(280_000, foreground = true, throttleEnabled = false))
    }
}
