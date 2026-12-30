package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkimmerScorerTest {

    @Test fun classicHc05AtThePumpIsHigh() {
        val a = SkimmerScorer.score("98:D3:31:F5:12:34", "HC-05", 0x001F00, -58, classicOnly = true)
        assertEquals(SkimmerLevel.HIGH, a.level)
        assertTrue(a.reasons.any { it.contains("Bolutek") })
        assertTrue(a.reasons.any { it.contains("uncategorised") })
    }

    @Test fun cloneModuleWithDefaultNameIsAtLeastMedium() {
        val a = SkimmerScorer.score("20:16:04:11:22:33", "HC-06", null, -75, classicOnly = true)
        assertTrue(a.level != SkimmerLevel.LOW)
    }

    @Test fun phoneOrHeadphonesAreLow() {
        assertEquals(SkimmerLevel.LOW, SkimmerScorer.score("3C:2E:F9:11:22:33", "Jo's iPhone", 0x5A020C, -55, false).level)
        assertEquals(SkimmerLevel.LOW, SkimmerScorer.score("00:1B:66:11:22:33", "WH-1000XM4", 0x240404, -55, true).level)
    }

    @Test fun obdDongleWithModuleClassIsNotHigh() {
        val a = SkimmerScorer.score("00:1D:A5:11:22:33", "OBDII", 0x001F00, -60, true)
        assertTrue(a.level != SkimmerLevel.HIGH)
    }

    @Test fun eftposPrintersAndImagingClassAreLowAndWordBoundariesHold() {
        for (brand in listOf("Tyro CounterTop", "Ingenico iCMP", "Verifone V400m", "Square Reader", "SumUp", "PAX A920", "EFTPOS", "Zebra ZQ520", "Epson TM-T88", "Clover Flex", "Stripe M2", "Bambora", "Star TSP100")) {
            val a = SkimmerScorer.score("AA:BB:CC:11:22:33", brand, 0x001F00, -55, true)
            assertEquals("expected LOW for $brand", SkimmerLevel.LOW, a.level)
        }
        val imaging = SkimmerScorer.score("AA:BB:CC:11:22:33", "Device", 0x000680, -55, true)
        assertEquals(SkimmerLevel.LOW, imaging.level)
        // Word boundaries prevent "car" matching "CARD" or "star" matching "START".
        val cardReader = SkimmerScorer.score("AA:BB:CC:11:22:33", "CARD-SERIAL", 0x001F00, -55, true)
        assertTrue(cardReader.reasons.none { it.contains("looks like an ordinary product") })
    }

    // Bluetooth properties from Table 3 of the Bluetana study; the last three address bytes are made up.
    private fun level(address: String, name: String?, cls: Int? = 0x1F00, rssi: Int = -70, ble: Boolean = false, paired: Boolean = false) =
        SkimmerScorer.score(address, name, cls, rssi, classicOnly = !ble, bleOnly = ble, paired = paired).level

    @Test fun everyModuleAddressInTheStudyIsNoticedEvenWithoutAName() {
        for (oui in listOf("00:06:66", "98:D3:31", "98:D3:35", "20:13:04", "20:17:11", "20:18:01", "20:18:04", "20:18:07", "20:18:08", "20:18:09", "20:18:10", "20:18:11")) {
            assertTrue("$oui unnamed", level("$oui:11:22:33", null) != SkimmerLevel.LOW)
            assertEquals("$oui default name", SkimmerLevel.HIGH, level("$oui:11:22:33", "HC-05", rssi = -88))
        }
    }

    @Test fun moduleDisguisedAsAPhoneIsHigh() {
        assertEquals(SkimmerLevel.HIGH, level("00:06:66:11:22:33", "iPhone"))
        assertEquals(SkimmerLevel.HIGH, level("20:18:08:11:22:33", "My phone"))
        assertEquals(SkimmerLevel.LOW, level("3C:2E:F9:11:22:33", "Jo's iPhone", cls = 0x20C))
        assertEquals(SkimmerLevel.LOW, level("00:06:66:11:22:33", "Printer phone", cls = 0x680))
    }

    @Test fun realMakersInTheDateRangeAreNotModules() {
        // Blocks IEEE gave to Apple, Samsung, Microsoft, Huawei and Intel; "20:13:44" has no month 44.
        for (a in listOf("20:15:82", "20:13:E0", "20:16:42", "20:14:C4", "20:16:B9", "98:D3:D7", "20:13:44")) {
            val r = SkimmerScorer.score("$a:11:22:33", null, 0x1F00, -70, classicOnly = true)
            assertEquals(a, SkimmerLevel.LOW, r.level)
            assertTrue(a, r.reasons.none { "modules are numbered" in it || "clone" in it })
        }
    }

    @Test fun bleDevicesAreNotSuspiciousForHavingNoClassAndNeverHigh() {
        assertEquals(SkimmerLevel.LOW, level("5A:11:22:33:44:55", null, rssi = -40, ble = true))
        for (n in listOf("HMSoft", "MLT-BT05", "BT05", "AT-09", "CC41-A", "JDY-10")) assertEquals(n, SkimmerLevel.MEDIUM, level("5A:11:22:33:44:55", n, rssi = -40, ble = true))
        assertEquals(SkimmerLevel.MEDIUM, level("98:D3:31:11:22:33", "HC-08", rssi = -40, ble = true))
    }

    @Test fun yourOwnPairedModuleIsNotHigh() {
        assertTrue(level("00:06:66:11:22:33", "RNBT-1A2B", rssi = -40, paired = true) != SkimmerLevel.HIGH)
        assertEquals(SkimmerLevel.HIGH, level("00:06:66:11:22:33", "RNBT-1A2B", rssi = -40))
    }
}
