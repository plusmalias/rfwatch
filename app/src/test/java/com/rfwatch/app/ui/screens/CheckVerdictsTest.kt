package com.rfwatch.app.ui.screens

import com.rfwatch.app.scan.BleScanState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckVerdictsTest {

    @Test fun radarIsNeverGreenWithoutAWorkingScan() {
        listOf(BleScanState.BLUETOOTH_OFF, BleScanState.FAILED, BleScanState.STOPPED).forEach { state ->
            val gap = bleScanGap(state, 1L, 50)
            assertNotNull(gap)
            val v = radarVerdict(0, 0, 0, false, 0, scanning = false, scanGap = gap)
            assertEquals("● NOT SCANNING", v.status)
            assertEquals(VerdictTone.WARN, v.tone)
            assertEquals("● 1 ALERT", radarVerdict(1, 0, 0, false, 0, scanning = false, scanGap = gap).status)
        }
        listOf(bleScanGap(BleScanState.SCANNING, 0L, 0), bleScanGap(BleScanState.SCANNING, 1L, 0)).forEach {
            assertEquals(VerdictTone.UNKNOWN, radarVerdict(0, 0, 0, false, 0, scanning = true, scanGap = it).tone)
        }
        assertNull(bleScanGap(BleScanState.SCANNING, 1L, 50))
        assertEquals(VerdictTone.GOOD, radarVerdict(0, 0, 0, false, 0, true, null).tone)
    }

    @Test fun radarDoesNotContradictFollowersOrAnActiveEncounter() {
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 1, false, 0, true, null).tone)
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 0, true, 0, true, null).tone)
        // A follower stays amber: a calm check, not an alarm.
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 3, false, 0, false, "Bluetooth is off").tone)
        assertEquals(VerdictTone.DANGER, radarVerdict(1, 2, 3, true, 0, true, null).tone)
    }

    @Test fun flaggedWifiHiddenByBleOnlyIsNotGreen() {
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 0, false, 2, true, null).tone)
    }

    @Test fun carSweepThatHeardNothingOrLostTheScannerIsNotClean() {
        assertEquals(VerdictTone.WARN, carSweepVerdict(0, 0, 0, 0, scanOk = true).tone)
        assertEquals(VerdictTone.WARN, carSweepVerdict(12, 7, 0, 0, scanOk = false).tone)
        assertEquals(VerdictTone.GOOD, carSweepVerdict(12, 7, 0, 0, scanOk = true).tone)
        assertEquals(VerdictTone.WARN, carSweepVerdict(12, 7, 1, 0, scanOk = true).tone)
        assertEquals(VerdictTone.DANGER, carSweepVerdict(12, 7, 1, 1, scanOk = false).tone)
    }

    @Test fun carSweepThatHeardOnlyWifiIsNotClean() {
        assertEquals(VerdictTone.WARN, carSweepVerdict(5, 0, 0, 0, scanOk = true).tone)
        assertTrue("No Bluetooth" in carSweepVerdict(5, 0, 1, 0, scanOk = true).text)
    }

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
        assertEquals(VerdictTone.WARN, stalkerwareHub("Stalkerware check: 0 apps, 0 critical/high. ", "Mon").tone)
        assertEquals(VerdictTone.GOOD, stalkerwareHub("Stalkerware check: 210 apps, 0 critical/high. ", "Mon").tone)
        assertEquals(VerdictTone.DANGER, stalkerwareHub("Stalkerware check: 210 apps, 2 critical/high. ", "Mon").tone)
        assertEquals(VerdictTone.WARN, carHub("Car sweep: 0 signals heard, 0 to check. ", "Mon").tone)
        assertEquals(VerdictTone.GOOD, carHub("Car sweep: 20 signals heard, 0 to check. ", "Mon").tone)
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: No ultrasonic tones · 17.0–22.0 kHz, 400 frames @ 48000 Hz · mic may not hear this band well", "Mon")!!.tone)
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: Brief ultrasonic blips only", "Mon")!!.tone)
        assertEquals(VerdictTone.GOOD, ultrasonicHub("Ultrasonic check: No ultrasonic tones", "Mon")!!.tone)
    }

    @Test fun oldReadingsAreNotLive() {
        assertTrue(readingIsLive(1_000_000, 1_010_000, monitoring = true))
        assertFalse(readingIsLive(1_000_000, 1_010_000, monitoring = false))
        assertFalse(readingIsLive(1_000_000, 1_000_000 + LIVE_READING_MAX_AGE_MS + 1, monitoring = true))
        assertFalse(readingIsLive(0, 10, monitoring = true))
    }
}
