package com.rfwatch.core.cs.cell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StingrayDetectorTest {

    private fun cell(
        radio: RadioType, cid: Long, area: Int, dbm: Int, serving: Boolean,
    ) = CellObservation(
        radio = radio, mcc = 505, mnc = 1, areaCode = area, cellId = cid,
        pci = null, channel = null, signalDbm = dbm, isServing = serving,
        isRegistered = serving, timestampMs = 0,
    )

    private fun normalLteScan() = listOf(
        cell(RadioType.LTE, 100, 5, -85, true),
        cell(RadioType.LTE, 101, 5, -95, false),
        cell(RadioType.LTE, 102, 5, -98, false),
        cell(RadioType.LTE, 103, 5, -101, false),
    )

    @Test
    fun normalNetworkIsNotFlagged() {
        val d = StingrayDetector(learningScans = 2)
        var t = 0L
        repeat(3) { d.analyze(normalLteScan(), t); t += 1000 }
        val a = d.analyze(normalLteScan(), t)
        assertEquals(CellThreatLevel.NONE, a.level)
        assertTrue(a.findings.isEmpty())
    }

    @Test
    fun imsiCatcherLikeCellIsHigh() {
        val d = StingrayDetector(learningScans = 2)
        var t = 0L
        // Learn a normal LTE area with neighbours.
        repeat(3) { d.analyze(normalLteScan(), t); t += 1000 }
        // Then a lone, unknown, implausibly strong 2G cell appears.
        val a = d.analyze(listOf(cell(RadioType.GSM, 999, 5, -40, true)), t)
        assertEquals(CellThreatLevel.HIGH, a.level)
        val types = a.findings.map { it.type }.toSet()
        assertTrue(CellFindingType.DOWNGRADE_2G in types)
        assertTrue(CellFindingType.LONE_CELL in types)
        assertTrue(CellFindingType.SIGNAL_ANOMALY in types)
        assertTrue(CellFindingType.UNKNOWN_CELL in types)
    }

    @Test
    fun areaCodeChangeForKnownCellIsFlagged() {
        val d = StingrayDetector(learningScans = 1)
        var t = 0L
        d.analyze(normalLteScan(), t); t += 1000           // learn cell 100 @ area 5
        d.analyze(normalLteScan(), t); t += 1000           // past learning
        val a = d.analyze(
            listOf(
                cell(RadioType.LTE, 100, 7, -85, true),      // same cell id, new area code
                cell(RadioType.LTE, 101, 7, -95, false),
            ),
            t,
        )
        assertTrue(a.findings.any { it.type == CellFindingType.AREA_INCONSISTENT })
        assertTrue(a.level.ordinal >= CellThreatLevel.MEDIUM.ordinal)
    }

    @Test
    fun staysQuietDuringLearningWindow() {
        val d = StingrayDetector(learningScans = 5)
        // Even a weird cell during learning should not alert (we don't know the area yet).
        val a = d.analyze(listOf(cell(RadioType.GSM, 777, 9, -40, true)), 0)
        assertEquals(CellThreatLevel.NONE, a.level)
        assertTrue(a.learning)
    }

    @Test
    fun ignoresUnavailableSignalGsmClampNullIdsAndDifferentRadioAreaKeys() {
        val d = StingrayDetector(learningScans = 1)
        // Learn normal LTE cell 100 (mcc=505, mnc=1, area=5) with neighbours.
        d.analyze(normalLteScan(), 0L)

        // Int.MAX_VALUE signal and GSM clamped -51 must not trigger SIGNAL_ANOMALY.
        val unavailable = cell(RadioType.LTE, 100, 5, Int.MAX_VALUE, true)
        assertTrue(d.analyze(listOf(unavailable, cell(RadioType.LTE, 101, 5, -95, false)), 1_000L).findings.none {
            it.type == CellFindingType.SIGNAL_ANOMALY
        })
        val gsmClamped = cell(RadioType.LTE, 100, 5, -51, true)
        assertTrue(d.analyze(listOf(gsmClamped, cell(RadioType.LTE, 101, 5, -95, false)), 2_000L).findings.none {
            it.type == CellFindingType.SIGNAL_ANOMALY
        })

        // Null cellId/areaCode must not trigger UNKNOWN_CELL or RAPID_RESELECTION.
        val nullId = CellObservation(RadioType.LTE, 505, 1, null, null, null, null, -85, true, true, 0)
        repeat(6) { i ->
            val res = d.analyze(listOf(nullId, cell(RadioType.LTE, 101, 5, -95, false)), 3_000L + i * 1_000L)
            assertTrue(res.findings.none { it.type == CellFindingType.UNKNOWN_CELL || it.type == CellFindingType.RAPID_RESELECTION })
        }

        // Same numeric cellId on a different radio/MNC must not trigger AREA_INCONSISTENT.
        val otherMnc = CellObservation(RadioType.LTE, 505, 2, 99, 100, null, null, -85, true, true, 0)
        assertTrue(d.analyze(listOf(otherMnc, cell(RadioType.LTE, 101, 99, -95, false)), 10_000L).findings.none {
            it.type == CellFindingType.AREA_INCONSISTENT
        })

        // LONE_CELL must be decoupled from SIGNAL_ANOMALY when there is no neighbour history.
        val fresh = StingrayDetector(learningScans = 0)
        val loneStrong = fresh.analyze(listOf(cell(RadioType.LTE, 200, 5, -40, true)), 0L)
        val types = loneStrong.findings.map { it.type }.toSet()
        assertTrue(CellFindingType.SIGNAL_ANOMALY in types)
        assertTrue(CellFindingType.LONE_CELL !in types)
    }

    @Test
    fun reportsScanProgressServingCellAndNeighbors() {
        val d = StingrayDetector(learningScans = 5)
        val a1 = d.analyze(normalLteScan(), 1_000L)
        assertEquals(1, a1.scanCount)
        assertEquals(5, a1.learningScans)
        assertEquals(100L, a1.serving?.cellId)
        assertEquals(3, a1.neighbors.size)
        assertEquals(1_000L, a1.updatedAtMs)
        assertTrue(a1.learning)
    }
}

