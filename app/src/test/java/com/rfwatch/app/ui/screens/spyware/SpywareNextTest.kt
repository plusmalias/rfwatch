package com.rfwatch.app.ui.screens.spyware

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import com.rfwatch.core.cs.spy.*
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** How each page opens, the order of the first page, and that nothing unread ever looks like nothing found. */
class SpywareNextTest {
    private val nothing = view(report(app("a.ok"), app("b.ok")))
    private fun check(id: String, state: HealthState, title: String = id, meaning: String = "") = HealthCheck(id, title, state, "found", meaning, WhyNot.FAILED.takeIf { state == HealthState.COULD_NOT_CHECK })
    private fun paired(id: String, isNew: Boolean = false, mine: Boolean = false, name: String? = id) = PairedDevice(id, name, PairedKind.PHONE, NOW - 86_400_000, isNew, mine)
    private fun activity(p: String, sent: Long, got: Long = 0, off: Long? = 0) = AppActivity(p, dataBytes = sent + got, data = DataUse(sent, got, off, off))
    private fun background(vararg a: AppActivity, gaps: List<Gap> = emptyList(), removed: Reading<DataUse> = Reading.Read(DataUse(0, 0, 0, 0))) =
        Reading.Read(BackgroundReport(NOW - 9 * 86_400_000L, NOW, a.toList(), gaps = gaps, removedApps = removed))

    // ---- Not read is never nothing found

    @Test fun `every page that wasn't read says so first, in amber`() {
        val none = listOf(SpywareWords.PAIRED_NONE, SpywareWords.DIARY_NONE, SpywareWords.NOTICED_NONE, SpywareWords.DATA_NONE, SpywareWords.NOTHING_CHANGED)
        for (why in WhyNot.entries) {
            val no = Reading.NotRead(why)
            val v = view(report(app("a"), background = no, changes = no))
            listOf(
                pairedOpening(no), diaryOpening(no), noticedOpening(Noticed(no, true, null)), dataOpening(v, dataRows(v), true), runningOpening(v, true), changesOpening(v, times),
            ).forEach { o ->
                assertEquals(Tone.LOOK, o.tone, "$why: ${o.line}")
                assertTrue(none.none { it in o.line }, "$why: ${o.line}")
                assertTrue(o.next.isNotBlank())
            }
            assertTrue(pairedNote(no).startsWith("Not checked"), pairedNote(no))
            assertTrue(noticedNote(Noticed(no, true, null)) != SpywareWords.NOTICED_NONE)
            assertTrue(dataNote(v, dataRows(v)).startsWith("Not checked"))
        }
    }

    @Test fun `data that no app gave an answer for is not no data`() {
        val v = view(report(app("a"), background = background(AppActivity("a"), gaps = listOf(Gap(SpywareWords.GAP_DATA, WhyNot.ANDROID_TOO_OLD)))))
        val o = dataOpening(v, dataRows(v), true)
        assertEquals(Tone.LOOK, o.tone)
        assertTrue(o.line.startsWith("Not checked"), o.line)
        assertTrue(dataNote(v, dataRows(v)).startsWith("Not checked"))
    }

    @Test fun `a diary with nothing in it only counts for the times someone was watching`() {
        val watching = diaryOpening(Reading.Read(SensorDiary(emptyList(), listOf(NOW - 9_000..NOW))))
        assertEquals(SpywareWords.DIARY_NONE, watching.line)
        assertEquals(SpywareWords.WATCHED_ONLY, watching.also)
        for (w in listOf(emptyList(), listOf(NOW..NOW))) {
            val not = diaryOpening(Reading.Read(SensorDiary(emptyList(), w)))
            assertEquals(SpywareWords.DIARY_NOT_WATCHING, not.line)
            assertEquals(Tone.LOOK, not.tone)
        }
    }

    // ---- One result and one next step

    @Test fun `what is found opens the page, and only a known match is red`() {
        val spy = app("a.spy", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STALKERWARE)
        assertEquals(Tone.KNOWN, lookAtOpening(view(report(spy))).tone)
        assertEquals(SpywareWords.NEXT_READ_FIRST, lookAtOpening(view(report(spy))).next)
        val look = lookAtOpening(view(report(app("a.one", VerdictLevel.LOOK), app("a.two", VerdictLevel.LOOK))))
        assertEquals(Tone.LOOK, look.tone)
        assertIs<SpywarePage.App>((look.go as Go.Page).page)
        // Nothing on these pages is a match by itself.
        val n = Noticed(Reading.Read(listOf(WatchNote(WatchKind.ON_THE_LIST, NOW, "a", "A"))), true, null)
        listOf(
            noticedOpening(n), pairedOpening(Reading.Read(listOf(paired("x", isNew = true)))), healthOpening(view(report(app("a"), health = listOf(check("x", HealthState.RISK))))),
            diaryOpening(Reading.Read(SensorDiary(listOf(SensorDiaryEntry(SensorKind.CAMERA, NOW, null, false)), emptyList()))),
        ).forEach { assertEquals(Tone.LOOK, it.tone, it.line) }
        assertEquals(1, n.listed())
        assertEquals(SpywareWords.NEXT_READ_FIRST, noticedOpening(n).next)
    }

