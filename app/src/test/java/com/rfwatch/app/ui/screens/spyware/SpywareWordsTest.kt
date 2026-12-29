package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.*
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal val zone: ZoneId = ZoneId.of("Australia/Sydney")
internal fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 12, year: Int = 2026) =
    ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()
internal val NOW = at(29, 14, 0) // a Tuesday
internal val times = Times(NOW, zone, locale = Locale.ENGLISH)

internal fun app(
    pkg: String, level: VerdictLevel = VerdictLevel.ORDINARY, category: ThreatCategory? = null, strength: MatchStrength = MatchStrength.STRONG,
    label: String = pkg.substringAfterLast('.'), score: Int = 0, profile: (AppProfile) -> AppProfile = { it },
) = AppReport(
    profile(AppProfile(pkg, label)), AppIdentity(),
    if (category == null) emptyList() else listOf(IndicatorMatch(if (strength == MatchStrength.WEAK) IndicatorKind.PACKAGE else IndicatorKind.CERT_SHA1, "AA", FamilyInfo("ExampleSpy", category), strength)),
    SpyVerdict(level, score, "Reads the screen", emptyList()),
)

internal fun report(vararg apps: AppReport, gaps: List<Gap> = emptyList(), health: List<HealthCheck> = emptyList(), atMs: Long = NOW - 5 * 60_000,
    background: Reading<BackgroundReport> = Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS), deep: Reading<DeepReport> = Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN),
    changes: Reading<ChangeReport> = Reading.Read(ChangeReport(null, emptyList())),
) = ScanReport(atMs, DbInfo("2026-12-20", mapOf(com.rfwatch.core.cs.spy.IndicatorKind.PACKAGE to 1), 1), apps.toList(), health, background, deep, changes, gaps)

internal fun view(r: ScanReport, mine: Set<String> = emptySet()) = ReportView(r, mine, NOW)

class SpywareWordsTest {
    private val folder = listOf("src/main/java", "app/src/main/java").map { File(it, "com/rfwatch/app/ui/screens/spyware") }.first { it.isDirectory }

    /** Text between quotes, without comments and imports. A `${"$"}{…}` with quotes inside is cut into pieces, each still checked. */
    private fun literals(file: File): List<String> {
        val code = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines()
            .filterNot { it.startsWith("import ") }.joinToString("\n") { it.replace(Regex("(^|\\s)//.*"), "") }
        return Regex("\"((?:\\\\.|[^\"\\\\])*)\"").findAll(code).map { it.groupValues[1] }.toList()
    }

    @Test fun `no sentence promises too much or frightens`() {
        val banned = Regex("\\b(clean(ed|er)?|safe(ly|ty)?|protected|all clear|infected|infection|hacked|threats?)\\b", RegexOption.IGNORE_CASE)
        val words = literals(File(folder, "SpywareWords.kt"))
        assertTrue(words.size > 300, "the words weren't found: ${words.size}")
        assertEquals(emptyList(), words.filter { banned.containsMatchIn(it) })
        assertEquals(emptyList(), words.filter { '!' in it || '—' in it || '✓' in it })
        // Only the advice about what to do may say it.
        assertTrue(words.filter { it.contains("danger", ignoreCase = true) }.all { "get advice first" in it })
    }

    @Test fun `rounded-up minutes say up to, and a use still going says so`() {
        val day = LocalDate.of(2026, 12, 29)
        fun mic(ms: Long, running: Boolean = false) = SpywareWords.use(SensorUse("a.b", SensorKind.MICROPHONE, at(29, 3, 12), ms, UseState.BACKGROUND, running), day, times)
        assertTrue(" for up to 1 min, in the background." in mic(60_000), mic(60_000))
        assertTrue(" for 3 h" in mic(10_800_500), mic(10_800_500))
        assertTrue(mic(300_500, running = true).endsWith("Still in use when this phone was scanned."))
        assertTrue("last used" in SpywareWords.sensorPeriod(null, times))
    }

