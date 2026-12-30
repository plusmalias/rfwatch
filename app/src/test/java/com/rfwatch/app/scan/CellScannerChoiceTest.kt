package com.rfwatch.app.scan

import com.rfwatch.core.cs.cell.CellObservation
import com.rfwatch.core.cs.cell.RadioType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CellScannerChoiceTest {
    private fun cell(id: Long?, mnc: Int, radio: RadioType = RadioType.LTE, registered: Boolean = true) =
        CellObservation(radio, 234, mnc, 1, id, null, null, -90, false, registered, 0)

    @Test fun staysWithTheSameOperatorWhenTheTowerChanges() {
        val last = cell(1, 20)
        assertEquals(1, chooseServing(listOf(cell(7, 10), cell(8, 20)), last))
        assertEquals("the same tower first", 2, chooseServing(listOf(cell(7, 20), cell(8, 10), cell(1, 20)), last))
        assertEquals(0, chooseServing(listOf(cell(7, 10), cell(8, 15)), last))
    }

    @Test fun prefersNewerRadioAndAKnownTowerNumber() {
        assertEquals(1, chooseServing(listOf(cell(1, 10, RadioType.GSM), cell(2, 10)), null))
        assertEquals(1, chooseServing(listOf(cell(null, 10), cell(2, 10)), null))
        assertNull(chooseServing(listOf(cell(1, 10, registered = false)), null))
    }

    @Test fun oldRememberedCellsAreDropped() {
        val s = 1_000_000_000L
        assertEquals(97_000L, cellMeasuredAt(100_000L, 500 * s, 497 * s))
        assertNull(cellMeasuredAt(100_000L, 500 * s, 400 * s))
        assertEquals("no usable time", 100_000L, cellMeasuredAt(100_000L, 500 * s, Long.MAX_VALUE))
        assertEquals(100_000L, cellMeasuredAt(100_000L, 500 * s, 0L))
    }
}
