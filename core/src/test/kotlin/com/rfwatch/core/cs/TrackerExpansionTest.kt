package com.rfwatch.core.cs

import com.rfwatch.core.cs.trackers.DultParser
import com.rfwatch.core.cs.trackers.FindingNetwork
import com.rfwatch.core.cs.trackers.TrackerFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures under /trackers are raw advertising-data bytes (AD structures) built per the cited spec
 * for each family; see ExtendedTrackers / DultParser for the field layouts.
 */
class TrackerExpansionTest {

    private val alertGate = 0.8 // TrackerAlertGate.MIN_CONFIDENCE

    private fun load(name: String): BleAdvertisement {
        val hex = javaClass.getResource("/trackers/$name")!!.readText().trim()
        return AdvParser.fromRawAdvBytes(AdvParser.hex(hex), address = "C1:22:33:44:55:66", rssi = -60, timestampMs = 0)
    }

    private fun parse(name: String): TrackerMatch = TrackerParser.parse(load(name)).also { assertNotNull(name, it) }!!

    // ---- DULT 0xFCB2 ----

    @Test
    fun dultGoogleSeparated() {
        val m = parse("dult_google_separated.hex")
        assertEquals(TrackerType.GOOGLE_FIND_MY, m.type)
        assertEquals(TrackerState.SEPARATED, m.state)
        assertEquals(TrackerFamily.DULT_ACCESSORY, m.family)
        assertEquals(FindingNetwork.GOOGLE_FIND_HUB, m.network)
        assertTrue(m.confidence >= alertGate)
        assertTrue(m.evidence.contains("0xFCB2"))
    }

    @Test
    fun dultAppleNearOwnerStaysUnderAlertGate() {
        val m = parse("dult_apple_near_owner.hex")
        assertEquals(TrackerType.APPLE_FIND_MY_ACCESSORY, m.type)
        assertEquals(TrackerState.NEARBY, m.state)
        assertEquals(FindingNetwork.APPLE_FIND_MY, m.network)
        assertTrue(m.confidence < alertGate)
    }

    @Test
    fun dultSamsungAndAmazonNetworks() {
        val s = parse("dult_samsung_separated.hex")
        assertEquals(TrackerType.SAMSUNG_SMARTTAG, s.type)
        assertEquals(FindingNetwork.SAMSUNG_FIND, s.network)
        val a = parse("dult_amazon_separated.hex")
        assertEquals(TrackerType.DULT_GENERIC, a.type)
        assertEquals(FindingNetwork.AMAZON, a.network)
        // reserved high bits set, near-owner LSB clear → separated
        assertEquals(TrackerState.SEPARATED, a.state)
    }

    @Test
    fun dultUnregisteredNetworkIsGeneric() {
        val m = parse("dult_unregistered_network.hex")
        assertEquals(TrackerType.DULT_GENERIC, m.type)
        assertEquals(FindingNetwork.UNKNOWN, m.network)
        assertEquals(TrackerState.SEPARATED, m.state)
    }

    @Test
    fun dultReservedNetworkIdIsIgnored() {
        assertNull(DultParser.parse(load("dult_reserved_network.hex")))
        assertNull(TrackerParser.parse(load("dult_reserved_network.hex")))
    }

    @Test
    fun dultParserDecodesFields() {
        val d = DultParser.parse(load("dult_google_separated.hex"))!!
        assertEquals(0x02, d.networkId)
        assertEquals(false, d.nearOwner)
        assertEquals(6, d.proprietaryLength)
    }

    @Test
    fun dultOversizedPayloadRejected() {
        val adv = BleAdvertisement(
            manufacturerData = emptyMap(),
            serviceData16 = mapOf(0xFCB2 to ByteArray(2 + 23) { if (it == 0) 0x01 else 0 }),
            serviceUuids16 = setOf(0xFCB2), address = "x", rssi = -60, timestampMs = 0,
        )
        assertNull(DultParser.parse(adv))
    }

    // ---- Apple Find My sub-types ----

    @Test
    fun airtagSeparatedByStatusType() {
        val m = parse("apple_airtag_separated_type1.hex")
        assertEquals(TrackerType.APPLE_FIND_MY, m.type)
        assertEquals(TrackerFamily.AIRTAG, m.family)
        assertEquals(TrackerState.SEPARATED, m.state)
        assertEquals(BatteryHint.FULL, m.battery)
        assertTrue(m.confidence > 0.9)
    }

    @Test
    fun thirdPartyFindMyAccessorySeparated() {
        val m = parse("apple_findmy_accessory_separated.hex")
        assertEquals(TrackerType.APPLE_FIND_MY_ACCESSORY, m.type)
        assertEquals(TrackerFamily.APPLE_FIND_MY_ACCESSORY, m.family)
        assertEquals(TrackerState.SEPARATED, m.state)
    }

    @Test
    fun airtagNearOwnerKeepsLegacyConfidence() {
        val m = parse("apple_airtag_near_owner.hex")
        assertEquals(TrackerFamily.AIRTAG, m.family)
        assertEquals(TrackerState.NEARBY, m.state)
        assertEquals(0.8, m.confidence, 1e-9)
    }

