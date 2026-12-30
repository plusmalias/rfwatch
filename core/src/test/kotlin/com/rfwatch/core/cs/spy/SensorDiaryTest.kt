package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.DiaryUse.*
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SensorDiaryTest {
    private val t0 = 1_760_054_400_000L
    private val min = 60_000L

    /** At [s] seconds. [wall]: how far the phone's clock is off by then. */
    private fun at(s: Int, mic: DiaryUse = NONE, camera: DiaryUse = NONE, location: DiaryUse = OWN, screen: Boolean? = false, call: Boolean = false, wall: Long = 0) =
        DiarySighting(t0 + s * 1000L + wall, 5_000 + s * 1000L, mic, camera, location, screen, call)
    private fun diary(vararg s: DiarySighting) = s.fold(DiaryFile()) { f, it -> f.seen(it) }
    private fun DiaryFile.one() = toDiary().entries.single()

    @Test fun `a use has a start, an end and the screen as it was`() {
        val f = diary(at(0), at(30, mic = ANOTHER), at(60, mic = ANOTHER, screen = true), at(90))
        assertEquals(SensorDiaryEntry(SensorKind.MICROPHONE, t0 + 30_000, t0 + 90_000, screenOn = false), f.one())
        assertEquals(listOf(t0..t0 + 90_000), f.toDiary().watched)
    }

    @Test fun `RF Watch's own use is left out, also when Android says so a moment late`() {
        assertEquals(emptyList(), diary(at(0), at(30, mic = OWN, camera = OWN), at(60)).uses)
        assertEquals(emptyList(), diary(at(0), at(30, camera = ANOTHER), at(33, camera = OWN), at(60)).uses)
        val f = diary(at(0), at(30, camera = ANOTHER), at(90, camera = OWN))
        assertEquals(t0 + 90_000, f.one().endMs, "someone else had it for a minute first")
    }

    @Test fun `while RF Watch uses the location others can't be seen, which isn't their end`() {
        assertNull(diary(at(0, location = NONE), at(30, location = ANOTHER), at(90, location = OWN)).one().endMs)
    }

    @Test fun `a call explains what began and ended with it`() {
        assertTrue(diary(at(0), at(30, mic = ANOTHER, camera = ANOTHER, call = true), at(60)).toDiary().entries.all { it.duringCall })
        assertTrue(diary(at(0), at(30, mic = ANOTHER), at(33, mic = ANOTHER, call = true), at(60)).one().duringCall, "the call was announced late")
        assertFalse(diary(at(0), at(30, location = ANOTHER, call = true)).one().duringCall)
    }

    @Test fun `a call doesn't explain a recording that was already going`() {
        assertFalse(diary(at(0), at(30, mic = ANOTHER), at(300, mic = ANOTHER, call = true), at(400)).one().duringCall)
    }

    @Test fun `a recording that goes on after the call is a new entry`() {
        val going = diary(at(0), at(30, mic = ANOTHER, call = true), at(60, mic = ANOTHER), at(90, mic = ANOTHER))
        val after = SensorDiaryEntry(SensorKind.MICROPHONE, t0 + 60_000, null, screenOn = false)
        val during = SensorDiaryEntry(SensorKind.MICROPHONE, t0 + 30_000, t0 + 60_000, screenOn = false, duringCall = true)
        assertEquals(listOf(after, during), going.toDiary().entries)
        assertEquals(listOf(after.copy(endMs = t0 + 85_000), during), diary(at(0), at(30, mic = ANOTHER, call = true), at(60, mic = ANOTHER), at(85)).toDiary().entries)
        assertEquals(1, diary(at(0), at(30, mic = ANOTHER, call = true), at(60, mic = ANOTHER), at(62)).uses.size, "it takes a moment to hang up")
        assertEquals(1, diary(at(0), at(30, mic = ANOTHER, call = true), at(60, mic = ANOTHER), at(63, mic = ANOTHER, call = true), at(95, mic = ANOTHER, call = true)).uses.size)
    }

    @Test fun `what can't be seen isn't watched and has no known end`() {
        val f = diary(at(0), at(30, mic = ANOTHER), at(60, mic = UNKNOWN), at(90, mic = UNKNOWN), at(120), at(150))
        assertNull(f.one().endMs)
        assertEquals(listOf(t0 + 120_000..t0 + 150_000, t0..t0 + 30_000), f.toDiary().watched)
        assertEquals(emptyList(), diary(at(0, camera = UNKNOWN), at(30, camera = UNKNOWN)).watched)
    }

    @Test fun `a clock moved forward isn't an hour of watching or recording`() {
        val hour = 60 * min
        val f = diary(at(0), at(30, mic = ANOTHER), at(60, mic = ANOTHER, wall = hour), at(90, wall = hour))
        assertEquals(listOf(t0 + hour + 60_000 to t0 + hour + 90_000, t0 + 30_000 to null), f.toDiary().entries.map { it.startMs to it.endMs })
        assertEquals(listOf(t0 + hour + 60_000..t0 + hour + 90_000, t0..t0 + 30_000), f.toDiary().watched)
    }

    @Test fun `a clock moved back gives no use that ends before it starts`() {
        val f = diary(at(0), at(30, mic = ANOTHER), at(60, mic = ANOTHER, wall = -500 * min), at(90, wall = -500 * min))
        assertTrue(f.uses.all { u -> u.endMs?.let { it >= u.startMs } != false })
        assertEquals(2, f.watched.size)
        assertEquals(1, diary(at(0), at(30, mic = ANOTHER), at(31, wall = -5_000)).uses.size, "a clock put right by seconds changes nothing")
        assertEquals(t0 + 30_000, diary(at(0), at(30, mic = ANOTHER), at(31, wall = -5_000)).one().endMs)
    }

    @Test fun `after a restart nothing goes on and the gap wasn't watched`() {
        val f = diary(at(0), at(30, mic = ANOTHER), at(60, mic = ANOTHER))
        val again = assertIs<Reading.Read<DiaryFile>>(DiaryFile.decode(f.encode())).value
        assertEquals(f.uses to f.watched, again.uses to again.watched)
        val later = again.seen(at(600, mic = ANOTHER)).seen(at(630))
        assertEquals(listOf(t0 + 630_000, null), later.toDiary().entries.map { it.endMs })
        assertEquals(2, later.watched.size)
        assertEquals(2, f.stopped().seen(at(600)).watched.size)
    }

    @Test fun `the list has a limit and drops the oldest`() {
        var f = DiaryFile()
        for (i in 0 until DiaryFile.MAX_USES + 5) f = f.seen(at(i * 60, mic = ANOTHER)).seen(at(i * 60 + 30))
        assertEquals(DiaryFile.MAX_USES, f.uses.size)
        assertEquals(t0 + (DiaryFile.MAX_USES + 4) * 60_000L, f.toDiary().entries.first().startMs)
    }

    @Test fun `a damaged file isn't an empty diary`() {
        for (bad in listOf("", "{}", "[1]", """{"version":9,"data":{}}""", """{"version":1}"""))
            assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, assertIs<Reading.NotRead>(DiaryFile.decode(bad), bad).why)
    }

    @Test fun `what each answer of Android means`() {
        fun use(u: LiveUse, kind: SensorKind = SensorKind.MICROPHONE, own: Boolean = false) = DiaryRules.use(kind, Reading.Read(u), own)
        assertEquals(listOf(UNKNOWN, NONE, ANOTHER, NONE, OWN, ANOTHER, ANOTHER), LiveUse.entries.map { use(it) })
        assertEquals(UNKNOWN, use(LiveUse.MAYBE_RF_WATCH, own = true))
        assertEquals(UNKNOWN, use(LiveUse.MAYBE_RF_WATCH, SensorKind.LOCATION))
        assertEquals(UNKNOWN, DiaryRules.use(SensorKind.CAMERA, Reading.NotRead(WhyNot.FAILED), false))
        assertEquals(NONE, DiaryRules.use(SensorKind.CAMERA, Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE), false))
    }

    @Test fun `an app is named only when exactly one fits`() {
        fun likely(vararg apps: String, mayUse: (String) -> Boolean) = DiaryRules.likely(SensorKind.CAMERA, RunningApps(apps.toSet(), null), true, "me", mayUse)
        assertEquals("a", likely("a", "b", "me") { it != "b" })
        assertNull(likely("a", "b") { true })
        assertNull(likely("me", "b") { it == "me" })
        val f = diary(at(0), at(30, mic = ANOTHER)).withLikely(SensorKind.MICROPHONE, t0 + 30_000, "a")
        assertEquals("a", f.one().likelyApp)
        assertEquals("a", f.seen(at(60)).one().likelyApp)
        assertEquals(f, f.withLikely(SensorKind.CAMERA, t0 + 30_000, "b"))
    }

    @Test fun `talking to the keyboard isn't put on the app behind it`() {
        fun likely(speech: Set<String>?, screenOn: Boolean?, mayUse: (String) -> Boolean = { true }) =
            DiaryRules.likely(SensorKind.MICROPHONE, RunningApps(setOf("chat"), speech), screenOn, "me", mayUse)
        assertNull(likely(setOf("keyboard"), true))
        assertNull(likely(setOf("keyboard"), null))
        assertNull(likely(null, true), "which keyboard isn't known")
        assertEquals("chat", likely(setOf("keyboard"), false), "nobody types with the screen off")
        assertEquals("chat", likely(setOf("keyboard"), true) { it != "keyboard" })
        assertEquals("chat", likely(setOf("chat"), true))
    }

    @Test fun `the words say likely, explain a call and name no certainty`() {
        val f = diary(at(0), at(30, mic = ANOTHER, call = true), at(330)).withLikely(SensorKind.MICROPHONE, t0 + 30_000, "a.b")
        val d = f.toDiary()
        val lines = SensorDiaryWords.lines(d.entries.single(), d, t0 + 600_000, ZoneOffset.UTC) { "Chat" }
        assertEquals("On at 12:00 am today, for 5 min".replace(":00", ""), lines[0])
        assertEquals("The screen was off", lines[1])
        assertTrue("which would explain it" in lines[2])
        assertTrue(lines[3].startsWith("Likely Chat.") && "doesn't confirm" in lines[3])
        assertEquals("Microphone once while RF Watch was watching", SensorDiaryWords.summary(Reading.Read(d), t0, ZoneOffset.UTC))
        val open = diary(at(0, camera = ANOTHER)).toDiary()
        val first = SensorDiaryWords.lines(open.entries.single(), open, t0, ZoneOffset.UTC) { null }.first()
        assertTrue(first.startsWith("Already on when RF Watch began to look") && "end wasn't seen" in first, first)
    }

    @Test fun `not watched and couldn't open never read as not used`() {
        assertTrue("hasn't watched" in SensorDiaryWords.summary(Reading.Read(SensorDiary(emptyList())), t0))
        val none = SensorDiaryWords.summary(Reading.Read(diary(at(0), at(60)).toDiary()), t0 + 60_000, ZoneOffset.UTC)
        assertEquals("No use of the microphone or camera seen while RF Watch was watching. Last watched from 12 am today to 12:01 am today.", none)
        assertFalse("location" in none.lowercase(), "it wasn't covered, so nothing may be said about it")
        for (why in WhyNot.entries) assertFalse(SensorDiaryWords.summary(Reading.NotRead(why), t0).startsWith("No use"))
        assertNull(SensorDiaryWords.notSaved(null))
        assertTrue("may not be kept" in SensorDiaryWords.notSaved(Reading.NotRead(WhyNot.FAILED, "x"))!!)
    }
}
