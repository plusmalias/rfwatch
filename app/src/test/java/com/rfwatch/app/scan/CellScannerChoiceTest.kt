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

    @Test fun aTowerInUseIsKeptWithoutASignalValue() {
        assertEquals(-90, signalToKeep(-90, registered = false))
        assertEquals(Int.MAX_VALUE, signalToKeep(null, registered = true))
        assertNull(signalToKeep(null, registered = false))
        val mute = cell(1, 10).copy(signalDbm = Int.MAX_VALUE)
        assertEquals(0, chooseServing(listOf(mute, cell(2, 10, registered = false)), null))
        assertEquals("one with a value first", 1, chooseServing(listOf(mute, cell(2, 20, RadioType.GSM)), null))
    }

    @Test fun oneReadingHasOneTimeHoweverLateItIsRead() {
        val ns = 1_000_000L
        // The clocks are read together, so both are later by the same wait.
        assertEquals(cellMeasuredAt(100_000L, 500_000 * ns, 497_000 * ns), cellMeasuredAt(103_090L, 503_090 * ns, 497_000 * ns))
    }

    @Test fun theMobileSignalGoesOutOfDate() {
        val m = MobileSignal()
        assertEquals(MobileSignal.Reading(null, measured = false), m.read(0))
        m.update(-85, connected = true, 1_000)
        assertEquals(MobileSignal.Reading(-85, measured = true), m.read(61_000))
        assertEquals("flight mode: no new readings", MobileSignal.Reading(null, measured = false), m.read(61_001))
        m.update(null, connected = false, 70_000)
        assertEquals("towers heard, none in use", MobileSignal.Reading(null, measured = true), m.read(70_000))
        m.update(null, connected = true, 80_000)
        assertEquals("in use, no value given", MobileSignal.Reading(null, measured = false), m.read(80_000))
    }
}
