package com.rfwatch.core.df

import com.rfwatch.core.geo.LocalFrame
import com.rfwatch.core.model.Band
import com.rfwatch.core.model.GpsFix
import com.rfwatch.core.model.RadioObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sin

class DriveByEstimatorTest {
    private val frame = LocalFrame(-27.47, 153.02)

    private fun obs(east: Double, north: Double, rssi: Int, accM: Double = 5.0, bearing: Double? = null, tMs: Long = 0L): RadioObservation {
        val (lat, lon) = frame.toLatLon(east, north)
        return RadioObservation("d", Band.BLE, rssi, tMs, fix = GpsFix(lat, lon, accM, tMs, bearingDeg = bearing))
    }

    @Test fun coarseFixesOver25mAreRejected() {
        val pts = (0 until 12).map { i ->
            val e = if (i < 6) -100.0 + i * 40.0 else 100.0
            val n = if (i < 6) 0.0 else (i - 5) * 35.0
            val b = if (i < 6) 90.0 else 0.0
            obs(e, n, (-40 - 27 * log10(hypot(e, n).coerceAtLeast(1.0))).toInt(), accM = 30.0, bearing = b, tMs = i * 1000L)
        }
        val est = DriveByEstimator.estimate(pts, null, 20_000L)
        assertEquals(EstimateStatus.INSUFFICIENT, est.status)
    }

    @Test fun singleOutlierSpikeDoesNotFakeSpread() {
        val cluster = (0 until 9).map { i ->
            obs(i * 1.0, (i % 2) * 1.0, -60 - (i % 3), accM = 5.0, bearing = if (i % 2 == 0) 0.0 else 90.0, tMs = i * 1000L)
        }
        val spike = obs(500.0, 500.0, -75, accM = 5.0, bearing = 45.0, tMs = 10_000L)
        val est = DriveByEstimator.estimate(cluster + spike, null, 15_000L)
        assertEquals(EstimateStatus.INSUFFICIENT, est.status)
    }

    @Test fun validLShapedDriveLocatesEmitter() {
        val ex = 20.0; val en = 40.0
        val pts = ArrayList<RadioObservation>()
        for (i in 0 until 8) {
            val e = -120.0 + i * 35.0
            val n = -40.0
            val d = hypot(e - ex, n - en).coerceAtLeast(1.0)
            pts += obs(e, n, (-40 - 27 * log10(d)).toInt(), accM = 5.0, bearing = 90.0, tMs = i * 2000L)
        }
        for (i in 1 until 8) {
            val e = 125.0
            val n = -40.0 + i * 30.0
            val d = hypot(e - ex, n - en).coerceAtLeast(1.0)
            pts += obs(e, n, (-40 - 27 * log10(d)).toInt(), accM = 5.0, bearing = 0.0, tMs = (i + 7) * 2000L)
        }
        val est = DriveByEstimator.estimate(pts, null, 40_000L)
        assertEquals(EstimateStatus.LOCATED, est.status)
        assertTrue(est.lat != null && est.lon != null)
    }

    @Test fun degenerateFallbackFitReturnsInsufficient() {
        // 8 equidistant points on a 120 m circle with identical RSSI: by exact symmetry (x, y) stays at (0, 0),
        // making the P0 and n Jacobian columns collinear (singular covariance → usedFallback = true).
        val pts = (0 until 8).map { i ->
            val ang = i * Math.PI / 4.0
            val e = 120.0 * cos(ang)
            val n = 120.0 * sin(ang)
            val b = (i * 45.0 + 90.0) % 360.0
            obs(e, n, -70, accM = 5.0, bearing = b, tMs = i * 2000L)
        }
        val est = DriveByEstimator.estimate(pts, null, 20_000L)
        assertEquals(EstimateStatus.INSUFFICIENT, est.status)
    }
}
