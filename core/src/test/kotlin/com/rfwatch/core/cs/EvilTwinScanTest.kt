package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole scans through [EvilTwinDetector.observeScan], the way the app runs it: homes that change, and real fakes. */
class EvilTwinScanTest {
    private val min = 60_000L
    private val lat = -10.0; private val lon = 20.0
    private val router = ScannedAp("HomeNet", "50:c7:bf:00:10:20", "WPA2", "2.4 GHz")
    private fun ap(mac: String, sec: String = "WPA2", band: String = "5 GHz") = ScannedAp("HomeNet", mac, sec, band)

    /** The router alone for an hour, then [after] every 30 s for an hour. */
    private fun live(before: List<ScannedAp>, after: List<ScannedAp>, place: Boolean = true, minutes: Int = 60): List<TwinScanResult> {
        val d = EvilTwinDetector()
        val la = lat.takeIf { place }; val lo = lon.takeIf { place }
        for (m in 0..60) assertTrue(d.observeScan(before, m * min, la, lo).alerts.isEmpty())
        return (1..minutes * 2).map { d.observeScan(after, 60 * min + it * 30_000L, la, lo) }
    }
    private fun List<TwinScanResult>.alerts() = flatMap { it.alerts }

    @Test fun homesThatGrowOrChangeStayQuiet() {
        val old = listOf(router)
        val cases = mapOf(
            "mesh units with unrelated local addresses" to old + listOf(ap("02:11:aa:00:00:01"), ap("06:22:bb:00:00:01"), ap("0a:33:cc:00:00:01")),
            "one mesh unit with two radios on local addresses" to old + listOf(ap("02:11:aa:00:00:01"), ap("06:11:aa:00:00:05", band = "2.4 GHz")),
            "local address listed before the unit's own" to old + listOf(ap("a6:40:a0:00:00:05"), ap("a4:40:a0:00:00:01")),
            "extender of another maker, WPA2 on a WPA2/WPA3 home" to listOf(router.copy(security = "WPA2/WPA3"), ap("a0:40:a0:00:00:01")),
            "router replaced by one of another maker" to listOf(ap("a0:40:a0:00:00:01"), ap("a2:40:a0:00:00:02")),
            "WPA3 switched on" to listOf(router.copy(security = "WPA2/WPA3")),
        )
        for ((name, after) in cases) {
            val before = if ("WPA2/WPA3 home" in name) listOf(router.copy(security = "WPA2/WPA3")) else old
            for (place in listOf(true, false)) assertEquals("$name, place=$place", emptyList<EvilTwinDetection>(), live(before, after, place).alerts())
        }
    }

    @Test fun a6GhzRadioIsNotTheYardstickForTheOtherBands() {
        val six = ap("50:c7:bf:44:00:01", "WPA3", "6 GHz")
        assertTrue(live(listOf(six), listOf(six, ap("50:c7:bf:55:00:09", "WPA2/WPA3"))).alerts().isEmpty())
        assertEquals("an open copy still counts", 1, live(listOf(six), listOf(six, ap("50:c7:bf:55:00:09", "Open"))).alerts().size)
        assertEquals("WPA3 to WPA2 on the same band", 1, live(listOf(six.copy(band = "5 GHz")), listOf(ap("a0:40:a0:00:00:09"))).alerts().size)
    }

    @Test fun anOpenCopyAlertsInTheFirstScanWhateverComesWithIt() {
        val three = listOf(ap("02:11:aa:00:00:01", "Open"), ap("02:11:aa:00:00:02", "Open"), ap("02:11:aa:00:00:03", "Open"))
        for (place in listOf(true, false)) {
            val r = live(listOf(router), listOf(router) + three, place)
            assertEquals(3, r.first().alerts.size); assertTrue(r.first().alerts.all { it.securityDropped })
            assertEquals("once each", 3, r.alerts().size)
        }
        assertEquals("derived from the router's own address", 1, live(listOf(router), listOf(router, ap("52:c7:bf:00:10:21", "Open"))).alerts().size)
    }

    @Test fun aSingleOddAddressAlertsOnceItStays() {
        val r = live(listOf(router), listOf(router, ap("02:11:aa:00:00:01")))
        assertEquals(1, r.alerts().size)
        assertEquals("after 90 s", 3, r.indexOfFirst { it.alerts.isNotEmpty() })
        val d = EvilTwinDetector()
        for (m in 0..60) d.observeScan(listOf(router), m * min, lat, lon)
        assertTrue("passing by", (0..1).all { d.observeScan(listOf(router, ap("02:11:aa:00:00:01")), 61 * min + it * 30_000, lat, lon).alerts.isEmpty() })
    }

    @Test fun aTwoRadioCopyWithTheSamePasswordIsOnlyMentioned() {
        val r = live(listOf(router), listOf(router, ap("02:11:aa:00:00:01"), ap("02:11:aa:00:00:02")))
        assertTrue(r.alerts().isEmpty())
        assertEquals(listOf("HomeNet"), r.first().newButOrdinary)
    }

    @Test fun losingThePasswordOnTheSameAddressAlertsOnce() {
        val r = live(listOf(router), listOf(router.copy(security = "Open")))
        assertEquals(1, r.alerts().size)
        assertEquals("WPA2", EvilTwinDetection.securityBefore(r.alerts()[0].describe()))
        assertEquals(null, EvilTwinDetection.securityBefore(live(listOf(router), listOf(ap("02:11:aa:00:00:01", "Open"))).alerts()[0].describe()))
    }

    @Test fun aFlaggedCopyNeverBecomesTheYardstick() {
        val d = EvilTwinDetector()
        for (m in 0..60) d.observeScan(listOf(router), m * min, lat, lon)
        val first = ap("02:11:aa:00:00:01", "Open")
        for (m in 61..120) d.observeScan(listOf(router, first), m * min, lat, lon)
        assertEquals(1, d.observeScan(listOf(router, first, ap("02:77:aa:00:00:01", "Open")), 121 * min, lat, lon).alerts.size)
        val again = EvilTwinDetector()
        again.learn("HomeNet", router.bssid, "WPA2", 0, lat, lon)
        again.learn("HomeNet", first.bssid, "Open", 0, lat, lon, flagged = true)
        assertTrue("not repeated after a restart", again.observeScan(listOf(router, first), 60 * min, lat, lon).alerts.isEmpty())
        assertEquals(1, again.observeScan(listOf(ap("02:77:aa:00:00:01", "Open")), 61 * min, lat, lon).alerts.size)
    }

    @Test fun withoutAPositionAnotherTownIsNotThisPlace() {
        val d = EvilTwinDetector()
        for (m in 0..60) d.observeScan(listOf(router.copy(ssid = "ChainCafe")), m * min)
        val open = ScannedAp("ChainCafe", "a0:40:a0:00:00:01", "Open", "5 GHz")
        assertTrue(d.observeScan(listOf(open), 200 * min).alerts.isEmpty())
        val here = EvilTwinDetector()
        for (m in 0..60) here.observeScan(listOf(router.copy(ssid = "ChainCafe")), m * min)
        assertEquals("the real one was heard minutes ago", 1, here.observeScan(listOf(open), 65 * min).alerts.size)
    }
}
