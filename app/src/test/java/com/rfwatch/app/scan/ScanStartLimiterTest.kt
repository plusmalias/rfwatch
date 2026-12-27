package com.rfwatch.app.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanStartLimiterTest {

    @Test fun firstStartIsImmediateAndRepeatsAreSpaced() {
        val l = ScanStartLimiter()
        assertEquals(0L, l.delayMs(1_000))
        l.onStart(1_000)
        assertEquals(4_000L, l.delayMs(2_000))
        assertEquals(0L, l.delayMs(6_000))
    }

    @Test fun constantRetriesNeverReachAndroidsFiveStartsInThirtySeconds() {
        val l = ScanStartLimiter()
        val starts = ArrayList<Long>()
        for (now in 0L..300_000L step 500L) if (l.delayMs(now) == 0L) { l.onStart(now); starts += now }
        assertTrue(starts.size > 20)
        starts.windowed(5).forEach { assertTrue("$it", it.last() - it.first() > 30_000) }
    }
}
