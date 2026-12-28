package com.rfwatch.core.cs

import com.rfwatch.core.alerts.AlertPhrasing
import com.rfwatch.core.alerts.AlertType
import com.rfwatch.core.alerts.LawAction
import com.rfwatch.core.alerts.LawEncounterTracker
import com.rfwatch.core.cs.cell.CellFindingType
import com.rfwatch.core.cs.cell.CellObservation
import com.rfwatch.core.cs.cell.RadioType
import com.rfwatch.core.cs.cell.StingrayDetector
import com.rfwatch.core.rules.Threat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Regression tests for the detection / scoring / alert-logic audit fixes. */
class DetectionAuditTest {

    // ---- FollowerScorer ----

    private val stops = listOf(
        Triple(-37.810, 144.960, 0L),
        Triple(-37.820, 144.962, 10 * 60_000L),
        Triple(-37.830, 144.964, 20 * 60_000L),
    )
    private val track = stops.map { UserPoint(it.first, it.second, it.third) }

    @Test
    fun invalidFixesDoNotCountAsDistinctLocations() {
        // Device always heard at one place, plus fixes with no position: must not become "4 places".
        val s = (0 until 4).map { Sighting(-37.810, 144.960, it * 600_000L, -60) } +
            listOf(Sighting(Double.NaN, Double.NaN, 5_000L, -60), Sighting(0.0, 0.0, 6_000L, -60), Sighting(95.0, 10.0, 7_000L, -60))
        val r = FollowerScorer.score("tv", s, track)
        assertEquals(1, r.distinctLocations)
        assertFalse(r.isFollower)
    }

    @Test
    fun nanFixDoesNotHideARealFollower() {
        val s = stops.map { Sighting(it.first, it.second, it.third, -70) } + Sighting(Double.NaN, 1.0, 15 * 60_000L, -70)
        val r = FollowerScorer.score("f", s, track + UserPoint(Double.NaN, Double.NaN, 1L))
        assertTrue("score=${r.score} sep=${r.maxSeparationM} travel=${r.userTravelM}", r.isFollower)
        assertTrue(r.maxSeparationM.isFinite() && r.userTravelM.isFinite())
    }

    @Test
    fun userTravelIsMeasuredInTimeOrder() {
        val sorted = FollowerScorer.score("f", emptyList(), track).userTravelM
        val shuffled = FollowerScorer.score("f", emptyList(), listOf(track[0], track[2], track[1])).userTravelM
        assertEquals(sorted, shuffled, 1e-6)
    }

    // ---- TrackerAlertGate ----

    @Test
    fun clockSteppingBackDoesNotSilenceTrackerAlerts() {
        val g = TrackerAlertGate()
        val future = 10_000_000_000L
        assertFalse(g.shouldAlert("a", future, 0.9))
        assertFalse(g.shouldAlert("a", future + 30_000, 0.9))
        assertTrue(g.shouldAlert("a", future + 61_000, 0.9))
        // Clock corrected back by months: a new tracker must still be able to alert.
        val now = 1_000_000_000L
        assertFalse(g.shouldAlert("b", now, 0.9))
        assertFalse(g.shouldAlert("b", now + 30_000, 0.9))
        assertTrue(g.shouldAlert("b", now + 61_000, 0.9))
    }

    @Test
    fun nanConfidenceNeverAlerts() {
        val g = TrackerAlertGate(minSightings = 1, minPersistenceMs = 0)
        assertFalse(g.shouldAlert("a", 1_000, Double.NaN))
        assertTrue(g.shouldAlert("a", 2_000, 0.9))
    }

    @Test
    fun perDeviceCooldownsArePrunedForRotatingAddresses() {
        val g = TrackerAlertGate(minSightings = 1, minPersistenceMs = 0, globalCooldownMs = 0)
        var t = 1L
        repeat(500) { i -> g.shouldAlert("mac-$i", t, 0.9); t += 60 * 60_000L }
        assertTrue("held ${g.trackedCount()}", g.trackedCount() <= 20)
    }

    // ---- TrackerIdentityLinker ----

    private val tag = TrackerMatch(TrackerType.SAMSUNG_SMARTTAG, TrackerState.SEPARATED, BatteryHint.UNKNOWN, null, 0.9, "x")

    @Test
    fun twoConcurrentTrackersAtSimilarRssiStaySeparate() {
        // A and B are both live for the whole minute, interleaved, at near-identical RSSI.
        val obs = (0 until 12).flatMap { i ->
            listOf(TrackerObservation("A", -60, i * 5_000L, tag), TrackerObservation("B", -61, i * 5_000L + 2_000, tag))
        }
        val ids = TrackerIdentityLinker().link(obs)
        assertEquals(2, ids.size)
        assertEquals(setOf(setOf("A"), setOf("B")), ids.map { it.addresses }.toSet())
    }

