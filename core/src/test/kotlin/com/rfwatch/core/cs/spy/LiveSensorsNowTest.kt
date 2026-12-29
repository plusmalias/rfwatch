package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.LiveUse.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSensorsNowTest {
    private val nobody = OwnUse(false, false, false)
    private fun Reading<LiveUse>.use() = valueOrNull()

    @Test fun cameraIsInUseWhileAnyCameraIsTaken() {
        val t = LiveSensorTracker(startedMs = 0)
        t.camera("0", inUse = false); t.camera("1", inUse = false)
        assertEquals(NOT_IN_USE, t.now(100, nobody).camera.use())
        t.camera("1", inUse = true)
        assertEquals(IN_USE, t.now(100, nobody).camera.use())
        t.camera("1", inUse = true); t.camera("1", inUse = false)
        assertEquals(NOT_IN_USE, t.now(100, nobody).camera.use())
    }

    @Test fun ownCameraIsLabelledAndASecondOneIsNot() {
        val t = LiveSensorTracker(startedMs = 0)
        t.camera("0", inUse = true)
        assertEquals(RF_WATCH, t.now(1, nobody.copy(camera = true)).camera.use())
        t.camera("1", inUse = true)
        assertEquals(RF_WATCH_AND_ANOTHER, t.now(1, nobody.copy(camera = true)).camera.use())
    }

    @Test fun microphoneCountsOwnRecordingOnce() {
        val t = LiveSensorTracker(startedMs = 0)
        t.recordings(active = 1, muted = 0)
        assertEquals(IN_USE, t.now(1, nobody).microphone.use())
        assertEquals(RF_WATCH, t.now(1, nobody.copy(microphone = true)).microphone.use())
        t.recordings(active = 2, muted = 0)
        assertEquals(RF_WATCH_AND_ANOTHER, t.now(1, nobody.copy(microphone = true)).microphone.use())
        t.recordings(active = 0, muted = 0)
        assertEquals(NOT_IN_USE, t.now(1, nobody).microphone.use())
    }

    @Test fun mutedRecordingHearsNothingButIsShown() {
        val t = LiveSensorTracker(startedMs = 0)
        t.recordings(active = 0, muted = 1)
        assertEquals(MUTED, t.now(1, nobody).microphone.use())
        t.recordings(active = 1, muted = 1)
        assertEquals(IN_USE, t.now(1, nobody).microphone.use())
    }

    @Test fun ownUseThatHasNotStartedYetIsNotAnotherApp() {
        val t = LiveSensorTracker(startedMs = 0)
        t.recordings(active = 0, muted = 0)
        assertEquals("told we are recording before the count catches up", RF_WATCH, t.now(1, nobody.copy(microphone = true)).microphone.use())
    }

    /** Android doesn't say whether the chip was already on, so the first seconds are a wait, not a "no". */
    @Test fun gpsWaitsBeforeSayingNo() {
        val t = LiveSensorTracker(startedMs = 1_000)
        assertEquals(CHECKING, t.now(2_000, nobody).location.use())
        assertEquals(NOT_IN_USE, t.now(8_000, nobody).location.use())
        t.gpsSign(9_000)
        assertEquals(IN_USE, t.now(9_500, nobody).location.use())
        t.gpsStopped()
        assertEquals(NOT_IN_USE, t.now(9_600, nobody).location.use())
    }

    /** Android tells us about every camera and we ask for the recordings, so silence means the question failed. */
    @Test fun noWordAboutTheCameraOrMicrophoneIsNotANo() {
        val t = LiveSensorTracker(startedMs = 1_000)
        assertEquals(CHECKING, t.now(1_100, nobody).camera.use())
        assertEquals(CHECKING, t.now(1_100, nobody).microphone.use())
        assertEquals(RF_WATCH, t.now(1_100, nobody.copy(microphone = true)).microphone.use())
        assertEquals(Reading.NotRead(WhyNot.TIMED_OUT), t.now(8_000, nobody).camera)
        assertEquals(Reading.NotRead(WhyNot.TIMED_OUT), t.now(8_000, nobody).microphone)
        t.camera("0", inUse = false); t.recordings(active = 0, muted = 0)
        assertEquals(NOT_IN_USE, t.now(9_000, nobody).camera.use())
        assertEquals(NOT_IN_USE, t.now(9_000, nobody).microphone.use())
    }

    @Test fun gpsWithNoSignForAWhileIsOff() {
        val t = LiveSensorTracker(startedMs = 0)
        t.gpsSign(10_000)
        assertEquals("the stop was missed", NOT_IN_USE, t.now(30_000, nobody).location.use())
    }

    @Test fun ownGpsHidesEveryoneElses() {
        val t = LiveSensorTracker(startedMs = 0)
        t.gpsSign(10_000)
        val r = t.now(10_500, nobody.copy(location = true)).location
        assertEquals(RF_WATCH, r.use())
        assertTrue(LiveWords.line(SensorKind.LOCATION, r).contains("can't tell if another app is too"))
    }

    @Test fun whenAndroidIsTooOldToSayItMayBeUs() {
        val t = LiveSensorTracker(startedMs = 0)
        t.gpsSign(10_000)
        assertEquals(MAYBE_RF_WATCH, t.now(10_500, OwnUse(null, null, null)).location.use())
        assertEquals(NOT_IN_USE, t.now(60_000, OwnUse(null, null, null)).location.use())
    }

    @Test fun whatCantBeWatchedIsNotCalledOff() {
        val t = LiveSensorTracker(startedMs = 0)
        t.cantWatch(SensorKind.LOCATION, WhyNot.NEEDS_PERMISSION)
        t.cantWatch(SensorKind.CAMERA, WhyNot.NOT_ON_THIS_PHONE)
        val now = t.now(60_000, nobody)
        assertEquals(Reading.NotRead(WhyNot.NEEDS_PERMISSION), now.location)
        assertEquals("Couldn't check GPS. RF Watch needs the location permission for this.", LiveWords.line(SensorKind.LOCATION, now.location))
        assertEquals("This phone has no camera Android will show us.", LiveWords.line(SensorKind.CAMERA, now.camera))
    }

    @Test fun everyLineInUseSaysAndroidHidesTheApp() {
        for (k in listOf(SensorKind.CAMERA, SensorKind.MICROPHONE, SensorKind.LOCATION)) {
            val line = LiveWords.line(k, Reading.Read(IN_USE))
            assertTrue(line, line.endsWith("Android doesn't tell us which app."))
        }
        assertTrue(LiveWords.line(SensorKind.MICROPHONE, Reading.Read(NOT_IN_USE)).contains("isn't shown"))
    }

    @Test fun linesKeepToTheHouseWords() {
        val never = Regex("(?i)\\b(clean|safe|protected|all clear|infected|hacked|threat|danger)\\b|\u2014|!")
        for (k in listOf(SensorKind.CAMERA, SensorKind.MICROPHONE, SensorKind.LOCATION)) {
            val readings = LiveUse.entries.map { Reading.Read(it) } + WhyNot.entries.map { Reading.NotRead(it) }
            readings.map { LiveWords.line(k, it) }.forEach { assertTrue(it, it.isNotBlank() && !never.containsMatchIn(it)) }
        }
    }
}
