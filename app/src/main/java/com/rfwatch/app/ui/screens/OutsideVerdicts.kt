package com.rfwatch.app.ui.screens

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
        a.serving == null -> OutsideResult("No mobile signal", "The phone isn't on a tower, so there is nothing to check.", VerdictTone.UNKNOWN)
        a.learning -> OutsideResult("Learning the towers here", "No result yet. This takes about 2 minutes after monitoring starts.", VerdictTone.UNKNOWN)
        a.level == CellThreatLevel.LOW -> OutsideResult(
            "Small change, usually harmless", "Normal when you move around, make a call or have weak signal.", VerdictTone.UNKNOWN,
        )
        else -> OutsideResult("Nothing unusual seen", "This can't rule out a fake tower. See what it can't check below.", VerdictTone.UNKNOWN)
    }
    if (live) return r
    return OutsideResult("Not checking now", "Last reading: ${r.title}. Start monitoring and check that Location is on.", r.tone)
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

/** A jump is only worth showing as odd once the position has stayed at the new place. */
private const val JUMP_SETTLED_MS = 10_000L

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
        jump != null && !jump.returned && g.updatedAtMs - jump.atMs >= JUMP_SETTLED_MS -> OutsideResult(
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
        else -> OutsideResult(
            "Nothing odd seen",
            if (jump != null) "One reading jumped and came back, as happens near buildings. A careful fake signal can still go unnoticed."
            else "The position moves the way a phone can move. A careful fake signal can still go unnoticed.",
            VerdictTone.UNKNOWN,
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

/** Radio environment and GPS line. Pass only live readings; null when there are none. The most serious one speaks. */
internal fun rfEnvHub(rf: RfEnvSnapshot?, gnss: GnssAssessment?): Verdict? {
    if (rf == null && gnss == null) return null
    val g = gnss?.let { gnssResult(it, true) }
    val r = rf?.let { rfEnvResult(it, true) }
    listOfNotNull(g, r).filter { it.tone == VerdictTone.DANGER || it.tone == VerdictTone.WARN }.maxByOrNull { it.tone.ordinal }
        ?.let { return Verdict("${it.title}. Tap for what to do", it.tone) }
    return Verdict(listOfNotNull(r?.let { "Signals: ${it.title.replaceFirstChar(Char::lowercase)}" }, g?.let { "GPS: ${it.title.replaceFirstChar(Char::lowercase)}" }).joinToString(" · "), VerdictTone.UNKNOWN)
}
