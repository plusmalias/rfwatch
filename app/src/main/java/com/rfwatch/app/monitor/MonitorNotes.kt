package com.rfwatch.app.monitor

import com.rfwatch.app.scan.BleScanState
import com.rfwatch.app.scanProblem

/** Why running monitoring can't hear trackers, short enough for the widget and tile, or null when it can. */
internal fun monitorProblem(locationOn: Boolean, bluetoothAllowed: Boolean, ble: BleScanState): String? =
    when (scanProblem(running = true, locationOn = locationOn, bluetoothAllowed = bluetoothAllowed, ble = ble)) {
        null -> null
        "LOCATION OFF" -> "Location is off"
        "BLUETOOTH OFF" -> "Bluetooth is off"
        else -> "Bluetooth scan not working"
    }

/**
 * Reports a problem only once it has lasted [holdMs]: a scan start or retry takes a few seconds and must not make
 * the notification flicker. A recovery is reported at once. Times are from a monotonic clock.
 */
internal class ProblemHold(private val holdMs: Long = 8_000L) {
    private var sinceMs: Long? = null

    fun update(problem: String?, nowMs: Long): String? {
        if (problem == null) { sinceMs = null; return null }
        val since = sinceMs ?: nowMs.also { sinceMs = it }
        return problem.takeIf { nowMs - since >= holdMs }
    }
}

/** Title and text of the service notifications. The [discreet] ones must not say what the app does. */
internal data class MonitorNote(val title: String, val text: String)

internal fun runningNote(discreet: Boolean, problem: String?): MonitorNote = when {
    discreet -> MonitorNote("Reminders", if (problem == null) "Running in the background" else "Paused. Open to check")
    problem == null -> MonitorNote("RFWatch monitoring", "Scanning for trackers and priority devices")
    else -> MonitorNote("RFWatch can't hear trackers", problem)
}

internal fun stoppedNote(discreet: Boolean): MonitorNote =
    if (discreet) MonitorNote("Reminders", "Paused. Tap to open")
    else MonitorNote("RFWatch monitoring stopped", "Trackers aren't being checked. Tap to start again")
