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
    }

    @Test fun mutedOrStalledMicIsReported() {
        assertNotNull(recordingProblem(0, 0, 960_000))
        assertNotNull(recordingProblem(960_000, 0, 960_000))
        assertNull(recordingProblem(940_000, 800_000, 960_000))
    }

    @Test fun hubReadsTheLoggedSummaries() {
        fun skim(n: Int, h: Int, m: Int) = skimmerHub("Skimmer check: $n Classic Bluetooth devices, $h high, $m medium. ", "Mon")!!.tone
        assertEquals(VerdictTone.DANGER, skim(4, 1, 0))
        assertEquals(VerdictTone.WARN, skim(4, 0, 2))
        assertEquals(VerdictTone.UNKNOWN, skim(0, 0, 0))
        assertEquals(VerdictTone.UNKNOWN, skim(4, 0, 0))
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: No ultrasonic tones · 17.0–22.0 kHz, 400 frames @ 48000 Hz · mic may not hear this band well", "Mon")!!.tone)
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: Brief ultrasonic blips only", "Mon")!!.tone)
        assertEquals(VerdictTone.GOOD, ultrasonicHub("Ultrasonic check: No ultrasonic tones", "Mon")!!.tone)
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
        assertEquals(VerdictTone.GOOD, ultrasonicHub("Ultrasonic check: No ultrasonic tones", "Mon", atMs = 5 * day, nowMs = 5 * day + 60_000)!!.tone)
        assertEquals(VerdictTone.UNKNOWN, ultrasonicHub("Ultrasonic check: No ultrasonic tones", "Mon", atMs = 5 * day, nowMs = 7 * day)!!.tone)
        assertEquals(VerdictTone.UNKNOWN, ultrasonicHub("Ultrasonic check: No ultrasonic tones", "Mon", atMs = 5 * day, nowMs = 4 * day)!!.tone)
        assertEquals(VerdictTone.DANGER, ultrasonicHub("Ultrasonic check: Beacon-like ultrasonic signal found · x", "Mon", atMs = day, nowMs = 9 * day)!!.tone)
    }
}
