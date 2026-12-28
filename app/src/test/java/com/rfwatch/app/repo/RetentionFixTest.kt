package com.rfwatch.app.repo

import com.rfwatch.app.data.DeviceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Retention must also forget where the phone was when a kept device row was last heard. */
class RetentionFixTest {
    private fun device(observedAtMs: Long?) = DeviceEntity(
        id = "AA:BB:CC:DD:EE:FF", band = "BLE", displayName = "Tag", lastMac = "AA:BB:CC:DD:EE:FF",
        firstSeenMs = 1_000L, lastSeenMs = 9_000L, lastRssi = -70,
        isOwnDevice = true, nickname = "Keys",
        observedLat = observedAtMs?.let { -27.47 }, observedLon = observedAtMs?.let { 153.02 },
        observedAccuracyM = observedAtMs?.let { 8.0 }, observedAtMs = observedAtMs,
    )

    @Test fun fixOlderThanCutoffIsDroppedAndMarksKept() {
        val out = device(observedAtMs = 4_999L).withoutObservedFixBefore(cutoffMs = 5_000L)
        assertNull(out.observedLat)
        assertNull(out.observedLon)
        assertNull(out.observedAccuracyM)
        assertNull(out.observedAtMs)
        assertEquals(true, out.isOwnDevice)
        assertEquals("Keys", out.nickname)
        assertEquals(9_000L, out.lastSeenMs)
    }

    @Test fun fixAtOrAfterCutoffIsKept() {
        val d = device(observedAtMs = 5_000L)
        assertSame(d, d.withoutObservedFixBefore(cutoffMs = 5_000L))
    }

    @Test fun deviceWithoutFixIsUnchanged() {
        val d = device(observedAtMs = null)
        assertSame(d, d.withoutObservedFixBefore(cutoffMs = Long.MAX_VALUE))
    }
}
