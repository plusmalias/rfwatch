package com.rfwatch.core.map

import com.rfwatch.core.geo.haversineM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapGeoRegressionTest {

    @Test
    fun distanceBearingAcrossAntimeridian() {
        // Regression: unwrapped Δlon made 0.002° across ±180° read as ~40 000 km due west.
        val (d, b) = MapAgg.distanceBearing(-17.0, 179.999, -17.0, -179.999)
        assertEquals(213.0, d, 2.0)
        assertEquals(90.0, b, 0.01)
        val (d2, b2) = MapAgg.distanceBearing(-17.0, -179.999, -17.0, 179.999)
        assertEquals(d, d2, 1e-6)
        assertEquals(270.0, b2, 0.01)
    }

    @Test
    fun distanceBearingLongRangeIsGreatCircle() {
        // Sydney → Melbourne ≈ 714 km at an initial great-circle bearing of ≈ 230.3°.
        val (d, b) = MapAgg.distanceBearing(-33.8688, 151.2093, -37.8136, 144.9631)
        assertEquals(haversineM(-33.8688, 151.2093, -37.8136, 144.9631), d, 1e-6)
        assertEquals(713_000.0, d, 3_000.0)
        assertEquals(230.3, b, 0.5)
        // Short range is unchanged (flat earth).
        val (ds, bs) = MapAgg.distanceBearing(0.0, 0.0, 0.001, 0.0)
        assertEquals(111.32, ds, 0.01); assertEquals(0.0, bs, 1e-9)
    }

    @Test
    fun trackAcrossAntimeridianIsOneLine() {
        val tb = TrackBuilder()
        assertTrue(tb.add(GeoLocation(-17.0, 179.9998, 5.0), 0, true))
        assertTrue("20 m step east across ±180° is a normal step", tb.add(GeoLocation(-17.0, -179.99999, 5.0), 10_000, true))
        assertEquals(1, tb.segments().size)
    }
}