    @Test
    fun airpodsNearOwnerDoNotAlert() {
        val m = parse("apple_airpods_near_owner.hex")
        assertEquals(TrackerFamily.AIRPODS, m.family)
        assertFalse(m.family!!.purposeBuilt)
        assertTrue(m.confidence < alertGate)
    }

    @Test
    fun existingAppleFixtureStillSeparatedHighConfidence() {
        val m = parse("apple_airtag_separated.hex")
        assertEquals(TrackerState.SEPARATED, m.state)
        assertTrue(m.confidence > 0.9)
        assertEquals(BatteryHint.MEDIUM, m.battery)
    }

    @Test
    fun truncatedAppleFindMyDoesNotCrash() {
        val adv = BleAdvertisement(
            manufacturerData = mapOf(0x004C to byteArrayOf(0x12)),
            serviceData16 = emptyMap(), serviceUuids16 = emptySet(), address = "x", rssi = -60, timestampMs = 0,
        )
        TrackerParser.parse(adv) // legacy branch handles it; must not throw
        val bogusLen = BleAdvertisement(
            manufacturerData = mapOf(0x004C to byteArrayOf(0x10, 0x7F, 0x01)),
            serviceData16 = emptyMap(), serviceUuids16 = emptySet(), address = "x", rssi = -60, timestampMs = 0,
        )
        assertNull(TrackerParser.parse(bogusLen))
    }

    // ---- Samsung ----

    @Test
    fun smartTagOvermatureOfflineIsSeparated() {
        val m = parse("samsung_smarttag_overmature_offline.hex")
        assertEquals(TrackerType.SAMSUNG_SMARTTAG, m.type)
        assertEquals(TrackerState.SEPARATED, m.state)
        assertEquals(true, m.registered)
        assertTrue(m.confidence >= alertGate)
    }

    @Test
    fun smartTagConnectedIsNearby() {
        val m = parse("samsung_smarttag_connected.hex")
        assertEquals(TrackerState.NEARBY, m.state)
        assertTrue(m.confidence < alertGate)
    }

    @Test
    fun legacySmartTagFixtureUnchanged() {
        val m = parse("samsung_smarttag_registered.hex")
        assertEquals(TrackerState.SEPARATED, m.state)
        assertNull(m.family) // header doesn't match AirGuard's 0x10/0xF8 filter → original branch
    }

    @Test
    fun samsungFindMyMobileIsPersonalDevice() {
        val m = parse("samsung_find_my_mobile.hex")
        assertEquals(TrackerFamily.SAMSUNG_FIND_MY_MOBILE, m.family)
        assertEquals(FindingNetwork.SAMSUNG_FIND, m.network)
        assertTrue(m.confidence < alertGate)
    }

    // ---- Google Find Hub (incl. Moto Tag, Pebblebee Clip 5, Chipolo LOOP/POP…) ----

    @Test
    fun findHubTagNormalAndUtp() {
        val n = parse("google_fmdn_tag.hex")
        assertEquals(TrackerType.GOOGLE_FIND_MY, n.type)
        assertEquals(TrackerFamily.GOOGLE_FIND_HUB_TAG, n.family)
        assertEquals(TrackerState.UNKNOWN, n.state)
        val u = parse("google_fmdn_tag_utp.hex")
        assertEquals(TrackerState.SEPARATED, u.state)
        assertTrue(u.confidence >= alertGate)
    }

    @Test
    fun findHubPhoneIsNotATag() {
        val m = parse("google_fmdn_phone.hex")
        assertEquals(TrackerFamily.GOOGLE_FIND_HUB_PHONE, m.family)
        assertTrue(m.confidence < alertGate)
    }

    @Test
    fun legacyFmdnFixtureWithoutFlagsIsTag() {
        val m = parse("google_fmdn_utp.hex")
        assertEquals(TrackerFamily.GOOGLE_FIND_HUB_TAG, m.family)
        assertEquals(TrackerState.SEPARATED, m.state)
    }

    // ---- Pebblebee ----

    @Test
    fun pebblebeeByServiceUuid() {
        val m = parse("pebblebee.hex")
        assertEquals(TrackerFamily.PEBBLEBEE, m.family)
        assertEquals("Pebblebee", m.family!!.brand)
        assertEquals(FindingNetwork.PEBBLEBEE, m.network)
    }

    // ---- Negatives: ordinary devices must not be flagged ----

    @Test
    fun ordinaryDevicesAreNotTrackers() {
        for (f in listOf("eddystone_uid.hex", "heart_rate_monitor.hex", "iphone_nearby_info.hex", "samsung_phone_mfr.hex", "not_a_tracker.hex")) {
            assertNull(f, TrackerParser.parse(load(f)))
        }
    }

    @Test
    fun networkRegistryMapping() {
        assertEquals(FindingNetwork.APPLE_FIND_MY, FindingNetwork.fromDultId(0x01))
        assertEquals(FindingNetwork.GOOGLE_FIND_HUB, FindingNetwork.fromDultId(0x02))
        assertEquals(FindingNetwork.SAMSUNG_FIND, FindingNetwork.fromDultId(0x03))
        assertEquals(FindingNetwork.AMAZON, FindingNetwork.fromDultId(0x04))
        assertEquals(FindingNetwork.UNKNOWN, FindingNetwork.fromDultId(0x05))
    }
}