/** What counts as a fake tower, with a place and in a country that still has 2G (MCC 234) unless said otherwise. */
class FakeTowerRulesTest {
    private fun cell(radio: RadioType, cid: Long, dbm: Int, serving: Boolean, mcc: Int = 234, mnc: Int = 10) =
        CellObservation(radio, mcc, mnc, 5, cid, null, null, dbm, serving, serving, 0)
    private fun lte(dbm: Int = -85, mcc: Int = 234, mnc: Int = 10) =
        listOf(cell(RadioType.LTE, 100, dbm, true, mcc, mnc), cell(RadioType.LTE, 101, dbm - 8, false, mcc, mnc), cell(RadioType.LTE, 102, dbm - 9, false, mcc, mnc))
    private fun gsm(dbm: Int = -65, cid: Long = 900, mcc: Int = 234, mnc: Int = 10) = listOf(cell(RadioType.GSM, cid, dbm, true, mcc, mnc))

    private var t = 0L
    private fun StingrayDetector.feed(n: Int, scan: List<CellObservation>, lat: Double? = 52.0, call: Boolean = false): CellAssessment {
        var a: CellAssessment? = null
        repeat(n) { t += 6_000; a = analyze(scan, t, lat, lat?.let { -1.5 }, call) }
        return a!!
    }
    private fun CellAssessment.has(type: CellFindingType) = findings.any { it.type == type }

    @Test fun aLoneNew2gTowerStaysHighForAsLongAsItHoldsThePhone() {
        val d = StingrayDetector(); d.feed(40, lte())
        repeat(200) { assertEquals(CellThreatLevel.HIGH, d.feed(1, gsm()).level) }
        assertEquals(CellThreatLevel.NONE, d.feed(1, lte()).level)
        assertEquals("it does not become a tower used before", CellThreatLevel.HIGH, d.feed(1, gsm()).level)
    }

