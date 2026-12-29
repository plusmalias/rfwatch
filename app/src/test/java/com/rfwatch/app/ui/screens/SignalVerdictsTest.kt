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
        assertEquals(VerdictTone.GOOD, skimmerVerdict(3, 0, 0, completed = true).tone)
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
        assertEquals(VerdictTone.GOOD, skim(4, 0, 0))
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: No ultrasonic tones · 17.0–22.0 kHz, 400 frames @ 48000 Hz · mic may not hear this band well", "Mon")!!.tone)
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: Brief ultrasonic blips only", "Mon")!!.tone)
        assertEquals(VerdictTone.GOOD, ultrasonicHub("Ultrasonic check: No ultrasonic tones", "Mon")!!.tone)
    }
}