    @Test fun `every sentence is in SpywareWords, so the check above sees all of them`() {
        val sentence = Regex("[A-Za-z']{2,} [A-Za-z']")
        folder.listFiles()!!.filter { it.name != "SpywareWords.kt" }.forEach { f ->
            assertEquals(emptyList(), literals(f).filter { sentence.containsMatchIn(it) }, f.name)
        }
    }

    private fun words(r: ScanReport, mine: Set<String> = emptySet()) = SpywareWords.result(view(r, mine), times)

    @Test fun `known spyware is counted and named as such`() {
        val r = words(report(app("a.spy", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STALKERWARE), app("b.ok")))
        assertEquals("1 known spyware app", r.heading)
        assertEquals(listOf("2 apps checked · 5 min ago"), r.lines)
        assertEquals("2 known spyware apps", words(report(app("a", VerdictLevel.KNOWN_SPYWARE), app("b", VerdictLevel.KNOWN_SPYWARE))).heading)
    }

    @Test fun `nothing known still says it can miss some`() {
        val r = words(report(app("b.ok")))
        assertEquals("No known spyware found", r.heading)
        assertTrue("New or hidden spyware can be missed." in r.lines)
        assertTrue("1 app to look at." in words(report(app("b", VerdictLevel.LOOK))).lines)
    }

    @Test fun `a list that would not open is never nothing found`() {
        val r = report(app("a")).copy(db = DbInfo("", emptyMap(), 0), gaps = listOf(Gap("The list of known spyware", WhyNot.FAILED)))
        val w = words(r)
        assertEquals("Only partly checked", w.heading)
        assertTrue("couldn't be opened" in w.lines.first(), w.lines.first())
    }

    @Test fun `a failure is never a good result`() {
        val failed = Gap("App files", WhyNot.FAILED, listOf("a", "b"))
        val r = words(report(app("a"), app("b"), app("c"), gaps = listOf(failed, Gap("Records", WhyNot.TIMED_OUT, listOf("b")))))
        assertEquals("Only partly checked", r.heading)
        assertTrue("2 of 3 apps couldn't be fully checked." in r.lines, r.lines.toString())
        // A finding still comes first.
        assertEquals("1 known spyware app", words(report(app("a", VerdictLevel.KNOWN_SPYWARE), gaps = listOf(failed))).heading)
        assertEquals("No result", words(report()).heading)
        // Something Android never tells anyone doesn't spoil the result.
        assertEquals("No known spyware found", words(report(app("a"), gaps = listOf(Gap("x", WhyNot.ANDROID_HIDES_IT)))).heading)
    }

    @Test fun `an old result says when it was`() {
        val r = words(report(app("a"), atMs = at(12, 9)))
        assertEquals("Last checked 12 December", r.heading)
        assertEquals("1 known spyware app", words(report(app("a", VerdictLevel.KNOWN_SPYWARE), atMs = at(12, 9))).heading)
    }

    @Test fun `result cards have three lines at most`() {
        val gap = Gap("App files", WhyNot.FAILED, listOf("a"))
        listOf(VerdictLevel.LOOK, VerdictLevel.ORDINARY, VerdictLevel.KNOWN_SPYWARE).forEach { l ->
            listOf(emptyList(), listOf(gap)).forEach { g -> listOf(NOW, at(1, 1)).forEach { t ->
                assertTrue(words(report(app("a", l), gaps = g, atMs = t)).lines.size <= 3)
            } }
        }
    }

    @Test fun `days and times read naturally`() {
        assertEquals("just now", times.ago(NOW - 5_000))
        assertEquals("3 h ago", times.ago(NOW - 3 * 3_600_000 - 9))
        assertEquals("yesterday", times.ago(at(28, 9)))
        assertEquals("Sunday", times.ago(at(27, 9)))
        assertEquals("12 December", times.ago(at(12, 9)))
        assertEquals("12 December 2025", times.day(LocalDate.of(2025, 12, 12)))
        // The clock was moved back since: never "just now".
        assertFalse(times.ago(NOW + 86_400_000 * 3).contains("ago") || times.ago(NOW + 86_400_000 * 3) == "just now")
        assertEquals("21:41", Times(NOW, zone, h24 = true, locale = Locale.ENGLISH).hour(at(28, 21, 41)))
    }

