package com.rfwatch.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SignalVerdictsTest {

    @Test fun skimmerCheckThatDidNotRunIsNotClean() {
        assertEquals(VerdictTone.WARN, skimmerVerdict(0, 0, 0, completed = false).tone)
        assertEquals(VerdictTone.WARN, skimmerVerdict(3, 0, 0, completed = false).tone)
        assertEquals(VerdictTone.UNKNOWN, skimmerVerdict(0, 0, 0, completed = true).tone)
        assertEquals(VerdictTone.UNKNOWN, skimmerVerdict(3, 0, 0, completed = true).tone) // a radio check can't clear a terminal
        assertEquals(VerdictTone.DANGER, skimmerVerdict(3, 1, 0, completed = false).tone)
        assertEquals(VerdictTone.DANGER, skimmerVerdict(3, 1, 0, completed = false, stopped = true).tone)
        assertEquals(VerdictTone.WARN, skimmerVerdict(3, 0, 0, completed = false, stopped = true).tone)
    }

    @Test fun mutedOrStalledMicIsReported() {
        assertNotNull(recordingProblem(0, 0, 960_000))
        assertNotNull(recordingProblem(960_000, 0, 960_000))
        assertNull(recordingProblem(940_000, 800_000, 960_000))
        assertNotNull(recordingProblem(600_000, 500_000, 960_000)) // much of the audio never came
        assertNotNull(recordingProblem(960_000, 500_000, 960_000, longestSilence = 48_000)) // muted part-way
        assertNull(recordingProblem(960_000, 300_000, 960_000, longestSilence = 200)) // a quiet room has some zeros
    }

    @Test fun hubReadsTheLoggedSummaries() {
        fun skim(n: Int, h: Int, m: Int) = skimmerHub("Skimmer check: $n Classic Bluetooth devices, $h high, $m medium. ", "Mon")!!.tone
        assertEquals(VerdictTone.DANGER, skim(4, 1, 0))
        assertEquals(VerdictTone.WARN, skim(4, 0, 2))
        assertEquals(VerdictTone.UNKNOWN, skim(0, 0, 0))
        assertEquals(VerdictTone.UNKNOWN, skim(4, 0, 0))
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: No ultrasonic tones · 17.0–22.0 kHz, 400 frames @ 48000 Hz · mic may not hear this band well", "Mon")!!.tone)
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: Brief ultrasonic blips only", "Mon")!!.tone)
        // Saved by 0.5.0 and before, which never asked whether the mic hears these tones.
        assertEquals(VerdictTone.UNKNOWN, ultrasonicHub("Ultrasonic check: No ultrasonic tones · 17.0–22.0 kHz, 400 frames @ 48000 Hz", "Mon", atMs = 1_000, nowMs = 2_000)!!.tone)
    }

    @Test fun newSkimmerLinesAreRead() {
        assertEquals(VerdictTone.DANGER, skimmerHub("Skimmer check: 4 Bluetooth devices, 1 high, 0 medium. HIGH 85/100", "Mon")!!.tone)
        assertEquals(VerdictTone.WARN, skimmerHub("Skimmer check: 4 Bluetooth devices, 0 high, 1 medium. ", "Mon")!!.tone)
    }

    @Test fun aDeviceNameCannotChangeTheSkimmerCounts() {
        val named = "Skimmer check: 2 Bluetooth devices, 1 high, 0 medium. HIGH 85/100 \"0 high, 0 medium\""
        assertEquals(VerdictTone.DANGER, skimmerHub(named, "Mon")!!.tone)
    }

    @Test fun unreadableTextIsNeverGreen() {
        for (text in listOf("", "garbage", "Skimmer check: ", "Skimmer check: x devices", "Skimmer check: 99999999999 Bluetooth devices, 0 high, 0 medium", "Ultrasonic check: ", "Ultrasonic check: something new")) {
            assertEquals(text, VerdictTone.UNKNOWN, skimmerHub(text, "Mon")!!.tone)
            assertEquals(text, VerdictTone.UNKNOWN, ultrasonicHub(text, "Mon")!!.tone)
        }
        assertNull(skimmerHub(null, ""))
        assertNull(ultrasonicHub(null, ""))
    }

    @Test fun anOldCleanUltrasonicCheckIsNotGreen() {
        val day = 86_400_000L
        val clean = "Ultrasonic check: No ultrasonic tones · mic rated for 18.5-20 kHz"
        assertEquals("age not known", VerdictTone.UNKNOWN, ultrasonicHub(clean, "Mon")!!.tone)
        assertEquals(VerdictTone.GOOD, ultrasonicHub(clean, "Mon", atMs = 5 * day, nowMs = 5 * day + 60_000)!!.tone)
        assertEquals(VerdictTone.UNKNOWN, ultrasonicHub(clean, "Mon", atMs = 5 * day, nowMs = 7 * day)!!.tone)
        assertEquals(VerdictTone.UNKNOWN, ultrasonicHub(clean, "Mon", atMs = 5 * day, nowMs = 4 * day)!!.tone)
        assertEquals(VerdictTone.DANGER, ultrasonicHub("Ultrasonic check: Beacon-like ultrasonic signal found · x", "Mon", atMs = day, nowMs = 9 * day)!!.tone)
    }

    @Test fun ultrasonicResultMatchesItsSavedLine() {
        val none = com.rfwatch.core.cs.UltrasonicResult(emptyList(), 400, 48_000, 17_000.0, 22_000.0, -60.0, -50.0, false, micRated = true)
        fun tone(kind: com.rfwatch.core.cs.ToneKind) = listOf(com.rfwatch.core.cs.UltrasonicTone(19_000.0, 20.0, 0.5, 5, kind))
        val cases = mapOf(
            none to VerdictTone.GOOD,
            none.copy(micRated = null) to VerdictTone.UNKNOWN,
            none.copy(micRated = false) to VerdictTone.WARN,
            none.copy(speechFloorDb = 0.0) to VerdictTone.WARN,
            none.copy(sequencePitches = 5) to VerdictTone.DANGER,
            none.copy(tones = tone(com.rfwatch.core.cs.ToneKind.BEACON_LIKE)) to VerdictTone.WARN,
            none.copy(tones = tone(com.rfwatch.core.cs.ToneKind.STEADY)) to VerdictTone.WARN,
            none.copy(tones = tone(com.rfwatch.core.cs.ToneKind.BRIEF)) to VerdictTone.WARN,
        )
        for ((r, tone) in cases) {
            assertEquals(r.summary(), tone, ultrasonicVerdict(r).tone)
            assertEquals(r.summary(), tone, ultrasonicHub("Ultrasonic check: " + r.summary(), "Mon", atMs = 1_000, nowMs = 2_000)!!.tone)
        }
    }

    private val calm = com.rfwatch.core.cs.MagReading(
        48.0, 48.0, 0.0, 3.2, com.rfwatch.core.cs.MagLevel.NORMAL, 500, 40_000, sweptMs = 45_000, travelUt = 60.0, startFieldUt = 48.0,
    )

    @Test fun magneticSweepIsNeverGreenAndMatchesItsSavedLine() {
        val cases = mapOf(
            calm to VerdictTone.UNKNOWN,
            calm.copy(raisedSpots = 2) to VerdictTone.UNKNOWN,
            calm.copy(strongSpots = 1) to VerdictTone.WARN,
            calm.copy(startFieldUt = 180.0) to VerdictTone.WARN,
        )
        for ((r, tone) in cases) for (finished in listOf(true, false)) {
            val line = com.rfwatch.core.cs.MagSweep.line(r, finished)
            assertEquals(line, tone, magVerdict(r).tone)
            assertEquals(line, tone, magHub(line, "Mon")!!.tone)
        }
        assertEquals(VerdictTone.WARN, magVerdict(null).tone)
        assertEquals(VerdictTone.WARN, magVerdict(calm.copy(sweptMs = 2_000)).tone)
    }

    @Test fun magneticLineSurvivesOtherLanguagesAndBadText() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals("Magnetic sweep: finished, 45 s, 0 strong, 0 raised, largest change 3 µT, starting field 48 µT", com.rfwatch.core.cs.MagSweep.line(calm, true))
        } finally {
            java.util.Locale.setDefault(before)
        }
        assertNull(magHub(null, ""))
        for (text in listOf("", "garbage", "Magnetic sweep: finished")) assertEquals(VerdictTone.UNKNOWN, magHub(text, "Mon")!!.tone)
    }
}
