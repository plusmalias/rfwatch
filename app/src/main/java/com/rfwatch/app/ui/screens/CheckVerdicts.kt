package com.rfwatch.app.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.rfwatch.app.scan.BleScanState
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.SpywareLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * What each check may claim. One rule everywhere: no scan, no permission, no input or an old
 * reading means "not checked" ([VerdictTone.UNKNOWN]), never a green all-clear.
 */
internal enum class VerdictTone { GOOD, UNKNOWN, WARN, DANGER }

internal fun VerdictTone.color(): Color = when (this) {
    VerdictTone.GOOD -> OkGreen
    VerdictTone.UNKNOWN -> ConsoleMuted
    VerdictTone.WARN -> WarnAmber
    VerdictTone.DANGER -> DangerRed
}

internal data class Verdict(val text: String, val tone: VerdictTone, val status: String = "")

/** The advert rate is published every 10 s; an older one is left from before scanning restarted. */
internal fun healthIsCurrent(updatedMs: Long, nowMs: Long): Boolean = updatedMs > 0L && nowMs - updatedMs <= 25_000L

/** Why nothing can be concluded from an empty Bluetooth list, or null when the scanner is hearing adverts. */
internal fun bleScanGap(state: BleScanState, healthUpdatedMs: Long, blePerMin: Int, nowMs: Long): String? = when (state) {
    BleScanState.BLUETOOTH_OFF -> "Bluetooth is off — nothing is being checked"
    BleScanState.FAILED -> "Bluetooth scan isn't working — check Bluetooth and permissions"
    BleScanState.STOPPED -> "Scanning is stopped — nothing is being checked"
    BleScanState.SCANNING -> when {
        !healthIsCurrent(healthUpdatedMs, nowMs) -> "Scan is starting — no result yet"
        blePerMin <= 0 -> "No Bluetooth signals heard — can't tell yet"
        else -> null
    }
}

/**
 * Radar header line. [followers] are the devices in the "Travelling with you" card; [hiddenAlerts] and
 * [hiddenChecks] are Wi-Fi devices left off the scope by "BLE only". Findings stay up after scanning
 * stops, so then they are named as last known instead of standing in for a current result.
 */
internal fun radarVerdict(
    alerts: Int, checks: Int, followers: Int, lawActive: Boolean, hiddenAlerts: Int, hiddenChecks: Int, scanning: Boolean, scanGap: String?,
): Verdict {
    fun alert(n: Int, text: String, lastKnown: String) =
        Verdict(if (scanning) text else "Not scanning — last known: $lastKnown", VerdictTone.DANGER, "● $n ALERT${if (n == 1) "" else "S"}")
    fun check(text: String, status: String, lastKnown: String) =
        if (scanning) Verdict(text, VerdictTone.WARN, status)
        else Verdict("Not scanning — last known: $lastKnown", VerdictTone.WARN, "● NOT SCANNING")
    return when {
        alerts > 0 -> alert(alerts, "Review active alert${if (alerts == 1) "" else "s"}", "$alerts alert${if (alerts == 1) "" else "s"}")
        hiddenAlerts > 0 -> alert(hiddenAlerts, "Flagged Wi-Fi hidden by “BLE only”", "flagged Wi-Fi hidden by “BLE only”")
        lawActive -> check("See the public-safety notice below", "● TO CHECK", "the public-safety notice below")
        checks > 0 -> check("Nothing urgent — calm checks", "● $checks TO CHECK", "$checks to check")
        followers > 0 -> check("See “Travelling with you” below", "● $followers PERSISTENT NEARBY", "“Travelling with you” below")
        hiddenChecks > 0 -> check("Flagged Wi-Fi hidden by “BLE only”", "● $hiddenChecks TO CHECK", "flagged Wi-Fi hidden by “BLE only”")
        !scanning -> Verdict(scanGap ?: "Nothing is being checked", VerdictTone.WARN, "● NOT SCANNING")
        scanGap != null -> Verdict(scanGap, VerdictTone.UNKNOWN, "● NO RESULT YET")
        else -> Verdict("Nothing flagged right now", VerdictTone.GOOD, "● NONE FLAGGED")
    }
}

/** Whether a car sweep can hear trackers now: with Location off, Android keeps the scan running but delivers nothing. */
internal fun carSweepHearing(state: BleScanState, locationOn: Boolean): Boolean = locationOn && state == BleScanState.SCANNING

/** Whether the phone's clock was changed during a check, given how long it ran by that clock and by one nobody can set. */
internal fun clockMoved(wallMs: Long, elapsedMs: Long): Boolean = kotlin.math.abs(wallMs - elapsedMs) > 3_000L

