package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.EventEntity
import com.rfwatch.core.cs.GnssAssessment
import com.rfwatch.core.cs.GnssLevel
import com.rfwatch.core.cs.RfEnvSnapshot
import com.rfwatch.core.cs.RfEnvState
import com.rfwatch.core.cs.cell.CellAssessment
import com.rfwatch.core.cs.cell.CellFindingType
import com.rfwatch.core.cs.cell.CellThreatLevel

/** A result as the Out & about screens show it: a short [title], what it means, and how serious it is. */
internal data class OutsideResult(val title: String, val meaning: String, val tone: VerdictTone)

/**
 * What the tower check may say. An app sees so little of the mobile network that quiet is never green and even the
 * strongest finding is amber: something to look into, not a fake tower found.
 */
internal fun cellResult(a: CellAssessment?, live: Boolean): OutsideResult {
    a ?: return OutsideResult("Not checked yet", "Needs monitoring on, Location on, and the Phone and Location permissions.", VerdictTone.UNKNOWN)
    val r = when {
        a.level == CellThreatLevel.HIGH && a.findings.any { it.type == CellFindingType.NO_2G_NETWORK } -> OutsideResult(
            "On 2G where 2G was switched off",
            "This operator closed its 2G network, so a 2G tower using its name is not expected. A fake tower is one explanation. A wrong reading from the phone is another.",
            VerdictTone.WARN,
        )
        a.level == CellThreatLevel.HIGH -> OutsideResult(
            "Unusual. Worth checking",
            "Several odd things at once. A fake tower can cause this, and so can a fault or work on the real network.",
            VerdictTone.WARN,
        )
        a.level == CellThreatLevel.MEDIUM -> OutsideResult(
            "Something changed", "One odd thing. On its own it usually has an ordinary cause.", VerdictTone.WARN,
        )
        a.serving == null -> OutsideResult(
            "No tower to check", "The phone hears towers but didn't say which one it is using, so nothing can be checked right now.", VerdictTone.UNKNOWN,
        )
        a.learning -> OutsideResult("Learning the towers here", "No result yet. This takes about 2 minutes after monitoring starts.", VerdictTone.UNKNOWN)
        a.level == CellThreatLevel.LOW -> OutsideResult(
            "Small change, usually harmless", "Normal when you move around, make a call or have weak signal.", VerdictTone.UNKNOWN,
        )
        else -> OutsideResult("Nothing unusual seen", "This can't rule out a fake tower. See what it can't check below.", VerdictTone.UNKNOWN)
    }
    if (live) return r
    return OutsideResult("Not checking now", "Last reading: ${r.title}. Start monitoring and check that Location is on.", r.tone)
}

/** Whether what is on screen gets saved, for the "What to do" card. Null when the reading isn't live. */
internal fun cellSavedNote(a: CellAssessment, live: Boolean): String? = when {
    !live -> null
    a.level == CellThreatLevel.HIGH ->
        "If it lasts over 3 minutes, the time is saved in the event log, and the place if it is known. The same tower is saved at most once an hour."
    else -> "This one isn't saved in the event log. If you want a record, write down the time and place."
}

/** Cellular line. [live] is false once the reading is old or monitoring has stopped. */
internal fun cellHub(cell: CellAssessment?, live: Boolean): Verdict {
    val r = cellResult(cell, live)
    return when {
        cell == null -> Verdict(r.title, r.tone)
        !live -> Verdict("Not checking now. Last reading: ${cellResult(cell, true).title}", r.tone)
        r.tone == VerdictTone.WARN -> Verdict("${r.title}. Tap for what to do", r.tone)
        cell.level == CellThreatLevel.NONE && cell.serving != null && !cell.learning -> Verdict("Nothing unusual seen. Can't rule out a fake tower", r.tone)
        else -> Verdict(r.title, r.tone)
    }
}

internal fun cellFindingTitle(type: CellFindingType): String = when (type) {
    CellFindingType.NO_2G_NETWORK -> "2G where there should be none"
    CellFindingType.DOWNGRADE_2G -> "Moved to 2G for no clear reason"
    CellFindingType.FALLBACK_2G -> "On 2G"
    CellFindingType.LONE_CELL -> "No other towers listed"
    CellFindingType.UNKNOWN_CELL -> "New tower"
    CellFindingType.AREA_INCONSISTENT -> "Tower changed its area number"
    CellFindingType.RAPID_RESELECTION -> "Many tower changes"
    CellFindingType.SIGNAL_ANOMALY -> "Very strong signal"
}

