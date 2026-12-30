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

    // After a restart: what was stored, then scans.

    private val day = 24 * 60 * min
    private val now = 100 * day
    private fun row(a: ScannedAp, firstDay: Long, alerts: List<String> = emptyList(), marked: Boolean = false, atLat: Double? = lat) =
        StoredAp(a.ssid!!, a.bssid, a.security, firstDay * day, atLat, lon.takeIf { atLat != null }, a.band, marked, alerts)
    private fun restarted(vararg rows: StoredAp) = EvilTwinDetector().also { it.seed(rows.toList(), now) }
    /** 10 minutes of the same scan. */
    private fun EvilTwinDetector.hear(aps: List<ScannedAp>, from: Long = now, atLat: Double? = lat) =
        (0..20).map { observeScan(aps, from + it * 30_000L, atLat, lon) }.alerts()
    private fun alertFor(after: List<ScannedAp>) = live(listOf(router), after).alerts().single().describe()

    private val fakeA = ap("02:11:aa:00:00:01", "Open")
    private val fakeB = ap("02:11:aa:00:00:02", "Open", "2.4 GHz")
    private val newFake = ap("02:77:aa:00:00:01", "Open")

    @Test fun aStoredFakeWhoseAlertIsGoneIsNotTrustedAfterARestart() {
        // Neither has an alert row left: one was never saved by an older version, the other was deleted by age.
        val d = restarted(row(router, 1), row(fakeA, 5), row(fakeB, 5))
        assertTrue("already reported once", d.hear(listOf(router, fakeA, fakeB)).isEmpty())
        val found = d.hear(listOf(router, fakeA, fakeB, newFake), now + 60 * min)
        assertEquals(listOf(newFake.bssid), found.map { it.suspect.bssid })
        assertTrue(found.single().securityDropped)
    }

    @Test fun aNetworkThatMixesOpenAndSecuredStaysQuietAfterARestart() {
        val open = ap("a0:40:a0:00:00:01", "Open"); val laterOpen = ap("a0:40:a0:00:07:01", "Open")
        // First heard minutes apart, or the open one first; another open one joined days later.
        for (first in listOf(row(open, 1).copy(firstSeenMs = 1 * day + 5 * min), row(open, 0))) {
            val d = restarted(row(router, 1), first, row(laterOpen, 9))
            assertTrue(d.hear(listOf(router, open, laterOpen, ap("a0:40:a0:00:09:01", "Open"))).isEmpty())
        }
        // Another branch 2 km away that is open.
        val far = lat + 0.02
        val d = restarted(row(router, 1), row(open, 5, atLat = far))
        assertTrue(d.hear(listOf(open, ap("a0:40:a0:00:09:01", "Open")), atLat = far).isEmpty())
    }

    @Test fun aReportedDropOnTheSameAddressIsNotRepeatedWhileItIsStillOpen() {
        val said = alertFor(listOf(router.copy(security = "Open")))
        val open = router.copy(security = "Open")
        for (marked in listOf(false, true)) {
            val d = restarted(row(open, 1, listOf(said), marked))
            assertTrue(d.hear(listOf(open)).isEmpty())
            assertEquals("and it still counts as a secured network", 1, d.hear(listOf(open, newFake), now + 60 * min).size)
        }
        val recovered = restarted(row(router, 1, listOf(said)))
        assertTrue(recovered.hear(listOf(router)).isEmpty())
        assertEquals("it had its password back, so losing it again is news", 1, recovered.hear(listOf(open), now + 60 * min).size)
    }

    @Test fun aRouterMarkedAsMineStillAlertsWhenItLosesItsPassword() {
        val d = restarted(row(router, 1, marked = true))
        assertEquals(1, d.hear(listOf(router.copy(security = "Open"))).size)
    }

    @Test fun markingAReportedMeshUnitClearsItAtOnceAndAfterARestart() {
        val unit = ap("02:11:aa:00:00:01"); val sister = ap("02:11:aa:00:00:05", band = "2.4 GHz")
        val said = alertFor(listOf(router, unit))
        assertEquals("not marked: its next radio alerts", 1, restarted(row(router, 1), row(unit, 5, listOf(said))).hear(listOf(router, unit, sister)).size)
        assertTrue(restarted(row(router, 1), row(unit, 5, listOf(said), marked = true)).hear(listOf(router, unit, sister)).isEmpty())
        val d = restarted(row(router, 1), row(unit, 5, listOf(said)))
        d.setMarked(unit.bssid.uppercase(), true)
        assertTrue(d.hear(listOf(router, unit, sister)).isEmpty())
        assertEquals("a copy on its own address", 1, d.hear(listOf(router, unit.copy(security = "Open"), sister), now + 60 * min).size)

        // In the run that reported it, too.
        val live = EvilTwinDetector()
        for (m in 0..60) live.observeScan(listOf(router), m * min, lat, lon)
        assertEquals(1, live.hear(listOf(router, unit), 61 * min).size)
        live.setMarked(unit.bssid, true)
        assertTrue(live.hear(listOf(router, unit, sister), 90 * min).isEmpty())
        assertEquals(1, live.hear(listOf(router, unit.copy(security = "Open"), sister), 120 * min).size)
    }

    @Test fun takingTheMarkBackMakesItSuspectAgain() {
        val unit = ap("02:11:aa:00:00:01")
        val d = restarted(row(router, 1), row(unit, 5, listOf(alertFor(listOf(router, unit)))))
        d.setMarked(unit.bssid, true); d.setMarked(unit.bssid, false)
        assertEquals(1, d.hear(listOf(router, unit, ap("02:11:aa:00:00:05"))).size)
    }

    @Test fun aMarkedOpenAccessPointDoesNotLowerWhatIsExpected() {
        val said = alertFor(listOf(router, fakeA))
        val seeded = restarted(row(router, 1), row(fakeA, 5, listOf(said), marked = true))
        val noAlertLeft = restarted(row(router, 1), row(fakeA, 5, marked = true))
        val live = restarted(row(router, 1), row(fakeA, 5, listOf(said))).also { it.setMarked(fakeA.bssid, true) }
        for (d in listOf(seeded, noAlertLeft, live)) assertEquals(1, d.hear(listOf(router, fakeA, newFake)).size)
        // A network that is open altogether has nothing to lose.
        assertTrue(restarted(row(fakeA, 1, marked = true)).hear(listOf(fakeA, newFake)).isEmpty())
    }

    @Test fun theMeshStaysQuietAfterARestart() {
        val units = listOf(ap("02:11:aa:00:00:01"), ap("06:22:bb:00:00:01"), ap("0a:33:cc:00:00:01"))
        val d = restarted(row(router, 1), *units.map { row(it, 5) }.toTypedArray())
        assertTrue(d.hear(listOf(router) + units).isEmpty())
        assertTrue("one more unit", d.hear(listOf(router) + units + ap("0e:44:dd:00:00:01"), now + 60 * min).isEmpty())
    }

    @Test fun aRouterFirstHeardWithTheClockAheadCountsAgainAfterTenMinutes() {
        val d = restarted(row(router, 465))
        assertTrue(d.hear(listOf(router)).isEmpty())
        assertEquals(1, d.hear(listOf(router, newFake), now + 11 * min).size)
        // The clock put right while running.
        val live = EvilTwinDetector()
        live.observeScan(listOf(router), now + 365 * day, lat, lon)
        live.hear(listOf(router))
        assertEquals(1, live.hear(listOf(router.copy(security = "Open")), now + 11 * min).size)
    }
}
