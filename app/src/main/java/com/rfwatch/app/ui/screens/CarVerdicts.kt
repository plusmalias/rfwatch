package com.rfwatch.app.ui.screens

import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.repo.HomeStatus
import com.rfwatch.app.scan.BleScanState
import com.rfwatch.core.cs.Baseline
import com.rfwatch.core.cs.CarConcern
import com.rfwatch.core.cs.CarShape
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Whether a car sweep can hear trackers now: with Location off, Android keeps the scan running but delivers nothing. */
internal fun carSweepHearing(state: BleScanState, locationOn: Boolean): Boolean = locationOn && state == BleScanState.SCANNING

/** After this long the last car sweep says little about the car now. */
internal const val CAR_SWEEP_STALE_MS = 7 * 86_400_000L

/**
 * Car sweep result. [scanOk] is false when Bluetooth could not be heard for the whole sweep or the clock was changed.
 * [bleHeard] is the Bluetooth part of [heard]: a stalled scan still says it is running, and Wi-Fi alone can't clear a car.
 * [trackers] is how many of [toCheck] are shown in red. [skipped] names the places on the car that were not checked;
 * [quiet] is true when one of them was listened at but no Bluetooth at all was heard. [leftOut] is how many devices
 * would be listed if they weren't marked as mine or trusted: someone else may have marked them, so that is never green.
 */
internal fun carSweepVerdict(
    heard: Int, bleHeard: Int, toCheck: Int, trackers: Int, scanOk: Boolean, skipped: List<String> = emptyList(),
    leftOut: Int = 0, quiet: Boolean = false,
): Verdict = when {
    toCheck > 0 -> Verdict(
        "$toCheck device${if (toCheck == 1) "" else "s"} to check, out of $heard heard. Use Hunt to walk to the strongest point." +
            when {
                !scanOk -> " The sweep was interrupted, so there may be more — run it again."
                bleHeard == 0 -> " No Bluetooth signals were heard, so there may be more — run it again."
                skipped.isNotEmpty() -> " Not checked: ${skipped.joinToString()}. There may be more there."
                else -> ""
            },
        if (trackers > 0) VerdictTone.DANGER else VerdictTone.WARN,
    )
    !scanOk -> Verdict("Sweep incomplete: Bluetooth scanning was interrupted, Location was off, the phone's clock changed or RF Watch was closed during a stop. Check that Bluetooth and Location are on and monitoring is started, then run it again.", VerdictTone.WARN)
    heard == 0 -> Verdict("No result: no signals at all were heard. Check that Bluetooth, permissions and monitoring are on, then run it again.${if (quiet) QUIET_NOTE else ""}", VerdictTone.WARN)
    bleHeard == 0 -> Verdict("No result: only Wi-Fi was heard, no Bluetooth, so trackers can't be ruled out. Turn Bluetooth off and on, then run it again.${if (quiet) QUIET_NOTE else ""}", VerdictTone.WARN)
    skipped.isNotEmpty() -> Verdict("Nothing tracker-like heard so far, but not every place was checked. Not checked: ${skipped.joinToString()}.${if (quiet) QUIET_NOTE else ""}", VerdictTone.WARN)
    else -> Verdict(
        "Nothing tracker-like among $heard signals heard${apartFrom(leftOut)}. Note: many GPS trackers only use cellular and stay silent on Bluetooth/Wi-Fi — a physical check is still worth doing.",
        if (leftOut > 0) VerdictTone.UNKNOWN else VerdictTone.GOOD,
    )
}

/** For a place where no Bluetooth was heard: the phone can't tell a quiet spot from a scan that has stopped. */
private const val QUIET_NOTE = " Hearing no Bluetooth can be normal in a very quiet spot, but the phone may also have stopped listening. " +
    "To be sure, sweep again with something that sends Bluetooth close by, such as earphones in pairing mode."

private fun apartFrom(leftOut: Int): String = if (leftOut > 0) ", apart from $leftOut marked as yours or trusted" else ""

/** One saved line of a sweep. The ID lets a later sweep recognise the same address. */
internal data class CarLine(val concern: CarConcern, val name: String, val id: String, val maxRssi: Int, val place: String?)

/** The text saved for a sweep. Every count comes before the first device name, because a name can hold any text. */
internal fun carSweepLog(heard: Int, bleHeard: Int, lines: List<CarLine>, scanOk: Boolean, skipped: List<String>, leftOut: Int = 0): String =
    "Car sweep: $heard signals heard, ${lines.size} to check. ${lines.count { it.concern.red }} red. " +
        (if (!scanOk) "Interrupted. " else "") +
        (if (bleHeard == 0) "No Bluetooth heard. " else "") +
        (if (skipped.isNotEmpty()) "Not checked: ${skipped.joinToString()}. " else "") +
        (if (leftOut > 0) "$leftOut left out as yours or trusted. " else "") +
        lines.joinToString(" | ") { l ->
            val name = l.name.replace('|', '/').replace('\n', ' ')
            "${l.concern.label}: $name${if (name == l.id) "" else " [${l.id}]"} max ${l.maxRssi} dBm" + (l.place?.let { ", $it" } ?: "")
        }

