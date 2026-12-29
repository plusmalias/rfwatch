package com.rfwatch.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarVerdictsTest {

    @Test fun carSweepThatHeardNothingOrLostTheScannerIsNotClean() {
        assertEquals(VerdictTone.WARN, carSweepVerdict(0, 0, 0, 0, scanOk = true).tone)
        assertEquals(VerdictTone.WARN, carSweepVerdict(12, 7, 0, 0, scanOk = false).tone)
        assertEquals(VerdictTone.GOOD, carSweepVerdict(12, 7, 0, 0, scanOk = true).tone)
        assertEquals(VerdictTone.WARN, carSweepVerdict(12, 7, 1, 0, scanOk = true).tone)
        assertEquals(VerdictTone.DANGER, carSweepVerdict(12, 7, 1, 1, scanOk = false).tone)
    }

    @Test fun carSweepThatHeardOnlyWifiIsNotClean() {
        assertEquals(VerdictTone.WARN, carSweepVerdict(5, 0, 0, 0, scanOk = true).tone)
        assertTrue("No Bluetooth" in carSweepVerdict(5, 0, 1, 0, scanOk = true).text)
    }

    @Test fun hubReadsTheLoggedSummaries() {
        assertEquals(VerdictTone.WARN, carHub("Car sweep: 0 signals heard, 0 to check. ", "Mon").tone)
        assertEquals(VerdictTone.GOOD, carHub("Car sweep: 20 signals heard, 0 to check. ", "Mon").tone)
    }
}
