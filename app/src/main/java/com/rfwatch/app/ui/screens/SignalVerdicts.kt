package com.rfwatch.app.ui.screens

import com.rfwatch.core.cs.MagReading
import com.rfwatch.core.cs.MagSweep
import com.rfwatch.core.cs.ToneKind
import com.rfwatch.core.cs.UltrasonicResult

/**
 * Skimmer check result. [completed] is false when discovery never ran or Bluetooth went off. A clean check is
 * never green: even inspectors' Bluetooth scans missed 6 of 42 skimmers (Bluetana, USENIX Security 2019).
 */
internal fun skimmerVerdict(heard: Int, high: Int, medium: Int, completed: Boolean, stopped: Boolean = false): Verdict = when {
    high > 0 -> Verdict(
        "$high strong match${if (high == 1) "" else "es"} for the Bluetooth parts used in card skimmers. This isn't proof: harmless gadgets use the same parts. " +
            "Don't use this terminal until staff have checked it.",
        VerdictTone.DANGER,
    )
    medium > 0 -> Verdict("$medium device${if (medium == 1) "" else "s"} worth a closer look. See why below, and do the checks by hand.", VerdictTone.WARN)
    !completed && stopped -> Verdict("Stopped early, so there is no result. Run the full minute.", VerdictTone.WARN)
    !completed -> Verdict("Check didn't run properly — no result. Make sure Bluetooth and Location are on and Nearby devices / Location permission is allowed, then try again.", VerdictTone.WARN)
    heard == 0 -> Verdict("No Bluetooth devices heard. That doesn't clear this terminal: some skimmers have no Bluetooth. Do the checks by hand.", VerdictTone.UNKNOWN)
    else -> Verdict("Nothing skimmer-like among $heard device${if (heard == 1) "" else "s"} heard. That doesn't clear this terminal: some skimmers have no Bluetooth. Do the checks by hand.", VerdictTone.UNKNOWN)
}

/**
 * Why a recording can't be used, or null when it can. A muted mic (privacy switch, another app
 * holding it) delivers pure zeros, which would otherwise read as "no ultrasonic tones".
 */
internal fun recordingProblem(samplesRead: Long, nonZeroSamples: Long, expectedSamples: Long, longestSilence: Long = 0): String? = when {
    nonZeroSamples == 0L && samplesRead > 0 -> "the microphone is muted or in use by another app"
    samplesRead < expectedSamples * 9 / 10 -> "the microphone stopped delivering audio"
    longestSilence > expectedSamples / 40 -> "the microphone was muted for part of the check"
    else -> null
}

/** Ultrasonic result card. Only a mic its maker rates for this band can give a green result. */
internal fun ultrasonicVerdict(r: UltrasonicResult): Verdict = when {
    r.dataLike -> Verdict("Beacon-like tones found", VerdictTone.DANGER)
    r.beaconLike -> Verdict("A pulsing tone found. It could be a beacon", VerdictTone.WARN)
    r.tones.any { it.kind == ToneKind.STEADY } -> Verdict("Steady tone only. Probably electronics", VerdictTone.WARN)
    r.tones.isNotEmpty() || r.shortTone -> Verdict("Brief blips only. Can't tell what they are", VerdictTone.WARN)
    r.micMayMiss -> Verdict("Nothing heard, but this mic may not hear these tones", VerdictTone.WARN)
    r.micRated == null -> Verdict("Nothing heard", VerdictTone.UNKNOWN)
    else -> Verdict("No ultrasonic tones in these 20 seconds", VerdictTone.GOOD)
}

/** The counts at the start of a saved skimmer line. Anchored: device names, which anyone can choose, come later in it. */
private val SKIMMER_LINE = Regex("^Skimmer check: (\\d+) (?:Classic )?Bluetooth devices, (\\d+) high, (\\d+) medium\\b")

private fun unreadable(at: String) = Verdict("Last check $at can't be read. Check again", VerdictTone.UNKNOWN)

/** Never green: skimmers with no radio, or switched off, can't be heard. */
internal fun skimmerHub(detail: String?, at: String): Verdict? {
    detail ?: return null
    val (heard, high, medium) = SKIMMER_LINE.find(detail)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return unreadable(at) } ?: return unreadable(at)
    return when {
        high > 0 -> Verdict("Last check $at: $high strong match${if (high == 1) "" else "es"}. Don't use that terminal", VerdictTone.DANGER)
        medium > 0 -> Verdict("Last check $at: $medium worth a closer look", VerdictTone.WARN)
        heard == 0 -> Verdict("Last check $at: no devices heard", VerdictTone.UNKNOWN)
        else -> Verdict("Last check $at: no skimmer-like Bluetooth. Some skimmers can't be heard", VerdictTone.UNKNOWN)
    }
}

/** A clean ultrasonic check only speaks for that place and time. */
internal const val ULTRASONIC_STALE_MS = 86_400_000L

