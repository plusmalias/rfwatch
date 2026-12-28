package com.rfwatch.app.monitor

import android.content.Intent
import com.rfwatch.app.scan.BleScanState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
        for (note in listOf(runningNote(true, null), runningNote(true, "Bluetooth is off")) + OffReason.entries.map { stoppedNote(true, it) }) {
            val text = "${note.title} ${note.text}".lowercase()
            for (word in listOf("rf", "track", "monitor", "scan", "bluetooth", "location")) assertFalse(word in text, "$word in $text")
        }
    }

    @Test
    fun `a restart or update reminds only a user who wants monitoring on`() {
        for ((action, reason) in listOf(Intent.ACTION_BOOT_COMPLETED to OffReason.RESTART, Intent.ACTION_MY_PACKAGE_REPLACED to OffReason.UPDATE)) {
            fun reminder(wanted: Boolean?, running: Boolean = false, mayMonitor: Boolean = true) = offReminder(action, wanted, running, mayMonitor, sinceBootMs = 60_000)
            assertEquals(reason, reminder(wanted = true))
            assertEquals(reason, reminder(wanted = true, mayMonitor = false), "a permission taken away must not hide it")
            for (allowed in listOf(true, false)) assertNull(reminder(wanted = false, mayMonitor = allowed), "stopped by the user")
            for (wanted in listOf(true, false, null)) assertNull(reminder(wanted, running = true), "already running")
            // Not recorded yet: it was on if the app could start it by itself.
            assertEquals(reason, reminder(wanted = null))
            assertNull(reminder(wanted = null, mayMonitor = false))
        }
        assertNull(offReminder("some.other.ACTION", wanted = true, running = false, mayMonitor = true, sinceBootMs = 0))
        assertNull(offReminder(null, wanted = true, running = false, mayMonitor = true, sinceBootMs = 0))
    }

    @Test
    fun `a restart is blamed only when the phone has just started`() {
        fun reason(action: String, sinceBootMs: Long) = offReminder(action, wanted = true, running = false, mayMonitor = true, sinceBootMs = sinceBootMs)
        assertEquals(OffReason.RESTART, reason(Intent.ACTION_BOOT_COMPLETED, RECENT_BOOT_MS - 1))
        // Android 15+ sends the same broadcast when a force-stopped app is opened days later.
        assertEquals(OffReason.UNKNOWN, reason(Intent.ACTION_BOOT_COMPLETED, RECENT_BOOT_MS))
        assertEquals("RF Watch is off", stoppedNote(false, OffReason.UNKNOWN).title)
        assertEquals(OffReason.UPDATE, reason(Intent.ACTION_MY_PACKAGE_REPLACED, 100 * RECENT_BOOT_MS))
    }

    @Test
    fun `the reminder says what ended monitoring`() {
        assertEquals("RF Watch is off since the restart", stoppedNote(false, OffReason.RESTART).title)
        assertEquals("RF Watch is off since the update", stoppedNote(false, OffReason.UPDATE).title)
        for (reason in OffReason.entries) assertTrue("Tap to start" in stoppedNote(false, reason).text)
    }

    @Test
    fun `the main screen control shows the true state`() {
        fun control(running: Boolean, allowed: Boolean = true, now: String? = null, lasting: String? = null, wanted: Boolean? = true) =
            monitorControl(running, wanted, allowed, now, lasting)
        val on = control(running = true)
        assertTrue(on.action == MonitorAction.STOP && !on.warn && !on.offerKeepOff)
        for (allowed in listOf(true, false)) {
            val off = control(running = false, allowed = allowed, now = "Bluetooth is off")
            assertTrue(off.warn)
            assertEquals(if (allowed) MonitorAction.START else MonitorAction.ALLOW_LOCATION, off.action)
            // Only someone who would be reminded needs a way to say no.
            assertTrue(off.offerKeepOff)
            for (wanted in listOf(false, null)) assertFalse(control(running = false, allowed = allowed, wanted = wanted).offerKeepOff)
            assertEquals("Monitoring is off", off.title)
            assertTrue("Nothing is being watched" in off.text)
        }
        // On but blocked, with the reason the notification, widget and tile also give.
        val blocked = listOf(
            monitorProblem(locationOn = false, bluetoothAllowed = true, ble = BleScanState.SCANNING),
            monitorProblem(true, false, BleScanState.STOPPED),
            monitorProblem(true, true, BleScanState.BLUETOOTH_OFF),
        )
        assertEquals(listOf("Location is off", "Bluetooth isn't allowed", "Bluetooth is off"), blocked)
        for (reason in blocked) {
            val c = control(running = true, now = reason)
            assertTrue(c.action == MonitorAction.STOP && c.warn && reason!! in c.text, "$c")
        }
        // A scan that is only starting is no fault; one that stays silent is.
        assertFalse(control(running = true, now = SCAN_NOT_WORKING).warn)
        assertTrue(control(running = true, now = SCAN_NOT_WORKING, lasting = SCAN_NOT_WORKING).warn)
    }
}
