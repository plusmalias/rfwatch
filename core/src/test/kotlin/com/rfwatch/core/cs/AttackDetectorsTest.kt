package com.rfwatch.core.cs

import com.rfwatch.core.rules.DeviceFacts
import com.rfwatch.core.rules.RuleEngine
import com.rfwatch.core.rules.RulePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttackDetectorsTest {

    @Test fun bleSpamBurstFromRotatingAddressesIsDetected() {
        val d = BleSpamDetector()
        var hit: BleSpamDetection? = null
        for (i in 0 until 20) {
            hit = hit ?: d.onPopupAdvert("C0:00:00:00:00:%02X".format(i), if (i % 2 == 0) "Apple proximity pairing" else "Google Fast Pair", -55, i * 300L)
        }
        assertNotNull(hit)
        assertTrue(hit!!.distinctAddresses >= 8)
        assertTrue(hit.describe().contains("pairing pop-up"))
    }

    @Test fun oneRealAirPodsCaseIsNotSpam() {
        val d = BleSpamDetector()
        repeat(100) { assertNull(d.onPopupAdvert("AA:BB:CC:DD:EE:FF", "Apple proximity pairing", -50, it * 100L)) }
    }

    @Test fun popupTypeRecognisesPayloads() {
        val apple = AdvParser.fromRawAdvBytes(AdvParser.hex("1BFF4C00 0719 010E20 000000000000000000000000000000000000000000"), "x", -50, 0)
        assertEquals("Apple proximity pairing", BleSpamDetector.popupType(apple))
        // TLV walk finds 0x0F after preceding 0x10 Nearby Info frame.
        val nested = BleAdvertisement(mapOf(0x004C to byteArrayOf(0x10, 0x02, 0x01, 0x07, 0x0F, 0x03, 0xC0.toByte(), 0x09, 0x00)), emptyMap(), emptySet(), "x", -50, 0)
        assertEquals("Apple nearby action", BleSpamDetector.popupType(nested))
        val fp = AdvParser.fromRawAdvBytes(AdvParser.hex("06162CFE123456"), "x", -50, 0)
        assertEquals("Google Fast Pair", BleSpamDetector.popupType(fp))
        // Non-discoverable Fast Pair frame (length != 3) must be ignored.
        val fpNonDisc = BleAdvertisement(emptyMap(), mapOf(0xFE2C to byteArrayOf(0x00, 0x01, 0x02, 0x03)), setOf(0xFE2C), "x", -50, 0)
        assertNull(BleSpamDetector.popupType(fpNonDisc))
    }

    @Test fun bleSpamRequiresTwelveAddressesInTightRssiClusterAndClearsHits() {
        val d = BleSpamDetector()
        // 11 addresses is below the new threshold of 12.
        for (i in 0 until 11) {
            assertNull(d.onPopupAdvert("C0:00:00:00:00:%02X".format(i), "Google Fast Pair", -55, i * 200L))
        }
        // Spread across two distant RSSI clusters (6 at -45, 6 at -75) -> no single 12-address cluster.
        val dSpread = BleSpamDetector()
        for (i in 0 until 12) {
            val rssi = if (i < 6) -45 else -75
            assertNull(dSpread.onPopupAdvert("C1:00:00:00:00:%02X".format(i), "Google Fast Pair", rssi, i * 200L))
        }
        // Omitting RSSI still works (backward compat) and fires at 12, then clears hits.
        val dNoRssi = BleSpamDetector()
        var hit: BleSpamDetection? = null
        for (i in 0 until 12) {
            hit = dNoRssi.onPopupAdvert("C2:00:00:00:00:%02X".format(i), "Google Fast Pair", ts = i * 200L)
        }
        assertNotNull(hit)
        assertEquals(12, hit!!.distinctAddresses)
        // After cooldown, a single new packet must not re-fire from stale hits.
        assertNull(dNoRssi.onPopupAdvert("C2:00:00:00:00:FF", "Google Fast Pair", ts = 10 * 60_000L))
    }

    @Test fun evilTwinWithOpenSecurityIsFlagged() {
        val t = EvilTwinDetector()
        t.learn("HomeNet", "3C:2E:F9:00:11:22", "WPA2", 0)
        val det = t.observe("HomeNet", "02:13:37:AA:BB:CC", "Open", 20 * 60_000L)
        assertNotNull(det)
        assertTrue(det!!.reasons.any { it.startsWith("security dropped") })
        assertTrue(det.describe().contains("Don't join it"))
    }

    @Test fun meshNodeFromSameVendorIsNotFlagged() {
        val t = EvilTwinDetector()
        t.learn("HomeNet", "3C:2E:F9:00:11:22", "WPA2", 0)
        assertNull(t.observe("HomeNet", "3C:2E:F9:00:11:33", "WPA2", 20 * 60_000L))
    }

    @Test fun routerDerivedVirtualBssidIsNotFlagged() {
        // Real false-alarm pattern (2026-11-01, addresses changed): a Telstra (Vantiva) modem's second radio / virtual AP sets the
        // locally-administered bit (d4 → d6) and bumps the last byte (b9 → c1). Same SSID, same WPA2.
        val t = EvilTwinDetector()
        t.learn("Telstra0010B9", "d4:35:1d:00:10:b9", "WPA2", 0)
        assertNull(t.observe("Telstra0010B9", "d6:35:1d:00:10:c1", "WPA2", 20 * 60_000L))
    }

    @Test fun routerDerivedBssidThatDropsSecurityIsStillFlagged() {
        val t = EvilTwinDetector()
        t.learn("Telstra0010B9", "d4:35:1d:00:10:b9", "WPA2", 0)
        val det = t.observe("Telstra0010B9", "d6:35:1d:00:10:c1", "Open", 20 * 60_000L)
        assertNotNull(det)
        assertTrue(det!!.reasons.any { it.startsWith("security dropped") })
    }

    @Test fun unrelatedRandomisedBssidIsStillFlagged() {
        val t = EvilTwinDetector()
        t.learn("Telstra0010B9", "d4:35:1d:00:10:b9", "WPA2", 0)
        val det = t.observe("Telstra0010B9", "da:a1:19:42:0e:77", "WPA2", 20 * 60_000L)
        assertNotNull(det)
        assertTrue(det!!.reasons.any { it.contains("randomised address") })
    }

    @Test fun derivedBssidMatching() {
        assertTrue(EvilTwinDetector.derivedFrom("d6:35:1d:00:10:c1", "d4:35:1d:00:10:b9"))
        assertTrue(EvilTwinDetector.derivedFrom("3e:2e:f9:00:11:20", "3C:2E:F9:00:11:22"))
        assertTrue(EvilTwinDetector.derivedFrom("d6:35:1d:00:11:b9", "d4:35:1d:00:10:b9")) // exact 0x100 offset
        assertEquals(false, EvilTwinDetector.derivedFrom("d6:35:1d:00:11:c1", "d4:35:1d:00:10:b9")) // tail 0x100+ apart
        assertEquals(false, EvilTwinDetector.derivedFrom("d6:99:1d:00:10:c1", "d4:35:1d:00:10:b9")) // octet 2 differs
        assertEquals(false, EvilTwinDetector.derivedFrom("d5:35:1d:00:10:c1", "d4:35:1d:00:10:b9")) // multicast bit
    }

    @Test fun evilTwinIgnoresUnknownSecurityTransitionsGenericSsidsAndDistantAps() {
        val t = EvilTwinDetector()
        t.learn("CafeNet", "3C:2E:F9:00:11:22", "Unknown", 0)
        assertNull(t.observe("CafeNet", "3C:2E:F9:00:11:33", "Open", 20 * 60_000L))

        t.learn("OfficeNet", "3C:2E:F9:00:22:01", "WPA2", 0)
        assertNull(t.observe("OfficeNet", "3C:2E:F9:00:22:02", "WPA2/WPA3", 20 * 60_000L))
        assertNull(t.observe("OfficeNet", "3C:2E:F9:00:22:03", "OWE", 20 * 60_000L))

        val genericSsids = listOf("Guest", "iPhone", "Alice's iPhone", "AndroidAP_99", "eduroam", "Free WiFi", "Telstra Air", "Optus", "xfinitywifi", "HP-Print-42", "DIRECT-AB-Printer")
        for (ssid in genericSsids) {
            t.learn(ssid, "3C:2E:F9:00:33:01", "WPA2", 0)
            assertNull("expected generic SSID '$ssid' ignored", t.observe(ssid, "02:13:37:AA:BB:CC", "Open", 20 * 60_000L))
        }

        // Same SSID seen 2 km away must not trigger evil twin.
        val geo = EvilTwinDetector(maxScopeMeters = 500.0)
        geo.learn("LocalCoffee", "3C:2E:F9:00:44:01", "WPA2", 0, lat = -37.810, lon = 144.960)
        assertNull(geo.observe("LocalCoffee", "02:13:37:AA:BB:CC", "Open", 20 * 60_000L, lat = -37.830, lon = 144.960))
        assertNotNull(geo.observe("LocalCoffee", "02:13:37:AA:BB:CD", "Open", 20 * 60_000L, lat = -37.8105, lon = 144.9605))
    }

    @Test fun attackToolRules() {
        val engine = RuleEngine(RulePacks.loadBuiltin())
        fun tool(f: DeviceFacts) = engine.evaluate(f).firstOrNull { it.packId == "attack_tools" }?.ruleId
        assertEquals("flipper_zero", tool(DeviceFacts(null, null, "Flipper El1a7te")))
        assertEquals("flipper_zero", tool(DeviceFacts(null, null, null, companyIds = setOf(0x0E29))))
        assertEquals("esp32_attack_firmware", tool(DeviceFacts("02:11:22:33:44:55", "pwned", null)))
        assertEquals("wifi_pineapple", tool(DeviceFacts("00:13:37:11:22:33", "Pineapple_ABCD", null)))
        assertEquals("hardware_implant", tool(DeviceFacts("02:11:22:33:44:55", "O.MG", null)))
        assertEquals(null, tool(DeviceFacts("00:13:37:11:22:33", "HomeNet", null)))
    }

    @Test
    fun evilTwinMemoryStaysBoundedUnderABeaconFloodAndStillKnowsTheHomeNetwork() {
        val t = EvilTwinDetector(maxSsids = 100, maxApsPerSsid = 20)
        t.learn("HomeNet", "00:11:22:00:00:01", "WPA2", 0L)
        for (i in 0 until 5_000) {
            t.observe("flood-$i", "02:00:00:00:%02x:%02x".format(i shr 8, i and 0xFF), "Open", 1_000L + i)
            t.observe("HomeNet", "00:11:22:00:00:01", "WPA2", 1_000L + i)
        }
        assertTrue(t.trackedAps() <= 100 * 20)
        assertNotNull(t.observe("HomeNet", "02:aa:bb:cc:dd:ee", "Open", 60 * 60_000L))
        // Many fake BSSIDs on one name: bounded, the real one is never pushed out, no repeat for the same address.
        for (i in 0 until 5_000) t.observe("HomeNet", "02:bb:00:00:%02x:%02x".format(i shr 8, i and 0xFF), "Open", 60 * 60_000L)
        assertTrue(t.trackedAps() <= 100 * 20)
        assertNotNull(t.observe("HomeNet", "02:cc:bb:cc:dd:ee", "Open", 61 * 60_000L))
        assertEquals(null, t.observe("HomeNet", "02:cc:bb:cc:dd:ee", "Open", 62 * 60_000L))
    }

    private val min = 60_000L

    @Test
    fun evilTwinLearnsANewSiteOfAChainThatIsAlreadyFull() {
        val t = EvilTwinDetector()
        for (i in 0 until 300) t.learn("ChainWiFi", "00:11:22:%02x:%02x:01".format(i shr 8, i and 0xFF), "WPA2", 0L, -30.0, 150.0)
        // Twenty access points at another site, heard every minute.
        fun site(i: Int) = "02:44:%02x:aa:bb:01".format(i)
        for (m in 0L..15L) for (i in 0 until 20) assertEquals(null, t.observe("ChainWiFi", site(i), "WPA2", (100 + m) * min, -31.0, 151.0))
        assertTrue(t.trackedAps() <= 256)
        // Learned: a fake at that site is caught, and the site's own access points stay quiet when the position is lost.
        assertNotNull(t.observe("ChainWiFi", "02:aa:bb:cc:dd:ee", "Open", 116 * min, -31.0, 151.0))
        for (i in 0 until 20) assertEquals(null, t.observe("ChainWiFi", site(i), "WPA2", 117 * min))
    }

    @Test
    fun evilTwinRemembersTheHomeNetworkAfterPassingThousandsOfOthers() {
        val t = EvilTwinDetector()
        for (m in 0L..15L) t.observe("HomeNet", "00:11:22:00:00:01", "WPA2", m * min)
        // Away for days: 30,000 names, each heard for a moment.
        for (i in 0 until 30_000) t.observe("passed-$i", "00:22:33:%02x:%02x:01".format(i shr 8, i and 0xFF), "WPA2", 20 * min + i * 10_000L)
        val back = 20 * min + 30_000 * 10_000L
        assertTrue(t.trackedAps() <= 10_000)
        assertEquals(null, t.observe("HomeNet", "00:11:22:00:00:01", "WPA2", back))
        assertNotNull(t.observe("HomeNet", "02:aa:bb:cc:dd:ee", "Open", back + min))
    }

    @Test
    fun evilTwinSlowFloodOfOneNameDoesNotPushOutTheRealAccessPoint() {
        val t = EvilTwinDetector()
        t.learn("HomeNet", "00:11:22:00:00:01", "WPA2", 0L)
        for (i in 0 until 2_000) t.observe("HomeNet", "02:bb:00:00:%02x:%02x".format(i shr 8, i and 0xFF), "WPA2", 20 * min + i * 5_000L)
        assertTrue(t.trackedAps() <= 256)
        val known = t.observe("HomeNet", "02:cc:bb:cc:dd:ee", "Open", 400 * min)!!.known
        assertTrue(known.any { it.bssid == "00:11:22:00:00:01" })
    }
}