    @Test fun everydayReasonsAreNamedAndNeverHigh() {
        fun check(word: String, before: List<CellObservation>, on2g: List<CellObservation>, lat: Double = 52.0, call: Boolean = false) {
            val d = StingrayDetector(); d.feed(40, before)
            val a = d.feed(20, on2g, lat, call)
            assertTrue("$word: ${a.findings}", a.findings.any { it.type == CellFindingType.FALLBACK_2G && word in it.detail })
            assertTrue(word, a.level.ordinal < CellThreatLevel.HIGH.ordinal)
        }
        check("phone call", lte(), gsm(), call = true)
        check("signal was weak", lte(-115), gsm())
        check("another operator", lte(), gsm(mnc = 20))
        check("little signal", lte(), gsm(-100))
        val d = StingrayDetector(); d.feed(40, lte()); d.feed(1, lte(), 52.01)
        assertTrue(d.feed(1, gsm(), 52.02).findings.any { "travelling" in it.detail })
    }

    @Test fun afterACallTheTowerIsJudgedAgain() {
        val d = StingrayDetector(); d.feed(40, lte()); d.feed(10, gsm(), call = true)
        assertEquals(CellThreatLevel.HIGH, d.feed(12, gsm()).level)
    }

    @Test fun rural2gFarFromAnyGood4gIsNotADowngrade() {
        val d = StingrayDetector(); d.feed(40, lte())
        t += 60 * 60_000L
        val a = d.feed(20, gsm(), 52.3)
        assertTrue(a.findings.none { it.type == CellFindingType.DOWNGRADE_2G }); assertTrue(a.level.ordinal < CellThreatLevel.HIGH.ordinal)
    }

    @Test fun twoGOnAnAustralianOperatorIsHighOnlyWhereItWasSwitchedOff() {
        fun level(lat: Double?, lon: Double, mnc: Int = 1): CellThreatLevel {
            val d = StingrayDetector(learningScans = 0)
            return d.analyze(gsm(-90, mcc = 505, mnc = mnc), 0, lat, lat?.let { lon }).level
        }
        assertEquals(CellThreatLevel.HIGH, level(-30.0, 145.0))
        assertEquals("Christmas Island kept 2G", CellThreatLevel.LOW, level(-10.45, 105.6))
        assertEquals("place unknown", CellThreatLevel.LOW, level(null, 0.0))
        assertEquals("another operator", CellThreatLevel.LOW, level(-30.0, 145.0, mnc = 62))
    }

    @Test fun secondSimOn2gIsSeenBehindThe4gOne() {
        val d = StingrayDetector(learningScans = 0)
        val scan = lte(mcc = 505, mnc = 1) + cell(RadioType.GSM, 9, -80, false, 505, 2).copy(isRegistered = true)
        assertTrue(d.analyze(scan, 0, -30.0, 145.0).has(CellFindingType.NO_2G_NETWORK))
    }

    @Test fun travelSignsAloneNeverReachHigh() {
        val d = StingrayDetector(learningScans = 2); d.feed(5, lte())
        repeat(30) { i ->
            val a = d.feed(1, listOf(cell(RadioType.LTE, 1_000L + i, -80, true)), 52.0 + i * 0.002)
            assertTrue("${a.findings}", a.level.ordinal < CellThreatLevel.HIGH.ordinal)
        }
    }

    @Test fun gateNeedsThreeMinutesForgivesOneMissAndReportsATowerOnce() {
        val d = StingrayDetector(); d.feed(40, lte())
        val high = d.feed(1, gsm()); val calm = d.feed(1, lte())
        val g = CellAlertGate()
        val alerts = (0L..60L).filter { g.onAssessment(if (it == 5L) calm else high, it * 6_000) }
        assertEquals("after 3 minutes", listOf(30L), alerts)
        val flicker = CellAlertGate()
        assertTrue((0L..60L).none { flicker.onAssessment(if (it % 4 < 2) calm else high, it * 6_000) })
        assertTrue("again after an hour", g.onAssessment(high, 71 * 60_000L) || g.onAssessment(high, 72 * 60_000L) || g.onAssessment(high, 73 * 60_000L))
    }

