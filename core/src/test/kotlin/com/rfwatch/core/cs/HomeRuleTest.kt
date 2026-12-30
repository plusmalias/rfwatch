package com.rfwatch.core.cs

import com.rfwatch.core.cs.HomeRule.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRuleTest {
    private val day = HomeRule.MIN_LEARNING_MS
    private val newTracker = HomeHearing(
        concerning = true, stableWifi = false, mineOrTrusted = false, hitsThisVisit = 6, spanThisVisitMs = 10 * 60_000L,
        rssi = -72, visitsHeard = 0, visits = 3, learningMs = day,
    )

    @Test fun newTrackerThatStaysAlerts() = assertEquals(Decision.ALERT, HomeRule.decide(newTracker))

    @Test fun quietUntilThreeVisitsOverADay() {
        assertEquals(Decision.QUIET, HomeRule.decide(newTracker.copy(visits = 2)))
        assertEquals(Decision.QUIET, HomeRule.decide(newTracker.copy(learningMs = day - 1)))
        assertFalse(HomeRule.learned(5, day - 1))
        assertFalse(HomeRule.learned(0, day * 9))
        assertTrue(HomeRule.learned(3, day))
    }

    @Test fun passingFaintOrOwnDevicesStayQuiet() {
        assertEquals(Decision.QUIET, HomeRule.decide(newTracker.copy(hitsThisVisit = 5)))
        assertEquals(Decision.QUIET, HomeRule.decide(newTracker.copy(spanThisVisitMs = 10 * 60_000L - 1)))
        assertEquals(Decision.QUIET, HomeRule.decide(newTracker.copy(rssi = -73)))
        assertEquals(Decision.QUIET, HomeRule.decide(newTracker.copy(mineOrTrusted = true)))
    }

    @Test fun whatWasThereWhileLearningIsNormal() {
        assertEquals(Decision.QUIET, HomeRule.decide(newTracker.copy(visitsHeard = 1, visits = 5)))
        assertEquals(Decision.ALERT, HomeRule.decide(newTracker.copy(visitsHeard = 1, visits = 6)))
    }

    @Test fun ordinaryDevicesNeverAlertAndWifiNeedsASecondVisit() {
        val plain = newTracker.copy(concerning = false)
        assertEquals(Decision.QUIET, HomeRule.decide(plain))
        assertEquals(Decision.ALERT_IF_SEEN_BEFORE, HomeRule.decide(plain.copy(stableWifi = true)))
        assertEquals(Decision.ALERT, HomeRule.decide(newTracker.copy(stableWifi = true)))
    }

    @Test fun whatThePersonDoesntKnowIsNeverLearnedAgain() {
        val counts = HomeRule.learn(setOf("known", "new", "unknown"), mapOf("known" to 2, "unknown" to 0, "absent" to 4))
        assertEquals(mapOf("known" to 3, "new" to 1), counts)
        for (visits in 3..12) assertEquals(Decision.ALERT, HomeRule.decide(newTracker.copy(visitsHeard = 0, visits = visits)))
    }

    @Test fun whatThePersonDoesntKnowIncludesAnAddressHeardOnlyOnThisVisit() {
        val counts = mapOf("learned" to 1, "said before" to 0, "other" to 4)
        val marked = HomeRule.dontKnow(listOf("learned", "this visit", "said before"), counts)
        assertEquals(mapOf("learned" to 0, "this visit" to 0), marked)
        assertEquals("the visit ends", mapOf("other" to 5), HomeRule.learn(setOf("learned", "this visit", "other"), counts + marked))
    }

    @Test fun tellsWhatMayHaveComeAfterLearning() {
        assertFalse(HomeRule.mayHaveComeLater(1, 3))
        assertTrue(HomeRule.mayHaveComeLater(1, 4))
        assertFalse(HomeRule.mayHaveComeLater(2, 4))
        assertFalse(HomeRule.mayHaveComeLater(10, 10))
    }
}
