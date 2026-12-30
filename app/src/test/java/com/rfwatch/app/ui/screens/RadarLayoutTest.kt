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

    @Test fun closingTheCardGoesBackToTheRowItWasOpenedFrom() {
        assertEquals(30 to 12, placeWithoutCards(30, 12, cardAt = 1, cards = 0))
        assertEquals(30 to 12, placeWithoutCards(32, 12, cardAt = 1, cards = 2)) // another row, with a card and chart above it
        assertEquals(1 to 0, placeWithoutCards(2, 400, cardAt = 1, cards = 2)) // part-way down the chart itself
        assertEquals(0 to 5, placeWithoutCards(0, 5, cardAt = 1, cards = 1))
    }

    @Test fun theListSaysWhenItShowsFewerThanAreNearby() {
        assertEquals("12 of 40 nearby · 3 categories", nearbyHeading(12, 40, 3, 0))
        assertEquals("40 nearby · 1 category · 2 not on the radar yet", nearbyHeading(40, 40, 1, 2))
    }

    private fun note(verdict: String = "Nothing flagged right now", law: Boolean = false, followers: Int = 0, silent: Boolean = false, wifiMs: Long = 1_000_000L, gps: Boolean = true) =
        radarStripNote(verdict, law, followers, silent, wifiMs, gps, nowMs = 1_060_000L)

    @Test fun theOneRowHeaderNamesWarningsTheVerdictLeavesOut() {
        assertEquals("Public-safety notice below · “Travelling with you” below", note("Review active alert", law = true, followers = 1))
        fun verdict(followers: Int, law: Boolean, scanning: Boolean) = radarVerdict(0, 0, followers, law, 0, 0, scanning, null).text
        for (scanning in listOf(true, false)) { // already said, so not said twice
            assertEquals(null, note(verdict(0, true, scanning), law = true))
            assertEquals(null, note(verdict(1, false, scanning), followers = 1))
        }
    }

    @Test fun theOneRowHeaderNamesScanProblems() {
        assertEquals(null, note())
        assertEquals("No GPS fix", note(gps = false))
        assertEquals("No Wi-Fi scan yet", note(wifiMs = 0L))
        assertEquals("Last Wi-Fi scan 4 min ago", note(wifiMs = 1_060_000L - 4 * 60_000L))
        assertEquals("No Bluetooth signals heard", note("Review active alert", silent = true))
        assertEquals(null, note("No Bluetooth signals heard — can't tell yet", silent = true))
    }
}