/**
 * Car sweep result. [scanOk] is false when Bluetooth could not be heard for the whole sweep or the clock was changed.
 * [bleHeard] is the Bluetooth part of [heard]: a stalled scan still says it is running, and Wi-Fi alone can't clear a car.
 */
internal fun carSweepVerdict(heard: Int, bleHeard: Int, toCheck: Int, trackers: Int, scanOk: Boolean): Verdict = when {
    toCheck > 0 -> Verdict(
        "$toCheck device(s) to check, out of $heard heard. Use Hunt to walk to the strongest point." +
            when {
                !scanOk -> " The sweep was interrupted, so there may be more — run it again."
                bleHeard == 0 -> " No Bluetooth signals were heard, so there may be more — run it again."
                else -> ""
            },
        if (trackers > 0) VerdictTone.DANGER else VerdictTone.WARN,
    )
    !scanOk -> Verdict("Sweep incomplete: Bluetooth scanning was interrupted, Location was off or the phone's clock changed. Check that Bluetooth and Location are on and monitoring is started, then run it again.", VerdictTone.WARN)
    heard == 0 -> Verdict("No result: no signals at all were heard. Check that Bluetooth, permissions and monitoring are on, then run it again.", VerdictTone.WARN)
    bleHeard == 0 -> Verdict("No result: only Wi-Fi was heard, no Bluetooth, so trackers can't be ruled out. Turn Bluetooth off and on, then run it again.", VerdictTone.WARN)
    else -> Verdict(
        "Nothing tracker-like among $heard signals heard. Note: many GPS trackers only use cellular and stay silent on Bluetooth/Wi-Fi — a physical check is still worth doing.",
        VerdictTone.GOOD,
    )
}

/** Skimmer check result. [completed] is false when Classic discovery never ran or Bluetooth went off. */
internal fun skimmerVerdict(heard: Int, high: Int, medium: Int, completed: Boolean): Verdict = when {
    high > 0 -> Verdict("$high HIGH-likelihood skimmer module(s). Don't use this terminal; tell staff and report it.", VerdictTone.DANGER)
    medium > 0 -> Verdict("$medium device(s) worth a closer look — see the evidence below.", VerdictTone.WARN)
    !completed -> Verdict("Check didn't run properly — no result. Make sure Bluetooth and Location are on and Nearby devices / Location permission is allowed, then try again.", VerdictTone.WARN)
    heard == 0 -> Verdict("No Classic Bluetooth devices heard. Note: some skimmers use no radio at all (they're collected physically) — still check for loose or bulky card readers.", VerdictTone.UNKNOWN)
    else -> Verdict("Nothing skimmer-like among $heard device(s). Physical checks still matter.", VerdictTone.GOOD)
}

/**
 * Why a recording can't be used, or null when it can. A muted mic (privacy switch, another app
 * holding it) delivers pure zeros, which would otherwise read as "no ultrasonic tones".
 */
internal fun recordingProblem(samplesRead: Long, nonZeroSamples: Long, expectedSamples: Long): String? = when {
    samplesRead < expectedSamples / 2 -> "the microphone stopped delivering audio"
    nonZeroSamples == 0L -> "the microphone is muted or in use by another app"
    else -> null
}

private fun count(detail: String, pattern: String): Int? = Regex("(\\d+) $pattern").find(detail)?.groupValues?.get(1)?.toIntOrNull()

/** After this long the last spyware check says little about the phone now. */
internal const val SPYWARE_CHECK_STALE_MS = 7 * 86_400_000L

/**
 * Hub status lines, read back from the summaries the repository writes to the event log. A spyware check is
 * never green: finding nothing known doesn't mean nothing is there. [atMs] is when the check ran; without it
 * only [at] is shown and an old check can't be told from a new one.
 */