    @Test
    fun sameAddressIsNotSplitByAnRssiJump() {
        val obs = listOf(
            TrackerObservation("A", -50, 0, tag),
            TrackerObservation("A", -85, 10_000, tag), // pocketed
            TrackerObservation("A", -52, 20_000, tag),
        )
        val ids = TrackerIdentityLinker().link(obs)
        assertEquals(1, ids.size)
        assertEquals(3, ids[0].observations)
    }

    @Test
    fun rotationStillLinksWhenOldAddressStops() {
        val obs = (0 until 5).map { TrackerObservation("A", -60, it * 10_000L, tag) } +
            (5 until 10).map { TrackerObservation("B", -62, it * 10_000L, tag) }
        val ids = TrackerIdentityLinker().link(obs)
        assertEquals(1, ids.size)
        assertEquals(setOf("A", "B"), ids[0].addresses)
    }

    // ---- Baseline ----

    @Test
    fun baselineStaysBoundedAndAdapts() {
        var b: GeofenceBaseline? = null
        repeat(1_000) { i -> b = Baseline.update(b, "home", setOf("router", "tv", "rand-$i")) }
        val base = b!!
        assertTrue("sessions=${base.sessions}", base.sessions < Baseline.MAX_SESSIONS)
        assertTrue("map size=${base.deviceSessionCounts.size}", base.deviceSessionCounts.size < 40)
        assertEquals(1.0, base.presence("router"), 1e-9)
        // A new housemate's phone becomes "known" within a bounded number of visits.
        var cur = base
        var visits = 0
        while (Baseline.anomalies(cur, setOf("router", "tv", "housemate"), emptySet(), emptySet())
                .any { it.deviceId == "housemate" } && visits < 100) {
            cur = Baseline.update(cur, "home", setOf("router", "tv", "housemate")); visits++
        }
        assertTrue("took $visits visits", visits <= 15)
        cur.deviceSessionCounts.values.forEach { assertTrue(it <= cur.sessions) }
    }

    // ---- UltrasonicDetector ----

