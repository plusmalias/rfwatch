package com.rfwatch.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lock screen poses as a calculator, so its sums have to be right. */
class CalculatorTest {
    @Test fun ordinarySums() {
        assertEquals("14", evaluate("2+3×4"))
        assertEquals("0.5", evaluate("50%"))
        assertEquals("0", evaluate(""))
        assertNull(evaluate("5÷0"))
    }

    @Test fun equalsKeyFitsInSplitScreenAndLandscape() {
        assertTrue(needsCompactKeys(411f, 430f, 1f))
        assertTrue(needsCompactKeys(850f, 380f, 1f))
        assertFalse(needsCompactKeys(411f, 830f, 1f))
        assertFalse(needsCompactKeys(360f, 592f, 1f))
        assertTrue(needsCompactKeys(360f, 592f, 1.5f))
    }

    @Test fun correctingTheLastDigitAfterEqualsKeepsTheRest() {
        fun type(keys: String) = keys.fold(CalcState()) { s, k -> s.press(k.toString()) }
        assertEquals("1235", type("1234=⌫5").raw)
        assertEquals("5", type("1234=5").raw)
        assertEquals("1234+5", type("1234=+5").raw)
        assertEquals("Error", type("5÷0=").display)
        assertEquals("7", type("5÷0=7").raw)
    }

    @Test fun carryingOnFromANegativeResult() {
        val first = evaluate("3−8")!!
        assertEquals("−5", first)
        assertEquals("−3", evaluate("$first+2"))
        assertEquals("−10", evaluate("$first×2"))
    }
}