private val CAR_LOG = Regex("^Car sweep: (\\d+) signals heard, (\\d+) to check\\.(?: (\\d+) red\\.)?( Interrupted\\.)?( No Bluetooth heard\\.)?(?: Not checked: ([^.|]*)\\.)?(?: (\\d+) left out as yours or trusted\\.)?(.*)$", RegexOption.DOT_MATCHES_ALL)

/**
 * Protect page line. Lines saved before 0.6 have no "red" count, so it is worked out from the label in front of each device.
 * [atMs] is when the sweep ran; without it an old sweep can't be told from a new one.
 */
internal fun carHub(detail: String?, at: String, atMs: Long? = null, nowMs: Long = System.currentTimeMillis()): Verdict {
    detail ?: return Verdict("No recent check — guided walk-around", VerdictTone.WARN)
    val m = CAR_LOG.find(detail)?.groupValues
    val heard = m?.get(1)?.toIntOrNull()
    val toCheck = m?.get(2)?.toIntOrNull()
    if (m == null || heard == null || toCheck == null) return Verdict("Last sweep $at: result can't be read — run it again", VerdictTone.WARN)
    val stale = atMs != null && nowMs - atMs !in -86_400_000L..CAR_SWEEP_STALE_MS
    val on = if (stale) SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(atMs!!)) else at
    return when {
        toCheck > 0 -> {
            val red = m[3].toIntOrNull()?.let { it > 0 } ?: !onlyUnidentified(m[8], toCheck)
            Verdict("Last sweep $on: $toCheck to check", if (red) VerdictTone.DANGER else VerdictTone.WARN)
        }
        heard == 0 -> Verdict("Last sweep $on heard no signals — run it again", VerdictTone.WARN)
        m[4].isNotEmpty() || m[5].isNotEmpty() -> Verdict("Last sweep $on didn't finish — run it again", VerdictTone.WARN)
        m[6].isNotEmpty() -> Verdict("Last sweep $on: nothing tracker-like, but not checked: ${m[6]}", VerdictTone.WARN)
        stale -> Verdict("Last sweep $on. Too long ago to rely on", VerdictTone.WARN)
        m[7].isNotEmpty() -> Verdict("Last sweep $on: nothing tracker-like, apart from ${m[7]} marked as yours or trusted", VerdictTone.UNKNOWN)
        else -> Verdict("Last sweep $on: nothing tracker-like", VerdictTone.GOOD)
    }
}

/** Whether all [n] devices of an older saved line are the amber kind. Anything unclear is not. */
private fun onlyUnidentified(devices: String, n: Int): Boolean =
    devices.trim().split(" | ").count { it.startsWith("${CarConcern.UNKNOWN_STRONG.label}:") } == n &&
        CarConcern.entries.none { it.red && "${it.label}:" in devices }

/** Plain words for how a signal changed round the car. */
internal fun CarShape.words(): String = when (this) {
    is CarShape.StrongestAt -> "Strongest ${stop.at}. Look there first."
    is CarShape.OnlyAt -> "Only heard ${stop.at}. Look there first. It could also be in a car or building on that side."
    CarShape.SameEverywhere -> "About the same everywhere, also away from the car. It may be on you: check your bag, coat and pockets."
    CarShape.StrongerAway -> "Stronger away from the car than beside it, so it may belong to something else nearby. Not certain."
    CarShape.NoClearPlace -> "Heard round the car with no clear strongest place."
    CarShape.TooFew -> "Not enough readings to say where it is."
}

/** The same, short, for the saved line. */
internal fun CarShape.saved(): String? = when (this) {
    is CarShape.StrongestAt -> "strongest ${stop.at}"
    is CarShape.OnlyAt -> "only heard ${stop.at}"
    CarShape.SameEverywhere -> "same everywhere"
    CarShape.StrongerAway -> "stronger away from the car"
    CarShape.NoClearPlace, CarShape.TooFew -> null
}

/** Without a location for this long, being home or not is a guess. */
internal const val HOME_FIX_STALE_MS = 15 * 60_000L

/** Protect page line. Green only while it can really alert: scanning runs, it has learned enough, and the phone has a location. */
internal fun homeHub(home: HomeStatus, monitoring: Boolean = MonitorService.running.value, nowMs: Long = System.currentTimeMillis()): Verdict {
    val fixKnown = home.lastFixMs > 0L && nowMs - home.lastFixMs in -60_000L..HOME_FIX_STALE_MS
    val here = if (home.inside && fixKnown) " · you're home" else ""
    return when {
        !home.loaded && !home.isSet -> Verdict("Tap to see Home watch", VerdictTone.UNKNOWN)
        !home.isSet -> Verdict("Not set — tap to set Home", VerdictTone.WARN)
        !monitoring -> Verdict("Off: scanning is stopped", VerdictTone.WARN)
        !home.mature -> Verdict("Learning ${home.visitsLearned}/${Baseline.MIN_SESSIONS} visits$here. No alerts yet", VerdictTone.UNKNOWN)
        !home.ready(nowMs) -> Verdict("Learning$here. Alerts start after a full day", VerdictTone.UNKNOWN)
        !fixKnown -> Verdict("No location now, so it can't tell if you're home", VerdictTone.WARN)
        else -> Verdict("Watching$here", VerdictTone.GOOD)
    }
}
