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
        // One very close (-40, rotates A → A2) and one far (-90): RSSI gap > threshold → two identities.
        val obs = listOf(
            TrackerObservation("MAC:A", -40, 0, match),
            TrackerObservation("MAC:B", -90, 5_000, match),
            TrackerObservation("MAC:A2", -42, 120_000, match),
        )
        val ids = TrackerIdentityLinker().link(obs)
        assertEquals(2, ids.size)
    }

    @Test
    fun twoTrackersHeardAtTheSameTimeStaySeparate() {
        val match = TrackerMatch(TrackerType.APPLE_FIND_MY, TrackerState.SEPARATED, BatteryHint.FULL, null, 0.95, "x")
        val obs = (0 until 60).flatMap { i ->
            listOf(
                TrackerObservation("MAC:OWN", -60 - i % 3, i * 5_000L, match),
                TrackerObservation("MAC:STALKER", -62 + i % 3, i * 5_000L + 1_000L, match),
            )
        }
        // Also at every intermediate moment: the app keeps an identity once two addresses share one.
        for (n in 1..obs.size) {
            for (id in TrackerIdentityLinker().link(obs.take(n))) assertEquals("after $n", 1, id.addresses.size)
        }
    }

    @Test
    fun ownTrackerNextToAnUnknownOneDoesNotHideIt() {
        val match = TrackerMatch(TrackerType.APPLE_FIND_MY, TrackerState.SEPARATED, BatteryHint.FULL, null, 0.95, "x")
        val linker = TrackerIdentityLinker()
        val gate = TrackerAlertGate()
        val window = ArrayList<TrackerObservation>()
        val vid = HashMap<String, String>()
        var alerts = 0
        // Same steps as the app: link the window, share one sticky id per identity, suppress it for own devices.
        fun hear(addr: String, rssi: Int, t: Long, own: Boolean) {
            window += TrackerObservation(addr, rssi, t, match)
            val group = linker.link(window).first { addr in it.addresses }
            val id = group.addresses.mapNotNull { vid[it] }.minOrNull() ?: "v-$addr"
            group.addresses.forEach { vid[it] = id }
            if (own) gate.suppress(id) else if (gate.shouldAlert(id, t, match.confidence)) alerts++
        }
        for (i in 0 until 100) {
            hear("MAC:OWN", -60, i * 5_000L, own = true)
            hear("MAC:STALKER", -63, i * 5_000L + 1_000L, own = false)
        }
        assertEquals(1, alerts)
    }

    @Test
    fun rotationIsLinkedOnceTheOldAddressHasGoneQuiet() {
        val match = TrackerMatch(TrackerType.APPLE_FIND_MY, TrackerState.SEPARATED, BatteryHint.FULL, null, 0.95, "x")
        val obs = (0 until 40).map { i -> TrackerObservation(if (i < 20) "MAC:1" else "MAC:2", -60, i * 5_000L, match) }
        val ids = TrackerIdentityLinker().link(obs)
        assertEquals(1, ids.size)
        assertEquals(40, ids[0].observations)
    }

    @Test
    fun oneAddressStaysOneIdentityWhenItsSignalJumps() {
        val match = TrackerMatch(TrackerType.APPLE_FIND_MY, TrackerState.SEPARATED, BatteryHint.FULL, null, 0.95, "x")
        val ids = TrackerIdentityLinker().link(listOf(
            TrackerObservation("MAC:1", -45, 0, match),
            TrackerObservation("MAC:1", -80, 5_000, match),
        ))
        assertEquals(1, ids.size)
    }

    private fun dult(vararg sd: Int) = BleAdvertisement(
        manufacturerData = emptyMap(),
        serviceData16 = mapOf(0xFCB2 to ByteArray(sd.size) { sd[it].toByte() }),
        serviceUuids16 = emptySet(), address = "C0:00:00:00:00:01", rssi = -60, timestampMs = 0,
    )

    @Test
    fun dultLocationEnabledPayloadFollowsTheNearOwnerBit() {
        // draft-ietf-dult-accessory-protocol: network ID, then a byte whose lowest bit is 1 near the owner.
        val separated = TrackerParser.parse(dult(0x02, 0x00, 0x11, 0x22))!!
        assertEquals(TrackerType.DULT_GENERIC, separated.type)
        assertEquals(TrackerState.SEPARATED, separated.state)
        assertTrue(separated.confidence >= 0.8)

        val near = TrackerParser.parse(dult(0x02, 0x01, 0x11, 0x22))!!
        assertEquals(TrackerState.NEARBY, near.state)
        assertTrue(near.confidence < 0.8)

        // Truncated payloads prove nothing about the owner.
        for (short in listOf(dult(), dult(0x02))) {
            val m = TrackerParser.parse(short)!!
            assertEquals(TrackerState.UNKNOWN, m.state)
            assertTrue(m.confidence < 0.8)
        }
        assertEquals("tracker", com.rfwatch.core.id.Makers.ble(dult(0x02, 0x00), "C0:00:00:00:00:01", null, false)?.kind)
        assertEquals("notice", com.rfwatch.core.id.Makers.ble(dult(0x02, 0x01), "C0:00:00:00:00:01", null, false)?.kind)
    }

    /** [crowd] fixed trackers plus one that changes address every 15 minutes; one sample per address each 5 s. */
    private fun crowdWindow(crowd: Int, fromMs: Long, toMs: Long): List<TrackerObservation> {
        val match = TrackerMatch(TrackerType.SAMSUNG_SMARTTAG, TrackerState.SEPARATED, BatteryHint.FULL, null, 0.9, "x")
        return (fromMs until toMs step 5_000L).flatMap { t ->
            (0 until crowd).map { TrackerObservation("CROWD:$it", -75 - it % 10, t + it, match) } +
                TrackerObservation("TAG:${t / 900_000L}", -60, t + 100, match)
        }
    }

    @Test
    fun rotatingTrackerIsLinkedInACrowd() {
        for (crowd in listOf(0, 16, 30, 60)) {
            // Rotates at 15 min; heard for five minutes before and two after.
            val ids = TrackerIdentityLinker().link(crowdWindow(crowd, 600_000L, 1_020_000L))
            assertEquals("crowd $crowd", crowd + 1, ids.size)
            assertEquals("crowd $crowd", setOf("TAG:0", "TAG:1"), ids.single { "TAG:1" in it.addresses }.addresses)
        }
    }

    @Test
    fun linkingThousandsOfSamplesStaysFast() {
        val match = TrackerMatch(TrackerType.APPLE_FIND_MY, TrackerState.SEPARATED, BatteryHint.FULL, null, 0.95, "x")
        val busy = crowdWindow(35, 600_000L, 1_020_000L).takeLast(3_000)
        // The worst a hostile sender can do: every sample from a new address, too far apart in strength to join.
        val flood = (0 until 3_000).map { TrackerObservation("F:$it", if (it < 1_500) -30 else -95, it * 60L, match) }
        fun medianMs(obs: List<TrackerObservation>): Double {
            val linker = TrackerIdentityLinker()
            repeat(10) { linker.link(obs) }
            return (0 until 9).map { val t = System.nanoTime(); linker.link(obs); (System.nanoTime() - t) / 1e6 }.sorted()[4]
        }
        val a = medianMs(busy)
        val b = medianMs(flood)
        println("LINK busy=$a ms flood=$b ms")
        assertTrue("busy $a ms, flood $b ms", a < 200.0 && b < 200.0)
    }
}
