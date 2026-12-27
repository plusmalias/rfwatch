package com.rfwatch.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The lock screen poses as a calculator, so its sums have to be right. */
class CalculatorTest {
    @Test fun ordinarySums() {
        assertEquals("14", evaluate("2+3×4"))
        assertEquals("0.5", evaluate("50%"))
        assertEquals("0", evaluate(""))
        assertNull(evaluate("5÷0"))
    }

    @Test fun carryingOnFromANegativeResult() {
        val first = evaluate("3−8")!!
        assertEquals("−5", first)
        assertEquals("−3", evaluate("$first+2"))
        assertEquals("−10", evaluate("$first×2"))
    }
}
