package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.LOG_ALERTS
import com.rfwatch.app.data.LOG_EVENTS
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectHubTest {
    private val zone = ZoneId.of("Australia/Brisbane")
    private fun ms(text: String) = ZonedDateTime.parse("$text+10:00").toInstant().toEpochMilli()
    private val now = ms("2026-12-30T08:29:00") // a Wednesday
    private fun at(text: String, nowMs: Long = now, z: ZoneId = zone) = checkWhen(ms(text), nowMs, z, Locale.UK)

    @Test fun recentChecksShowTheWeekdayAndOlderOnesADate() {
        assertEquals("Wed 08:16", at("2026-12-30T08:16:00"))
        assertEquals("Tue 15:16", at("2026-12-29T15:16:00"))
        assertEquals("Thu 00:01", at("2026-12-24T00:01:00"))
        // The same weekday of last week must not look like today, even less than 7 x 24 hours later.
        assertEquals("23 Dec", at("2026-12-23T23:59:00"))
        assertEquals("30 Dec 2025", at("2025-12-30T15:16:00")) // also a Tuesday
        assertEquals("the year counts even when recent months are near", "20 Dec 2026", at("2026-12-20T12:00:00", ms("2027-01-05T12:00:00")))
        assertEquals("Thu 23:00", at("2026-12-31T23:00:00", ms("2027-01-02T12:00:00")))
    }

    @Test fun aTimeAheadOfTheClockIsAFullDateAndOld() {
        assertEquals("30 Dec 2026 15:16", at("2026-12-30T15:16:00"))
        assertEquals("a small step back of the clock is normal", "Wed 08:30", at("2026-12-30T08:30:00"))
        assertTrue(isOldCheck(ms("2026-12-30T15:16:00"), now))
        assertTrue("clock has changed" in oldCheckNote(ms("2026-12-30T15:16:00"), now)!!)
        assertNull(oldCheckNote(ms("2026-12-23T08:29:00"), now))
        assertTrue(oldCheckNote(ms("2026-12-15T08:29:00"), now)!!.startsWith("15 days ago"))
    }

    @Test fun timesFollowThePhonesZone() {
        assertEquals("Tue 05:16", at("2026-12-29T15:16:00", z = ZoneId.of("UTC")))
    }

    private val day = 86_400_000L

    @Test fun anOldCheckIsNeverGreenButAFindingStays() {
        fun line(tone: VerdictTone, age: Long) = savedCheckLine(Verdict("Last check: x", tone), "none", now - age, now)
        assertEquals(CardLine("Last check: x", VerdictTone.GOOD, CardState.NONE), line(VerdictTone.GOOD, day))
        for (age in listOf(8 * day, 400 * day, -day)) {
            assertEquals(VerdictTone.UNKNOWN to CardState.OLD, line(VerdictTone.GOOD, age).let { it.tone to it.state })
            assertEquals(VerdictTone.WARN to CardState.LOOK, line(VerdictTone.WARN, age).let { it.tone to it.state })
            assertEquals(VerdictTone.DANGER to CardState.FOUND, line(VerdictTone.DANGER, age).let { it.tone to it.state })
            assertTrue(line(VerdictTone.DANGER, age).text.endsWith("Check again."))
        }
        assertEquals("Last check: x. 8 days ago, so things may have changed. Check again.", line(VerdictTone.GOOD, 8 * day).text)
    }

    @Test fun aMissingCheckIsNotCheckedEvenIfItsLineIsAmber() {
        assertEquals(CardLine("none", VerdictTone.UNKNOWN, CardState.NOT_CHECKED), savedCheckLine(null, "none", null, now))
        assertEquals(CardState.NOT_CHECKED, savedCheckLine(Verdict("No recent check", VerdictTone.WARN), "none", null, now).state)
        assertEquals(CardState.NOT_CHECKED, spywareLine(stalkerwareHub(null, ""), null, now).state)
    }

    @Test fun theSpywareCardUsesTheSameTimeAsTheOthers() {
        val line = "Stalkerware check: 210 apps, 0 critical/high, 0 medium. "
        val at = ms("2026-12-29T15:16:00")
        assertEquals("Last scan Tue 15:16: no known stalkerware found", stalkerwareHub(line, checkWhen(at, now, zone, Locale.UK), at, now).text)
        val old = ms("2026-12-10T15:16:00")
        val v = stalkerwareHub(line, checkWhen(old, now, zone, Locale.UK), old, now)
        assertEquals("Last checked 10 Dec. Apps may have changed since", v.text)
        assertEquals(CardState.OLD, spywareLine(v, old, now).state)
    }

    @Test fun whatIsNotBeingWatchedNowIsNotChecked() {
        assertEquals(CardLine("x", VerdictTone.UNKNOWN, CardState.NOT_CHECKED), liveLine(Verdict("x", VerdictTone.GOOD), current = false))
        assertEquals(CardState.NONE, liveLine(Verdict("x", VerdictTone.GOOD), current = true).state)
        assertEquals("a finding doesn't go away when monitoring stops", CardState.FOUND, liveLine(Verdict("x", VerdictTone.DANGER), current = false).state)
        val watching = Verdict("Watching", VerdictTone.GOOD)
        assertEquals(VerdictTone.GOOD, homeLine(watching, isSet = true, monitoring = true).tone)
        assertEquals(VerdictTone.UNKNOWN to CardState.NOT_CHECKED, homeLine(watching, isSet = true, monitoring = false).let { it.tone to it.state })
        assertEquals(CardState.NOT_CHECKED, homeLine(Verdict("Not set", VerdictTone.WARN), isSet = false, monitoring = true).state)
    }

    private fun item(dest: HubDest, state: CardState) = HubItem(dest, dest.name, state)

    @Test fun findingsComeBeforeGaps() {
        val items = listOf(item(HubDest.STALKERWARE, CardState.NOT_CHECKED), item(HubDest.CAR, CardState.LOOK), item(HubDest.ROOM, CardState.FOUND), item(HubDest.HOME, CardState.OLD))
        val s = hubSummary(items)
        assertEquals(HubDest.ROOM, s.open?.dest)
        assertEquals(VerdictTone.DANGER, s.tone)
        assertEquals("ROOM. Then: CAR. Also 1 not checked, 1 out of date.", s.text)
        assertEquals(HubDest.CAR, hubSummary(items - items[2]).open?.dest)
        assertEquals("Start with: STALKERWARE", hubSummary(listOf(items[0], items[3])).title)
        assertEquals(HubDest.HOME, hubSummary(listOf(items[3])).open?.dest)
    }

    @Test fun theSummaryNeverGivesTheAllClear() {
        val s = hubSummary(HubDest.entries.map { item(it, CardState.NONE) })
        assertNull(s.open)
        assertTrue("doesn't prove" in s.text)
        for (state in CardState.entries) assertFalse(hubSummary(listOf(item(HubDest.CAR, state))).tone == VerdictTone.GOOD)
    }

    @Test fun theCopiedLogIsValidAndSaysWhenItIsCut() {
        fun event(i: Long) = com.rfwatch.app.data.EventEntity(rowId = i, kind = "CAR_SWEEP", timestampMs = now, detail = "a \"quoted\"\nline")
        val alert = com.rfwatch.app.data.AlertEntity(type = "X\"Y", timestampMs = now, deviceId = null, message = "m")
        fun parsed(n: Int) = kotlinx.serialization.json.Json.parseToJsonElement(logJson((1L..n).map(::event), listOf(alert), now)).toString()
        assertTrue("All alerts and events in the log when this was copied. Devices and sightings are only in a report." in parsed(2))
        assertTrue("Only the newest 500 checks and events are listed" in parsed(LOG_EVENTS))
        assertNull(logLimitNote(LOG_ALERTS - 1, LOG_EVENTS - 1))
        assertEquals("Only the newest 200 alerts and 500 checks and events are listed. A report has everything that is still saved.", logLimitNote(200, 500))
    }

    @Test fun theLogShowsAWholeDate() = assertEquals("Tue 29 Dec 2026, 15:16:00", logTime(ms("2026-12-29T15:16:00"), zone, Locale.UK))

    @Test fun theReportWarningNamesWhatIsPrivate() {
        val all = reportWarnings(oneDevice = false).joinToString(" ")
        for (s in listOf("home", "names you gave", "people near you", "apps on this phone", "isn't locked", "watching this phone")) assertTrue(s, s in all)
        assertFalse("apps on this phone" in reportWarnings(oneDevice = true).joinToString(" "))
    }
}
