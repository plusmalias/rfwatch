package com.rfwatch.app.ui.screens

import com.rfwatch.app.repo.HomeStatus
import com.rfwatch.app.scan.BleScanState
import com.rfwatch.core.cs.Baseline

/** Whether a car sweep can hear trackers now: with Location off, Android keeps the scan running but delivers nothing. */
internal fun carSweepHearing(state: BleScanState, locationOn: Boolean): Boolean = locationOn && state == BleScanState.SCANNING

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

internal fun carHub(detail: String?, at: String): Verdict {
    detail ?: return Verdict("No recent check — 60 s walk-around", VerdictTone.WARN)
    val toCheck = count(detail, "to check") ?: 0
    return when {
        toCheck > 0 -> Verdict("Last sweep $at: $toCheck to check", VerdictTone.DANGER)
        count(detail, "signals heard") == 0 -> Verdict("Last sweep $at heard no signals — run it again", VerdictTone.WARN)
        else -> Verdict("Last sweep $at: nothing tracker-like", VerdictTone.GOOD)
    }
}

/** Home watch line. */
internal fun homeHub(home: HomeStatus): Verdict {
    val here = if (home.inside) " · you're home" else ""
    return when {
        !home.isSet -> Verdict("Not set — tap to set Home", VerdictTone.WARN)
        !home.mature -> Verdict("Learning ${home.visitsLearned}/${Baseline.MIN_SESSIONS} visits$here", VerdictTone.UNKNOWN)
        else -> Verdict("Watching$here", VerdictTone.GOOD)
    }
}
