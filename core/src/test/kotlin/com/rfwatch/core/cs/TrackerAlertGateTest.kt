package com.rfwatch.core.cs

import kotlin.test.Test
import kotlin.test.assertEquals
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

    /** Feeds one sighting a minute and returns the times that alerted. */
    private fun TrackerAlertGate.feed(id: String, fromMs: Long, minutes: Int): List<Long> =
        (0..minutes).map { fromMs + it * 60_000L }.filter { shouldAlert(id, it, 0.9) }

    @Test
    fun `clock set back does not hold back a new tracker until it catches up`() {
        val start = 100 * HOUR
        val gate = TrackerAlertGate()
        assertEquals(1, gate.feed("a", start, 10).size)

        // Set back a day: another tracker still needs its own five minutes of evidence, then alerts.
        val back = start - 24 * HOUR
        assertEquals(listOf(back + 5 * 60_000L), gate.feed("b", back, 20))
    }

    @Test
    fun `evidence gathered before the clock was set back is not mixed with new times`() {
        val start = 100 * HOUR
        val gate = TrackerAlertGate()
        assertTrue(gate.feed("a", start, 4).isEmpty())
        val back = start - 24 * HOUR
        assertEquals(listOf(back + 5 * 60_000L), gate.feed("a", back, 20))
    }

    @Test
    fun `clock set back repeats a known tracker at most once, then its cooldown holds`() {
        val start = 100 * HOUR
        val gate = TrackerAlertGate()
        assertEquals(1, gate.feed("a", start, 10).size)
        assertEquals(1, gate.feed("a", start - 24 * HOUR, 5 * 60).size)
    }

    @Test
    fun `small clock corrections neither repeat an alert nor lose evidence`() {
        val start = 100 * HOUR
        val gate = TrackerAlertGate()
        assertTrue(gate.feed("a", start, 4).isEmpty())
        assertTrue(gate.shouldAlert("a", start + 5 * 60_000L, 0.9))
        // Corrected back by 45 s, right after the alert.
        assertTrue(gate.feed("a", start + 5 * 60_000L - 45_000L, 5 * 60).isEmpty())

        val other = TrackerAlertGate()
        assertTrue(other.feed("b", start, 4).isEmpty())
        assertFalse(other.shouldAlert("b", start + 4 * 60_000L - 45_000L, 0.9))
        assertTrue(other.shouldAlert("b", start + 5 * 60_000L, 0.9))
    }

    private companion object { const val HOUR = 60 * 60_000L }
}
