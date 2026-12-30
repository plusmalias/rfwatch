package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RfEnvironmentScorerTest {

    @Test
    fun learnsBaselineThenClassifiesBands() {
        val scorer = RfEnvironmentScorer(learningSamples = 6, historySize = 30)
        var t = 1_000L

        repeat(6) { i ->
            val snap = scorer.update(bleCount = 10, wifiCount = 5, cellSignalDbm = -82, nowMs = t)
            assertEquals(RfEnvState.LEARNING, snap.state)
            assertNull(snap.dropRatio)
            assertEquals(i + 1, snap.sampleCount)
            assertEquals(-82, snap.cellSignalDbm)
            t += 1_000L
        }

        val normal = scorer.update(bleCount = 10, wifiCount = 5, cellSignalDbm = -80, nowMs = t)
        assertEquals(RfEnvState.NORMAL, normal.state)
        assertEquals(10.0, normal.bleBaseline!!, 0.001)
        assertEquals(5.0, normal.wifiBaseline!!, 0.001)
        assertEquals(1.0, normal.dropRatio!!, 0.001)

        // Busy and crowded readings after learning.
        val busy = scorer.update(bleCount = 20, wifiCount = 10, cellSignalDbm = -78, nowMs = t + 1_000L)
        assertEquals(RfEnvState.BUSY, busy.state)

        val crowded = scorer.update(bleCount = 35, wifiCount = 20, cellSignalDbm = -75, nowMs = t + 2_000L)
        assertEquals(RfEnvState.CROWDED, crowded.state)
    }

    @Test
    fun suddenDropTriggeredAfterBaselineWithCalmWording() {
        val scorer = RfEnvironmentScorer(learningSamples = 6, historySize = 30)
        var t = 0L
        repeat(6) {
            scorer.update(bleCount = 12, wifiCount = 8, cellSignalDbm = -85, nowMs = t)
            t += 1_000L
        }

        // Combined baseline = 20; 0.35 * 20 = 7. Dropping to 5 (ratio 0.25) triggers SUDDEN_DROP.
        val drop = scorer.update(bleCount = 3, wifiCount = 2, cellSignalDbm = -95, nowMs = t)
        assertEquals(RfEnvState.SUDDEN_DROP, drop.state)
        assertNotNull(drop.dropRatio)
        assertEquals(0.25, drop.dropRatio!!, 0.001)
        assertEquals(
            "Sharp drop in nearby signals — could be shielding, walking away, or interference",
            drop.summary,
        )
    }

    @Test
    fun suddenDropNotTriggeredWhenBaselineBelowFiveOrDuringLearning() {
        val scorer = RfEnvironmentScorer(learningSamples = 6, historySize = 30)
        var t = 0L
        // Even zero during learning must stay LEARNING.
        repeat(6) {
            val s = scorer.update(bleCount = 2, wifiCount = 2, cellSignalDbm = null, nowMs = t)
            assertEquals(RfEnvState.LEARNING, s.state)
            t += 1_000L
        }
        // Combined baseline = 4 (< 5), drop to 0 should be QUIET, not SUDDEN_DROP.
        val quiet = scorer.update(bleCount = 0, wifiCount = 0, cellSignalDbm = null, nowMs = t)
        assertEquals(RfEnvState.QUIET, quiet.state)
    }

    @Test
    fun medianBaselineResistsSingleOutlier() {
        val scorer = RfEnvironmentScorer(learningSamples = 6, historySize = 10)
        var t = 0L
        repeat(5) {
            scorer.update(bleCount = 10, wifiCount = 5, cellSignalDbm = -80, nowMs = t)
            t += 1_000L
        }
        // One huge outlier spike during learning should not skew the median baseline.
        scorer.update(bleCount = 200, wifiCount = 150, cellSignalDbm = Int.MAX_VALUE, nowMs = t)
        t += 1_000L

        val after = scorer.update(bleCount = 10, wifiCount = 5, cellSignalDbm = Int.MAX_VALUE, nowMs = t)
        assertEquals(RfEnvState.NORMAL, after.state)
        assertEquals(10.0, after.bleBaseline!!, 0.001)
        assertEquals(5.0, after.wifiBaseline!!, 0.001)
        assertNull(after.cellSignalDbm)
    }

    @Test
    fun negativeCountsAreClampedToZero() {
        val scorer = RfEnvironmentScorer(learningSamples = 2, historySize = 10)
        val snap = scorer.update(bleCount = -4, wifiCount = -2, cellSignalDbm = -88, nowMs = 500L)
        assertEquals(0, snap.bleCount)
        assertEquals(0, snap.wifiCount)
        assertEquals(500L, snap.updatedAtMs)
    }

    private fun learned(ble: Int = 20, wifi: Int = 12) = RfEnvironmentScorer(learningSamples = 6, historySize = 60).also { d ->
        repeat(6) { d.update(ble, wifi, -90, it * 10_000L, still = true) }
    }

    @Test
    fun walkingAwayIsNeverALastingDrop() {
        val d = learned()
        assertTrue((6..60).none { d.update(2, 1, -90, it * 10_000L, still = false).dropLasting })
    }

    @Test
    fun dropWhileThePhoneStaysPutLastsAfterHalfAMinute() {
        val d = learned()
        val lasting = (6..12).map { d.update(2, 1, -90, it * 10_000L, still = true).dropLasting }
        assertEquals(listOf(false, false, false, true, true, true, true), lasting)
        assertEquals("moving off ends it", false, d.update(2, 1, -90, 130_000L, still = false).dropLasting)
    }

    @Test
    fun aRefusedScanIsNotSilenceAndIsNotLearned() {
        val d = learned()
        val a = d.update(20, null, -90, 70_000L, still = true)
        assertEquals(RfEnvState.NOT_MEASURED, a.state)
        repeat(100) { d.update(null, null, null, 80_000L + it * 10_000L, still = true) }
        assertEquals(RfEnvState.BUSY, d.update(20, 12, -90, 2_000_000L, still = true).state)
        assertEquals(20.0, d.update(20, 12, -90, 2_010_000L, still = true).bleBaseline!!, 0.001)
    }

    @Test
    fun aCrowdLeavingWhileWifiStaysIsNotADrop() {
        val d = learned(ble = 60, wifi = 6)
        assertTrue(d.update(5, 6, -90, 70_000L, still = true).state != RfEnvState.SUDDEN_DROP)
    }

    @Test
    fun noTowerInUseIsNotTheSameAsNotMeasured() {
        val d = RfEnvironmentScorer()
        assertEquals(false, d.update(5, 5, null, 0L).cellMeasured)
        assertEquals(true, d.update(5, 5, null, 10_000L, cellMeasured = true).cellMeasured)
        assertEquals(true, d.update(5, null, -90, 20_000L).cellMeasured)
    }
}
