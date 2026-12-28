package com.rfwatch.app

import com.rfwatch.app.monitor.MonitorChoice
import com.rfwatch.app.scan.BleScanState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MonitoringStateTest {

    @Test
    fun `the badge is green only when Bluetooth is really being scanned`() {
        assertNull(scanProblem(running = true, locationOn = true, bluetoothAllowed = true, ble = BleScanState.SCANNING))
        for (state in BleScanState.entries - BleScanState.SCANNING) {
            assertNotNull(scanProblem(true, true, true, state), "$state")
        }
        // Android keeps the scan registered but withholds its results.
        assertEquals("LOCATION OFF", scanProblem(true, false, true, BleScanState.SCANNING))
        assertEquals("NO BLUETOOTH SCAN", scanProblem(true, true, false, BleScanState.SCANNING))
        assertEquals("NOT SCANNING", scanProblem(false, true, true, BleScanState.SCANNING))
    }

    @Test
    fun `a stop by the user lasts until the user asks to start`() {
        val choice = MonitorChoice()
        assertTrue(choice.mayAutoStart)
        choice.stoppedByUser()
        assertFalse(choice.mayAutoStart)
        assertFalse(choice.takeStartRequest())
        choice.startRequested()
        assertTrue(choice.mayAutoStart)
        assertTrue(choice.takeStartRequest())
        assertFalse(choice.takeStartRequest())
    }

    @Test
    fun `the user's choice outlives the process, and nothing else changes it`() {
        var saved: Boolean? = null
        fun newProcess() = MonitorChoice(saved) { saved = it }
        assertTrue(newProcess().mayAutoStart)
        assertNull(saved)
        // The first run counts as wanting it, so losing a permission later is not passed over in silence.
        newProcess().ran()
        assertEquals(true, newProcess().wanted)
        newProcess().stoppedByUser()
        assertEquals(false, newProcess().wanted)
        assertFalse(newProcess().mayAutoStart)
        assertFalse(newProcess().takeStartRequest())
        // A stop made while monitoring was starting stands.
        newProcess().ran()
        assertEquals(false, newProcess().wanted)
        newProcess().startRequested()
        assertEquals(true, newProcess().wanted)
        assertTrue(newProcess().mayAutoStart)
        assertFalse(newProcess().takeStartRequest(), "a request is not repeated after a restart")
    }

    @Test
    fun `a stop cancels a start that has not happened yet`() {
        val choice = MonitorChoice()
        choice.startRequested()
        choice.stoppedByUser()
        assertFalse(choice.takeStartRequest())
        assertFalse(choice.mayAutoStart)
    }
}
