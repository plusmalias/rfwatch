package com.rfwatch.app.ui.screens

import com.rfwatch.core.cs.CameraCheck
import com.rfwatch.core.cs.CameraCheckLog
import com.rfwatch.core.cs.CameraFind
import com.rfwatch.core.cs.InfraredTest
import com.rfwatch.core.cs.RoomGrade
import com.rfwatch.core.cs.RoomSignal
import com.rfwatch.core.cs.RoomSweepLog
import com.rfwatch.core.cs.RoomSweepResult
import com.rfwatch.core.cs.SpotBlob
import com.rfwatch.core.cs.SpotFinder
import com.rfwatch.core.cs.SpotFrame
import com.rfwatch.core.cs.SpotShape
import com.rfwatch.core.cs.SpotState
import com.rfwatch.core.cs.TorchTestResult
import com.rfwatch.core.cs.TrackedSpot
import com.rfwatch.core.model.Band
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraVerdictsTest {
    private fun signal(grade: RoomGrade, rssi: Int = -50) = RoomSignal("02:00:00:00:00:01", "x", Band.WIFI, rssi, grade, "why")
    private fun result(vararg s: RoomSignal, ble: Boolean = true, wifi: Boolean = true, early: Boolean = false, clock: Boolean = false) =
        RoomSweepResult(0, 120_000, 120_000, 5, 5, 3, ble, wifi, early, clock, s.toList())
    private fun hub(r: RoomSweepResult) = roomHub(RoomSweepLog.line(r), "Tue 15:16")
    private fun verdict(r: RoomSweepResult) = roomVerdict(r, r.signals)

    @Test fun `a sweep is never an all-clear`() {
        assertEquals(VerdictTone.UNKNOWN, verdict(result()).tone)
        assertEquals(VerdictTone.UNKNOWN, verdict(result(signal(RoomGrade.LOW))).tone)
        assertEquals(VerdictTone.UNKNOWN, hub(result())!!.tone)
    }

    @Test fun `a sweep that didn't really run says not checked and is not saved`() {
        for (r in listOf(result(ble = false), result(wifi = false), result(early = true), result(clock = true), result(ble = false, wifi = false))) {
            assertTrue(verdict(r).text, verdict(r).text.startsWith("Not checked."))
            assertEquals(VerdictTone.WARN, verdict(r).tone)
            assertNull(RoomSweepLog.line(r))
        }
    }

    @Test fun `findings count by how close and how camera-like they are`() {
        assertEquals(VerdictTone.DANGER, verdict(result(signal(RoomGrade.CAMERA))).tone)
        assertEquals(VerdictTone.WARN, verdict(result(signal(RoomGrade.CAMERA, -88))).tone)
        assertEquals(VerdictTone.WARN, verdict(result(signal(RoomGrade.CHECK))).tone)
        assertEquals(VerdictTone.DANGER, hub(result(signal(RoomGrade.CAMERA)))!!.tone)
        assertEquals(VerdictTone.WARN, hub(result(signal(RoomGrade.CAMERA, -88)))!!.tone)
        assertEquals(VerdictTone.WARN, hub(result(signal(RoomGrade.CHECK)))!!.tone)
        assertTrue("partly" in hub(result(signal(RoomGrade.CAMERA), early = true))!!.text)
        assertTrue("stopped early" in verdict(result(signal(RoomGrade.CAMERA), early = true)).text)
    }

    @Test fun `the Protect line of a camera check`() {
        fun line(f: CameraFind) = cameraHub(CameraCheckLog.line(CameraCheck(f, setOf(1, 2), 30, 30, InfraredTest.NOT_TRIED)), "Tue 15:16")!!
        assertEquals(VerdictTone.UNKNOWN, line(CameraFind.NOTHING).tone)
        assertTrue("2 of 9" in line(CameraFind.NOTHING).text)
        assertEquals(VerdictTone.WARN, line(CameraFind.UNSURE).tone)
        assertEquals(VerdictTone.DANGER, line(CameraFind.CAMERA).tone)
    }

    @Test fun `never run and unreadable`() {
        assertNull(cameraHub(null, "")); assertNull(roomHub(null, ""))
        assertEquals(VerdictTone.WARN, cameraHub("??", "Tue")!!.tone)
        assertEquals(VerdictTone.WARN, roomHub("??", "Tue")!!.tone)
    }

    private fun spot(state: SpotState, shape: SpotShape = SpotShape.POINT, still: Long = 0) = TrackedSpot(1, SpotBlob(0.5f, 0.5f, 4, 1, 200, shape), state, still)
    private fun status(
        vararg s: TrackedSpot, state: CameraState = CameraState.RUNNING, blank: Boolean = false, mode: FinderMode = FinderMode.IR,
        mean: Int = 10, busy: Boolean = false, big: Int = 0, ir: InfraredTest = InfraredTest.SEEN,
    ) = finderStatus(state, blank, mode, SpotFrame(s.map { it.blob }, big, mean, busy), s.toList(), ir)

    @Test fun `the picture line never says all clear`() {
        val quiet = listOf(
            status(), status(mode = FinderMode.LENS), status(big = 2), status(ir = InfraredTest.NOT_SEEN), status(mean = 120),
            status(blank = true), status(state = CameraState.FAILED), status(state = CameraState.NOT_ON_PHONE), status(state = CameraState.STARTING),
        )
        quiet.forEach { assertTrue(it.text, it.tone == VerdictTone.UNKNOWN || it.tone == VerdictTone.WARN) }
        assertEquals(VerdictTone.WARN, status(ir = InfraredTest.NOT_SEEN).tone)
    }

    @Test fun `steady lights are named, flashing and stuck ones explained`() {
        assertEquals(VerdictTone.DANGER, status(spot(SpotState.STEADY)).tone)
        assertTrue("ring" in status(spot(SpotState.STEADY, SpotShape.CLUSTER)).text)
        assertTrue("up close" in status(spot(SpotState.STEADY, SpotShape.GLOW)).text)
        assertTrue("flashing" in status(spot(SpotState.FLASHING)).text)
        assertTrue("mark on this phone" in status(spot(SpotState.STEADY, still = 5_000)).text)
        assertEquals(VerdictTone.WARN, status(spot(SpotState.STEADY), busy = true).tone)
    }

    @Test fun `only time that could show something counts as looking`() {
        assertTrue(pictureUsable(CameraState.RUNNING, false, FinderMode.IR, 20))
        assertTrue(pictureUsable(CameraState.RUNNING, false, FinderMode.LENS, 120))
        assertEquals(false, pictureUsable(CameraState.RUNNING, false, FinderMode.IR, 120))
        assertEquals(false, pictureUsable(CameraState.RUNNING, true, FinderMode.LENS, 0))
        assertEquals(false, pictureUsable(CameraState.FAILED, false, FinderMode.LENS, 20))
    }

    @Test fun `a picture too bright for a lens glint is not looking`() {
        assertTrue(pictureUsable(CameraState.RUNNING, false, FinderMode.LENS, LENS_MAX_BRIGHTNESS))
        assertEquals(false, pictureUsable(CameraState.RUNNING, false, FinderMode.LENS, LENS_MAX_BRIGHTNESS + 1))
        assertTrue("No small lights" in status(mode = FinderMode.LENS, mean = LENS_MAX_BRIGHTNESS).text)
        val bright = status(mode = FinderMode.LENS, mean = LENS_MAX_BRIGHTNESS + 1)
        assertTrue("Too bright" in bright.text)
        assertEquals(VerdictTone.WARN, bright.tone)
        // At the limit a glint can still be found.
        val picture = ByteArray(200 * 200) { LENS_MAX_BRIGHTNESS.toByte() }
        for (y in 100..102) for (x in 100..102) picture[y * 200 + x] = 255.toByte()
        assertEquals(1, SpotFinder.find(picture, 200, 200).spots.size)
    }

    @Test fun `an unheard Bluetooth sweep says to keep the screen on`() {
        assertTrue("keep the screen on" in roomGap(result(ble = false)))
    }

    @Test fun `a reflection is not called a camera`() {
        assertTrue("can be a camera lens, but also" in torchTestText(TorchTestResult(1, 0)))
        assertTrue("light of its own" in torchTestText(TorchTestResult(0, 1)))
        assertTrue("Couldn't tell" in torchTestText(null))
    }

    @Test fun `a camera marked as yours is still mentioned`() {
        val r = result(signal(RoomGrade.CAMERA))
        val line = RoomSweepLog.line(r, mine = setOf("02:00:00:00:00:01"))
        assertTrue("apart from 1" in roomHub(line, "Tue")!!.text)
        assertTrue("apart from 1" in roomVerdict(r, emptyList(), mine = 1).text)
        assertEquals(VerdictTone.UNKNOWN, roomHub(line, "Tue")!!.tone)
    }

    @Test fun `looking that couldn't show a camera is not counted`() {
        assertEquals(false, pictureUsable(CameraState.RUNNING, false, FinderMode.LENS, 50, busy = true))
        assertEquals(false, pictureUsable(CameraState.RUNNING, false, FinderMode.LENS, 50, hasTorch = false))
        assertEquals(true, pictureUsable(CameraState.RUNNING, false, FinderMode.IR, 20, hasTorch = false))
        val no = InfraredTest.NOT_SEEN; val yes = InfraredTest.SEEN; val untried = InfraredTest.NOT_TRIED
        assertEquals(0 to no, infraredLook(60_000, no, 0, untried))
        assertEquals(20 to yes, infraredLook(60_000, no, 20_000, yes))
        assertEquals(80 to untried, infraredLook(60_000, untried, 20_000, yes))
        assertEquals(0 to untried, infraredLook(0, untried, 0, untried))
    }
}