internal fun stalkerwareHub(detail: String?, at: String, atMs: Long? = null, nowMs: Long = System.currentTimeMillis()): Verdict {
    detail ?: return Verdict("No recent scan — tap to scan", VerdictTone.WARN)
    val on = atMs?.let { SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(it)) } ?: at
    // A check dated tomorrow or later means the clock was changed, so its age isn't known.
    val stale = atMs != null && nowMs - atMs !in -86_400_000L..SPYWARE_CHECK_STALE_MS
    val old = Verdict("Last checked $on. Apps may have changed since", VerdictTone.WARN)
    val s = SpywareLog.read(detail) ?: return olderStalkerwareHub(detail, on, if (stale) old else null)
    return when {
        s.known > 0 -> Verdict("Last scan $on: ${s.known} known spyware app${if (s.known == 1) "" else "s"}. Tap for what to do", VerdictTone.DANGER)
        s.apps == 0 -> Verdict("Last scan $on couldn't read the app list. Scan again", VerdictTone.WARN)
        stale -> old
        s.partly -> Verdict("Last scan $on: only partly checked" + (if (s.toLookAt > 0) ", ${s.toLookAt} to look at" else "") + ". Scan again", VerdictTone.WARN)
        s.toLookAt > 0 -> Verdict("No known spyware found on $on. ${s.toLookAt} app${if (s.toLookAt == 1) "" else "s"} to look at", VerdictTone.WARN)
        s.gaps > 0 -> Verdict("No known spyware found on $on. ${s.gaps} thing${if (s.gaps == 1) "" else "s"} not checked", VerdictTone.UNKNOWN)
        else -> Verdict("No known spyware found on $on. New spyware can be missed", VerdictTone.UNKNOWN)
    }
}

/** Checks logged by app versions before the rebuilt scan. [old] replaces the result when the check is out of date. */
private fun olderStalkerwareHub(detail: String, on: String, old: Verdict?): Verdict {
    val flagged = count(detail, "critical/high") ?: 0
    val medium = Regex("critical/high, (\\d+) medium").find(detail)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    return when {
        flagged > 0 -> Verdict("Last scan $on: $flagged app(s) flagged — review", VerdictTone.DANGER)
        count(detail, "apps") == 0 -> Verdict("Last scan $on couldn't read the app list — scan again", VerdictTone.WARN)
        old != null -> old
        medium > 0 -> Verdict("Last scan $on: $medium app(s) worth a look", VerdictTone.WARN)
        else -> Verdict("Last scan $on: no known stalkerware found", VerdictTone.UNKNOWN)
    }
}

internal fun skimmerHub(detail: String?, at: String): Verdict? {
    detail ?: return null
    val high = count(detail, "high") ?: 0
    val medium = count(detail, "medium") ?: 0
    return when {
        high > 0 -> Verdict("Last check $at: $high HIGH — don't use that terminal", VerdictTone.DANGER)
        medium > 0 -> Verdict("Last check $at: $medium worth a closer look", VerdictTone.WARN)
        count(detail, "Classic Bluetooth") == 0 -> Verdict("Last check $at: no devices heard", VerdictTone.UNKNOWN)
        else -> Verdict("Last check $at: nothing skimmer-like", VerdictTone.GOOD)
    }
}

internal fun ultrasonicHub(detail: String?, at: String): Verdict? {
    detail ?: return null
    return when {
        "Beacon-like ultrasonic signal found" in detail -> Verdict("Last check $at: beacon-like tone found", VerdictTone.DANGER)
        "Steady ultrasonic tone" in detail -> Verdict("Last check $at: steady tone only (electronics?)", VerdictTone.WARN)
        "Brief ultrasonic blips" in detail -> Verdict("Last check $at: brief blips — inconclusive", VerdictTone.WARN)
        "mic may not hear" in detail -> Verdict("Last check $at: nothing heard, but this mic may not hear the band", VerdictTone.WARN)
        else -> Verdict("Last check $at: nothing beacon-like", VerdictTone.GOOD)
    }
}

internal fun carHub(detail: String?, at: String): Verdict {
    detail ?: return Verdict("No recent check — 60 s walk-around", VerdictTone.WARN)
    val toCheck = count(detail, "to check") ?: 0
    return when {
        toCheck > 0 -> Verdict("Last sweep $at: $toCheck to check", VerdictTone.DANGER)
        count(detail, "signals heard") == 0 -> Verdict("Last sweep $at heard no signals — run it again", VerdictTone.WARN)
        else -> Verdict("Last sweep $at: nothing tracker-like", VerdictTone.GOOD)
    }
}

/** Live readings older than this are shown as the last reading, not the current state. */
internal const val LIVE_READING_MAX_AGE_MS = 180_000L

/** Repository readings are kept when monitoring stops, so age and [monitoring] decide whether one is still live. */
internal fun readingIsLive(updatedAtMs: Long, nowMs: Long, monitoring: Boolean): Boolean =
    monitoring && updatedAtMs > 0L && nowMs - updatedAtMs in -LIVE_READING_MAX_AGE_MS..LIVE_READING_MAX_AGE_MS

/** Current time, refreshed every few seconds so an ageing reading stops looking live while the screen is open. */
@Composable
internal fun rememberTickingNow(periodMs: Long = 5_000L): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(periodMs) { while (true) { delay(periodMs); now = System.currentTimeMillis() } }
    return now
}
