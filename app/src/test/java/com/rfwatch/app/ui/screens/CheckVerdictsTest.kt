package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.scan.BleScanState
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.categoryTier
import com.rfwatch.app.ui.deviceTier
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.model.Band
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckVerdictsTest {

    @Test fun radarIsNeverGreenWithoutAWorkingScan() {
        listOf(BleScanState.BLUETOOTH_OFF, BleScanState.FAILED, BleScanState.STOPPED).forEach { state ->
            val gap = bleScanGap(state, 1L, 50, nowMs = 2L)
            assertNotNull(gap)
            val v = radarVerdict(0, 0, 0, false, 0, 0, scanning = false, scanGap = gap)
            assertEquals("● NOT SCANNING", v.status)
            assertEquals(VerdictTone.WARN, v.tone)
            assertEquals("● 1 ALERT", radarVerdict(1, 0, 0, false, 0, 0, scanning = false, scanGap = gap).status)
        }
        listOf(bleScanGap(BleScanState.SCANNING, 0L, 0, nowMs = 2L), bleScanGap(BleScanState.SCANNING, 1L, 0, nowMs = 2L)).forEach {
            assertEquals(VerdictTone.UNKNOWN, radarVerdict(0, 0, 0, false, 0, 0, scanning = true, scanGap = it).tone)
        }
        assertNull(bleScanGap(BleScanState.SCANNING, 1L, 50, nowMs = 2L))
        assertEquals(VerdictTone.GOOD, radarVerdict(0, 0, 0, false, 0, 0, true, null).tone)
    }

    @Test fun advertRateFromBeforeARestartIsNotAResult() {
        assertNull(bleScanGap(BleScanState.SCANNING, 100_000L, 50, nowMs = 112_000L))
        assertNotNull(bleScanGap(BleScanState.SCANNING, 100_000L, 50, nowMs = 130_000L))
    }

    @Test fun radarDoesNotContradictFollowersOrAnActiveEncounter() {
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 1, false, 0, 0, true, null).tone)
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 0, true, 0, 0, true, null).tone)
        // A follower stays amber: a calm check, not an alarm.
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 3, false, 0, 0, false, "Bluetooth is off").tone)
        assertEquals(VerdictTone.DANGER, radarVerdict(1, 2, 3, true, 0, 0, true, null).tone)
    }

    @Test fun flaggedWifiHiddenByBleOnlyIsNotGreen() {
        assertEquals(VerdictTone.WARN, radarVerdict(0, 0, 0, false, 0, 2, true, null).tone)
    }

    @Test fun aCalmCheckDoesNotHideAnAlertOrAnEncounter() {
        val hidden = radarVerdict(0, 1, 0, false, 1, 0, true, null)
        assertEquals(VerdictTone.DANGER, hidden.tone)
        assertEquals("● 1 ALERT", hidden.status)
        assertFalse("urgent" in radarVerdict(0, 1, 0, true, 0, 0, true, null).text)
    }

    @Test fun findingsLeftFromBeforeScanningStoppedSaySo() {
        listOf(
            radarVerdict(0, 0, 2, false, 0, 0, false, "Bluetooth is off"), radarVerdict(0, 0, 0, true, 0, 0, false, "Bluetooth is off"),
            radarVerdict(0, 1, 0, false, 0, 0, false, "Bluetooth is off"), radarVerdict(0, 0, 0, false, 0, 1, false, "Bluetooth is off"),
        ).forEach {
            assertEquals("● NOT SCANNING", it.status)
            assertEquals(VerdictTone.WARN, it.tone)
            assertTrue(it.text.startsWith("Not scanning — last known: "))
        }
        val alert = radarVerdict(1, 0, 0, false, 0, 0, false, "Bluetooth is off")
        assertEquals("● 1 ALERT", alert.status)
        assertTrue(alert.text.startsWith("Not scanning"))
    }

    @Test fun radarTierCountsWhatTheCategoryAloneFlags() {
        val cam = LiveContact("w", Band.WIFI, "cam", "UNKNOWN", kind = DeviceKind.CAMERA_IOT)
        assertEquals(DeviceTier.HINT, deviceTier(cam))
        assertEquals(maxOf(categoryTier(Category.CAMERAS), DeviceTier.HINT), radarTier(cam, null))
        val alpr = LiveContact("p", Band.WIFI, "x", "UNKNOWN", category = "ALPR / licence-plate camera")
        assertEquals(DeviceTier.HINT, deviceTier(alpr))
        assertEquals(categoryTier(Category.PLATE_READERS), radarTier(alpr, null))
        assertTrue(radarTier(alpr, null) > DeviceTier.HINT)
        val stored = DeviceEntity("p", "WIFI", "x", "p", 0, 0, -60, category = alpr.category)
        assertTrue(radarTier(alpr, stored) > DeviceTier.HINT)
        assertEquals(DeviceTier.HINT, radarTier(alpr, stored.copy(isOwnDevice = true)))
        assertEquals(DeviceTier.HINT, radarTier(alpr, stored.copy(isAllowlisted = true)))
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
        assertEquals(VerdictTone.UNKNOWN, stalkerwareHub("Stalkerware check: 210 apps, 0 critical/high. ", "Mon").tone)
        assertEquals(VerdictTone.DANGER, stalkerwareHub("Stalkerware check: 210 apps, 2 critical/high. ", "Mon").tone)
        assertEquals(VerdictTone.UNKNOWN, stalkerwareHub("Stalkerware check: 210 apps, 0 critical/high, 0 medium. ", "Mon").tone)
        assertEquals("Last scan Mon: 3 app(s) worth a look", stalkerwareHub("Stalkerware check: 210 apps, 0 critical/high, 3 medium. ", "Mon").text)
        assertEquals(VerdictTone.WARN, stalkerwareHub("Stalkerware check: 210 apps, 0 critical/high, 3 medium. ", "Mon").tone)
        assertEquals(VerdictTone.DANGER, stalkerwareHub("Stalkerware check: 210 apps, 1 critical/high, 3 medium. ", "Mon").tone)
        assertEquals(VerdictTone.WARN, carHub("Car sweep: 0 signals heard, 0 to check. ", "Mon").tone)
        assertEquals(VerdictTone.GOOD, carHub("Car sweep: 20 signals heard, 0 to check. ", "Mon").tone)
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: No ultrasonic tones · 17.0–22.0 kHz, 400 frames @ 48000 Hz · mic may not hear this band well", "Mon")!!.tone)
        assertEquals(VerdictTone.WARN, ultrasonicHub("Ultrasonic check: Brief ultrasonic blips only", "Mon")!!.tone)
        assertEquals(VerdictTone.GOOD, ultrasonicHub("Ultrasonic check: No ultrasonic tones", "Mon")!!.tone)
    }

    @Test fun spywareCheckIsNeverGreenAndGoesStale() {
        val day = 86_400_000L
        val now = 1_798_513_509_000L
        fun line(known: Int = 0, look: Int = 0, gaps: Int = 0, partly: Boolean = false, apps: Int = 343) =
            "Spyware check: $apps apps, $known known spyware, $look to look at, $gaps not checked${if (partly) ", only partly done" else ""}. List built 2026-12-28."
        fun hub(detail: String, ageDays: Int = 0) = stalkerwareHub(detail, "Mon", now - ageDays * day, now)

        for (known in 0..1) for (look in 0..1) for (gaps in 0..2) for (partly in listOf(true, false)) for (apps in listOf(0, 343)) for (age in listOf(-3, 0, 7, 8, 400)) {
            val v = hub(line(known, look, gaps, partly, apps), age)
            assertTrue(v.text, v.tone != VerdictTone.GOOD)
            assertEquals(v.text, known > 0, v.tone == VerdictTone.DANGER) // a finding never ages away
            assertTrue(v.text, known > 0 || apps == 0 || age in 0..7 || "Apps may have changed since" in v.text)
        }
        assertTrue(hub(line(gaps = 4)).text.let { it.startsWith("No known spyware found on ") && it.endsWith("4 things not checked") })
        assertEquals(VerdictTone.UNKNOWN, hub(line()).tone)
        assertTrue("only partly checked" in hub(line(partly = true, gaps = 1)).text)
        assertTrue("couldn't read the app list" in hub(line(apps = 0)).text)
        assertEquals("No known spyware found on Mon. 1 app to look at", stalkerwareHub(line(look = 1), "Mon").text)
        // Lines written before the rebuilt scan.
        assertEquals(VerdictTone.WARN, hub("Stalkerware check: 210 apps, 0 critical/high, 0 medium. ", 30).tone)
        assertEquals(VerdictTone.DANGER, hub("Stalkerware check: 210 apps, 2 critical/high, 0 medium. ", 30).tone)
    }

    @Test fun oldReadingsAreNotLive() {
        assertTrue(readingIsLive(1_000_000, 1_010_000, monitoring = true))
        assertFalse(readingIsLive(1_000_000, 1_010_000, monitoring = false))
        assertFalse(readingIsLive(1_000_000, 1_000_000 + LIVE_READING_MAX_AGE_MS + 1, monitoring = true))
        assertFalse(readingIsLive(0, 10, monitoring = true))
    }
}
