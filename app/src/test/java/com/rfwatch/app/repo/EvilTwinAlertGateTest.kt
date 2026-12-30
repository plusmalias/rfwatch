package com.rfwatch.app.repo

import com.rfwatch.app.repo.EvilTwinAlertGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class EvilTwinAlertGateTest {
    private val loud = Decision(log = true, loud = true)
    private val silent = Decision(log = true, loud = false)
    private val rowOnly = Decision(log = false, loud = false)
    private val min = 60_000L

    @Test fun aLostPasswordIsNotHeldBackByAWeakerFinding() {
        val g = EvilTwinAlertGate()
        assertEquals(loud, g.decide("HomeNet", false, 0))
        assertEquals("three minutes later", loud, g.decide("HomeNet", true, 3 * min))
        assertEquals("a second radio of it", rowOnly, g.decide("homenet", true, 3 * min))
        assertEquals("and a weaker one after it", rowOnly, g.decide("HomeNet", false, 4 * min))
        assertEquals(loud, g.decide("HomeNet", true, 9 * min))
        val h = EvilTwinAlertGate()
        h.decide("HomeNet", false, 0)
        assertEquals("seconds later", loud, h.decide("HomeNet", true, 20_000))
    }

    @Test fun anotherNameMomentsLaterIsLoggedSilently() {
        val g = EvilTwinAlertGate()
        assertEquals(loud, g.decide("HomeNet", true, 0))
        assertEquals(silent, g.decide("ChainCafe", true, 10_000))
        assertEquals(loud, g.decide("OfficeNet", true, 2 * min))
        g.reset()
        assertEquals(loud, g.decide("HomeNet", false, 2 * min))
    }
}
