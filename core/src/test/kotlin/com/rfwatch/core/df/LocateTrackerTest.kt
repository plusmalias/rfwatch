package com.rfwatch.core.df

import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.PlaceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10

class LocateTrackerTest {
    private val perDeg = 111_320.0

    @Test fun walkingPastGivesSpotsAndAnEstimateNearTheDevice() {
        val t = LocateTracker()
        var ms = 1000L
        for (x in -100..100 step 8) {
            val rssi = (-59 - 24 * log10(maxOf(1.0, hypot(x.toDouble(), 6.0)))).toInt()
            t.observe("A", rssi, 6 / perDeg, x / perDeg, 8.0, ms); ms += 5000
        }
        val v = t.view("A")!!
        assertTrue(v.spots.size >= 20)
        assertEquals(PlaceKind.LIKELY, v.place!!.kind)
        assertTrue("off by ${v.place!!.lon * perDeg} m", abs(v.place!!.lon * perDeg) < 12)
    }

    @Test fun theSameAdvertCountsOnceAndBadFixesAddNoSpot() {
        val t = LocateTracker()
        t.observe("A", -60, 1.0, 2.0, 8.0, 5000); t.observe("A", -60, 1.0, 2.0, 8.0, 5000)
        t.observe("A", -50, 1.5, 2.5, 200.0, 6000)
        val v = t.view("A")!!
        assertEquals(1, v.hearings); assertEquals(1, v.spots.size); assertEquals(listOf(-60, -50), v.recent)
        assertNotNull(v.place)
        assertNull(t.view("nobody"))
    }

    @Test fun rejectsFixesWorseThan25m() {
        val t = LocateTracker()
        t.observe("A", -60, 1.0, 2.0, 30.0, 1000)
        t.observe("A", -62, 1.0, 2.0001, 20.0, 2000)
        val v = t.view("A")!!
        assertEquals(25.0, LocateTracker.MAX_FIX_M, 0.0)
        assertEquals(1, v.hearings)
        assertEquals(1, v.spots.size)
    }

    @Test fun viewPassesLayerToMapAgg() {
        val t = LocateTracker()
        t.observe("C", -70, 0.0, 0.0, 10.0, 1000)
        t.observe("C", -80, 0.0, 500.0 / perDeg, 10.0, 2000)
        val bleView = t.view("C")!!
        val cellView = t.view("C", Layer.CELL)!!
        assertEquals(PlaceKind.NEAR, bleView.place!!.kind)
        assertEquals(PlaceKind.LIKELY, cellView.place!!.kind)
        assertTrue(cellView.place!!.radiusM >= 300.0)
    }

    @Test fun cellKeyPackingSeparatesLargeLongitudes() {
        val t = LocateTracker()
        // Under old gy * 4_000_000 + gx packing, (0.0, 100.0) and (0.00005, -100.0) collided.
        t.observe("D", -60, 0.0, 100.0, 5.0, 1000)
        t.observe("D", -65, 0.00005, -100.0, 5.0, 2000)
        assertEquals(2, t.view("D")!!.spots.size)
    }
}
