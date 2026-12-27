package com.rfwatch.app.repo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CooldownsTest {
    @Test fun clockSetBackDoesNotSilenceAlerts() {
        assertTrue(cooledDown(1_000, null, 60_000))
        assertFalse(cooledDown(100_000, 50_000, 60_000))
        assertTrue(cooledDown(110_000, 50_000, 60_000))
        assertFalse("slightly late advert", cooledDown(50_000, 60_000, 60_000))
        assertFalse("Wi-Fi result two minutes old", cooledDown(1_000_000, 1_120_000, 60_000))
        assertTrue("clock set back an hour", cooledDown(6_400_000, 10_000_000, 60_000))
    }

    @Test fun quietEntryDoesNotHoldBackALoudAlert() {
        val c = LoudAwareCooldown(600_000)
        assertTrue(c.allow("d", 0, loud = false))
        assertTrue(c.allow("d", 1_000, loud = true))
        assertFalse(c.allow("d", 2_000, loud = true))
        assertFalse(c.allow("d", 3_000, loud = false))
        assertTrue(c.allow("d", 700_000, loud = false))
    }
}
