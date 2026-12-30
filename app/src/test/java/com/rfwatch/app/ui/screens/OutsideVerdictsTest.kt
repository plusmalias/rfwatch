package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.EventEntity
import com.rfwatch.core.cs.GnssAssessment
import com.rfwatch.core.cs.GnssJump
import com.rfwatch.core.cs.GnssLevel
import com.rfwatch.core.cs.RfEnvSnapshot
import com.rfwatch.core.cs.RfEnvState
import com.rfwatch.core.cs.cell.CellAssessment
import com.rfwatch.core.cs.cell.CellFinding
import com.rfwatch.core.cs.cell.CellFindingType
import com.rfwatch.core.cs.cell.CellObservation
import com.rfwatch.core.cs.cell.CellThreatLevel
import com.rfwatch.core.cs.cell.RadioType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutsideVerdictsTest {
    private val now = 1_800_000_000_000L
    private val tower = CellObservation(RadioType.LTE, 1, 1, 10, 100, null, null, -90, true, true, now)

    private fun cell(level: CellThreatLevel, type: CellFindingType? = null, serving: CellObservation? = tower, learning: Boolean = false) =
        CellAssessment(level, 0.0, listOfNotNull(type?.let { CellFinding(it, 0.5, "x") }), "", learning, 30, 20, serving, emptyList(), now)

    private fun gnss(
        level: GnssLevel = GnssLevel.CLEAR, used: Int = 8, mock: Boolean = false, jump: GnssJump? = null, reasons: List<String> = emptyList(),
        compared: Boolean = true,
    ) = GnssAssessment(
        level = level, score = 0.0, totalSats = 12, usedSats = used, constellationCount = 1, constellationNames = listOf("GPS"),
        meanCn0DbHz = 30.0, cn0StdDevDb = 5.0, isMock = mock,
        lastJumpSpeedMps = null, reasons = reasons, updatedAtMs = now, recentJump = jump, positionsCompared = compared,
    )

    private fun env(state: RfEnvState, lasting: Boolean = false) =
        RfEnvSnapshot(state, 3, 2, null, 20.0, 10.0, 0.2, 30, "No fresh Wi-Fi scan", now, dropLasting = lasting)

    @Test fun theTowerCheckIsNeverGreenAndNeverRed() {
        for (level in CellThreatLevel.entries) for (live in listOf(true, false)) for (serving in listOf(tower, null)) for (learning in listOf(true, false)) {
            val a = cell(level, serving = serving, learning = learning)
            for (tone in listOf(cellResult(a, live).tone, cellHub(a, live).tone)) assertTrue("$level", tone == VerdictTone.UNKNOWN || tone == VerdictTone.WARN)
        }
        assertEquals(VerdictTone.UNKNOWN, cellHub(null, false).tone)
    }

    @Test fun towerWordsMatchTheEvidence() {
        assertEquals("Nothing unusual seen", cellResult(cell(CellThreatLevel.NONE), true).title)
        assertTrue(cellHub(cell(CellThreatLevel.NONE), true).text.contains("Can't rule out"))
        assertEquals(VerdictTone.WARN, cellResult(cell(CellThreatLevel.HIGH), true).tone)
        assertEquals("On 2G where 2G was switched off", cellResult(cell(CellThreatLevel.HIGH, CellFindingType.NO_2G_NETWORK), true).title)
        assertEquals(VerdictTone.UNKNOWN, cellResult(cell(CellThreatLevel.LOW, CellFindingType.FALLBACK_2G), true).tone)
        assertEquals("No tower to check", cellResult(cell(CellThreatLevel.NONE, serving = null), true).title)
        assertEquals("Learning the towers here", cellResult(cell(CellThreatLevel.NONE, learning = true), true).title)
        assertEquals("Not checking now", cellResult(cell(CellThreatLevel.NONE), false).title)
        assertTrue(cellHub(cell(CellThreatLevel.NONE), false).text.startsWith("Not checking now"))
    }

    @Test fun the2gStepsFollowTheAndroidVersion() {
        assertTrue(turnOff2gSteps(36).contains("turn on “2G network protection”"))
        assertTrue(turnOff2gSteps(35).contains("turn off “Allow 2G”"))
        assertTrue(turnOff2gSteps(31).contains("turn off “Allow 2G”"))
        assertTrue(turnOff2gSteps(30).contains("no 2G switch"))
    }

    @Test fun gpsIsNeverGreenAndOldReadingsAreNotAResult() {
        assertEquals("Nothing odd seen", gnssResult(gnss(), true).title)
        assertEquals("Not compared yet", gnssResult(gnss(compared = false), true).title)
        assertEquals(VerdictTone.UNKNOWN, gnssResult(gnss(), true).tone)
        assertEquals("Not checking now", gnssResult(gnss(mock = true), false).title)
        assertEquals("No satellite position right now", gnssResult(gnss(GnssLevel.NO_FIX, 0), true).title)
        assertEquals("No satellite position right now", gnssResult(gnss(used = 3), true).title)
        assertEquals(VerdictTone.DANGER, gnssResult(gnss(mock = true), true).tone)
    }

    @Test fun onlyAJumpThatStaysIsPointedOut() {
        val at = now - 60_000
        assertEquals(VerdictTone.WARN, gnssResult(gnss(jump = GnssJump(at, 5_560.0, false)), true).tone)
        assertTrue(gnssResult(gnss(jump = GnssJump(at, 850.0, false)), true).meaning.contains("850 m"))
        assertEquals(VerdictTone.UNKNOWN, gnssResult(gnss(jump = GnssJump(at, 5_560.0, true)), true).tone)
        assertEquals("too soon to tell", VerdictTone.UNKNOWN, gnssResult(gnss(jump = GnssJump(now - 2_000, 5_560.0, false)), true).tone)
    }

    @Test fun onlyALastingDropIsAmber() {
        for (state in RfEnvState.entries) assertEquals("$state", VerdictTone.UNKNOWN, rfEnvResult(env(state), true).tone)
        assertEquals(VerdictTone.WARN, rfEnvResult(env(RfEnvState.SUDDEN_DROP, lasting = true), true).tone)
        assertEquals(VerdictTone.UNKNOWN, rfEnvResult(env(RfEnvState.SUDDEN_DROP, lasting = true), false).tone)
    }

    @Test fun theHubLineLetsTheMostSeriousOneSpeak() {
        assertNull(rfEnvHub(null, null, emptyList(), now))
        assertEquals(VerdictTone.DANGER, rfEnvHub(env(RfEnvState.SUDDEN_DROP, true), gnss(mock = true), emptyList(), now)!!.tone)
        assertEquals(VerdictTone.WARN, rfEnvHub(env(RfEnvState.SUDDEN_DROP, true), gnss(), emptyList(), now)!!.tone)
        val quiet = rfEnvHub(env(RfEnvState.NORMAL), gnss(), emptyList(), now)!!
        assertEquals(VerdictTone.UNKNOWN, quiet.tone)
        assertFalse(quiet.text.contains("GNSS"))
    }

    private fun twin(ageMs: Long) = listOf(EventEntity(kind = "EVIL_TWIN", timestampMs = now - ageMs, deviceId = null, detail = "why"))
    private val dayMs = 24 * 60 * 60_000L

    @Test fun aSavedFakeWifiFindingShowsOnTheHubLineWithItsDate() {
        val when3 = checkWhen(now - 3 * dayMs, now)
        val calm = rfEnvHub(env(RfEnvState.NORMAL), gnss(), twin(3 * dayMs), now)!!
        assertEquals(VerdictTone.WARN, calm.tone); assertEquals("Possible fake Wi-Fi, $when3. Tap for what to do", calm.text)
        val off = rfEnvHub(null, null, twin(3 * dayMs), now)!!
        assertEquals(VerdictTone.WARN, off.tone); assertTrue(off.text, "Not being checked now" in off.text)
        val mock = rfEnvHub(null, gnss(mock = true), twin(3 * dayMs), now)!!
        assertEquals(VerdictTone.DANGER, mock.tone); assertTrue(mock.text, mock.text.startsWith("An app is setting") && "fake Wi-Fi" in mock.text)
        assertEquals("after a week", VerdictTone.UNKNOWN, rfEnvHub(env(RfEnvState.NORMAL), gnss(), twin(8 * dayMs), now)!!.tone)
        assertNull(rfEnvHub(null, null, twin(8 * dayMs), now))
        assertNull("not read yet", rfEnvHub(null, null, null, now))
    }

    @Test fun theFakeWifiCardDoesNotSayNoneBeforeItHasRead() {
        for (live in listOf(true, false)) {
            assertEquals("Reading saved events…", fakeWifiResult(null, live, now).title)
            assertEquals(VerdictTone.WARN, fakeWifiResult(twin(dayMs), live, now).tone)
        }
        assertEquals("No odd copy seen", fakeWifiResult(emptyList(), true, now).title)
        assertEquals("Not checking now", fakeWifiResult(emptyList(), false, now).title)
    }

    @Test fun onlyAFindingThatIsSavedSaysSo() {
        assertTrue(cellSavedNote(cell(CellThreatLevel.HIGH), true)!!.contains("is saved in the event log"))
        assertTrue(cellSavedNote(cell(CellThreatLevel.MEDIUM), true)!!.contains("isn't saved"))
        assertNull(cellSavedNote(cell(CellThreatLevel.HIGH), false))
    }

    @Test fun cameBackIsSaidOnlyWhenItDidAndSoon() {
        fun say(jump: GnssJump) = gnssResult(gnss(jump = jump), true).let { it.title + " " + it.meaning }
        assertTrue(say(GnssJump(now - 60_000, 5_560.0, true, now - 55_000)).contains("came back, as happens near buildings"))
        assertFalse(say(GnssJump(now - 2_000, 5_560.0, false)).contains("came back"))
        val long = say(GnssJump(now - 300_000, 5_560.0, true, now - 60_000))
        assertTrue(long, "4 min" in long && "fake signal" in long && "near buildings" !in long)
        val open = gnssResult(gnss(jump = GnssJump(now - 25 * 60_000, 5_560.0, false)), true)
        assertEquals(VerdictTone.UNKNOWN, open.tone)
        assertTrue(open.meaning, "25 min ago" in open.meaning && "hasn't come back" in open.meaning)
    }
}
