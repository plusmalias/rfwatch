package com.rfwatch.app.ui.screens

import com.rfwatch.app.scan.BleScanState
import kotlin.test.Test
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
        assertFalse(frameIsBlank(IntArray(4_800) { it % 3 })) // sensor noise in a dark room
        assertFalse(frameIsBlank(IntArray(4_800).also { it[2_400] = 255 })) // one lit LED
        assertFalse(frameIsBlank(IntArray(4_800) { 200 })) // evenly lit wall
        assertFalse(frameIsBlank(IntArray(0)))
    }
}
