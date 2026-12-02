package com.rfwatch.core.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SurveillanceKitCorrelatorTest {

    private fun f(key: String, kind: String, title: String, tier: Tier = Tier.NOTIFY, t: Double = 100.0, deviceId: String = "") =
        Finding(key, kind, title, "", tier, 0.8, 2440.0, -65.0, t, deviceId = deviceId)

    @Test
    fun emitsVehicleKitWhenGovRadioAndPoliceBleCoincide() {
        val c = SurveillanceKitCorrelator(windowS = 90.0)
        assertTrue(c.observe(f("g1", "gov_radio", "Gov radio 412 MHz", Tier.NOTIFY, 100.0), 100.0).isEmpty())
        val kits = c.observe(f("p1", "police_ble", "Axon Body 4", Tier.LOUD, 120.0), 120.0)
        assertEquals(1, kits.size)
        assertEquals("surveillance_kit", kits[0].kind)
        assertEquals(Tier.LOUD, kits[0].tier)
        assertEquals("kit-vehicle", kits[0].key)
    }

    @Test
    fun emitsVehicleKitWhenPoliceBleAndAlprCoincide() {
        val c = SurveillanceKitCorrelator(windowS = 90.0)
        assertTrue(c.observe(f("p1", "police_ble", "Axon Body 3", Tier.LOUD, 100.0, deviceId = "00:25:DF:01:02:03"), 100.0).isEmpty())
        val kits = c.observe(f("a1", "alpr_camera", "Flock ALPR", Tier.NOTIFY, 105.0, deviceId = "AA:BB:CC:01:02:03"), 105.0)
        assertEquals(1, kits.size)
        assertEquals("surveillance_kit", kits[0].kind)
        assertEquals(Tier.LOUD, kits[0].tier)
    }

    @Test
    fun emitsRoadsideClusterForAlprPlusGunshot() {
        val c = SurveillanceKitCorrelator()
        assertTrue(c.observe(f("a1", "alpr_camera", "Flock ALPR", Tier.NOTIFY, 100.0), 100.0).isEmpty())
        val kits = c.observe(f("r1", "gunshot_sensor", "Raven sensor", Tier.NOTIFY, 110.0), 110.0)
        assertEquals(1, kits.size)
        assertEquals("kit-roadside", kits[0].key)
        assertEquals(Tier.NOTIFY, kits[0].tier)
    }

    @Test
    fun emitsTailPlusCellKitOnFollowerAndDowngrade() {
        val c = SurveillanceKitCorrelator()
        assertTrue(c.observe(f("fol1", "follower", "Unknown AirTag", Tier.LOUD, 200.0), 200.0).isEmpty())
        val kits = c.observe(f("c1", "cell_downgrade", "Cell downgraded to 2G GSM", Tier.LOUD, 230.0), 230.0)
        assertEquals(1, kits.size)
        assertEquals("kit-tail-cell", kits[0].key)
        assertEquals(Tier.LOUD, kits[0].tier)
    }

    @Test
    fun emitsMultiUnitPoliceKitWhenTwoAgencyEmittersCoincide() {
        val c = SurveillanceKitCorrelator(windowS = 90.0)
        assertTrue(c.observe(f("ble-safety-1", "safety_ble", "Tait TP9400 radio", Tier.NOTIFY, 100.0, deviceId = "AA:11:22:33:44:01"), 100.0).isEmpty())
        val kits = c.observe(f("ble-ev-2", "emergency_vehicle", "Safety Lighting lightbar", Tier.LOUD, 125.0, deviceId = "AA:11:22:33:44:02"), 125.0)
        assertEquals(1, kits.size)
        assertEquals("kit-police-multi", kits[0].key)
        assertEquals("surveillance_kit", kits[0].kind)
        assertEquals(Tier.LOUD, kits[0].tier)
        assertTrue(kits[0].title.contains("2"))
    }

    @Test
    fun deduplicatesSingleDeviceIdSoOneAxonDoesNotTriggerMultiUnitKit() {
        val c = SurveillanceKitCorrelator(windowS = 90.0)
        assertTrue(c.observe(f("ble-police-1", "police_ble", "Axon Body 4", Tier.LOUD, 100.0, deviceId = "00:25:DF:11:22:33"), 100.0).isEmpty())
        assertTrue(c.observe(f("axon-burst-1", "police_ble", "Axon activation burst", Tier.LOUD, 102.0, deviceId = "00:25:DF:11:22:33"), 102.0).isEmpty())
    }
}