    @Test fun `a good health result says how much of it was checked`() {
        val half = healthOpening(view(report(app("a"), health = listOf(check("x", HealthState.GOOD), check("y", HealthState.COULD_NOT_CHECK)))))
        assertEquals("1 of 2 checked. Nothing to change in those.", half.line)
        assertEquals(Go.Page(SpywarePage.Gaps), half.go)
        val none = healthOpening(view(report(app("a"), health = listOf(check("y", HealthState.COULD_NOT_CHECK)))))
        assertEquals(Tone.LOOK, none.tone)
        assertFalse(SpywareWords.HEALTH_GOOD in none.line)
    }

    @Test fun `a check of trackers says it can miss some`() {
        val o = trackersOpening(TrackerState.Done(emptyList(), 5, emptySet()))
        assertEquals(SpywareWords.TRACKERS_MISSED, o.also)
        assertEquals(Tone.LOOK, trackersOpening(TrackerState.Done(emptyList(), 0, setOf("a"))).tone)
    }

    // ---- The first page

    private val scanner = object : SpywareScanner {
        override suspend fun scan(onProgress: (ScanStep, Int, Int) -> Unit) = Reading.NotRead(WhyNot.FAILED)
        override fun lastReport(): ScanReport? = null
    }
    private val pairedPart = object : PairedPart { override suspend fun read() = Reading.Read(emptyList<PairedDevice>()); override fun setMine(id: String, on: Boolean) = Unit }
    private val diaryPart = object : DiaryPart { override suspend fun read() = Reading.NotRead(WhyNot.FAILED) }
    private val watchPart = object : WatchPart { override fun notes() = Reading.Read(emptyList<WatchNote>()); override var daily = false }
    private fun parts(apps: Boolean) = SpywareParts(scanner, watch = watchPart, paired = pairedPart, diary = diaryPart, canListApps = apps)

    @Test fun `the first page keeps its order`() {
        val all = homeParts(parts(true), nothing, done = true)
        assertEquals(listOf("Your apps", "What they did", "Your connections", "Your phone", "Look for yourself"), all.map { SpywareWords.homePart(it.first) })
        val pages = all.flatMap { it.second }
        assertEquals(pages.distinct(), pages)
        assertTrue(pages.containsAll(listOf(SpywarePage.LookAt, SpywarePage.Running, SpywarePage.Data, SpywarePage.Diary, SpywarePage.Paired, SpywarePage.Health, SpywarePage.Changes, SpywarePage.Noticed, SpywarePage.Look)))
        // Before a scan there is nothing to count, but what needs no scan is there.
        assertEquals(listOf(SpywarePage.Diary, SpywarePage.Paired, SpywarePage.Noticed, SpywarePage.Look), homeParts(parts(true), null, done = false).flatMap { it.second })
    }

    @Test fun `an edition that can't list apps shows none of the app parts, whatever it is given`() {
        val pages = homeParts(parts(false), nothing, done = true).flatMap { it.second }
        assertEquals(listOf(SpywarePage.Paired, SpywarePage.Look), pages)
    }

    @Test fun `a missing part has no row`() {
        val pages = homeParts(SpywareParts(scanner, canListApps = true), nothing, done = true).flatMap { it.second }
        assertTrue(listOf(SpywarePage.Paired, SpywarePage.Diary, SpywarePage.Noticed, SpywarePage.Trackers, SpywarePage.Links).none { it in pages })
    }

    // ---- What couldn't be checked

    @Test fun `every reason lands in exactly one list, and none is lost`() {
        val gaps = WhyNot.entries.map { Gap("Thing $it", it) }
        val v = view(report(app("a"), gaps = gaps))
        val kinds = v.gaps.groupBy(::gapKind)
        assertEquals(v.gaps.size, kinds.values.sumOf { it.size })
        gaps.forEach { assertTrue(it in v.gaps, it.what) }
        assertEquals(GapKind.OPTIONAL, gapKind(Gap("Paired devices", WhyNot.BLUETOOTH_OFF)))
        assertEquals("You can switch these on", SpywareWords.gapKind(GapKind.OPTIONAL))
        assertEquals("Look for yourself", SpywareWords.gapKind(GapKind.NEVER))
        assertEquals(Go.Scan, gapsOpening(v, true).go)
    }

