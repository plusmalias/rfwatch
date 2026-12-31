package com.rfwatch.core.df

import com.rfwatch.core.model.GpsFix
import com.rfwatch.core.model.HeadingSource
import com.rfwatch.core.model.SensorAccuracy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadingFusionTest {

    private fun fix(bearing: Double? = null, speed: Double? = null, accM: Double = 5.0) = GpsFix(
        lat = -37.81, lon = 144.96, accuracyM = accM, timestampMs = 0,
        bearingDeg = bearing, speedMps = speed,
    )

    @Test
    fun movingFastUsesGpsBearing() {
        val h = HeadingFusion.fuse(
            magneticHeadingDeg = 10.0, declinationDeg = 11.0,
            accuracy = SensorAccuracy.HIGH, fieldMagnitudeUT = 48.0,
            gps = fix(bearing = 200.0, speed = 15.0),
        )
        assertEquals(HeadingSource.GPS_BEARING, h.source)
        assertEquals(200.0, h.deg!!, 1e-6)
    }

    @Test
    fun stationaryCleanCompassUsesTrueNorth() {
        val h = HeadingFusion.fuse(
            magneticHeadingDeg = 10.0, declinationDeg = 11.5,
            accuracy = SensorAccuracy.HIGH, fieldMagnitudeUT = 48.0,
            gps = fix(speed = 0.5),
        )
        assertEquals(HeadingSource.COMPASS, h.source)
        assertEquals(21.5, h.deg!!, 1e-6) // magnetic + declination
    }

    @Test
    fun disturbedFieldFallsBackToGps() {
        val h = HeadingFusion.fuse(
            magneticHeadingDeg = 10.0, declinationDeg = 11.0,
            accuracy = SensorAccuracy.HIGH, fieldMagnitudeUT = 120.0, // ferrous disturbance
            gps = fix(bearing = 95.0, speed = 1.0),
        )
        assertEquals(HeadingSource.GPS_BEARING, h.source)
        assertEquals(95.0, h.deg!!, 1e-6)
    }

    @Test
    fun lowAccuracyWithNoGpsBearingReportsNone() {
        val h = HeadingFusion.fuse(
            magneticHeadingDeg = 10.0, declinationDeg = 11.0,
            accuracy = SensorAccuracy.LOW, fieldMagnitudeUT = 48.0,
            gps = fix(speed = 0.0),
        )
        assertEquals(HeadingSource.NONE, h.source)
        assertNull(h.deg)
    }

    @Test
    fun anOldFixGivesNoDirection() {
        val driving = fix(bearing = 200.0, speed = 15.0) // at 0 ms
        fun at(nowMs: Long, accuracy: SensorAccuracy) =
            HeadingFusion.fuse(10.0, 0.0, accuracy, 48.0, HeadingFusion.recent(driving, nowMs))
        assertEquals(200.0, at(HeadingFusion.MAX_FIX_AGE_MS, SensorAccuracy.HIGH).deg!!, 1e-6)
        assertEquals(HeadingSource.COMPASS, at(HeadingFusion.MAX_FIX_AGE_MS + 1, SensorAccuracy.HIGH).source)
        assertNull(at(HeadingFusion.MAX_FIX_AGE_MS + 1, SensorAccuracy.LOW).deg)
        assertNull(HeadingFusion.recent(null, 0))
    }

    @Test
    fun compassWrapsPastNorth() {
        val h = HeadingFusion.fuse(
            magneticHeadingDeg = 355.0, declinationDeg = 10.0,
            accuracy = SensorAccuracy.HIGH, fieldMagnitudeUT = 50.0,
            gps = null,
        )
        assertEquals(5.0, h.deg!!, 1e-6) // 355 + 10 = 365 → 5
    }

    @Test
    fun stationaryOrPoorGpsNeverClaimsHighGpsBearingAccuracy() {
        val stationaryFallback = HeadingFusion.fuse(
            magneticHeadingDeg = 10.0, declinationDeg = 0.0,
            accuracy = SensorAccuracy.HIGH, fieldMagnitudeUT = 120.0,
            gps = fix(bearing = 95.0, speed = 0.5, accM = 5.0),
        )
        assertEquals(HeadingSource.GPS_BEARING, stationaryFallback.source)
        assertNotEquals(SensorAccuracy.HIGH, stationaryFallback.accuracy)

        val poorGpsMoving = HeadingFusion.fuse(
            magneticHeadingDeg = 10.0, declinationDeg = 0.0,
            accuracy = SensorAccuracy.HIGH, fieldMagnitudeUT = 48.0,
            gps = fix(bearing = 200.0, speed = 15.0, accM = 40.0),
        )
        assertEquals(HeadingSource.COMPASS, poorGpsMoving.source)

        val poorGpsDisturbed = HeadingFusion.fuse(
            magneticHeadingDeg = null, declinationDeg = 0.0,
            accuracy = SensorAccuracy.LOW, fieldMagnitudeUT = 120.0,
            gps = fix(bearing = 200.0, speed = 15.0, accM = 40.0),
        )
        assertEquals(HeadingSource.GPS_BEARING, poorGpsDisturbed.source)
        assertEquals(SensorAccuracy.LOW, poorGpsDisturbed.accuracy)

        val missingCompassStationary = HeadingFusion.fuse(
            magneticHeadingDeg = null, declinationDeg = 0.0,
            accuracy = SensorAccuracy.HIGH, fieldMagnitudeUT = 48.0,
            gps = fix(bearing = 180.0, speed = 0.0, accM = 5.0),
        )
        assertEquals(HeadingSource.GPS_BEARING, missingCompassStationary.source)
        assertNotEquals(SensorAccuracy.HIGH, missingCompassStationary.accuracy)
    }
}