    private fun run(start: Long?, end: Long?, known: Boolean = true, off: Long = 0, types: Set<String> = emptySet()) =
        SpywareWords.run(ServiceRun("a", null, start, end, known, off, types), LocalDate.of(2026, 12, 28), times)

    @Test fun `runs say only what was recorded`() {
        assertEquals("2:10 PM to 3:20 PM. Screen off for 1 h 5 min. Allowed to use the mic, location.",
            run(at(28, 14, 10), at(28, 15, 20), off = 65 * 60_000, types = setOf("microphone", "location")).replace("pm", "PM"))
        assertEquals("Started 9:41 PM. No stop recorded, so it may still be running.", run(at(28, 21, 41), null).replace("pm", "PM"))
        // Over midnight the end names its day.
        assertEquals("9:41 PM to today, 6:02 AM.", run(at(28, 21, 41), at(29, 6, 2)).replace("pm", "PM").replace("am", "AM"))
        assertTrue(run(null, at(28, 6)).startsWith("Already running when the records begin."))
        assertTrue("wasn't recorded" in run(at(28, 1), at(28, 6), known = false))
        // The end is a restart, not a stop that was recorded.
        val untilRestart = run(null, at(28, 6), known = false, off = 9 * 3_600_000L)
        assertTrue("The end wasn't recorded, last seen" in untilRestart && "Stopped" !in untilRestart, untilRestart)
        assertTrue(untilRestart.endsWith("Screen off for up to 9 h."), untilRestart)
    }

    @Test fun `a run whose start the clock hid is not called already running`() {
        val r = ServiceRun("a", null, null, at(28, 6), true, 0, startUnclear = true)
        assertEquals("The phone's clock was changed, so we don't know when it started. Stopped 6:00 AM.", SpywareWords.run(r, LocalDate.of(2026, 12, 28), times).replace("am", "AM"))
        assertTrue("No stop recorded" in SpywareWords.run(r.copy(endMs = null, endKnown = false), null, times))
    }

    @Test fun `a new app is dated by when we saw it, not as if it was put there that day`() {
        assertTrue(SpywareWords.change(AppChange("a", "A", ChangeType.INSTALLED, null, "from a file", ChangeLevel.LISTED, NOW), times).startsWith("First seen "))
    }

    @Test fun `an app whose icon vanished comes before a pile of ordinary changes`() {
        fun c(t: ChangeType, l: ChangeLevel) = AppChange("a", "A", t, null, null, l, NOW)
        val groups = changeGroups(List(90) { c(ChangeType.POWER_ON, ChangeLevel.LISTED) } + c(ChangeType.REMOVED, ChangeLevel.LISTED) + c(ChangeType.POWER_OFF, ChangeLevel.LISTED) + c(ChangeType.ICON_GONE, ChangeLevel.LOOK_NOW))
        assertEquals(ChangeType.ICON_GONE, groups.first().second.first().type)
        assertEquals(listOf("New apps", "New powers"), changeGroups(listOf(c(ChangeType.POWER_ON, ChangeLevel.LISTED), c(ChangeType.INSTALLED, ChangeLevel.LISTED))).map { it.first })
    }

    @Test fun `what an app can do counts only what is on`() {
        val a = AppProfile("a", "A", granted = setOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_BACKGROUND_LOCATION"),
            requested = setOf("android.permission.CAMERA"), powers = Power.entries.associateWith { PowerState.OFF } + mapOf(Power.OVERLAY to PowerState.AVAILABLE, Power.VPN to PowerState.UNKNOWN, Power.NOTIFICATIONS to PowerState.ON))
        assertEquals(listOf("Read notifications", "See your location, even in the background"), SpywareWords.canDo(a))
        assertEquals(listOf("Draw over apps"), SpywareWords.offNow(a))
        assertEquals(listOf("Carry your internet traffic"), SpywareWords.powersNotRead(a))
        assertEquals(listOf("Use Accessibility"), SpywareWords.canDo(AppProfile("a", "A", powers = mapOf(Power.ACCESSIBILITY to PowerState.ON))))
    }

