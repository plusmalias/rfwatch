package com.rfwatch.app.discreet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinGuardTest {
    private val saved = HashMap<String, Long>()
    private var now = 5_000L
    private var boot = 3
    private fun guard() = PinGuard(object : PinTries {
        override fun get(key: String) = saved[key]
        override fun save(values: Map<String, Long>) { saved += values }
    }, { now }, { boot }) // a new one each time: nothing may depend on the app staying open
    private fun type(pin: String) = guard().attempt(pin) { it == "2468" }

    /** Made outside the app. If this fails, everyone with a PIN is locked out by the next update. */
    @Test fun pinsSavedByEarlierVersionsStillMatch() {
        assertEquals(
            "a1435e9d0112f7a9db85b7542f0f1c9f319c212e0e38992e16770771afe0060d",
            Discreet.hash("0123456789abcdef0123456789abcdef", "7391"),
        )
    }

    @Test fun anUpdateWithNothingSavedLetsTheRightPinIn() = assertTrue(type("2468"))

    @Test fun guessingIsSlowedAndTheWaitNeverGrows() {
        repeat(PinGuard.FREE - 1) { assertFalse(type("0000")) }
        assertEquals(0L, guard().waitMs())
        repeat(50) {
            assertFalse(type("0000"))
            assertEquals(PinGuard.WAIT_MS, guard().waitMs())
            now += 40_000
            assertFalse("not even the right one during the wait", type("2468"))
            assertFalse(type("1111"))
            assertEquals("a try during the wait doesn't extend it", 20_000L, guard().waitMs())
            now += 20_000
        }
        assertTrue(type("2468"))
        assertEquals(59, guard().missedBeforeUnlock())
        assertFalse(type("0000"))
        assertEquals("counting starts again", 0L, guard().waitMs())
    }

    @Test fun aRestartStartsTheWaitAgainButNeverAddsToIt() {
        repeat(PinGuard.FREE) { type("0000") }
        for (nowAfter in listOf(1_000L, 9_000_000L)) {
            boot++; now = nowAfter
            assertEquals(PinGuard.WAIT_MS, guard().waitMs())
            now += PinGuard.WAIT_MS
            assertEquals(0L, guard().waitMs())
        }
        assertTrue(type("2468"))
    }

    @Test fun withoutABootCountTheWaitStillEnds() {
        boot = -1; now = 9_000_000L
        repeat(PinGuard.FREE) { type("0000") }
        now = 1_000L
        assertEquals(PinGuard.WAIT_MS, guard().waitMs())
        now += PinGuard.WAIT_MS
        assertTrue(type("2468"))
    }

    @Test fun numbersThatCantBeAPinDontCount() {
        repeat(100) { assertFalse(type("12")); assertFalse(type("1234567890123")) }
        assertEquals(0L, guard().waitMs())
    }

    @Test fun missedTriesAreForgottenAfterTheNextCleanUnlock() {
        type("0000"); type("2468")
        assertEquals(1, guard().missedBeforeUnlock())
        type("2468")
        assertEquals(0, guard().missedBeforeUnlock())
    }

    @Test fun typedDigitsFromAnyKeyboardBecomeTheCalculatorsOwn() {
        assertEquals("1234", pinDigits("١٢٣٤"))
        assertEquals("1234", pinDigits("12-3 4x"))
        assertEquals(12, pinDigits("1".repeat(20)).length)
    }

    @Test fun easyPins() {
        for (p in listOf("1111", "1234", "9876", "000000")) assertTrue(p, isEasyPin(p))
        for (p in listOf("", "111", "2468", "1112", "7391")) assertFalse(p, isEasyPin(p))
    }
}
