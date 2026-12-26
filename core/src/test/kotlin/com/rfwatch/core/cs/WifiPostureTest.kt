package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiPostureTest {

    @Test
    fun emptyScanReturnsZeroSummary() {
        val summary = WifiPostureAnalyzer.analyze(emptyList(), nowMs = 1234L)
        assertEquals(0, summary.totalAps)
        assertEquals(0, summary.openCount)
        assertEquals(0, summary.legacyWepWpa1Count)
        assertEquals(0, summary.hiddenCount)
        assertNull(summary.congestedChannel)
        assertEquals(0, summary.congestedChannelCount)
        assertEquals(0, summary.hotspotClusterCount)
        assertEquals(1234L, summary.updatedAtMs)
    }

    @Test
    fun distinguishesOpenOweWpa3Wpa2AndLegacyWepWpa1() {
        val samples = listOf(
            WifiApSample("00:00:00:00:00:01", "OpenNet", "[ESS]", 2412, -70),
            WifiApSample("00:00:00:00:00:02", "OpenMfpc", "[ESS][MFPC]", 2412, -72),
            WifiApSample("00:00:00:00:00:03", "OweNet", "[RSN-OWE-CCMP][ESS]", 2437, -65),
            WifiApSample("00:00:00:00:00:04", "Wpa3Net", "[RSN-SAE-CCMP][ESS]", 5180, -60),
            WifiApSample("00:00:00:00:00:05", "TransitionNet", "[WPA2-PSK-CCMP][RSN-SAE-CCMP][ESS]", 5200, -62),
            WifiApSample("00:00:00:00:00:06", "Wpa2Net", "[WPA2-PSK-CCMP][ESS]", 5955, -66),
            WifiApSample("00:00:00:00:00:07", "LegacyWep", "[WEP][ESS]", 2412, -75),
            WifiApSample("00:00:00:00:00:08", "LegacyWpa1", "[WPA-PSK-TKIP][ESS]", 2412, -78),
            WifiApSample("00:00:00:00:00:09", "LegacyWpa1Eap", "[WPA-EAP-TKIP][ESS]", 2462, -79),
            // Dual-mode WPA + WPA2 should NOT be flagged legacy WPA1-only.
            WifiApSample("00:00:00:00:00:0A", "DualMode", "[WPA-PSK-TKIP][WPA2-PSK-CCMP][ESS]", 2437, -68),
            // Hidden blank and null SSIDs.
            WifiApSample("00:00:00:00:00:0B", null, "[WPA2-PSK-CCMP][ESS]", 5180, -71),
            WifiApSample("00:00:00:00:00:0C", "   ", "[WPA2-PSK-CCMP][ESS]", 5220, -73),
        )

        val summary = WifiPostureAnalyzer.analyze(samples, nowMs = 5_000L)
        assertEquals(12, summary.totalAps)
        assertEquals(2, summary.openCount)
        assertEquals(3, summary.legacyWepWpa1Count)
        assertEquals(2, summary.hiddenCount)
        assertEquals(7, summary.band24Count)
        assertEquals(4, summary.band5Count)
        assertEquals(1, summary.band6Count)
        assertEquals(1, summary.congestedChannel)
        assertEquals(4, summary.congestedChannelCount)
        assertEquals(0, summary.hotspotClusterCount)
        assertTrue(summary.notes.any { it.contains("open", ignoreCase = true) })
        assertTrue(summary.notes.any { it.contains("WEP/WPA1", ignoreCase = true) })
        assertTrue(summary.notes.any { it.contains("hidden", ignoreCase = true) })
    }

    @Test
    fun detectsHotspotClustersWithoutFlaggingEnterpriseMultiAp() {
        val enterpriseOnly = listOf(
            WifiApSample("00:00:00:00:01:01", "Corp-WiFi", "[WPA2-EAP-CCMP][ESS]", 5180, -55),
            WifiApSample("00:00:00:00:01:02", "Corp-WiFi", "[WPA2-EAP-CCMP][ESS]", 5200, -58),
            WifiApSample("00:00:00:00:01:03", "Corp-WiFi", "[WPA2-EAP-CCMP][ESS]", 5220, -61),
            WifiApSample("00:00:00:00:01:04", "Corp-WiFi", "[WPA2-EAP-CCMP][ESS]", 5240, -64),
        )
        val enterpriseSummary = WifiPostureAnalyzer.analyze(enterpriseOnly, nowMs = 1_000L)
        assertEquals(0, enterpriseSummary.hotspotClusterCount)
        assertEquals(0, enterpriseSummary.openCount)
        assertEquals(0, enterpriseSummary.legacyWepWpa1Count)

        val mixedHotspots = enterpriseOnly + listOf(
            // Locally-administered prefix 02:00:01 x 3 => 1 LAA cluster.
            WifiApSample("02:00:01:00:00:01", "Node-A", "[WPA2-PSK-CCMP][ESS]", 2412, -60),
            WifiApSample("02:00:01:00:00:02", "Node-B", "[WPA2-PSK-CCMP][ESS]", 2412, -62),
            WifiApSample("02:00:01:00:00:03", "Node-C", "[WPA2-PSK-CCMP][ESS]", 2412, -63),
            // Phone hotspot naming hints (dual-band same SSID counts once).
            WifiApSample("06:00:00:00:00:01", "Sample iPhone", "[RSN-SAE-CCMP][ESS]", 2437, -50),
            WifiApSample("06:00:00:00:00:02", "Sample iPhone", "[RSN-SAE-CCMP][ESS]", 5180, -52),
            WifiApSample("0A:00:00:00:00:01", "AndroidAP_99", "[WPA2-PSK-CCMP][ESS]", 2462, -55),
        )
        val hotspotSummary = WifiPostureAnalyzer.analyze(mixedHotspots, nowMs = 2_000L)
        assertEquals(3, hotspotSummary.hotspotClusterCount)
    }

    @Test
    fun mapsSpecial24And6GhzChannels() {
        val samples = listOf(
            WifiApSample("00:00:00:00:02:01", "Ch14", "[WPA2-PSK-CCMP][ESS]", 2484, -70),
            WifiApSample("00:00:00:00:02:02", "Ch2_6G", "[RSN-SAE-CCMP][ESS]", 5935, -70),
            WifiApSample("00:00:00:00:02:03", "Ch2_6G_b", "[RSN-SAE-CCMP][ESS]", 5935, -72),
        )
        val summary = WifiPostureAnalyzer.analyze(samples, nowMs = 3_000L)
        assertEquals(1, summary.band24Count)
        assertEquals(0, summary.band5Count)
        assertEquals(2, summary.band6Count)
        assertEquals(2, summary.congestedChannel)
        assertEquals(2, summary.congestedChannelCount)
    }
}
