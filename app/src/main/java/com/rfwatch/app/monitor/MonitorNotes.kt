package com.rfwatch.app.monitor

import android.content.Intent
import com.rfwatch.app.scan.BleScanState
import com.rfwatch.app.scanProblem

/** Why running monitoring can't hear trackers, short enough for the widget and tile, or null when it can. */
internal fun monitorProblem(locationOn: Boolean, bluetoothAllowed: Boolean, ble: BleScanState): String? =
    when (scanProblem(running = true, locationOn = locationOn, bluetoothAllowed = bluetoothAllowed, ble = ble)) {
        null -> null
        "LOCATION OFF" -> "Location is off"
        "BLUETOOTH OFF" -> "Bluetooth is off"
        else -> if (bluetoothAllowed) SCAN_NOT_WORKING else "Bluetooth isn't allowed"
    }

internal const val SCAN_NOT_WORKING = "Bluetooth scan not working"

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

/** Why monitoring that should be on is off. */
internal enum class OffReason { REFUSED, RESTART, UPDATE, UNKNOWN }

internal fun stoppedNote(discreet: Boolean, reason: OffReason): MonitorNote = when {
    discreet -> MonitorNote("Reminders", "Paused. Tap to open")
    reason == OffReason.RESTART -> MonitorNote("RF Watch is off since the restart", "Trackers aren't being checked. Tap to start")
    reason == OffReason.UPDATE -> MonitorNote("RF Watch is off since the update", "Trackers aren't being checked. Tap to start")
    reason == OffReason.UNKNOWN -> MonitorNote("RF Watch is off", "Trackers aren't being checked. Tap to start")
    else -> MonitorNote("RFWatch monitoring stopped", "Trackers aren't being checked. Tap to start again")
}

/**
 * Which reminder the broadcast [action] calls for, or null for none. [wanted] is null when monitoring
 * has not run since this was first recorded (e.g. just updated from an older version). The app starts by itself once
 * it is allowed to, so [mayMonitor] decides then. Otherwise a missing permission is no reason to stay quiet: opening
 * the app explains it.
 *
 * Android 15+ also sends BOOT_COMPLETED when a force-stopped app is opened again, so the restart is only blamed
 * when the phone started a short time ago ([sinceBootMs]).
 */
internal fun offReminder(action: String?, wanted: Boolean?, running: Boolean, mayMonitor: Boolean, sinceBootMs: Long): OffReason? {
    val reason = when (action) {
        Intent.ACTION_BOOT_COMPLETED -> if (sinceBootMs < RECENT_BOOT_MS) OffReason.RESTART else OffReason.UNKNOWN
        Intent.ACTION_MY_PACKAGE_REPLACED -> OffReason.UPDATE
        else -> return null
    }
    return reason.takeIf { !running && (wanted ?: mayMonitor) }
}

/** It is also sent late, once the phone is first unlocked; after this long the reminder just doesn't name a cause. */
internal const val RECENT_BOOT_MS = 15 * 60_000L

internal enum class MonitorAction { START, STOP, ALLOW_LOCATION }

/** The start/stop control on the main screen. [offerKeepOff]: it is off, but the user would be reminded to start it. */
internal data class MonitorControl(
    val title: String, val text: String, val warn: Boolean, val action: MonitorAction, val offerKeepOff: Boolean = false,
)

/** [now] is the current [monitorProblem]; [lasting] is the same once it has lasted (see [ProblemHold]). */
internal fun monitorControl(running: Boolean, wanted: Boolean?, locationAllowed: Boolean, now: String?, lasting: String?): MonitorControl = when {
    !running && locationAllowed -> MonitorControl(
        "Monitoring is off", "Nothing is being watched while it is off.",
        warn = true, MonitorAction.START, offerKeepOff = wanted == true,
    )
    // Settings, not a question: Android stops asking after two refusals, and a button that does nothing is worse.
    !running -> MonitorControl(
        "Monitoring is off",
        "Nothing is being watched. In Permissions, set Location to \"While using the app\" with precise location on.",
        warn = true, MonitorAction.ALLOW_LOCATION, offerKeepOff = wanted == true,
    )
    now == null -> MonitorControl("Monitoring is on", "Checking for trackers and priority devices.", warn = false, MonitorAction.STOP)
    // The scan takes a moment to start; calling that a fault would alarm for nothing.
    now == SCAN_NOT_WORKING && lasting == null -> MonitorControl("Monitoring is on", "Starting the Bluetooth scan…", warn = false, MonitorAction.STOP)
    else -> MonitorControl("Monitoring is on, but blocked", "$now, so trackers can't be heard.", warn = true, MonitorAction.STOP)
}
