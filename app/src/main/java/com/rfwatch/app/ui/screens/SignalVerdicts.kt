package com.rfwatch.app.ui.screens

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

/** Magnetic sweep line, read back from the event log. Null when never run. */
internal fun magHub(detail: String?, at: String): Verdict? = detail?.let { Verdict("Last sweep $at", VerdictTone.UNKNOWN) }