    @Test fun `everything to look at has a reason and two or three steps`() {
        val health = listOf(check("sim", HealthState.COULD_NOT_CHECK, "SIM cards", "Settings, SIM cards."))
        val v = view(report(app("a.b"), health = health))
        // The name the count gives a health check must be the one its own words are found by.
        assertEquals("Settings, SIM cards.", lookItem(NotChecked.all(v.report).single { it.what == "SIM cards" }, v).steps[0])
        val made = listOf(Gap("SIM cards", WhyNot.ANDROID_HIDES_IT), Gap("App files", WhyNot.ANDROID_HIDES_IT, listOf("a.b")), Gap(NotChecked.BACKGROUND, WhyNot.ANDROID_TOO_OLD), Gap("Other", WhyNot.NOT_ON_THIS_PHONE)).map { lookItem(it, v) }
        (SpywareWords.LOOK_ITEMS + made).forEach {
            assertTrue(it.steps.size in 2..3, it.title)
            assertTrue(it.why.isNotBlank() && it.title.isNotBlank())
        }
        assertEquals("Settings, SIM cards.", made[0].steps[0])
        assertFalse(made.any { "a.b" in it.id })
        assertEquals(SpywareWords.LOOK_ITEMS.size, SpywareWords.LOOK_ITEMS.map { it.id }.toSet().size)
    }

    @Test fun `what this scan couldn't see and what no scan can are one list, each with its own apps`() {
        val gaps = listOf(Gap("App files", WhyNot.ANDROID_HIDES_IT, listOf("a.one")), Gap("App files", WhyNot.ANDROID_TOO_OLD, listOf("a.two")), Gap("Records", WhyNot.FAILED))
        val list = lookYourself(view(report(app("a.one", label = "One"), app("a.two", label = "Two"), gaps = gaps)))
        assertEquals(listOf("One", "Two"), list.filter { it.title == "App files" }.map { it.about })
        assertTrue(list.none { it.title == "Records" })
        assertEquals(SpywareWords.LOOK_ITEMS, list.takeLast(SpywareWords.LOOK_ITEMS.size))
    }

    @Test fun `a diary that doesn't know when it was watching says that`() {
        val e = SensorDiaryEntry(SensorKind.CAMERA, NOW - 9_000, NOW, screenOn = true)
        assertEquals(SpywareWords.WATCHED_UNKNOWN, diaryOpening(Reading.Read(SensorDiary(listOf(e), emptyList()))).also)
        assertEquals(SpywareWords.WATCHED_ONLY, diaryOpening(Reading.Read(SensorDiary(listOf(e), listOf(NOW - 10_000..NOW)))).also)
    }

    @Test fun `the thing looked at longest ago comes next, and an unread date isn't called never`() {
        val items = SpywareWords.LOOK_ITEMS
        val dates = items.associate { it.id to NOW } + (items[2].id to at(1, 9))
        assertTrue(items[2].title in lookOpening(items, Reading.Read(dates)).next)
        assertTrue(items[1].title in lookOpening(items, Reading.Read(dates - items[1].id)).next)
        assertEquals("Last looked: 1 December", lookedNote(items[2], Reading.Read(dates), times))
        assertEquals(SpywareWords.NOT_LOOKED, lookedNote(items[0], Reading.Read(emptyMap()), times))
        assertFalse(SpywareWords.NOT_LOOKED in lookedNote(items[0], Reading.NotRead(WhyNot.FAILED), times)!!)
        assertNull(lookedNote(items[0], null, times))
    }

    // ---- Rows

    @Test fun `new devices come first, and marking one as mine ends that`() {
        val list = listOf(paired("mine", mine = true), paired("old"), paired("new", isNew = true), paired("seen", isNew = true, mine = true))
        assertEquals("new", list.inOrder().first().id)
        assertEquals("1 new paired device.", pairedOpening(Reading.Read(list)).line)
        assertEquals("New · Phone · first seen yesterday", SpywareWords.pairedNote(list[2], times))
        assertFalse("New" in SpywareWords.pairedNote(list[3], times))
        assertEquals(SpywareWords.NO_NAME, paired("x", name = null).shownName())
    }

