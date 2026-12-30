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

    @Test
    fun roughIndoorReadingsThatDisagreeAreNotAJump() {
        val monitor = GnssIntegrityMonitor()
        // Wi-Fi and GPS positions taking turns, 200 m apart, each claiming 35 to 45 m.
        for (i in 0 until 60) {
            val a = monitor.updateFix(fixAt(if (i % 2 == 0) 0.0 else 0.0018, i * 1_000L, accM = if (i % 2 == 0) 35f else 45f))
            assertEquals(GnssLevel.CLEAR, a.level); assertNull(a.recentJump)
        }
    }

    @Test
    fun planeAndTunnelAreNotJumps() {
        val plane = GnssIntegrityMonitor()
        for (i in 0 until 60) assertEquals(GnssLevel.CLEAR, plane.updateFix(fixAt(i * 0.00225, i * 1_000L).copy(speedMps = 250f)).level)
        val tunnel = GnssIntegrityMonitor()
        tunnel.updateFix(fixAt(0.0, 0L))
        assertEquals("nothing heard inside", GnssLevel.NO_FIX, tunnel.snapshot(100_000L).level)
        assertEquals("3.3 km in 2 min", GnssLevel.CLEAR, tunnel.updateFix(fixAt(0.03, 120_000L)).level)
    }

    @Test
    fun aJumpIsRememberedAndMarkedWhenThePositionComesBack() {
        val stays = GnssIntegrityMonitor()
        stays.updateFix(fixAt(0.0, 0L)); stays.updateFix(fixAt(0.05, 2_000L))
        val later = stays.updateFix(fixAt(0.05, 30_000L))
        assertEquals(false, later.recentJump!!.returned); assertEquals(5_560.0, later.recentJump!!.distanceM, 20.0)
        val back = GnssIntegrityMonitor()
        back.updateFix(fixAt(0.0, 0L)); back.updateFix(fixAt(0.05, 2_000L))
        assertEquals(true, back.updateFix(fixAt(0.0, 4_000L)).recentJump!!.returned)
        back.updateFix(fixAt(0.0, 700_000L))
        assertNull(back.snapshot(700_000L).recentJump)
    }

    @Test
    fun anOldPositionIsNotAClearResult() {
        val monitor = GnssIntegrityMonitor()
        monitor.updateFix(fixAt(0.0, 0L))
        assertEquals(GnssLevel.CLEAR, monitor.snapshot(30_000L).level)
        assertEquals(GnssLevel.NO_FIX, monitor.snapshot(61_000L).level)
    }

    @Test
    fun aWifiPositionAtTheRealPlaceDoesNotEndAGpsJump() {
        // 400 ms after a GPS fix, and more than a second after it.
        for (offset in listOf(400L, 0L)) {
            val monitor = GnssIntegrityMonitor()
            monitor.updateFix(fixAt(0.0, 0L).copy(provider = "gps"))
            var last = monitor.snapshot(0L)
            for (s in 2L..60L) {
                if (offset == 0L && s % 10 == 0L) monitor.updateFix(fixAt(0.0, s * 1_000L, accM = 20f).copy(provider = "network"))
                else {
                    last = monitor.updateFix(fixAt(0.05, s * 1_000L).copy(provider = "gps"))
                    if (offset > 0L && s % 10 == 0L) last = monitor.updateFix(fixAt(0.0, s * 1_000L + offset, accM = 20f).copy(provider = "network"))
                }
                assertEquals("still away at $s s", false, last.recentJump!!.returned)
                assertEquals("one jump, not a new one each time", 2_000L, last.recentJump!!.atMs)
            }
            assertEquals(true, monitor.updateFix(fixAt(0.0, 70_000L).copy(provider = "gps")).recentJump!!.returned)
        }
    }

    @Test
    fun aJumpThatNeverCameBackIsNotForgottenAfterTenMinutes() {
        val monitor = GnssIntegrityMonitor()
        monitor.updateFix(fixAt(0.0, 0L)); monitor.updateFix(fixAt(0.05, 2_000L))
        assertEquals(false, monitor.updateFix(fixAt(0.05, 60 * 60_000L)).recentJump!!.returned)
        val back = monitor.updateFix(fixAt(0.0, 90 * 60_000L)).recentJump!!
        assertEquals(90 * 60_000L, back.returnedAtMs)
        assertEquals("kept, not moved, while it stays", back, monitor.updateFix(fixAt(0.0, 95 * 60_000L)).recentJump)
        assertNull(monitor.snapshot(101 * 60_000L).recentJump)
    }

    @Test
    fun wifiPositionsAloneAreNotAComparison() {
        val monitor = GnssIntegrityMonitor()
        for (s in 0L..5L) assertEquals(false, monitor.updateFix(fixAt(0.0, s * 2_000L).copy(provider = "network")).positionsCompared)
        assertEquals("one GPS position", false, monitor.updateFix(fixAt(0.0, 12_000L).copy(provider = "gps")).positionsCompared)
        assertEquals(true, monitor.updateFix(fixAt(0.0, 14_000L).copy(provider = "gps")).positionsCompared)
        assertEquals("GPS stopped, Wi-Fi goes on", false, monitor.updateFix(fixAt(0.0, 10 * 60_000L).copy(provider = "network")).positionsCompared)
    }
}
