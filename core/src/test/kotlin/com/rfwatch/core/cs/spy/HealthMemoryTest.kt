package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.BiometricBefore.KEY_MADE
import com.rfwatch.core.cs.spy.BiometricBefore.NONE_SET_UP
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HealthMemoryTest {
    private fun state(before: BiometricBefore?, enrolled: Boolean, key: TripwireKey) = HealthMemory.biometrics(before, enrolled, key).valueOrNull()

    @Test fun firstScanSaysNothing() {
        assertEquals(Reading.NotRead(WhyNot.FIRST_SCAN), HealthMemory.biometrics(null, true, TripwireKey.MISSING))
        assertEquals(BiometricState.NONE_SET_UP, state(null, false, TripwireKey.MISSING))
    }

    @Test fun laterScans() {
        assertEquals(BiometricState.SAME, state(KEY_MADE, true, TripwireKey.WORKS))
        assertEquals(BiometricState.CHANGED, state(KEY_MADE, true, TripwireKey.DESTROYED))
        assertEquals(BiometricState.CHANGED, state(KEY_MADE, true, TripwireKey.MISSING))
        assertEquals(BiometricState.CHANGED, state(KEY_MADE, false, TripwireKey.DESTROYED))
        // The first finger ever added is as new as a second one.
        assertEquals(BiometricState.CHANGED, state(NONE_SET_UP, true, TripwireKey.MISSING))
        assertEquals(BiometricState.NONE_SET_UP, state(NONE_SET_UP, false, TripwireKey.MISSING))
    }

    @Test fun emptiedKeyStoreIsNotANewFinger() {
        assertEquals(Reading.NotRead(WhyNot.FAILED), HealthMemory.biometrics(KEY_MADE, true, TripwireKey.LOST))
        assertEquals(Reading.NotRead(WhyNot.FAILED), HealthMemory.biometrics(KEY_MADE, false, TripwireKey.LOST))
    }

    @Test fun simsAreOnlyComparedWhenThePhoneHasThemAll() {
        fun s(before: Set<Int>?, now: Set<Int>, settled: Boolean = true) = HealthMemory.sims(before, now, settled)
        assertEquals(SimChange.NOTHING_TO_COMPARE, s(null, setOf(1)))
        assertEquals(SimChange.SAME, s(setOf(1, 2), setOf(2, 1)))
        assertEquals(SimChange.CHANGED, s(setOf(1), setOf(2)))
        assertEquals(SimChange.CHANGED, s(setOf(1), emptySet()))
        // Just after a restart or in flight mode, a SIM that is only missing may still be in the phone.
        assertEquals(SimChange.NOT_READY, s(setOf(1), emptySet(), settled = false))
        assertEquals(SimChange.NOT_READY, s(setOf(1, 2), setOf(1), settled = false))
        assertEquals(SimChange.NOT_READY, s(null, emptySet(), settled = false))
        assertEquals(SimChange.NOT_READY, s(null, setOf(1), settled = false))
        assertEquals(SimChange.SAME, s(setOf(1), setOf(1), settled = false))
        // One the phone has not had before is new at any time.
        assertEquals(SimChange.CHANGED, s(setOf(1), setOf(3), settled = false))
    }

    @Test fun changesAreRepeatedForAWeek() {
        val t = 1_000_000_000_000L
        assertTrue(HealthMemory.stillShown(t, t))
        assertTrue(HealthMemory.stillShown(t, t + HealthMemory.REPEAT_MS - 1))
        assertFalse(HealthMemory.stillShown(t, t + HealthMemory.REPEAT_MS))
        assertTrue(HealthMemory.stillShown(t, t - 5))
        assertFalse(HealthMemory.stillShown(null, t))
    }
}
