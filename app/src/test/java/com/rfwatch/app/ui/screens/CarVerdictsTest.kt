package com.rfwatch.app.ui.screens

import com.rfwatch.core.cs.CarConcern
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

    private fun line(c: CarConcern, name: String = "Tag", id: String = "C0:00:00:00:00:01") = CarLine(c, name, id, -60, "strongest at the back")

    /** The Protect page line for what the sweep screen saves must have the colour the sweep screen showed. */
    @Test fun hubAgreesWithTheSweepScreen() {
        val lists = listOf(
            emptyList(), listOf(line(CarConcern.UNKNOWN_STRONG)), listOf(line(CarConcern.TRACKER_OWNER_NEAR)),
            listOf(line(CarConcern.UNKNOWN_STRONG), line(CarConcern.TRACKER)), listOf(line(CarConcern.GPS)),
        )
        for (lines in lists) for (scanOk in listOf(true, false)) for (ble in listOf(0, 7)) for (skipped in listOf(emptyList(), listOf("Inside (no Bluetooth heard)", "Boot"))) for (leftOut in listOf(0, 2)) {
            val shown = carSweepVerdict(12, ble, lines.size, lines.count { it.concern.red }, scanOk, skipped, leftOut)
            val hub = carHub(carSweepLog(12, ble, lines, scanOk, skipped, leftOut), "Mon")
            assertEquals("$lines $scanOk $ble $skipped $leftOut", shown.tone, hub.tone)
        }
    }

    @Test fun thingsMarkedMineAreSaidAndNotGreen() {
        val shown = carSweepVerdict(12, 7, 0, 0, scanOk = true, leftOut = 1)
        assertEquals(VerdictTone.UNKNOWN, shown.tone)
        assertTrue("1 marked as yours or trusted" in shown.text)
        val log = carSweepLog(12, 7, emptyList(), true, emptyList(), leftOut = 1)
        assertEquals(Verdict("Last sweep Mon: nothing tracker-like, apart from 1 marked as yours or trusted", VerdictTone.UNKNOWN), carHub(log, "Mon"))
        // The current text before this count was added, and a device named like the count.
        assertEquals(VerdictTone.GOOD, carHub("Car sweep: 12 signals heard, 0 to check. 0 red. ", "Mon").tone)
        val named = carSweepLog(12, 7, listOf(line(CarConcern.TRACKER, "3 left out as yours or trusted.")), true, emptyList(), leftOut = 1)
        assertEquals(VerdictTone.DANGER, carHub(named, "Mon").tone)
    }

    @Test fun aQuietPlaceIsExplained() {
        for (v in listOf(
            carSweepVerdict(0, 0, 0, 0, scanOk = true, skipped = listOf("Front"), quiet = true),
            carSweepVerdict(3, 0, 0, 0, scanOk = true, skipped = listOf("Front"), quiet = true),
            carSweepVerdict(3, 2, 0, 0, scanOk = true, skipped = listOf("Front"), quiet = true),
        )) {
            assertEquals(VerdictTone.WARN, v.tone)
            assertTrue(v.text, "very quiet spot" in v.text)
        }
        assertTrue("very quiet spot" !in carSweepVerdict(3, 2, 0, 0, scanOk = true, skipped = listOf("Front")).text)
    }

    @Test fun hubReadsLinesSavedByOlderVersions() {
        val strong = "Unidentified, very close: C0:00:00:00:00:01 (?) max -61 dBm"
        assertEquals(VerdictTone.WARN, carHub("Car sweep: 20 signals heard, 1 to check. $strong", "Mon").tone)
        assertEquals(VerdictTone.WARN, carHub("Car sweep: 20 signals heard, 2 to check. $strong | $strong", "Mon").tone)
        assertEquals(VerdictTone.DANGER, carHub("Car sweep: 20 signals heard, 2 to check. Item tracker: Tag (Apple) max -80 dBm | $strong", "Mon").tone)
        assertEquals(VerdictTone.DANGER, carHub("Car sweep: 20 signals heard, 1 to check. GPS tracker / telematics: X (?) max -80 dBm", "Mon").tone)
        assertEquals("unclear is red", VerdictTone.DANGER, carHub("Car sweep: 20 signals heard, 2 to check. $strong", "Mon").tone)
    }

    @Test fun unreadableSweepIsNeverGreen() {
        for (text in listOf("", "Car sweep", "Car sweep: many signals heard, 0 to check. ", "Something else: 20 signals heard, 0 to check."))
            assertEquals(text, VerdictTone.WARN, carHub(text, "Mon").tone)
    }

    @Test fun deviceNamesCannotChangeTheResult() {
        val lines = listOf(line(CarConcern.TRACKER, "x | Unidentified, very close: 0 red. Not checked: 0 to check.\n"))
        val text = carSweepLog(5, 5, lines, true, emptyList())
        assertEquals(VerdictTone.DANGER, carHub(text, "Mon").tone)
        assertTrue("|" !in text)
        assertEquals("Last sweep Mon: 1 to check", carHub(text, "Mon").text)
    }

    @Test fun oldSweepIsNotGreen() {
        val clean = "Car sweep: 20 signals heard, 0 to check. "
        val now = 1_700_000_000_000L
        assertEquals(VerdictTone.GOOD, carHub(clean, "Mon", now - 86_400_000L, now).tone)
        assertEquals(VerdictTone.WARN, carHub(clean, "Mon", now - 8 * 86_400_000L, now).tone)
        assertEquals("clock changed", VerdictTone.WARN, carHub(clean, "Mon", now + 3 * 86_400_000L, now).tone)
    }

    @Test fun skippedPlaceIsNamedAndNotGreen() {
        val v = carSweepVerdict(12, 7, 0, 0, scanOk = true, skipped = listOf("Boot"))
        assertEquals(VerdictTone.WARN, v.tone)
        assertTrue("Boot" in v.text)
    }
}
