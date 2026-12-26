package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerParserTest {

    private fun load(name: String): BleAdvertisement {
        val hex = javaClass.getResource("/trackers/$name")!!.readText().trim()
        return AdvParser.fromRawAdvBytes(AdvParser.hex(hex), address = "AA:BB:CC:DD:EE:FF", rssi = -60, timestampMs = 0)
    }

    @Test
    fun appleAirtagSeparated() {
        val m = TrackerParser.parse(load("apple_airtag_separated.hex"))
        assertNotNull(m)
        assertEquals(TrackerType.APPLE_FIND_MY, m!!.type)
        assertEquals(TrackerState.SEPARATED, m.state)
        assertTrue(m.confidence > 0.9)
    }

    @Test
    fun samsungSmartTagRegistered() {
        val m = TrackerParser.parse(load("samsung_smarttag_registered.hex"))
        assertNotNull(m)
        assertEquals(TrackerType.SAMSUNG_SMARTTAG, m!!.type)
        assertEquals(true, m.registered)
    }

    @Test
    fun tileByServiceUuid() {
        val m = TrackerParser.parse(load("tile.hex"))
        assertNotNull(m)
        assertEquals(TrackerType.TILE, m!!.type)
    }

    @Test
    fun googleFmdnUnwantedTrackingMode() {
        val m = TrackerParser.parse(load("google_fmdn_utp.hex"))
        assertNotNull(m)
        assertEquals(TrackerType.GOOGLE_FIND_MY, m!!.type)
        assertEquals(TrackerState.SEPARATED, m.state) // frame 0x41 = UTP mode
    }

    @Test
    fun ordinaryAppleManufacturerPayloadIsNotFindMyTracker() {
        val adv = BleAdvertisement(
            manufacturerData = mapOf(TrackerParser.APPLE_COMPANY_ID to byteArrayOf(0x07, 0x01, 0x02)),
            serviceData16 = emptyMap(), serviceUuids16 = emptySet(),
            address = "AA:BB:CC:DD:EE:FF", rssi = -55, timestampMs = 0,
        )
        assertNull(TrackerParser.parse(adv))
    }

    @Test
    fun legacyEddystoneFrameIsNotGoogleFindMyTracker() {
        val adv = BleAdvertisement(
            manufacturerData = emptyMap(),
            serviceData16 = mapOf(0xFEAA to byteArrayOf(0x10, 0x00)),
            serviceUuids16 = setOf(0xFEAA),
            address = "AA:BB:CC:DD:EE:FF", rssi = -55, timestampMs = 0,
        )
        assertNull(TrackerParser.parse(adv))
    }

    @Test
    fun ordinaryDeviceIsNotATracker() {
        assertNull(TrackerParser.parse(load("not_a_tracker.hex")))
    }

    @Test
    fun appleFindMyWalksTlvsAndCapsNonTrackerOrNearbyBelowThreshold() {
        // Preceded by Nearby Info (0x10 len 0x05), followed by Find My separated (0x12 len 0x19) AirTag (status 0x50 -> devType 1).
        val airtagTlv = byteArrayOf(
            0x10, 0x05, 0x01, 0x02, 0x03, 0x04, 0x05,
            0x12, 0x19, 0x50, 0x11, 0x22, 0x33,
        )
        val airtagMatch = TrackerParser.parse(
            BleAdvertisement(mapOf(TrackerParser.APPLE_COMPANY_ID to airtagTlv), emptyMap(), emptySet(), "AA:BB:CC:DD:EE:01", -60, 0),
        )
        assertNotNull(airtagMatch)
        assertEquals(TrackerState.SEPARATED, airtagMatch!!.state)
        assertTrue(airtagMatch.confidence >= 0.8)

        // Separated payload with devType=0 (iPhone/Mac) and devType=3 (AirPods) must stay below 0.8.
        for (status in listOf(0x40, 0x70)) {
            val nonTracker = byteArrayOf(0x12, 0x19, status.toByte(), 0x11, 0x22)
            val m = TrackerParser.parse(
                BleAdvertisement(mapOf(TrackerParser.APPLE_COMPANY_ID to nonTracker), emptyMap(), emptySet(), "AA:BB:CC:DD:EE:02", -60, 0),
            )
            assertNotNull(m)
            assertTrue("expected confidence < 0.8 for status=0x${status.toString(16)}, got ${m!!.confidence}", m.confidence < 0.8)
        }

        // Nearby (short length != 0x19) AirTag must stay below 0.8.
        val nearby = byteArrayOf(0x12, 0x02, 0x50, 0x01)
        val nearbyMatch = TrackerParser.parse(
            BleAdvertisement(mapOf(TrackerParser.APPLE_COMPANY_ID to nearby), emptyMap(), emptySet(), "AA:BB:CC:DD:EE:03", -60, 0),
        )
        assertNotNull(nearbyMatch)
        assertEquals(TrackerState.NEARBY, nearbyMatch!!.state)
        assertTrue(nearbyMatch.confidence < 0.8)
    }

    @Test
    fun samsungSmartTagNearOwnerAndNoStatusStayBelowThreshold() {
        val separated = TrackerParser.parse(
            BleAdvertisement(emptyMap(), mapOf(0xFD5A to byteArrayOf(0x13, 0x01)), setOf(0xFD5A), "AA:BB:CC:DD:EE:01", -60, 0),
        )
        assertNotNull(separated)
        assertEquals(TrackerState.SEPARATED, separated!!.state)
        assertTrue(separated.confidence >= 0.8)

        val nearOwner = TrackerParser.parse(
            BleAdvertisement(emptyMap(), mapOf(0xFD5A to byteArrayOf(0x11, 0x01)), setOf(0xFD5A), "AA:BB:CC:DD:EE:02", -60, 0),
        )
        assertNotNull(nearOwner)
        assertEquals(TrackerState.NEARBY, nearOwner!!.state)
        assertTrue(nearOwner.confidence < 0.8)

        val noStatus = TrackerParser.parse(load("samsung_smarttag_registered.hex"))
        assertNotNull(noStatus)
        assertTrue(noStatus!!.confidence < 0.8)
    }

    @Test
    fun googleFmdnNormalFrameAndTileChipoloWithoutSeparatedBitStayBelowThreshold() {
        val fmdnNormal = TrackerParser.parse(
            BleAdvertisement(emptyMap(), mapOf(0xFEAA to byteArrayOf(0x40, 0x01, 0x02)), setOf(0xFEAA), "AA:BB:CC:DD:EE:01", -60, 0),
        )
        assertNotNull(fmdnNormal)
        assertTrue(fmdnNormal!!.confidence < 0.8)

        val tile = TrackerParser.parse(load("tile.hex"))
        assertNotNull(tile)
        assertTrue(tile!!.confidence < 0.8)

        val chipoloNearby = TrackerParser.parse(
            BleAdvertisement(emptyMap(), mapOf(0xFE33 to byteArrayOf(0x00, 0x00)), setOf(0xFE33), "AA:BB:CC:DD:EE:02", -60, 0),
        )
        assertNotNull(chipoloNearby)
        assertTrue(chipoloNearby!!.confidence < 0.8)

        val chipoloSeparated = TrackerParser.parse(
            BleAdvertisement(emptyMap(), mapOf(0xFE33 to byteArrayOf(0x00, 0x01)), setOf(0xFE33), "C0:BB:CC:DD:EE:03", -60, 0),
        )
        assertNotNull(chipoloSeparated)
        assertEquals(TrackerState.SEPARATED, chipoloSeparated!!.state)
        assertTrue(chipoloSeparated.confidence >= 0.8)
    }

    @Test
    fun linksAcrossAddressRotation() {
        val match = TrackerMatch(TrackerType.APPLE_FIND_MY, TrackerState.SEPARATED, BatteryHint.LOW, null, 0.95, "x")
        // Same tracker, three different MACs, steady RSSI, 2 min apart → one identity.
        val obs = listOf(
            TrackerObservation("MAC:1", -55, 0, match),
            TrackerObservation("MAC:2", -57, 120_000, match),
            TrackerObservation("MAC:3", -54, 240_000, match),
        )
        val ids = TrackerIdentityLinker().link(obs)
        assertEquals(1, ids.size)
        assertEquals(3, ids[0].addresses.size)
        assertEquals(3, ids[0].observations)
    }

    @Test
    fun separatesDistinctRssiClusters() {
        val match = TrackerMatch(TrackerType.TILE, TrackerState.UNKNOWN, BatteryHint.UNKNOWN, null, 0.9, "x")
        // One very close (-40) and one far (-90): RSSI gap > threshold → two identities.
        val obs = listOf(
            TrackerObservation("MAC:A", -40, 0, match),
            TrackerObservation("MAC:B", -90, 5_000, match),
            TrackerObservation("MAC:A2", -42, 10_000, match),
        )
        val ids = TrackerIdentityLinker().link(obs)
        assertEquals(2, ids.size)
    }
}