    @Test
    fun lowSampleRatesAreReportedNotCrashed() {
        for (rate in intArrayOf(8_000, 16_000, 22_050, 32_000)) {
            val d = UltrasonicDetector(rate)
            assertFalse(d.bandSupported)
            d.feed(FloatArray(20_000) { sin(2 * PI * 1_000 * it / rate).toFloat() })
            val r = d.result()
            assertFalse(r.bandSupported)
            assertTrue(r.tones.isEmpty())
            assertTrue(r.summary(), r.summary().contains("too low"))
        }
        assertTrue(UltrasonicDetector(44_100).bandSupported)
        assertTrue(UltrasonicDetector(48_000).bandSupported)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonPowerOfTwoFftIsRejected() {
        UltrasonicDetector(48_000, fftSize = 3000)
    }

    @Test
    fun steadyToneAt441kHzIsFoundAtTheRightPitch() {
        val rate = 44_100
        val d = UltrasonicDetector(rate)
        val n = rate * 3
        d.feed(FloatArray(n) { (0.1 * sin(2 * PI * 19_000.0 * it / rate) + 0.001 * sin(it * 1.7)).toFloat() })
        val r = d.result()
        val tone = r.tones.firstOrNull()
        assertNotNull(r.summary(), tone)
        assertEquals(19_000.0, tone!!.freqHz, 2 * rate / 4096.0)
        assertEquals(ToneKind.STEADY, tone.kind)
    }

    @Test
    fun feedCountLargerThanBufferIsClamped() {
        val d = UltrasonicDetector(48_000)
        d.feedPcm16(ShortArray(100), 10_000)
        d.feed(FloatArray(100), 10_000)
        assertEquals(0, d.result().frames)
    }

    // ---- BleSpamDetector / EvilTwinDetector ----

    @Test
    fun bleSpamRecoversFromClockStepBack() {
        val d = BleSpamDetector(minDistinctAddresses = 3)
        val t0 = 5_000_000L
        assertNull(d.onPopupAdvert("a", "x", -50, t0))
        assertNull(d.onPopupAdvert("b", "x", -50, t0 + 1))
        assertNotNull(d.onPopupAdvert("c", "x", -50, t0 + 2))
        // Clock steps back an hour: the next burst must still be detected, and not use stale hits.
        val t1 = t0 - 3_600_000L
        assertNull(d.onPopupAdvert("d", "x", -50, t1))
        assertNull(d.onPopupAdvert("e", "x", -50, t1 + 1))
        val det = d.onPopupAdvert("f", "x", -50, t1 + 2)
        assertNotNull(det)
        assertEquals(3, det!!.distinctAddresses)
    }

    @Test
    fun evilTwinMemoryIsBounded() {
        val e = EvilTwinDetector(maxSsids = 100)
        repeat(1_000) { i -> e.observe("net-$i", "00:11:22:33:%02x:%02x".format(i / 256, i % 256), "WPA2", i.toLong()) }
        assertEquals(100, e.ssidCount)
    }

    @Test
    fun evilTwinStillFlagsSecurityDropAfterManyOtherNetworks() {
        val e = EvilTwinDetector(maxSsids = 50)
        e.learn("Home", "00:11:22:33:44:55", "WPA2", 0)
        repeat(30) { i -> e.observe("drive-$i", "00:aa:bb:cc:00:%02x".format(i), "WPA2", 1_000L + i) }
        assertNotNull(e.observe("Home", "66:77:88:99:aa:bb", "Open", 3_600_000))
    }

    // ---- StingrayDetector ----

    private fun cell(radio: RadioType, mnc: Int, cid: Long?, area: Int?, serving: Boolean = true) = CellObservation(
        radio, 505, mnc, area, cid, null, null, -90, serving, serving, 0,
    )

    @Test
    fun sameCellIdOnAnotherRatOrOperatorIsNotAnAreaChange() {
        val d = StingrayDetector(learningScans = 0)
        val nb = cell(RadioType.LTE, 1, 999, 7, serving = false)
        d.analyze(listOf(cell(RadioType.LTE, 1, 1234, 10), nb), 0)
        val other = d.analyze(listOf(cell(RadioType.GSM, 1, 1234, 20), nb), 1_000)
        assertTrue(other.findings.none { it.type == CellFindingType.AREA_INCONSISTENT })
        val otherOp = d.analyze(listOf(cell(RadioType.LTE, 3, 1234, 30), nb), 2_000)
        assertTrue(otherOp.findings.none { it.type == CellFindingType.AREA_INCONSISTENT })
        // A real change on the same RAT + operator is still caught.
        val same = d.analyze(listOf(cell(RadioType.LTE, 1, 1234, 11), nb), 3_000)
        assertTrue(same.findings.any { it.type == CellFindingType.AREA_INCONSISTENT })
    }

    @Test
    fun unavailableSentinelsAreIgnored() {
        val d = StingrayDetector(learningScans = 0)
        val nb = cell(RadioType.LTE, 1, 999, 7, serving = false)
        d.analyze(listOf(cell(RadioType.LTE, 1, Int.MAX_VALUE.toLong(), 10), nb), 0)
        val a = d.analyze(listOf(cell(RadioType.LTE, 1, Int.MAX_VALUE.toLong(), 11), nb), 1_000)
        assertTrue(a.findings.none { it.type == CellFindingType.AREA_INCONSISTENT })
        d.analyze(listOf(cell(RadioType.LTE, 1, 55, Int.MAX_VALUE), nb), 2_000)
        val b = d.analyze(listOf(cell(RadioType.LTE, 1, 55, 12), nb), 3_000)
        assertTrue(b.findings.none { it.type == CellFindingType.AREA_INCONSISTENT })
    }

    @Test
    fun nrCellIdsAboveIntRangeAreStillTracked() {
        val d = StingrayDetector(learningScans = 0)
        val nb = cell(RadioType.NR, 1, 999, 7, serving = false)
        val big = 50_000_000_000L
        d.analyze(listOf(cell(RadioType.NR, 1, big, 10), nb), 0)
        val a = d.analyze(listOf(cell(RadioType.NR, 1, big, 11), nb), 1_000)
        assertTrue(a.findings.any { it.type == CellFindingType.AREA_INCONSISTENT })
    }

    // ---- LawEncounterTracker / AlertPhrasing ----

    @Test
    fun longEncounterDropsSignaturesThatWentQuiet() {
        val t = LawEncounterTracker()
        var now = 0L
        repeat(500) { i ->
            t.onHit("rot-$i", "radio", Threat.NOTABLE, -70, now); now += 30_000
        }
        val snap = t.snapshot()!!
        assertTrue(snap.active)
        assertTrue("held ${snap.signatures.size}", snap.signatures.size <= 6)
    }

    @Test
    fun encounterEndsAfterClockStepsBack() {
        val t = LawEncounterTracker()
        assertEquals(LawAction.ALERT, t.onHit("a", "x", Threat.NOTABLE, -60, 10_000_000))
        assertEquals(LawAction.ENDED, t.tick(1_000))
    }

    @Test
    fun nanBearingIsNotSpokenAsAhead() {
        assertEquals("Drone detected nearby", AlertPhrasing.phrase(AlertType.DRONE_NEARBY, Double.NaN, 0.9))
        assertEquals("ahead", AlertPhrasing.relativeSector(Double.POSITIVE_INFINITY))
        assertEquals("Drone detected nearby, left", AlertPhrasing.phrase(AlertType.DRONE_NEARBY, 270.0, 0.9))
    }
}