    @Test fun `an app we couldn't read all of is not said to have nothing on`() {
        val read = AppProfile("a", "A", powers = Power.entries.associateWith { PowerState.OFF })
        assertEquals(SpywareWords.CAN_DO_NOTHING, SpywareWords.canDoNothing(read, listOf(Gap("Files", WhyNot.FAILED, listOf("b")), Gap("Runs", WhyNot.NEEDS_USAGE_ACCESS))))
        assertEquals(SpywareWords.CAN_DO_NOT_READ, SpywareWords.canDoNothing(read, listOf(Gap("Permissions", WhyNot.FAILED, listOf("a")))))
        assertEquals(SpywareWords.CAN_DO_NOT_READ, SpywareWords.canDoNothing(read.copy(powers = read.powers + (Power.OVERLAY to PowerState.UNKNOWN)), emptyList()))
    }

    @Test fun `a shared name is never called spyware`() {
        val r = app("a", VerdictLevel.LOOK, ThreatCategory.STALKERWARE, MatchStrength.WEAK).let { it.copy(matches = it.matches.map { m -> m.copy(kind = IndicatorKind.PACKAGE) }) }
        assertTrue("honest apps can use that name too" in SpywareWords.whatItIs(r)!!)
        assertFalse(SpywareWords.rowNote(r)!!.startsWith("Known"))
        // A sample key that anyone can sign with isn't the name of anything.
        val key = r.copy(matches = r.matches.map { m -> m.copy(kind = IndicatorKind.CERT_SHA1, family = m.family.copy(name = "Shared or public signing key", category = ThreatCategory.OTHER)) })
        assertEquals(null, SpywareWords.whatItIs(key))
    }

    @Test fun `apps sold openly are described as what they are`() {
        fun known(level: VerdictLevel, family: String, headline: String, what: String? = null) = app("a", level, ThreatCategory.TRACKING, MatchStrength.WEAK).let {
            it.copy(identity = AppIdentity(what), matches = listOf(it.matches[0].copy(kind = IndicatorKind.PACKAGE, family = FamilyInfo(family, ThreatCategory.TRACKING))), verdict = it.verdict.copy(headline = headline))
        }
        val life = known(VerdictLevel.KNOWN_DUAL_USE, "Life360", "Location tracking app")
        assertTrue(SpywareWords.whatItIs(life)!!.startsWith("This is Life360. "))
        // The list names some apps by kind only. A call recorder doesn't follow anyone's location.
        val recorder = known(VerdictLevel.KNOWN_DUAL_USE, "Call recorder apps", "On a list of call recorder apps")
        assertEquals("On a list of call recorder apps", SpywareWords.rowNote(recorder))
        assertEquals("Its name is on a list of call recorder apps.", SpywareWords.whatItIs(recorder))
        assertEquals("Records calls.", SpywareWords.whatItIs(known(VerdictLevel.KNOWN_DUAL_USE, "Call recorder apps", "x", "Records calls.")))
    }

    @Test fun `a shared name says nothing about an ordinary app`() {
        val r = app("a", VerdictLevel.ORDINARY, ThreatCategory.BANKER, MatchStrength.WEAK).copy(identity = AppIdentity("Sends messages."))
        assertEquals("Sends messages.", SpywareWords.whatItIs(r))
        assertEquals(null, SpywareWords.whatItIs(r.copy(identity = AppIdentity())))
    }

    @Test fun `every kind of thing has words`() {
        ThreatCategory.entries.forEach { c ->
            assertNotNull(SpywareWords.whatItIs(app("a", if (c.honest) VerdictLevel.KNOWN_DUAL_USE else if (c.isUnwanted) VerdictLevel.LOOK else VerdictLevel.KNOWN_SPYWARE, c)))
            assertTrue(SpywareWords.category(c).isNotBlank())
        }
        ChangeType.entries.forEach { c -> assertTrue(SpywareWords.change(AppChange("a", "A", c, null, null, ChangeLevel.LISTED, NOW), times).isNotBlank()) }
        // Weekly totals and hashes stay readable.
        assertEquals("58,214", SpywareWords.number(58214))
        assertEquals("2 h", SpywareWords.duration(2 * 3_600_000L))
    }
}
