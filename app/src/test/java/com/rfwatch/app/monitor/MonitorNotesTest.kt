package com.rfwatch.app.monitor

import com.rfwatch.app.scan.BleScanState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MonitorNotesTest {

    @Test
    fun `every state that hears no trackers is a problem`() {
        assertNull(monitorProblem(locationOn = true, bluetoothAllowed = true, ble = BleScanState.SCANNING))
        for (state in BleScanState.entries - BleScanState.SCANNING) assertNotNull(monitorProblem(true, true, state), "$state")
        assertEquals("Bluetooth is off", monitorProblem(true, true, BleScanState.BLUETOOTH_OFF))
        assertEquals("Location is off", monitorProblem(false, true, BleScanState.SCANNING))
        assertNotNull(monitorProblem(true, false, BleScanState.SCANNING))
    }

    @Test
    fun `a short restart is not reported, a lasting problem is, and recovery clears it at once`() {
        val hold = ProblemHold(8_000)
        assertNull(hold.update("x", 1_000))
        assertNull(hold.update("x", 6_000))
        assertNull(hold.update(null, 7_000))
        assertNull(hold.update("x", 11_000)) // counted afresh
        assertEquals("x", hold.update("x", 21_000))
        assertEquals("y", hold.update("y", 26_000)) // the reason changed, the problem did not
        assertNull(hold.update(null, 31_000))
    }

    @Test
    fun `the notification stops claiming to scan, and discreet wording gives nothing away`() {
        assertNotEquals(runningNote(false, null), runningNote(false, "Bluetooth is off"))
        assertNotEquals(runningNote(true, null), runningNote(true, "Bluetooth is off"))
        for (note in listOf(runningNote(true, null), runningNote(true, "Bluetooth is off"), stoppedNote(true))) {
            val text = "${note.title} ${note.text}".lowercase()
            for (word in listOf("rf", "track", "monitor", "scan", "bluetooth", "location")) assertFalse(word in text, "$word in $text")
        }
    }
}
