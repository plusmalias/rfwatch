package com.rfwatch.core.cs.cell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CellBandTest {

    @Test
    fun mapsCommonLteEarfcnBands() {
        assertEquals("B1 · 2100 MHz", CellBand.describe(RadioType.LTE, 300))
        assertEquals("B3 · 1800 MHz", CellBand.describe(RadioType.LTE, 1500))
        assertEquals("B5 · 850 MHz", CellBand.describe(RadioType.LTE, 2500))
        assertEquals("B7 · 2600 MHz", CellBand.describe(RadioType.LTE, 3100))
        assertEquals("B8 · 900 MHz", CellBand.describe(RadioType.LTE, 3600))
        assertEquals("B20 · 800 MHz", CellBand.describe(RadioType.LTE, 6300))
        assertEquals("B28 · 700 MHz", CellBand.describe(RadioType.LTE, 9410))
        assertEquals("B38 · 2600 MHz", CellBand.describe(RadioType.LTE, 38000))
        assertEquals("B40 · 2300 MHz", CellBand.describe(RadioType.LTE, 39000))
        assertEquals("B41 · 2500 MHz", CellBand.describe(RadioType.LTE, 40620))
        assertEquals("B66 · 1700/2100 MHz", CellBand.describe(RadioType.LTE, 66886))
        assertEquals("B71 · 600 MHz", CellBand.describe(RadioType.LTE, 68761))
    }

    @Test
    fun mapsCommonNrArfcnBands() {
        assertEquals("n1 · 2100 MHz", CellBand.describe(RadioType.NR, 428000))
        assertEquals("n3 · 1800 MHz", CellBand.describe(RadioType.NR, 368500))
        assertEquals("n5 · 850 MHz", CellBand.describe(RadioType.NR, 176300))
        assertEquals("n7 · 2600 MHz", CellBand.describe(RadioType.NR, 530000))
        assertEquals("n8 · 900 MHz", CellBand.describe(RadioType.NR, 188500))
        assertEquals("n28 · 700 MHz", CellBand.describe(RadioType.NR, 155600))
        assertEquals("n41 · 2500 MHz", CellBand.describe(RadioType.NR, 510000))
        assertEquals("n78 · 3.5 GHz", CellBand.describe(RadioType.NR, 632628))
        assertEquals("n77 · 3.7 GHz", CellBand.describe(RadioType.NR, 656000))
        assertEquals("n79 · 4.7 GHz", CellBand.describe(RadioType.NR, 713334))
    }

    @Test
    fun returnsNullForInvalidChannelOrOtherRat() {
        assertNull(CellBand.describe(RadioType.LTE, null))
        assertNull(CellBand.describe(RadioType.LTE, -1))
        assertNull(CellBand.describe(RadioType.LTE, Int.MAX_VALUE))
        assertNull(CellBand.describe(RadioType.NR, 999999))
        assertNull(CellBand.describe(RadioType.GSM, 50))
        assertNull(CellBand.describe(RadioType.WCDMA, 10700))
        assertNull(CellBand.describe(RadioType.UNKNOWN, 9410))
    }

    @Test
    fun cellHistoryAndHandoverModelsHoldFields() {
        val from = CellHistoryEntry(RadioType.LTE, 100L, 5, 12, 9410, -90, 1_000L)
        val to = CellHistoryEntry(RadioType.NR, 200L, 5, 44, 632628, -82, 2_000L)
        val handover = CellHandover(from = from, to = to, timestampMs = 2_000L)
        assertEquals(from, handover.from)
        assertEquals(to, handover.to)
        assertEquals(2_000L, handover.timestampMs)
    }
}
