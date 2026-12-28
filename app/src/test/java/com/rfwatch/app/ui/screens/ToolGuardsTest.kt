package com.rfwatch.app.ui.screens

import com.rfwatch.app.scan.BleScanState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolGuardsTest {

    @Test fun `a car sweep only counts while Bluetooth can really be heard`() {
        assertTrue(carSweepHearing(BleScanState.SCANNING, locationOn = true))
        assertFalse(carSweepHearing(BleScanState.SCANNING, locationOn = false))
        assertFalse(carSweepHearing(BleScanState.BLUETOOTH_OFF, locationOn = true))
    }

    @Test fun `a frame with no light at all is not a clear room`() {
        assertTrue(frameIsBlank(IntArray(4_800)))
        assertTrue(frameIsBlank(IntArray(4_800) { 16 })) // video black
        assertTrue(frameIsBlank(IntArray(4_800) { 15 + it % 3 })) // rounding in the camera pipeline
        assertFalse(frameIsBlank(IntArray(4_800) { it % 6 })) // sensor noise in a dark room
        assertFalse(frameIsBlank(IntArray(4_800).also { it[2_400] = 255 })) // one lit LED
        assertFalse(frameIsBlank(IntArray(4_800) { 200 })) // evenly lit wall
        assertFalse(frameIsBlank(IntArray(0)))
    }

    @Test fun `a short black moment is not reported`() {
        val watch = BlankWatch()
        assertFalse(watch.update(blank = true, nowMs = 0))
        assertFalse(watch.update(blank = true, nowMs = 900))
        assertFalse(watch.update(blank = false, nowMs = 950))
        assertFalse(watch.update(blank = true, nowMs = 1_100))
        assertTrue(watch.update(blank = true, nowMs = 2_100))
    }

    @Test fun `a clock change in either direction makes a sweep incomplete`() {
        assertFalse(clockMoved(wallMs = 60_250, elapsedMs = 60_000))
        assertTrue(clockMoved(wallMs = -3_540_000, elapsedMs = 60_000))
        assertTrue(clockMoved(wallMs = 3_660_000, elapsedMs = 60_000))
    }

    @Test fun `a purge that removed nothing does not claim it did or that nothing is old`() {
        assertEquals("12 older record(s) deleted.", purgeResultText(12))
        assertTrue("Nothing was deleted" in purgeResultText(0) && "date looks wrong" in purgeResultText(0))
    }
}
