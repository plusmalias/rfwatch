package com.rfwatch.app.scan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerRingPolicyTest {

    private val flags = "020106"

    @Test fun classifiedTrackerAlwaysRingable() {
        assertTrue(TrackerRingPolicy.supportsRing(true, "", null))
    }

    @Test fun dultServiceDataQualifies() {
        // len 5, type 0x16 service data, UUID 0xFCB2 little-endian (B2 FC), 2 payload bytes.
        assertTrue(TrackerRingPolicy.supportsRing(false, "", flags + "0516B2FC0102"))
    }

    @Test fun googleFmdnNeedsTrackerFrameType() {
        assertTrue(TrackerRingPolicy.supportsRing(false, "", flags + "0516AAFE4011"))
        // Plain Eddystone-URL (frame 0x10) beacon is not a tracker.
        assertFalse(TrackerRingPolicy.supportsRing(false, "", flags + "0516AAFE1000"))
    }

    @Test fun appleOfflineFindingQualifiesButOtherAppleDoesNot() {
        assertTrue(TrackerRingPolicy.supportsRing(false, "", "1EFF4C001219" + "00".repeat(25)))
        assertFalse(TrackerRingPolicy.supportsRing(false, "", "0AFF4C001005031C000000"))
    }

    @Test fun uuidListQualifies() {
        assertTrue(TrackerRingPolicy.supportsRing(false, "", flags + "030344FD"))
    }

    @Test fun hexAtOddOffsetDoesNotQualify() {
        // "B2FC" appears in the hex, but straddling bytes inside a manufacturer payload.
        assertFalse(TrackerRingPolicy.supportsRing(false, "", flags + "05FF99000B2FC0"))
    }

    @Test fun truncatedOrGarbageAdvIsSafe() {
        assertFalse(TrackerRingPolicy.supportsRing(false, "", "1F16B2"))
        assertFalse(TrackerRingPolicy.supportsRing(false, "", "zz"))
        assertFalse(TrackerRingPolicy.supportsRing(false, "", ""))
    }

    @Test fun labelHints() {
        assertTrue(TrackerRingPolicy.supportsRing(false, "Chipolo ONE", null))
        assertFalse(TrackerRingPolicy.supportsRing(false, "Galaxy Buds", null))
    }

    @Test fun hexDecoding() {
        assertArrayEquals(byteArrayOf(0x0A, 0xFF.toByte()), TrackerRingPolicy.hexToBytes("0a:ff"))
        assertNull(TrackerRingPolicy.hexToBytes("abc"))
    }
}