    /** The other SIM's tower. */
    private fun other(radio: RadioType, cid: Long, dbm: Int = -80, mnc: Int = 20) = cell(radio, cid, dbm, false, mnc = mnc).copy(isRegistered = true)

    @Test fun theOtherSimsTowerIsNeitherANeighbourNorATowerUsedBefore() {
        val d = StingrayDetector(); d.feed(40, lte())
        assertEquals("both SIMs captured", CellThreatLevel.HIGH, d.feed(10, gsm() + other(RadioType.GSM, 901)).level)
        val e = StingrayDetector(); e.feed(40, lte() + other(RadioType.GSM, 900, mnc = 10))
        val a = e.feed(10, gsm())
        assertEquals("the other SIM was on it first", CellThreatLevel.HIGH, a.level); assertTrue(a.neighbors.isEmpty())
        // It must not teach the check that neighbours are normal where there are none.
        val f = StingrayDetector(); f.feed(40, lte().take(1) + other(RadioType.LTE, 500))
        assertTrue(!f.feed(1, gsm()).has(CellFindingType.LONE_CELL))
    }

    @Test fun aTowerOnlyHeardAsANeighbourIsNotOneThePhoneUsed() {
        val d = StingrayDetector(); d.feed(40, lte() + cell(RadioType.GSM, 900, -70, false))
        val a = d.feed(10, gsm())
        assertTrue("${a.findings}", a.has(CellFindingType.UNKNOWN_CELL) && a.has(CellFindingType.DOWNGRADE_2G))
        assertEquals(CellThreatLevel.HIGH, a.level)
        val e = StingrayDetector(); e.feed(40, lte()); e.feed(5, gsm(), call = true); e.feed(40, lte())
        assertTrue("one it did use", e.feed(1, gsm()).findings.any { "used this 2G tower before" in it.detail || "phone call" in it.detail })
    }

    @Test fun readingsThatResumeElsewhereDoNotContinueTheOld2gStay() {
        for (place in listOf(true, false)) for (gap in listOf(3 * 60_000L, 3 * 60 * 60_000L)) {
            val d = StingrayDetector(); val g = CellAlertGate()
            d.feed(120, lte(), 52.0.takeIf { place }); d.feed(1, gsm(), 52.0.takeIf { place })
            t += gap
            repeat(100) {
                val a = d.feed(1, gsm(cid = 950), 52.3.takeIf { place })
                assertTrue("place=$place gap=$gap ${a.findings}", a.level.ordinal < CellThreatLevel.HIGH.ordinal)
                assertTrue(!g.onAssessment(a, t))
            }
        }
    }

    @Test fun rareReadingsStillFindAFakeTowerThatHoldsThePhone() {
        for (place in listOf(true, false)) for (gap in listOf(4 * 60_000L, 9 * 60_000L)) {
            val d = StingrayDetector(); val g = CellAlertGate()
            d.feed(120, lte(), 52.0.takeIf { place })
            var alerts = 0
            repeat(6) { val a = d.feed(1, gsm(), 52.0.takeIf { place }); if (g.onAssessment(a, t)) alerts++; t += gap }
            assertEquals("place=$place gap=$gap", 1, alerts)
        }
    }

