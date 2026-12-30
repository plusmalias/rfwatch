package com.rfwatch.app.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomProblemTest {
    @Test fun `a dark screen is a problem even while some Bluetooth is heard`() {
        assertTrue("screen is off" in roomProblem(locationOn = true, screenOn = false, bleGap = null)!!)
        assertNull(roomProblem(locationOn = true, screenOn = true, bleGap = null))
    }

    @Test fun `the other problems are still named`() {
        assertTrue("Location is off" in roomProblem(locationOn = false, screenOn = false, bleGap = "gap")!!)
        assertEquals("gap", roomProblem(locationOn = true, screenOn = true, bleGap = "gap"))
    }
}
