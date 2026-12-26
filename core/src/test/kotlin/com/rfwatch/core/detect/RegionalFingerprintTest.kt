package com.rfwatch.core.detect

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fingerprint DB works in the UK / US / EU, and local (AU) agency name rules only alert at home. */
class RegionalFingerprintTest {
    private val db = FingerprintDb.bundled
    private fun ble(name: String? = null, cids: List<Int> = emptyList(), mac: String? = null, pub: Boolean = false) =
        db.best(db.matchBle(mac, pub, cids, emptyList(), name))
    private fun wifi(ssid: String) = db.best(db.matchWifi(null, ssid))
    private fun inCountry(iso: String?) { FingerprintDb.country = { iso } }

    @After fun reset() { FingerprintDb.country = null }

    @Test fun localAgencyNamesOnlyAlertInTheirCountry() {
        inCountry("AU")
        assertEquals(FingerprintDb.Grade.ALERT, ble("QPS-Car-214")!!.fp.grade)
        assertEquals(FingerprintDb.Grade.ALERT, wifi("Acusensus-Trailer-04")!!.fp.grade)
        for (c in listOf("GB", "US", "DE", null)) {
            inCountry(c)
            val m = ble("QPS-Car-214")!!
            assertEquals("police", m.fp.category)
            assertEquals("$c", FingerprintDb.Grade.NOTICE, m.fp.grade)
            assertTrue(m.evidence.contains("AU rule"))
        }
    }

    @Test fun registerVerifiedAndGlobalRulesAreNeverCapped() {
        for (c in listOf("AU", "GB", "US", null)) {
            inCountry(c)
            assertEquals(FingerprintDb.Grade.ALERT, ble(cids = listOf(0x034D))!!.fp.grade)
            assertEquals(FingerprintDb.Grade.ALERT, ble("Whelen CenCom Core")!!.fp.grade)
            assertEquals(FingerprintDb.Grade.ALERT, ble("Ambulance 12")!!.fp.grade)
        }
    }

    @Test fun ukEuUsEquipmentIsRecognised() {
        inCountry("GB")
        assertEquals("police", ble("ZEPCAM T3-0042")!!.fp.category)
        assertEquals(FingerprintDb.Grade.ALERT, ble("VideoBadge VB400")!!.fp.grade)
        assertEquals("alpr_camera", ble("Truvelo D-cam P")!!.fp.category)
        assertEquals("alpr_camera", ble("Redspeed Sentio")!!.fp.category)
        assertEquals("alpr_camera", wifi("SPECS3-0019")!!.fp.category)
        assertEquals("emergency_vehicle", ble("Premier Hazard Link")!!.fp.category)
        assertEquals("public_safety", ble("Sepura SC20")!!.fp.category)
        inCountry("US")
        assertEquals(FingerprintDb.Grade.ALERT, ble("Feniex Quantum")!!.fp.grade)
        assertEquals("public_safety", wifi("FirstNet-MiFi-8800")!!.fp.category)
        assertEquals("fleet_modem", wifi("IBR900-6c3")!!.fp.category)
        inCountry("DE")
        val pol = ble("Polizei-Funk 12")!!
        assertEquals("police", pol.fp.category)
        assertEquals(FingerprintDb.Grade.NOTICE, pol.fp.grade)
        assertEquals("police", ble(mac = zepcamOui(), pub = true)!!.fp.category)
    }

    @Test fun newCountryWordsDontCatchEverydayNames() {
        inCountry("GB")
        for (n in listOf("Samuel's AirPods", "Metro Speaker", "Itelligence", "Garden Light", "Opportunity", "Chpad", "Polizeiruf Fan"))
            assertNull(n, ble(n)?.takeIf { it.fp.grade <= FingerprintDb.Grade.NOTICE })
        assertNull(wifi("BT-Hub6-XYZ")?.takeIf { it.fp.grade == FingerprintDb.Grade.ALERT })
    }

    @Test fun regionalConsumerBrandsGetLabels() {
        fun label(cid: Int) = db.matchBle(null, false, listOf(cid), emptyList(), null).firstOrNull()?.fp?.label.orEmpty()
        assertTrue(label(0x0487).contains("Hive"))
        assertTrue(label(0x0942).contains("Tecno"))
        assertTrue(label(0x0CD1).contains("boAt"))
        assertTrue(db.matchBle(null, false, emptyList(), emptyList(), "Fire-Boltt Ninja").any { it.fp.label.contains("Fire-Boltt") })
    }

    @Test fun neuralImplantsAreIdentityOnly() {
        val oui = db.allRows.first { it.type == "mac_oui" && it.label.startsWith("Neuralink") }.value
        val m = db.matchBle(oui + ":10:20:30", true, emptyList(), emptyList(), null).first()
        assertEquals("identity", m.fp.category)
        assertEquals(FingerprintDb.Grade.INFO, m.fp.grade)
        assertNull(db.best(db.matchBle(oui + ":10:20:30", true, emptyList(), emptyList(), null)))
        assertTrue(db.matchBle(null, false, listOf(0x0D31), emptyList(), null).first().fp.label.contains("Synchron"))
        assertNull(db.best(db.matchBle(null, false, listOf(0x0D31, 0x0EC9, 0x0A31), emptyList(), "Neuralink N1")))
    }

    @Test fun cellebriteDevicesAreRecognisedAsNotice() {
        for ((name, cat) in listOf("Cellebrite UFED" to "forensics", "UFED Touch2" to "forensics", "UFED-4PC-0231" to "forensics",
                "Inseyets Kiosk 02" to "surveillance_hub", "Cellebrite-Responder-Kiosk" to "surveillance_hub")) {
            val m = ble(name)!!
            assertEquals(name, cat, m.fp.category)
            assertEquals(name, FingerprintDb.Grade.NOTICE, m.fp.grade)
        }
        assertEquals("forensics", wifi("Inseyets-Lab")!!.fp.category)
        val oui = ble(mac = "00:16:00:AA:BB:CC", pub = true)!!
        assertEquals(FingerprintDb.Grade.NOTICE, oui.fp.grade)
        assertTrue(oui.fp.label.contains("Cellebrite"))
        for (n in listOf("Ufeddy", "Responder Pro Headset", "Frontline Speaker"))
            assertNull(n, ble(n)?.takeIf { it.fp.category == "forensics" })
    }

    @Test fun inRegion() {
        assertTrue(FingerprintDb.inRegion("GLOBAL", null))
        assertTrue(FingerprintDb.inRegion("GB", "uk"))
        assertTrue(FingerprintDb.inRegion("EU", "DE"))
        assertFalse(FingerprintDb.inRegion("EU", "GB"))
        assertFalse(FingerprintDb.inRegion("AU", null))
    }

    private fun zepcamOui(): String {
        val row = db.allRows.first { it.type == "mac_oui" && it.label.startsWith("Zepcam") }
        return row.value + ":01:02:03"
    }
}