    @Test fun afterALongGapOnTheSameTowerTheAlertNeedsThreeMinutesAgain() {
        val d = StingrayDetector(); val g = CellAlertGate()
        d.feed(120, lte(), 52.0)
        repeat(4) { assertTrue(!g.onAssessment(d.feed(1, gsm(), 52.0), t)); t += 15 * 60_000L }
        val resumed = t
        var alertedAt: Long? = null
        repeat(60) { if (g.onAssessment(d.feed(1, gsm(), 52.0), t)) alertedAt = alertedAt ?: t }
        assertTrue("$alertedAt", alertedAt!! - resumed in 3 * 60_000L..4 * 60_000L)
    }

    @Test fun suspiciousReadingsFromBeforeABreakDoNotCountForAnotherTower() {
        val d = StingrayDetector(); d.feed(40, lte())
        val one = d.feed(1, gsm()); val two = one.copy(serving = gsm(cid = 901).first())
        assertEquals(CellThreatLevel.HIGH, one.level)
        val g = CellAlertGate()
        g.onAssessment(one, 0); g.onAssessment(one, 6_000)
        assertTrue("another tower three hours later", !g.onAssessment(two, 3 * 60 * 60_000L))
        val same = CellAlertGate()
        same.onAssessment(one, 0); same.onAssessment(one, 6_000)
        assertTrue("the same tower minutes later", same.onAssessment(one, 5 * 60_000L))
        val late = CellAlertGate()
        late.onAssessment(one, 0); late.onAssessment(one, 6_000)
        assertTrue("the same tower hours later", !late.onAssessment(one, 3 * 60 * 60_000L))
    }

    @Test fun anAlertAboutTheSecondSimNamesItsTowerAndComesOncePerHour() {
        val d = StingrayDetector(learningScans = 0); val g = CellAlertGate()
        var alerts = 0
        for (i in 0 until 300) { // 30 minutes, a new 4G tower every 2
            val scan = listOf(cell(RadioType.LTE, 100L + i / 20, -85, true, 505, 1), cell(RadioType.GSM, 9, -80, false, 505, 2).copy(isRegistered = true))
            val a = d.analyze(scan, i * 6_000L, -30.0, 145.0)
            assertEquals(9L, a.suspect?.cellId); assertTrue(a.suspectSummary, a.suspectSummary.startsWith("GSM cell 9 "))
            assertEquals(RadioType.LTE, a.serving?.radio)
            if (g.onAssessment(a, i * 6_000L)) alerts++
        }
        assertEquals(1, alerts)
        assertTrue(d.analyze(lte(), 2_000_000L).let { it.evidence == null && it.suspectSummary == it.servingSummary })
    }

    @Test fun aReadingWithoutASignalValueStillCounts() {
        val d = StingrayDetector(); d.feed(40, lte())
        assertEquals(CellThreatLevel.HIGH, d.feed(10, gsm(Int.MAX_VALUE)).level)
        // A faint tower in a basement that now and then gives no value stays explained.
        val e = StingrayDetector(); e.feed(40, lte()); e.feed(1, gsm(-101))
        repeat(20) { i -> assertTrue(e.feed(1, gsm(if (i % 3 == 0) -101 else Int.MAX_VALUE)).findings.any { "little signal" in it.detail }) }
    }

    @Test fun settingTheClockBackDoesNotLookLikeTravel() {
        val d = StingrayDetector()
        repeat(4) { i -> d.feed(10, lte().map { c -> c.copy(cellId = c.cellId!! + 10 * i) }) }
        t -= 60 * 60_000L
        d.feed(60, lte())
        val a = d.feed(10, gsm())
        assertTrue("${a.findings}", a.has(CellFindingType.DOWNGRADE_2G)); assertEquals(CellThreatLevel.HIGH, a.level)
    }

    @Test fun aCallFromBeforeTheClockWasSetBackDoesNotExplain2g() {
        val d = StingrayDetector(); d.feed(40, lte()); d.feed(1, lte(), call = true)
        t -= 60 * 60_000L
        d.feed(130, lte())
        val a = d.feed(10, gsm())
        assertTrue("${a.findings}", a.has(CellFindingType.DOWNGRADE_2G)); assertEquals(CellThreatLevel.HIGH, a.level)
    }
}
