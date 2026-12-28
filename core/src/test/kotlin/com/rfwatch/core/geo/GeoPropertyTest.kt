package com.rfwatch.core.geo

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoPropertyTest {

    @Test
    fun enuAcrossAntimeridianIsMetresNotPlanetWide() {
        // Regression: the lon difference was not wrapped, so 179.999E→179.999W was ~40 000 km east-west.
        val frame = LocalFrame(-17.0, 179.999) // Fiji
        val e = frame.toEnu(-17.0, -179.999)
        assertEquals(2 * 0.001 * LocalFrame.DEG2RAD * LocalFrame.EARTH_R * kotlin.math.cos(-17.0 * LocalFrame.DEG2RAD), e.east, 1e-3)
        val (lat, lon) = frame.toLatLon(e.east, e.north)
        assertEquals(-17.0, lat, 1e-9)
        assertEquals(-179.999, lon, 1e-9)
        assertTrue("lon normalised: $lon", lon >= -180.0 && lon < 180.0)
    }

    @Test
    fun frameAtPoleNeverProducesNaNOrInfinity() {
        val frame = LocalFrame(90.0, 0.0)
        val (lat, lon) = frame.toLatLon(10.0, -10.0)
        assertTrue(lat.isFinite() && lon.isFinite())
        val e = frame.toEnu(89.9999, 45.0)
        assertTrue(e.east.isFinite() && e.north.isFinite())
    }

    @Test
    fun haversineAntipodalIsFiniteHalfCircumference() {
        val d = haversineM(10.0, 20.0, -10.0, -160.0)
        assertTrue("antipodal distance must not be NaN, was $d", d.isFinite())
        assertEquals(Math.PI * LocalFrame.EARTH_R, d, 1.0)
        // Antimeridian: 0.002° of longitude at the equator ≈ 222 m.
        assertEquals(222.4, haversineM(0.0, 179.999, 0.0, -179.999), 0.5)
    }

    @Test
    fun randomRoundTripsAreSubMetreWorldwide() {
        val rng = Random(5)
        repeat(2000) {
            val refLat = rng.nextDouble() * 160 - 80
            val refLon = rng.nextDouble() * 360 - 180
            val frame = LocalFrame(refLat, refLon)
            val lat = refLat + (rng.nextDouble() - 0.5) * 0.02
            val lon = normalizeLonDeg(refLon + (rng.nextDouble() - 0.5) * 0.02)
            val e = frame.toEnu(lat, lon)
            val (lat2, lon2) = frame.toLatLon(e.east, e.north)
            val err = haversineM(lat, lon, lat2, lon2)
            assertTrue("round trip at ($refLat,$refLon) err $err m", err < 0.01)
            // Equirectangular distance agrees with haversine to < 0.5 % over ~1 km.
            val flat = distanceM(e.east, e.north)
            val gc = haversineM(refLat, refLon, lat, lon)
            assertTrue("flat $flat vs gc $gc", abs(flat - gc) <= 0.005 * gc + 0.05)
        }
    }

    @Test
    fun circularMeanHandlesWrapAround() {
        // The classic bug: arithmetic mean(359°, 1°) = 180°.
        assertEquals(0.0, angularDiffDeg(circularMeanDeg(listOf(359.0, 1.0))!!, 0.0), 1e-9)
        assertEquals(0.0, angularDiffDeg(circularMeanDeg(listOf(350.0, 10.0, 0.0, 355.0, 5.0))!!, 0.0), 1e-9)
        assertEquals(355.0, circularMeanDeg(listOf(350.0, 0.0))!!, 1e-9)
        // Opposite directions have no mean.
        assertNull(circularMeanDeg(listOf(0.0, 180.0)))
        assertNull(circularMeanDeg(emptyList()))
        // Weighted: heavier weight pulls toward 10°.
        val w = circularMeanDeg(listOf(350.0, 10.0), listOf(1.0, 3.0))!!
        assertTrue("weighted mean $w", angularDiffDeg(w, 5.0) < 0.5)
        // NaN entries are ignored.
        assertEquals(1.0, circularMeanDeg(listOf(1.0, Double.NaN))!!, 1e-9)
    }

    @Test
    fun circularMeanIsRotationEquivariant() {
        val rng = Random(9)
        repeat(500) {
            val base = List(7) { rng.nextDouble() * 60.0 - 30.0 }
            val rot = rng.nextDouble() * 720.0 - 360.0
            val m0 = circularMeanDeg(base)!!
            val m1 = circularMeanDeg(base.map { it + rot })!!
            assertEquals(0.0, angularDiffDeg(m1, m0 + rot), 1e-7)
        }
    }

    @Test
    fun meanResultantLengthBounds() {
        assertEquals(1.0, meanResultantLength(listOf(359.0, 359.0, 359.0)), 1e-12)
        assertEquals(0.0, meanResultantLength(listOf(0.0, 90.0, 180.0, 270.0)), 1e-12)
    }

    @Test
    fun meanLonAcrossAntimeridian() {
        assertEquals(180.0, abs(meanLonDeg(listOf(179.9, -179.9))), 1e-9)
        assertEquals(179.0 + 5.0 / 6.0, meanLonDeg(listOf(179.0, -179.0, 179.5)), 1e-3)
        // Ordinary sets keep the exact arithmetic mean.
        assertEquals(145.0, meanLonDeg(listOf(144.0, 146.0)), 0.0)
    }

    @Test
    fun normalisersStayInRange() {
        for (d in listOf(-720.0, -360.0, -1e-15, 0.0, 359.9999999999999, 360.0, 1e6 + 0.5)) {
            val n = normalizeDeg(d)
            assertTrue("normalizeDeg($d) = $n", n >= 0.0 && n < 360.0)
            val l = wrapLonDeltaDeg(d)
            assertTrue("wrapLonDeltaDeg($d) = $l", l >= -180.0 && l < 180.0)
        }
        assertEquals(-179.0, wrapLonDeltaDeg(181.0), 1e-12)
        assertEquals(179.0, wrapLonDeltaDeg(-181.0), 1e-12)
        assertEquals(-180.0, wrapLonDeltaDeg(180.0), 1e-12)
    }

    @Test
    fun bearingIsRotationConsistent() {
        val rng = Random(3)
        repeat(1000) {
            val e = rng.nextGaussian() * 100; val n = rng.nextGaussian() * 100
            val b = bearingDeg(e, n)
            val r = Math.toRadians(30.0)
            // Rotating the vector 30° clockwise (compass sense) adds 30° to the bearing.
            val e2 = e * kotlin.math.cos(r) + n * kotlin.math.sin(r)
            val n2 = -e * kotlin.math.sin(r) + n * kotlin.math.cos(r)
            assertEquals(0.0, angularDiffDeg(bearingDeg(e2, n2), b + 30.0), 1e-9)
        }
    }
}
