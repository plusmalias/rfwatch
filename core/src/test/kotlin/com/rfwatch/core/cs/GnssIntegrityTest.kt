package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssIntegrityTest {

    @Test
    fun noFixBeforeFirstValidSample() {
        val monitor = GnssIntegrityMonitor()
        val initial = monitor.snapshot(nowMs = 1_000L)
        assertEquals(GnssLevel.NO_FIX, initial.level)
        assertEquals(0.0, initial.score, 0.001)
        assertTrue(initial.reasons.isEmpty())
    }

    @Test
    fun mockLocationFlagRaisesAlert() {
        val monitor = GnssIntegrityMonitor()
        val assessment = monitor.updateFix(
            GnssFixSample(
                lat = 0.0,
                lon = 0.0,
                altitudeM = 10.0,
                speedMps = 0f,
                accuracyM = 5f,
                isMock = true,
                timestampMs = 1_000L,
            ),
        )
        assertEquals(GnssLevel.ALERT, assessment.level)
        assertTrue(assessment.isMock)
        assertTrue(assessment.reasons.any { it.contains("mock", ignoreCase = true) })
    }

    @Test
    fun accurateFastJumpFlagsCheckAndAlertWhileCoarseJumpIsIgnored() {
        val monitor = GnssIntegrityMonitor()
        monitor.updateFix(
            GnssFixSample(lat = 0.0, lon = 0.0, altitudeM = 0.0, speedMps = 0f, accuracyM = 8f, isMock = false, timestampMs = 0L),
        )

        // ~0.002 deg lat ~ 222 m in 1 s => ~222 m/s (CHECK).
        val checkJump = monitor.updateFix(
            GnssFixSample(lat = 0.002, lon = 0.0, altitudeM = 0.0, speedMps = 1f, accuracyM = 8f, isMock = false, timestampMs = 1_000L),
        )
        assertEquals(GnssLevel.CHECK, checkJump.level)
        assertNotNull(checkJump.lastJumpSpeedMps)
        assertTrue(checkJump.lastJumpSpeedMps!! > 200.0)

        // ~0.005 deg lat ~ 556 m in 1 s => ~556 m/s (ALERT).
        val alertJump = monitor.updateFix(
            GnssFixSample(lat = 0.007, lon = 0.0, altitudeM = 0.0, speedMps = 1f, accuracyM = 8f, isMock = false, timestampMs = 2_000L),
        )
        assertEquals(GnssLevel.ALERT, alertJump.level)
        assertTrue(alertJump.lastJumpSpeedMps!! > 300.0)

        // Coarse cell/network jump (accuracy > 50 m) must be ignored.
        val coarseJump = monitor.updateFix(
            GnssFixSample(lat = 0.05, lon = 0.0, altitudeM = null, speedMps = null, accuracyM = 120f, isMock = false, timestampMs = 3_000L),
        )
        assertEquals(GnssLevel.CLEAR, coarseJump.level)
        assertNull(coarseJump.lastJumpSpeedMps)
    }

    @Test
    fun uniformStrongCn0RaisesCheckButIndoorMultipathStaysClear() {
        val monitor = GnssIntegrityMonitor()
        monitor.updateFix(
            GnssFixSample(lat = 0.0, lon = 0.0, altitudeM = 5.0, speedMps = 0f, accuracyM = 10f, isMock = false, timestampMs = 1_000L),
        )

        // Indoor weak / noisy signals must stay CLEAR.
        monitor.updateStatus(
            GnssConstellationSnapshot(
                totalSats = 8,
                usedSats = 4,
                constellationCount = 2,
                constellationNames = listOf("GPS", "Galileo"),
                meanCn0DbHz = 22.0,
                cn0StdDevDb = 6.5,
                timestampMs = 1_500L,
            ),
        )
        assertEquals(GnssLevel.CLEAR, monitor.snapshot(1_500L).level)

        // Many strong indoor-impossible uniform satellites (used >= 6, mean >= 38, stdDev <= 1.2) => CHECK.
        monitor.updateStatus(
            GnssConstellationSnapshot(
                totalSats = 10,
                usedSats = 8,
                constellationCount = 1,
                constellationNames = listOf("GPS"),
                meanCn0DbHz = 41.5,
                cn0StdDevDb = 0.8,
                timestampMs = 2_000L,
            ),
        )
        val uniform = monitor.snapshot(2_000L)
        assertEquals(GnssLevel.CHECK, uniform.level)
        assertTrue(uniform.reasons.any { it.contains("uniform", ignoreCase = true) })
    }

    @Test
    fun ignoresInvalidNanCoordinates() {
        val monitor = GnssIntegrityMonitor()
        val invalid = monitor.updateFix(
            GnssFixSample(
                lat = Double.NaN,
                lon = 0.0,
                altitudeM = null,
                speedMps = null,
                accuracyM = 5f,
                isMock = false,
                timestampMs = 1_000L,
            ),
        )
        assertEquals(GnssLevel.NO_FIX, invalid.level)
    }

    private fun fixAt(lat: Double, tMs: Long, accM: Float = 8f) =
        GnssFixSample(lat = lat, lon = 0.0, altitudeM = 0.0, speedMps = 1f, accuracyM = accM, isMock = false, timestampMs = tMs)

    @Test
    fun jumpIsStillSeenWhenACoarseFixArrivesInBetween() {
        val monitor = GnssIntegrityMonitor()
        monitor.updateFix(fixAt(0.0, 0L))
        assertEquals(GnssLevel.CLEAR, monitor.updateFix(fixAt(0.01, 2_000L, accM = 400f)).level)
        // 5.6 km in 4 s between the two accurate fixes.
        assertEquals(GnssLevel.ALERT, monitor.updateFix(fixAt(0.05, 4_000L)).level)
    }

    @Test
    fun jumpIsStillSeenWhenFixesArriveFasterThanOncePerSecond() {
        val monitor = GnssIntegrityMonitor()
        monitor.updateFix(fixAt(0.0, 0L))
        monitor.updateFix(fixAt(0.0, 500L))
        assertEquals(GnssLevel.ALERT, monitor.updateFix(fixAt(0.05, 1_000L)).level)
    }

    @Test
    fun normalDrivingWithCoarseAndFastFixesStaysClear() {
        val monitor = GnssIntegrityMonitor()
        // ~33 m/s with a fix every 500 ms, every fourth one coarse and 300 m off.
        for (i in 0 until 40) {
            val lat = i * 0.00015
            val a = if (i % 4 == 3) monitor.updateFix(fixAt(lat + 0.0027, i * 500L, accM = 300f)) else monitor.updateFix(fixAt(lat, i * 500L))
            assertEquals("fix $i", GnssLevel.CLEAR, a.level)
        }
        // A clock step backwards restarts the comparison instead of blocking it.
        monitor.updateFix(fixAt(0.0, 1_000L))
        assertEquals(GnssLevel.ALERT, monitor.updateFix(fixAt(0.05, 3_000L)).level)
    }
}