/** How to stop the phone using 2G. The switch came with Android 12; in Android 16 its name and meaning turned around. */
internal fun turnOff2gSteps(sdk: Int): String = when {
    sdk >= 36 -> "Open Settings, search for “2G” and turn on “2G network protection”. On some phones it is still called “Allow 2G”: turn that off."
    sdk >= 31 -> "Open Settings, search for “2G” and turn off “Allow 2G”. If nothing comes up, this phone doesn't have the switch."
    else -> "This phone's Android version has no 2G switch. It came with Android 12, on phones whose hardware supports it."
}

internal const val FAKE_WIFI_SHOWN_MS = 7 * 24 * 60 * 60_000L

/** The newest saved fake Wi-Fi finding, while it is recent enough to show. */
internal fun recentFakeWifi(saved: List<EventEntity>?, nowMs: Long): EventEntity? =
    saved?.maxByOrNull { it.timestampMs }?.takeIf { nowMs - it.timestampMs <= FAKE_WIFI_SHOWN_MS }

/** The fake Wi-Fi card. [saved] is null until it has been read. [live]: Wi-Fi is being scanned. */
internal fun fakeWifiResult(saved: List<EventEntity>?, live: Boolean, nowMs: Long): OutsideResult {
    val last = recentFakeWifi(saved, nowMs)
    return when {
        last != null -> OutsideResult("Possible fake Wi-Fi, ${checkWhen(last.timestampMs, nowMs)}", last.detail, VerdictTone.WARN)
        saved == null -> OutsideResult("Reading saved events…", "", VerdictTone.UNKNOWN)
        !live -> OutsideResult("Not checking now", "None saved in the last 7 days. Needs monitoring, Wi-Fi and Location on.", VerdictTone.UNKNOWN)
        else -> OutsideResult(
            "No odd copy seen",
            "None saved in the last 7 days. Networks this phone has heard for over 10 minutes are compared with new ones using the same name.",
            VerdictTone.UNKNOWN,
        )
    }
}

/** A jump is only worth showing as odd once the position has stayed at the new place. */
private const val JUMP_SETTLED_MS = 10_000L
private const val JUMP_WARN_MS = 10 * 60_000L
/** Away for longer than this was not one bad reading. */
private const val JUMP_SHORT_MS = 60_000L

/** What a jump that isn't amber (any more) means, or null when there was none lately. */
private fun jumpNote(g: GnssAssessment): OutsideResult? {
    val jump = g.recentJump ?: return null
    val agoMs = g.updatedAtMs - jump.atMs
    val far = distanceText(jump.distanceM)
    val awayMs = jump.returnedAtMs?.let { it - jump.atMs }
    return when {
        !jump.returned && agoMs < JUMP_SETTLED_MS -> OutsideResult("Your position just jumped", "By $far. Waiting to see whether it comes back.", VerdictTone.UNKNOWN)
        !jump.returned -> OutsideResult(
            "No new jump",
            "Your position jumped $far about ${agoText(agoMs)} ago and hasn't come back. Check that the map shows where you really are. " +
                "If it does, the jump only corrected an earlier mistake.",
            VerdictTone.UNKNOWN,
        )
        awayMs != null && awayMs > JUMP_SHORT_MS -> OutsideResult(
            "Your position jumped and came back",
            "It was $far off for about ${agoText(awayMs)}. Poor reception can cause this, and so can a fake signal.",
            VerdictTone.UNKNOWN,
        )
        else -> OutsideResult("Nothing odd seen", "One reading jumped and came back, as happens near buildings. A careful fake signal can still go unnoticed.", VerdictTone.UNKNOWN)
    }
}

private fun agoText(ms: Long): String {
    val min = (ms / 60_000L).coerceAtLeast(1)
    return if (min < 120) "$min min" else "${min / 60} hours"
}

