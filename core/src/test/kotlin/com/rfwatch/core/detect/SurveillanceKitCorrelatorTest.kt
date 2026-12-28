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

    @Test
    fun twoHubsAloneDoNotSelfCorrelateAsSurvHubKit() {
        val c = SurveillanceKitCorrelator(windowS = 90.0)
        assertTrue(c.observe(f("h1", "surveillance_hub", "Hub A", Tier.NOTIFY, 100.0, deviceId = "AA:00:00:00:00:01"), 100.0).isEmpty())
        assertTrue(c.observe(f("h2", "surveillance_hub", "Hub B", Tier.NOTIFY, 110.0, deviceId = "AA:00:00:00:00:02"), 110.0).isEmpty())
        // Adding a distinct ALPR camera pairs with the hub into kit-surv-hub.
        val kits = c.observe(f("a1", "alpr_camera", "ALPR Cam", Tier.NOTIFY, 115.0, deviceId = "AA:00:00:00:00:03"), 115.0)
        assertTrue(kits.any { it.key == "kit-surv-hub" })
    }

    @Test
    fun singleDeviceAcrossTwoDomainsAndDistantSignalsDoNotFormKit() {
        val cSame = SurveillanceKitCorrelator(windowS = 90.0, maxDistanceM = 200.0)
        // Same physical identity in two different domains must not form a kit.
        assertTrue(cSame.observe(f("p1", "police_ble", "Axon BLE", Tier.LOUD, 100.0, deviceId = "00:25:DF:AA:BB:CC"), 100.0).isEmpty())
        assertTrue(cSame.observe(f("a1", "alpr_camera", "Same unit ALPR", Tier.NOTIFY, 105.0, deviceId = "00:25:DF:AA:BB:CC"), 105.0).isEmpty())

        // Distinct identities more than 200 m apart must not form a kit; within 200 m still does.
        val cGeo = SurveillanceKitCorrelator(windowS = 90.0, maxDistanceM = 200.0)
        val far1 = f("p2", "police_ble", "Unit 1", Tier.LOUD, 100.0, deviceId = "00:25:DF:00:00:01").apply { lat = -37.810; lon = 144.960 }
        val far2 = f("a2", "alpr_camera", "ALPR far", Tier.NOTIFY, 105.0, deviceId = "AA:BB:CC:00:00:02").apply { lat = -37.820; lon = 144.960 }
        assertTrue(cGeo.observe(far1, 100.0).isEmpty())
        assertTrue(cGeo.observe(far2, 105.0).isEmpty())
        val near = f("a3", "alpr_camera", "ALPR near", Tier.NOTIFY, 106.0, deviceId = "AA:BB:CC:00:00:03").apply { lat = -37.8104; lon = 144.960 }
        assertTrue(cGeo.observe(near, 106.0).any { it.key == "kit-vehicle" })
    }

    @Test
    fun purgedDeviceNoLongerCountsTowardsAKit() {
        val c = SurveillanceKitCorrelator()
        assertTrue(c.observe(f("p1", "police_ble", "Axon Body 3", Tier.LOUD, 100.0, deviceId = "00:25:DF:01:02:03"), 100.0).isEmpty())
        c.purgeDevice("00:25:DF:01:02:03")
        assertTrue(c.observe(f("a1", "alpr_camera", "Flock ALPR", Tier.NOTIFY, 105.0, deviceId = "02:00:00:01:02:03"), 105.0).isEmpty())
        // Purging one device leaves the others: a second police unit still completes the kit.
        assertEquals(1, c.observe(f("p2", "police_ble", "Axon Body 4", Tier.LOUD, 110.0, deviceId = "00:25:DF:01:02:04"), 110.0).size)
    }

    @Test
    fun clockSetBackNeitherSilencesKitsNorPairsWithOldSignals() {
        val c = SurveillanceKitCorrelator()
        c.observe(f("p1", "police_ble", "Axon Body 3", Tier.LOUD, deviceId = "00:25:DF:01:02:03"), 10_000.0)
        assertEquals(1, c.observe(f("a1", "alpr_camera", "Flock ALPR", deviceId = "02:00:00:01:02:03"), 10_005.0).size)
        // Clock set back an hour: the police signal from before no longer counts, a fresh pair does.
        assertTrue(c.observe(f("a1", "alpr_camera", "Flock ALPR", deviceId = "02:00:00:01:02:03"), 6_400.0).isEmpty())
        assertEquals(1, c.observe(f("p1", "police_ble", "Axon Body 3", Tier.LOUD, deviceId = "00:25:DF:01:02:03"), 6_405.0).size)
    }
}
