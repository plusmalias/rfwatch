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