internal fun ultrasonicHub(detail: String?, at: String, atMs: Long? = null, nowMs: Long = System.currentTimeMillis()): Verdict? {
    detail ?: return null
    val body = detail.removePrefix("Ultrasonic check: ")
    return when {
        body.startsWith("Beacon-like ultrasonic signal found") -> Verdict("Last check $at: beacon-like tones found", VerdictTone.DANGER)
        body.startsWith("Pulsing ultrasonic tone") -> Verdict("Last check $at: a pulsing tone found", VerdictTone.WARN)
        body.startsWith("Steady ultrasonic tone") -> Verdict("Last check $at: steady tone only (electronics?)", VerdictTone.WARN)
        body.startsWith("Brief ultrasonic blips") -> Verdict("Last check $at: brief blips — inconclusive", VerdictTone.WARN)
        !body.startsWith("No ultrasonic tones") -> unreadable(at)
        "mic may not hear" in body -> Verdict("Last check $at: nothing heard, but this mic may not hear the band", VerdictTone.WARN)
        atMs != null && nowMs - atMs !in 0L..ULTRASONIC_STALE_MS -> Verdict("Last check $at: nothing heard then. Check again where you are now", VerdictTone.UNKNOWN)
        // Lines from up to 0.5.0 don't say whether the mic could hear these tones.
        atMs == null || UltrasonicResult.MIC_RATED !in body -> Verdict("Last check $at: nothing heard", VerdictTone.UNKNOWN)
        else -> Verdict("Last check $at: nothing beacon-like", VerdictTone.GOOD)
    }
}

/**
 * Result of a magnetic sweep; [finished] is false when it was left early. Never green: small magnets show only
 * from very close, and the app can't know which places were passed over.
 */
internal fun magVerdict(r: MagReading?, finished: Boolean = true): Verdict {
    val problem = MagSweep.problem(r)
    if (r != null && r.strongSpots > 0) {
        return Verdict("${r.strongSpots} place${if (r.strongSpots == 1) "" else "s"} with a strong magnet or magnetic metal. Look there closely.", VerdictTone.WARN)
    }
    if (r != null && r.raisedSpots > 0) {
        val found = "${r.raisedSpots} place${if (r.raisedSpots == 1) "" else "s"} a little stronger than the rest. Screws, wires, metal frames and speakers do this."
        val doubt = when {
            !finished -> "the sweep was cut short"
            problem != null -> problem
            MagSweep.beganNearMagnet(r) -> "something magnetic was already close when the starting reading was taken"
            !r.sensorReliable -> "the phone's compass needed calibrating"
            else -> return Verdict("$found Nothing strong.", VerdictTone.UNKNOWN)
        }
        return Verdict("$found Only partly checked: $doubt. Sweep again.", VerdictTone.WARN)
    }
    return when {
        !finished -> Verdict("The sweep was cut short, so there is no result.", VerdictTone.WARN)
        r == null || problem != null -> Verdict("No result: $problem.", VerdictTone.WARN)
        MagSweep.beganNearMagnet(r) -> Verdict("Nothing stood out, but something magnetic was already close when the starting reading was taken, so a magnet could be missed.", VerdictTone.WARN)
        !r.sensorReliable -> Verdict("Nothing stood out, but the phone's compass needed calibrating, so a magnet could be missed.", VerdictTone.WARN)
        else -> Verdict("Nothing strongly magnetic where you passed the phone. That doesn't rule out a hidden device: this can't find ones without a magnet or steel.", VerdictTone.UNKNOWN)
    }
}

private val MAG_LINE = Regex("^Magnetic sweep: (finished|stopped early), (\\d+) s, (\\d+) strong, (\\d+) raised, ")

/** Magnetic sweep line, read back from the event log. Null when never run. */
internal fun magHub(detail: String?, at: String): Verdict? {
    detail ?: return null
    val m = MAG_LINE.find(detail)?.groupValues ?: return unreadable(at)
    val (seconds, strong, raised) = m.drop(2).map { it.toIntOrNull() ?: return unreadable(at) }
    val spots = "$raised weak spot${if (raised == 1) "" else "s"}"
    // Earlier lines never say "only partly checked", so the seconds are looked at too.
    val doubt = when {
        m[1] != "finished" || seconds < MagSweep.MIN_SWEEP_MS / 1000 || MagSweep.PARTLY in detail -> "only partly checked"
        MagSweep.BEGAN_NEAR in detail -> "began near something magnetic"
        MagSweep.SENSOR_OFF in detail -> "the compass needed calibrating"
        else -> null
    }
    return when {
        strong > 0 -> Verdict("Last sweep $at: $strong strong spot${if (strong == 1) "" else "s"} to look at", VerdictTone.WARN)
        doubt != null -> Verdict("Last sweep $at: ${if (raised > 0) "$spots, but " else ""}$doubt. Sweep again", VerdictTone.WARN)
        raised > 0 -> Verdict("Last sweep $at: $spots, nothing strong", VerdictTone.UNKNOWN)
        else -> Verdict("Last sweep $at: nothing strongly magnetic", VerdictTone.UNKNOWN)
    }
}
