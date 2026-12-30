package com.rfwatch.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarLayoutTest {
    @Test fun aPhoneHeldUprightGetsTwoHalves() {
        assertEquals(RadarLayout.SPLIT, radarLayout(412f, 640f))
        assertEquals(RadarLayout.SPLIT, radarLayout(360f, 460f))
    }

    @Test fun sidewaysTheRadarSitsBesideTheList() {
        assertEquals(RadarLayout.SIDE_BY_SIDE, radarLayout(860f, 200f))
        assertEquals(RadarLayout.SIDE_BY_SIDE, radarLayout(1200f, 700f))
    }

    @Test fun tooLittleHeightFallsBackToOnePage() {
        assertEquals(RadarLayout.SCROLL, radarLayout(412f, 300f))
        assertEquals(RadarLayout.SCROLL, radarLayout(860f, 150f))
    }

    @Test fun theRingAndItsLettersStayInsideTheBox() {
        for ((w, h) in listOf(388f to 230f, 230f to 388f, 300f to 300f)) {
            assertTrue(radarRadius(w, h, 24f) + 22f <= minOf(w, h) / 2f) // letters reach 22 dp past the ring
        }
        assertEquals(1f, radarRadius(20f, 20f, 24f)) // never zero or less, which can't be drawn
    }
}
