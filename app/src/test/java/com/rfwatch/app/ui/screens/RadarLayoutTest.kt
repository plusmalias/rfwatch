package com.rfwatch.app.ui.screens

import com.rfwatch.core.df.HeadingFusion
import com.rfwatch.core.model.Heading
import com.rfwatch.core.model.HeadingSource
import com.rfwatch.core.model.SensorAccuracy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarLayoutTest {
    private fun compass(accuracy: SensorAccuracy, fieldUt: Double) = HeadingFusion.fuse(90.0, 0.0, accuracy, fieldUt, gps = null)
    private fun shown(h: Heading, hasCompass: Boolean = true) = radarView(hasCompass, h.deg) to compassAdvice(hasCompass, h)

    @Test fun aLostDirectionKeepsTheDirectionViewAndSaysWhatToDo() {
        for (lost in listOf(SensorAccuracy.MEDIUM, SensorAccuracy.LOW, SensorAccuracy.UNRELIABLE).map { compass(it, 48.0) } +
            listOf(compass(SensorAccuracy.HIGH, 120.0), compass(SensorAccuracy.HIGH, 10.0))) {
            assertEquals(RadarView.NO_DIRECTION to COMPASS_ADVICE, shown(lost))
        }
        for (word in listOf("metal", "magnets", "computers", "figure of eight")) assertTrue(word in COMPASS_ADVICE)
    }

    @Test fun theAdviceGoesOnceTheCompassIsGoodAgain() {
        assertEquals(RadarView.NO_DIRECTION, shown(compass(SensorAccuracy.LOW, 48.0)).first)
        assertEquals(RadarView.DIRECTION to null, shown(compass(SensorAccuracy.HIGH, 48.0)))
    }

    @Test fun beforeTheCompassSaysAnythingItIsNotBlamed() {
        assertEquals(RadarView.NO_DIRECTION to null, shown(Heading(null, HeadingSource.NONE, SensorAccuracy.NO_CONTACT)))
    }

    @Test fun theAdviceMovesToTheListWhereTheRadarIsTooSmall() {
        assertTrue(adviceFits(225f, 1f)) // an upright phone
        assertTrue(!adviceFits(225f, 2f))
        assertTrue(!adviceFits(60f, 1f))
        assertTrue(adviceFits(640f, 2f)) // full screen
    }

    @Test fun fullScreenStillSaysWhatItsHiddenNoticesSay() {
        assertEquals(null, fullScreenNote(null, lawActive = false, followers = 0))
        assertEquals("NOT SCANNING", fullScreenNote("NOT SCANNING", lawActive = false, followers = 0))
        assertEquals("LOCATION OFF · Public-safety notice · Travelling with you: 2", fullScreenNote("LOCATION OFF", lawActive = true, followers = 2))
    }

    @Test fun aPhoneWithoutACompassKeepsItsSectors() {
        assertEquals(RadarView.SECTORS to null, shown(Heading(null, HeadingSource.NONE, SensorAccuracy.NO_CONTACT), hasCompass = false))
        assertEquals(RadarView.SECTORS to null, shown(Heading(90.0, HeadingSource.GPS_BEARING, SensorAccuracy.HIGH), hasCompass = false))
    }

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