    @Test fun `a half known amount with the screen off says which half`() {
        val half = SpywareWords.dataUse(com.rfwatch.core.cs.spy.DataUse(9_000_000, 9_000_000, sentScreenOffBytes = 2_000_000, receivedScreenOffBytes = null))
        assertTrue("at least about" in half && "received then isn't known" in half, half)
        val none = SpywareWords.dataUse(com.rfwatch.core.cs.spy.DataUse(9_000_000, 9_000_000, sentScreenOffBytes = 0, receivedScreenOffBytes = 0))
        assertTrue("none seen sent" in none && "isn't known" !in none, none)
    }

    @Test fun `data is sorted by what was sent, and unknown is not zero`() {
        val v = view(report(app("a.up"), app("b.down"), app("c.off"), background = background(activity("a.up", 5_000_000, off = null), activity("b.down", 1_000, 90_000_000), AppActivity("c.off", dataBytes = 7_000_000), AppActivity("d.none"))))
        val rows = dataRows(v)!!
        assertEquals(listOf("a.up", "b.down", "c.off"), rows.apps.map { it.packageName })
        assertEquals(1, rows.notRead)
        assertNotNull(dataOpening(v, rows, true).also)
        assertTrue("isn't known" in SpywareWords.data(rows.apps[0]))
        assertTrue("can't be told apart" in SpywareWords.data(rows.apps[2]))
        assertTrue(rows.apps.all { it.tone == Tone.PLAIN })
    }

    @Test fun `the diary names an app only as likely`() {
        val e = SensorDiaryEntry(SensorKind.MICROPHONE, at(28, 9), at(28, 9, 30), screenOn = null, likelyApp = "a")
        assertTrue(SpywareWords.diary(e, "Recorder", times).endsWith("Likely Recorder."))
        assertTrue("isn't known" in SpywareWords.diary(e, "Recorder", times))
        assertTrue(SpywareWords.NOBODY_NAMED in SpywareWords.diary(e.copy(likelyApp = null, endMs = null), null, times))
        assertTrue("No end recorded" in SpywareWords.diary(e.copy(endMs = null), null, times))
    }

    @Test fun `the daily check says when it last compared or why it couldn't`() {
        assertTrue(SpywareWords.daily(true, Reading.Read(at(28, 9)), times).startsWith("It last compared yesterday, 9:00"))
        assertTrue(SpywareWords.REMEMBER_OFF in SpywareWords.daily(true, Reading.NotRead(WhyNot.NEEDS_PERMISSION), times))
        assertEquals(SpywareWords.DAILY_NEVER, SpywareWords.daily(true, null, times))
        assertTrue(SpywareWords.DAILY_OFF in SpywareWords.daily(false, Reading.Read(NOW), times))
        assertTrue(SpywareWords.daily(null, null, times).startsWith("Not checked"))
    }

    @Test fun `every kind has words`() {
        WatchKind.entries.forEach { assertTrue(SpywareWords.note(it).isNotBlank()) }
        PairedKind.entries.forEach { assertTrue(SpywareWords.pairedKind(it).isNotBlank()) }
        SensorKind.entries.forEach { assertTrue(SpywareWords.sensorName(it).isNotBlank()) }
    }

    // ---- Warnings and folds

    @Test fun `every card about removing an app warns in view that it can be noticed`() {
        AdviceKind.entries.filter { it != AdviceKind.KEEP_AS_IS }.map(SpywareWords::advice).forEach { assertTrue("may notice" in it.text + it.warning.orEmpty(), it.heading) }
        assertTrue("may notice" in SpywareWords.PAIRED_CAREFUL && "may notice" in SpywareWords.LOOK_CAREFUL)
    }

    /** What is folded holds limits and readings. A sentence about being noticed or in danger must not be one of them. */
    @Test fun `no warning is among the folded lines`() {
        val folded = SpywareWords.PAIRED_HOW + SpywareWords.DATA_HOW + SpywareWords.DIARY_HOW + SpywareWords.NOTICED_HOW + SpywareWords.CANT_SHOW_LINES + SpywareWords.USAGE_LINE + SpywareWords.LINKS_LINE
        folded.forEach { assertFalse(Regex("notice\\b|danger|get advice|can see it").containsMatchIn(it), it) }
    }

    @Test fun `a fold is a button and a heading, and says whether it is open`() {
        for (open in listOf(true, false)) {
            val c = SemanticsConfiguration().apply { foldState(open) }
            assertEquals(Role.Button, c[SemanticsProperties.Role])
            assertEquals(if (open) "Open" else "Closed", c[SemanticsProperties.StateDescription])
            assertTrue(SemanticsProperties.Heading in c)
        }
        assertEquals("Close", foldAction(true))
        assertEquals("Show", foldAction(false))
    }
}
