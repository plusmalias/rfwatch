package com.rfwatch.core.cs

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackerAlertGateTest {
    @Test
    fun `requires repeated persistent sightings and limits global alert rate`() {
        val gate = TrackerAlertGate()
        assertFalse(gate.shouldAlert("candidate-a", 1_000_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-a", 1_075_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-a", 1_150_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-a", 1_225_000L, 0.9))
        assertTrue(gate.shouldAlert("candidate-a", 1_301_000L, 0.9))

        // Within 30 min global cooldown, a second persistent candidate is suppressed.
        assertFalse(gate.shouldAlert("candidate-b", 1_400_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-b", 1_475_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-b", 1_550_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-b", 1_625_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-b", 1_701_000L, 0.9))

        // After global cooldown expires, a fresh 5-sighting / 5-min persistence window fires.
        assertFalse(gate.shouldAlert("candidate-b", 3_200_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-b", 3_275_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-b", 3_350_000L, 0.9))
        assertFalse(gate.shouldAlert("candidate-b", 3_425_000L, 0.9))
        assertTrue(gate.shouldAlert("candidate-b", 3_501_000L, 0.9))
    }

    @Test
    fun `weak matches and brief sightings do not alert`() {
        val gate = TrackerAlertGate()
        repeat(6) { index ->
            assertFalse(gate.shouldAlert("candidate", 2_000_000L + index * 70_000L, 0.79))
        }
        // Only 4 sightings spanning > 5 min must not alert.
        assertFalse(gate.shouldAlert("four-hits", 2_000_000L, 0.9))
        assertFalse(gate.shouldAlert("four-hits", 2_120_000L, 0.9))
        assertFalse(gate.shouldAlert("four-hits", 2_240_000L, 0.9))
        assertFalse(gate.shouldAlert("four-hits", 2_360_000L, 0.9))

        // 5 sightings spanning < 5 min must not alert.
        assertFalse(gate.shouldAlert("short-span", 2_000_000L, 0.9))
        assertFalse(gate.shouldAlert("short-span", 2_060_000L, 0.9))
        assertFalse(gate.shouldAlert("short-span", 2_120_000L, 0.9))
        assertFalse(gate.shouldAlert("short-span", 2_180_000L, 0.9))
        assertFalse(gate.shouldAlert("short-span", 2_299_000L, 0.9))
    }

    @Test
    fun `suppressing a trusted candidate restarts persistence evidence`() {
        val gate = TrackerAlertGate()
        assertFalse(gate.shouldAlert("own-tag", 1_000_000L, 0.9))
        assertFalse(gate.shouldAlert("own-tag", 1_075_000L, 0.9))
        assertFalse(gate.shouldAlert("own-tag", 1_150_000L, 0.9))
        gate.suppress("own-tag")

        assertFalse(gate.shouldAlert("own-tag", 1_200_000L, 0.9))
        assertFalse(gate.shouldAlert("own-tag", 1_275_000L, 0.9))
        assertFalse(gate.shouldAlert("own-tag", 1_350_000L, 0.9))
        assertFalse(gate.shouldAlert("own-tag", 1_425_000L, 0.9))
        assertTrue(gate.shouldAlert("own-tag", 1_501_000L, 0.9))
    }
}
