package com.rfwatch.app.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PurgeClockTest {
    private val day = 24 * 60 * 60_000L
    private val now = 20_000 * day
    private val used = PurgeClock(trustedMs = now)

    @Test fun ordinaryUseKeepsPurging() {
        var c = PurgeClock()
        for (i in 0..40) c = c.check(now + i * day / 4, null).also { assertTrue(it.purge) }.next
        assertTrue("phone off for a day and a half", c.check(c.trustedMs + day * 3 / 2, null).purge)
    }

    @Test fun aDateSetYearsAheadNeverPurges() {
        val first = used.check(now + 900 * day, null)
        assertFalse(first.purge)
        assertFalse("six hours later", first.next.check(now + 900 * day + day / 4, null).purge)
        val corrected = first.next.check(now + day, null)
        assertTrue(corrected.purge)
        assertEquals(PurgeClock(now + day), corrected.next)
        assertFalse("the earlier doubt does not count towards a new one", corrected.next.check(now + 910 * day, null).purge)
    }

    @Test fun returningAfterALongBreakPurgesOnceTheClockHasRunOn() {
        var c = used
        val back = now + 200 * day
        val purged = (0..14).map { i -> c.check(back + i * day / 4, null).also { c = it.next }.purge }
        assertEquals(12, purged.indexOf(true))
        assertTrue(purged.drop(12).all { it })
    }

    @Test fun someoneWhoOpensTheAppOnceAWeekStillGetsAPurge() {
        val first = used.check(now + 7 * day, null)
        assertFalse(first.purge)
        assertTrue(first.next.check(now + 14 * day, null).purge)
    }

    @Test fun satelliteTimeSettlesIt() {
        val back = now + 200 * day
        assertTrue(used.check(back, back - 60_000).purge)
        assertFalse(used.check(back, now + day).purge)
        val waited = PurgeClock(now, back, back + 2 * day)
        assertFalse("satellites disagree with a clock that ran on", waited.check(back + 4 * day, now + 4 * day).purge)
    }

    @Test fun leapingAgainStartsTheWaitAfresh() {
        val first = used.check(now + 400 * day, null).next
        assertFalse(first.check(now + 800 * day, null).purge)
    }

    @Test fun aClockThatIsBehindIsHarmlessAndIsNotLeftInCharge() {
        val behind = used.check(now - 5_000 * day, null)
        assertTrue(behind.purge)
        assertFalse("back to a normal date: checked again before purging", behind.next.check(now, null).purge)
    }

    @Test fun survivesStorage() {
        val c = PurgeClock(5, 6, 7)
        assertEquals(c, PurgeClock.decode(c.encode()))
        assertEquals(PurgeClock(), PurgeClock.decode(null))
        assertEquals(PurgeClock(), PurgeClock.decode("x"))
    }
}