internal fun gnssResult(g: GnssAssessment?, live: Boolean): OutsideResult {
    if (g == null) return OutsideResult("Not checked yet", "Needs monitoring and Location on.", VerdictTone.UNKNOWN)
    if (!live) return OutsideResult("Not checking now", "The numbers below are the last reading.", VerdictTone.UNKNOWN)
    val jump = g.recentJump
    return when {
        g.isMock -> OutsideResult(
            "An app is setting a made-up location",
            "Android says this position comes from an app, not from satellites. If you don't use such an app, open Settings, " +
                "search for “mock location app” and see which one is chosen.",
            VerdictTone.DANGER,
        )
        jump != null && !jump.returned && g.updatedAtMs - jump.atMs in JUMP_SETTLED_MS..JUMP_WARN_MS -> OutsideResult(
            "Your position jumped",
            "It moved ${distanceText(jump.distanceM)} faster than you can travel. Common after a tunnel, indoors or between tall buildings. " +
                "Check the map: if it stays wrong outside under open sky, something may be disturbing or faking GPS.",
            VerdictTone.WARN,
        )
        g.reasons.isNotEmpty() && (g.lastJumpSpeedMps ?: 0.0) <= 120.0 -> OutsideResult(
            "Satellite signals look unusually alike",
            "Real satellites come in at different strengths. Under an open sky this can happen by chance. " +
                "Check that the map shows where you really are.",
            VerdictTone.WARN,
        )
        g.level == GnssLevel.NO_FIX || g.usedSats < 4 -> OutsideResult(
            "No satellite position right now",
            "Normal indoors, underground and in tunnels. Nothing can be checked until the phone hears at least 4 satellites.",
            VerdictTone.UNKNOWN,
        )
        else -> jumpNote(g) ?: if (!g.positionsCompared) OutsideResult(
            "Not compared yet", "Satellites are heard, but the phone hasn't given two exact GPS positions to compare.", VerdictTone.UNKNOWN,
        ) else OutsideResult(
            "Nothing odd seen", "The position moves the way a phone can move. A careful fake signal can still go unnoticed.", VerdictTone.UNKNOWN,
        )
    }
}

internal fun distanceText(m: Double): String = if (m < 1_000) "${m.toInt()} m" else "%.1f km".format(m / 1_000)

internal fun rfEnvResult(rf: RfEnvSnapshot?, live: Boolean): OutsideResult {
    if (rf == null) return OutsideResult("Not checked yet", "Needs monitoring on.", VerdictTone.UNKNOWN)
    if (!live) return OutsideResult("Not checking now", "The numbers below are the last reading.", VerdictTone.UNKNOWN)
    val counts = "${rf.bleCount} Bluetooth and ${rf.wifiCount} Wi-Fi signals heard."
    return when (rf.state) {
        RfEnvState.NOT_MEASURED -> OutsideResult(
            "Can't compare right now", "${rf.summary}. Android limits how often apps may scan Wi-Fi, more so with the screen off. " +
                "Complete silence looks the same to the app, so if calls and Wi-Fi have both stopped working too, move somewhere else.", VerdictTone.UNKNOWN,
        )
        RfEnvState.LEARNING -> OutsideResult("Learning what is normal here", "No result yet. $counts", VerdictTone.UNKNOWN)
        RfEnvState.SUDDEN_DROP -> if (rf.dropLasting) OutsideResult(
            "Signals around you dropped",
            "Bluetooth and Wi-Fi both fell sharply while the phone stayed in one place. Nearby devices may have been switched off, as in a " +
                "power cut, or something is blocking or jamming signals. Check whether calls and Wi-Fi still work. If not, move somewhere else.",
            VerdictTone.WARN,
        ) else OutsideResult("Fewer signals than before", "Normal when you walk away, go inside or put the phone in a bag. $counts", VerdictTone.UNKNOWN)
        RfEnvState.QUIET -> OutsideResult("Few signals nearby", counts, VerdictTone.UNKNOWN)
        RfEnvState.NORMAL -> OutsideResult("Ordinary number of signals", counts, VerdictTone.UNKNOWN)
        RfEnvState.BUSY, RfEnvState.CROWDED -> OutsideResult("Many signals nearby", "$counts Normal in towns, shops and flats.", VerdictTone.UNKNOWN)
    }
}

/**
 * Radio environment and GPS line. Pass only live readings; null when there are none. [fakeWifi] is the saved finding, null
 * until it has been read: it shows with its date for as long as on the screen itself, also with monitoring off.
 * Everything that needs a look is named, the most serious first.
 */
internal fun rfEnvHub(rf: RfEnvSnapshot?, gnss: GnssAssessment?, fakeWifi: List<EventEntity>?, nowMs: Long): Verdict? {
    val g = gnss?.let { gnssResult(it, true) }
    val r = rf?.let { rfEnvResult(it, true) }
    val w = recentFakeWifi(fakeWifi, nowMs)?.let { fakeWifiResult(fakeWifi, live = true, nowMs) }
    val found = listOfNotNull(g, r, w).filter { it.tone == VerdictTone.DANGER || it.tone == VerdictTone.WARN }.sortedByDescending { it.tone.ordinal }
    if (found.isNotEmpty()) {
        val off = if (rf == null && gnss == null) ". Not being checked now" else ""
        return Verdict("${found.joinToString(". ") { it.title }}$off. Tap for what to do", found.first().tone)
    }
    if (rf == null && gnss == null) return null
    return Verdict(listOfNotNull(r?.let { "Signals: ${it.title.replaceFirstChar(Char::lowercase)}" }, g?.let { "GPS: ${it.title.replaceFirstChar(Char::lowercase)}" }).joinToString(" · "), VerdictTone.UNKNOWN)
}
