package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.*
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpywareUiTest {
    private val spy = app("z.spy", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STALKERWARE)
    private val remote = app("b.remote", VerdictLevel.KNOWN_DUAL_USE, ThreatCategory.REMOTE_ACCESS, score = 20)
    private val odd = app("c.odd", VerdictLevel.LOOK, score = 60)
    private val plain = app("a.plain")

    @Test fun `known first, then by score, then by name`() {
        assertEquals(listOf("z.spy", "c.odd", "b.remote", "a.plain"), view(report(plain, remote, odd, spy)).rows.map { it.packageName })
    }

    @Test fun `only known spyware is red`() {
        VerdictLevel.entries.forEach { l -> assertEquals(l == VerdictLevel.KNOWN_SPYWARE, app("a", l, ThreatCategory.PARENTAL).tone == Tone.KNOWN) }
        assertEquals(ResultKind.LOOK, view(report(odd)).kind)
    }

    @Test fun `known spyware can never be marked as mine`() {
        val v = view(report(spy, remote, plain), mine = setOf("z.spy", "b.remote", "a.plain"))
        assertEquals(listOf("z.spy"), v.known.map { it.packageName })
        assertEquals(listOf("b.remote"), v.marked.map { it.packageName })
        assertTrue(v.toLookAt.isEmpty())
        // Even where the verdict is softer than the match.
        assertFalse(app("a", VerdictLevel.LOOK, ThreatCategory.STALKERWARE).canBeMine)
    }

    @Test fun `advice is careful wherever a person could have put it there`() {
        assertEquals("Don't remove it yet", PlainAdvice.forApp(app("a", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.RAT))!!.heading)
        assertEquals("Don't remove it yet", PlainAdvice.forApp(app("a", VerdictLevel.KNOWN_SPYWARE))!!.heading)
        assertEquals("Remove this app", PlainAdvice.forApp(app("a", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.BANKER))!!.heading)
        assertNull(PlainAdvice.forApp(remote))
        // Several findings: the most careful advice wins.
        val banker = app("d", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.BANKER)
        assertEquals("Don't remove it yet", PlainAdvice.forReport(report(banker, spy))!!.heading)
        assertEquals("Keep this phone as it is", PlainAdvice.forReport(report(banker, spy, app("e", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STATE)))!!.heading)
    }

    @Test fun `the match that decided the verdict is the one named`() {
        val both = app("a", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.ADWARE).let { it.copy(matches = it.matches + it.matches[0].copy(family = FamilyInfo("Spy", ThreatCategory.STALKERWARE))) }
        assertEquals("Spy", both.mainMatch?.family?.name)
        assertEquals("Known spyware", SpywareWords.rowNote(both))
    }

    @Test fun `couldn't check is counted once`() {
        val v = view(report(plain, gaps = listOf(Gap("Bootloader", WhyNot.ANDROID_HIDES_IT)), health = listOf(
            HealthCheck("boot", "Bootloader", HealthState.COULD_NOT_CHECK, "", ""),
            HealthCheck("sim", "SIM", HealthState.COULD_NOT_CHECK, "", "", WhyNot.NEEDS_PERMISSION),
            HealthCheck("lock", "Screen lock", HealthState.GOOD, "On", ""),
        )))
        assertEquals(listOf("Bootloader", "What ran in the background", "The deep scan", "SIM"), v.gaps.map { it.what })
        assertEquals(listOf(GapKind.NEVER, GapKind.OPTIONAL, GapKind.OPTIONAL, GapKind.OPTIONAL), v.gaps.map(::gapKind))
        assertEquals(1, v.healthChecked)
    }

    @Test fun `search and filters work together`() {
        val rows = view(report(spy, app("com.x.maps", label = "Maps") { it.copy(granted = setOf("android.permission.CAMERA")) }, plain)).rows
        assertEquals(listOf("com.x.maps"), rows.shown(null, " MAP ", AppSort.NAME).map { it.packageName })
        assertEquals(listOf("com.x.maps"), rows.shown(null, "com.x", AppSort.NAME).map { it.packageName })
        assertTrue(rows.shown(AppFilter.CAMERA, "plain", AppSort.NAME).isEmpty())
        assertEquals(listOf("z.spy"), rows.shown(AppFilter.TO_LOOK_AT, "", AppSort.IMPORTANT).map { it.packageName })
    }

    @Test fun `installed since leaves out built-in apps and counts missing dates`() {
        fun on(pkg: String, ms: Long, system: Boolean = false) = app(pkg) { it.copy(isSystem = system, install = InstallInfo(InstallSource.PLAY, firstInstallMs = ms)) }
        val v = view(report(on("old", at(1, 9)), on("new", at(20, 9)), on("newer", at(28, 9)), on("sys", at(28, 9), true), on("undated", 0)))
        assertEquals(listOf("newer", "new"), v.installedSince(at(20, 0)).map { it.packageName })
        assertEquals(1, v.withoutDate())
    }

    private fun run(pkg: String, start: Long?, end: Long?, off: Long = 0) = ServiceRun(pkg, "S", start, end, true, off)
    private fun background(vararg runs: ServiceRun) = Reading.Read(BackgroundReport(at(20, 8), NOW, runs.groupBy { it.packageName }.map { AppActivity(it.key, it.value) }))

    @Test fun `timeline is newest first with one heading a day and no repeated key`() {
        val same = run("a", at(28, 9), at(28, 10))
        val r = report(app("a"), app("sys") { it.copy(isSystem = true) }, background = background(same, same, run("a", null, at(20, 9)), run("a", at(28, 23), null), run("sys", at(28, 9), null)))
        val t = timeline(view(r), TimelineFilter.ALL, showBuiltIn = false, zone)
        assertEquals(listOf("Day", "Run", "Run", "Run", "Day", "Run"), t.items.map { it::class.simpleName })
        assertEquals(1, t.builtInHidden)
        val all = timeline(view(r), TimelineFilter.ALL, showBuiltIn = true, zone).items
        assertEquals(all.size, all.map { it.key }.toSet().size)
        // A run with no start sits where the records begin, not at 1970.
        assertEquals(at(20, 8), (t.items.last() as TimelineItem.Run).atMs)
    }

    @Test fun `screen off shows only runs with the screen off`() {
        val r = report(app("a"), background = background(run("a", at(28, 9), at(28, 10)), run("a", at(28, 1), at(28, 5), off = 60_000)))
        assertEquals(1, timeline(view(r), TimelineFilter.SCREEN_OFF, true, zone).items.count { it is TimelineItem.Run })
        assertEquals(60_000, runningApps(view(r), true).single().longestScreenOffMs)
    }

    @Test fun `data counted for several apps together says so`() {
        val r = report(app("a"), background = Reading.Read(BackgroundReport(at(20, 8), NOW, listOf(AppActivity("a", listOf(run("a", at(28, 9), at(28, 10))), dataBytes = 800_000_000, dataSharedWith = 4)))))
        val line = SpywareWords.runningApp(runningApps(view(r), true).single())
        assertTrue(line.endsWith("about 800 MB of data, counted together with 4 other apps"), line)
    }

    @Test fun `a run whose start the clock hid sits at its end`() {
        val r = report(app("a"), background = background(run("a", null, at(28, 9)).copy(startUnclear = true)))
        assertEquals(at(28, 9), timeline(view(r), TimelineFilter.ALL, true, zone).items.filterIsInstance<TimelineItem.Run>().single().atMs)
    }

    @Test fun `a built-in app that needs a look is never folded away`() {
        val r = report(app("sys", VerdictLevel.LOOK) { it.copy(isSystem = true) }, background = background(run("sys", at(28, 9), null)))
        assertEquals(0, timeline(view(r), TimelineFilter.ALL, showBuiltIn = false, zone).builtInHidden)
    }

    @Test fun `progress lists each finished step once`() {
        var s: ScanState = ScanState.Running(ScanStep.APP_LIST, 0, 0, emptyList())
        s = s.advance(ScanStep.APP_LIST, 343, 343).advance(ScanStep.APP_FILES, 1, 132).advance(ScanStep.APP_FILES, 132, 132).advance(ScanStep.KNOWN_SPYWARE, 0, 0)
        assertEquals(listOf(StepDone(ScanStep.APP_LIST, 343), StepDone(ScanStep.APP_FILES, 132)), s.finished)
        // A reader that goes back to a step: it is running, not finished.
        assertEquals(listOf(ScanStep.APP_LIST, ScanStep.KNOWN_SPYWARE), s.advance(ScanStep.APP_FILES, 0, 5).finished.map { it.step })
    }

    @Test fun `crash reports never look like a finding`() {
        fun hit(category: String, level: Int) = TrackerHit(category, "N", "C", category, level, "")
        assertEquals(TrackerTier.ORDINARY, tierOf(hit("crash", 1), true))
        assertEquals(TrackerTier.WORTH_A_LOOK, tierOf(hit("location_broker", 5), false))
        assertEquals(TrackerTier.WORTH_A_LOOK, tierOf(hit("location_ads", 4), true))
        assertEquals(TrackerTier.ADVERTS, tierOf(hit("location_ads", 4), false))
    }

    @Test fun `running now and self-waking are one line per app, built-in ones folded`() {
        val v = view(report(app("a"), app("sys") { it.copy(isSystem = true) }))
        val now = runningNow(v, listOf(RunningService("a", "X", true, at(29, 9), setOf("microphone")), RunningService("a", "Y", false, at(28, 9)), RunningService("sys", "Z", false, null)), showBuiltIn = false)
        assertEquals("2 services · since yesterday, 9:00 AM. Allowed to use the mic.", SpywareWords.runningNow(now.single(), times).replace("am", "AM"))
        val wakes = selfWakers(v, listOf(SelfWake("a", "alarm", 15 * 60_000, 96, true), SelfWake("gone", "job", null, null, false)), showBuiltIn = false)
        assertEquals(listOf("Every 15 min · 96 times so far · carries on after a restart", "1 timer"), wakes.map(SpywareWords::wakes))
    }

    /** An installed app writes its own name. It may be endless, invisible, many lines long, or turn the rest of the line around. */
    @Test fun `a hostile name still leaves a readable row`() {
        fun name(label: String) = view(report(app("com.x.y", VerdictLevel.LOOK, label = label))).let { v -> v.rows.single().label.also { assertEquals(it, v.labelOf("com.x.y")) } }
        listOf("", "   ", "\n\n", "\u200B\u200E", "\u3164\u3164", "\u2800", "\u202E").forEach { assertEquals("com.x.y", name(it), it.map { c -> c.code }.toString()) }
        assertEquals("Wi-Fi Helper", name("Wi-Fi\n\n\n\u202E Helper\t"))
        assertTrue(name("A".repeat(2_000_000)).length <= 62)
        assertTrue(name("a" + "\u0301".repeat(5_000)).length < 10)
        // Real names keep their own letters, joined emoji and joiners.
        listOf("\u0648\u0627\u062A\u0633\u0627\u0628", "\u0928\u094D\u200D\u092F", "\uD83D\uDC68\u200D\uD83D\uDC69 Family", "Cam\u00E9ra", "\u5FAE\u4FE1").forEach { assertEquals(it, name(it)) }
        assertEquals("WhatsApp", name("\u200EWhatsApp"))
        // Never cut through the middle of an emoji.
        assertFalse(name("\uD83D\uDE00".repeat(80)).dropLast(1).last().isHighSurrogate())
    }

    @Test fun `advice stays when a known spyware app has gone, and no longer says how to remove it`() {
        val full = object : AdvicePart {
            override fun forReport(report: ScanReport) = SafetyAdvice.forReport(report)
            override fun forApp(report: AppReport) = SafetyAdvice.forApp(report)
        }
        val here = full.onPage(spy, here = true)!!
        assertEquals("Don't remove it yet", here.heading)
        assertTrue(here.removal.isNotEmpty())
        val gone = full.onPage(spy, here = false)!!
        assertTrue("get advice first" in gone.text, gone.text)
        assertTrue(gone.contacts.any { it.reach == "1800 737 732" })
        assertTrue(gone.removal.isEmpty() && gone.steps.none { "remove" in it.title.lowercase() })
        // An app that was only worth a look and is gone needs nothing more said.
        assertNull(full.onPage(odd, here = false))
    }
}
