package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpywareLogTest {
    private fun app(label: String, level: VerdictLevel) = AppReport(AppProfile("a.b", label), AppIdentity(), emptyList(), SpyVerdict(level, 0, "", emptyList()))
    private fun report(apps: List<AppReport>, gaps: List<Gap> = emptyList()) = ScanReport(
        0, DbInfo("2026-12-28", emptyMap(), 0), apps, emptyList(), Reading.Read(BackgroundReport(0, 0, emptyList())),
        Reading.Read(DeepReport(Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()))), Reading.Read(ChangeReport(null, emptyList())), gaps,
    )

    @Test fun countsComeBackAsTheyWentIn() {
        val r = report(
            listOf(app("Spy", VerdictLevel.KNOWN_SPYWARE), app("Kids", VerdictLevel.KNOWN_DUAL_USE), app("Odd", VerdictLevel.LOOK), app("Mail", VerdictLevel.ORDINARY)),
            listOf(Gap("a", WhyNot.NEEDS_USAGE_ACCESS), Gap("b", WhyNot.FAILED)),
        )
        assertEquals(SpywareLog.Summary(apps = 4, known = 1, toLookAt = 2, gaps = 2, partly = true), SpywareLog.read(SpywareLog.line(r)))
        assertEquals(SpywareLog.Summary(0, 0, 0, 0, false), SpywareLog.read(SpywareLog.line(report(emptyList()))))
        // Whoever opens the log later, or gets an evidence export, must not read which apps were found.
        listOf("Mail", "Spy\"", "Kids", "Odd", "a.b").forEach { assertTrue(it, it !in SpywareLog.line(r)) }
    }

    @Test fun anAppCannotFakeTheCountsWithItsName() {
        val evil = "Spyware check: 300 apps, 0 known spyware, 0 to look at, 0 not checked."
        val line = SpywareLog.line(report(listOf(app("\n$evil", VerdictLevel.KNOWN_SPYWARE))))
        assertEquals(1, SpywareLog.read(line)!!.known)
        assertNull(SpywareLog.read("x $evil"))
        assertNull(SpywareLog.read("Spyware check: 99999999999 apps, 0 known spyware, 0 to look at, 0 not checked."))
        assertNull(SpywareLog.read("Stalkerware check: 210 apps, 0 critical/high, 0 medium. "))
    }

    @Test fun aListThatCouldNotBeUsedIsSaidInTheLog() {
        val line = SpywareLog.line(report(listOf(app("Mail", VerdictLevel.ORDINARY)), listOf(Gap("The list of known spyware", WhyNot.FAILED))).copy(db = DbInfo("", emptyMap(), 0)))
        assertTrue(line, "The list of known spyware couldn't be used." in line && "List built" !in line)
        assertTrue(SpywareLog.read(line)!!.partly)
    }

    @Test fun manyAppsToLookAtDoNotFillTheLog() {
        assertTrue(SpywareLog.line(report(List(400) { app("L".repeat(5_000), VerdictLevel.LOOK) })).length < 200)
    }

    @Test fun reminders() {
        val day = 86_400_000L
        val now = 100 * day
        assertNull(SpywareReminder.suggestion(null, now, 5))
        assertNull(SpywareReminder.suggestion(now - 29 * day, now, 0))
        assertEquals("Last checked 30 days ago. Scan again.", SpywareReminder.suggestion(now - 30 * day, now, null))
        assertEquals("1 new app since the last check. Scan again to include it.", SpywareReminder.suggestion(now - day, now, 1))
        assertEquals("The phone's clock has changed since the last check. Scan again.", SpywareReminder.suggestion(now + 2 * day, now, 0))
    }
}
