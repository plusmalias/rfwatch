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
}
