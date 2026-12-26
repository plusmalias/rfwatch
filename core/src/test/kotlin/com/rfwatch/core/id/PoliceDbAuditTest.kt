package com.rfwatch.core.id

import com.rfwatch.core.detect.FingerprintDb
import com.rfwatch.core.rules.DeviceFacts
import com.rfwatch.core.rules.RuleCategory
import com.rfwatch.core.rules.RuleEngine
import com.rfwatch.core.rules.RulePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit 2026-12-17 of the police / emergency / military fingerprints: every rule found to hit
 * everyday gear or the wrong company is pinned here so it cannot come back.
 */
class PoliceDbAuditTest {
    private val db = FingerprintDb.bundled
    private val rules = RuleEngine(RulePacks.loadBuiltin())
    private fun oui(prefix: String) = db.best(db.matchWifi("$prefix:11:22:33", "x"))
    private fun cid(id: Int) = db.best(db.matchBle(null, false, listOf(id), emptyList(), null))
    private val lawKinds = setOf(DeviceKind.LAW_ENFORCEMENT, DeviceKind.EMERGENCY, DeviceKind.MILITARY, DeviceKind.SURVEILLANCE_HUB)

    @Test fun registerVendorsAreTheRightCompany() {
        assertNull("Elsag Bailey Process = industrial automation, not ALPR", oui("00:C0:C9")?.takeIf { it.fp.category == "alpr_camera" })
        val draegerMed = oui("00:10:5D")!!
        assertNotEquals("fire_rescue", draegerMed.fp.category)
        assertEquals(FingerprintDb.Grade.NOTICE, draegerMed.fp.grade)
        val lifeVest = db.matchWifi("00:22:52:11:22:33", "x").first()
        assertEquals("identity", lifeVest.fp.category)
        assertEquals(FingerprintDb.Grade.INFO, lifeVest.fp.grade)
        val gentex = db.matchBle(null, false, listOf(0x0B47), emptyList(), null).first()
        assertEquals("identity", gentex.fp.category)
        assertTrue(gentex.fp.label.contains("HomeLink"))
        assertEquals(FingerprintDb.Grade.NOTICE, cid(0x01CA)!!.fp.grade)
        assertEquals("ambulance", cid(0x01CA)!!.fp.category)
    }

    @Test fun genuineRegisterMakersStillAlert() {
        assertEquals("alpr_camera", oui("00:40:DE")!!.fp.category)
        assertEquals("police", cid(0x034D)!!.fp.category)
        assertEquals(FingerprintDb.Grade.ALERT, cid(0x034D)!!.fp.grade)
    }

    @Test fun zteAxonPhonesAreNotPolice() {
        FingerprintDb.country = { "AU" }
        try {
            for (n in listOf("Axon 40 Ultra", "Axon 30 5G", "Axon 7 mini", "Axon M", "Axon 11 SE", "AXON-50"))
                assertTrue(n, db.best(db.matchBle(null, false, emptyList(), emptyList(), n))?.fp?.category != "police")
            for (n in listOf("Axon Body 3", "Axon Signal", "Axon Flex 2", "TASER 7", "Axon"))
                assertEquals(n, "police", db.best(db.matchBle(null, false, emptyList(), emptyList(), n))?.fp?.category)
        } finally { FingerprintDb.country = null }
    }

    @Test fun nameHintsIgnoreSurnamesAndChipMakers() {
        for (n in listOf("Barrett's iPhone", "Sarah Weinmann", "Bullard Family TV", "Altair Smart Lock", "Leonidas Pizza"))
            assertTrue(n, NameHints.ble(n)?.kind !in lawKinds)
        assertEquals(DeviceKind.MILITARY, NameHints.ble("Barrett-4050")!!.kind)
        assertEquals(DeviceKind.EMERGENCY, NameHints.ble("MSA ALTAIR 4XR")!!.kind)
        assertEquals(DeviceKind.EMERGENCY, NameHints.ble("Bullard TXS")!!.kind)
        for (c in listOf("RafaelMicro", "Rafaelmicro", "Thales Avionics In-Flight Systems, LLC", "Diehl Metering GmbH",
                "IQinVision", "Codan Argus Ag", "Gentex Corporation", "Netgenetech.co.,ltd.", "Draeger Medical Systems, Inc."))
            assertTrue(c, NameHints.company(c)?.kind !in lawKinds)
        assertEquals(DeviceKind.MILITARY, NameHints.company("Thales Communications Inc")!!.kind)
        assertEquals(DeviceKind.MILITARY, NameHints.company("Rafael Ltd.")!!.kind)
        assertEquals(DeviceKind.SURVEILLANCE_HUB, NameHints.company("Genetec Inc.")!!.kind)
        assertEquals(DeviceKind.EMERGENCY, NameHints.company("Draegerwerk AG & Co. KGaA")!!.kind)
    }

    @Test fun brandDbPrefixesAreNotEverydayNames() {
        for (n in listOf("RX-100", "Little Anne's Speaker", "Leonidas", "Bullard Home", "Weinmann Laptop"))
            assertTrue(n, BrandDb.match(name = n)?.let { it.entry.kind in lawKinds } != true)
        assertEquals("Leupold", BrandDb.match(name = "RX-FullDraw 5")?.entry?.brand)
        assertEquals("Weinmann Emergency", BrandDb.match(name = "MEDUMAT Standard2")?.entry?.brand)
        assertNotEquals("Gentex / Ops-Core", BrandDb.match(companyIds = listOf(0x0B47))?.entry?.brand)
    }

    @Test fun rulePackNamesAreNotEverydayDevices() {
        val law = setOf(RuleCategory.LAW_ENFORCEMENT, RuleCategory.EMERGENCY_SERVICES)
        for (n in listOf("ZTE Axon 40 Ultra", "Tronsmart T7 ", "Galaxy Buds X2 ", "Nissan Pathfinder", "Corsair K55 RGB",
                "Kustom Amp", "Pierce's iPhone", "Box-Amp", "Lunar Lamp", "Available", "BMW X series", "Decatur Library")) {
            val hits = rules.evaluate(DeviceFacts(mac = "02:00:00:00:00:01", ssid = null, name = n))
            assertTrue(n, hits.none { it.category in law })
        }
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", null, "Axon Body 4 X60A1234")).any { it.ruleId == "axon_bodycam" || it.ruleId == "axon" })
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", null, "TASER 7 CQ")).any { it.ruleId == "taser" })
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", null, "Stalker DSR 2X")).any { it.ruleId == "speed_radar" })
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", null, "MSA ALTAIR 5X")).any { it.ruleId == "fire_scba" })
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", "ZTE Axon 40", null)).none { it.category in law })
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", "WatchGuard-Guest", null)).none { it.category in law })
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", "Decatur Public Library", null)).none { it.category in law })
        assertTrue(rules.evaluate(DeviceFacts("00:0A:B1:11:22:33", "x", null)).none { it.category in law })
        assertTrue(rules.evaluate(DeviceFacts("6C:A4:01:11:22:33", "x", null)).none { it.category in law })
        assertTrue(rules.evaluate(DeviceFacts("00:10:5D:11:22:33", "x", null)).none { it.ruleId == "fire_scba" })
        assertTrue(rules.evaluate(DeviceFacts("02:00:00:00:00:01", "Axon-Fleet-3-1234", null)).any { it.ruleId == "axon_bodycam" || it.ruleId == "axon" })
    }
}
