package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.UsageKind.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataUseTest {
    private val hour = 3600_000L
    /** Midnight, UTC. */
    private val t0 = 1_760_054_400_000L
    private val day0 = LocalDate.of(2025, 10, 10)
    private fun ev(h: Double, kind: UsageKind) = UsageEvent(t0 + (h * hour).toLong(), kind)
    private fun block(h: Int, sent: Long, received: Long = 0, uid: Int = 10) = DataBlock(uid, t0 + h * hour, t0 + (h + 2) * hour, sent, received)
    private fun screen(vararg e: UsageEvent, now: Int = 24) = ScreenTimes.of(e.toList(), t0 + now * hour)

    /** Off from midnight to 7, on until 8, off until 22. */
    private val ordinary = screen(ev(0.0, SCREEN_OFF), ev(7.0, SCREEN_ON), ev(8.0, SCREEN_OFF), ev(22.0, SCREEN_ON))

    @Test fun `only blocks with the screen off throughout count as screen off`() {
        val use = DataUseRules.split(DataUse(1000, 60), listOf(block(0, 100, 10), block(2, 200), block(6, 700, 50)), ordinary)
        assertEquals(DataUse(1000, 60, 300, 10), use)
    }

    @Test fun `what can't be placed is not none`() {
        assertNull(DataUseRules.split(DataUse(700, 0), listOf(block(6, 700)), ordinary).sentScreenOffBytes, "a mixed block")
        assertNull(DataUseRules.split(DataUse(700, 0), emptyList(), ordinary).sentScreenOffBytes, "no blocks at all")
        assertNull(DataUseRules.split(DataUse(700, 0), listOf(block(0, 700)), null).sentScreenOffBytes, "no screen records")
        assertNull(DataUseRules.split(DataUse(700, 0), listOf(block(0, 700)), screen(ev(9.0, SCREEN_OFF))).sentScreenOffBytes, "before the records begin")
        assertEquals(0L, DataUseRules.split(DataUse(700, 0), listOf(block(22, 700)), ordinary).sentScreenOffBytes, "the screen was on throughout")
        assertEquals(0L, DataUseRules.split(DataUse(0, 5), listOf(block(6, 0, 5)), ordinary).sentScreenOffBytes, "nothing was sent")
        assertNull(DataUseRules.split(DataUse(700, 0), listOf(block(22, 100)), ordinary).sentScreenOffBytes, "600 are in no block")
    }

    @Test fun `the part never exceeds the total`() {
        assertEquals(50L, DataUseRules.split(DataUse(50, 0), listOf(block(0, 100)), ordinary).sentScreenOffBytes)
    }

    @Test fun `a block that isn't over yet is judged by what has passed`() {
        val now = screen(ev(0.0, SCREEN_ON), ev(2.0, SCREEN_OFF), now = 3)
        assertEquals(ScreenTimes.During.OFF, assertNotNull(now).during(t0 + 2 * hour, t0 + 4 * hour))
    }

    @Test fun `a clock moved back or records from the future give no split`() {
        assertNull(screen(ev(5.0, SCREEN_OFF), ev(3.0, SCREEN_ON)))
        assertNull(screen(ev(5.0, SCREEN_OFF), ev(30.0, SCREEN_ON)))
        assertNotNull(ScreenTimes.of(listOf(UsageEvent(t0 + 2_000, SCREEN_OFF), UsageEvent(t0, SCREEN_ON)), t0 + hour), "seconds late is only late")
    }

    @Test fun `after a flat battery the screen isn't known and after a shutdown it is`() {
        val flat = assertNotNull(screen(ev(0.0, SCREEN_OFF), ev(1.0, SERVICE_START), ev(6.0, STARTUP), ev(6.0, SCREEN_ON)))
        assertEquals(ScreenTimes.During.MIXED, flat.during(t0 + 2 * hour, t0 + 4 * hour))
        val off = assertNotNull(screen(ev(0.0, SCREEN_ON), ev(1.0, SHUTDOWN), ev(6.0, STARTUP), ev(6.0, SCREEN_ON)))
        assertEquals(ScreenTimes.During.OFF, off.during(t0 + 2 * hour, t0 + 4 * hour))
        assertEquals(ScreenTimes.During.ON, off.during(t0 + 8 * hour, t0 + 10 * hour))
    }

    @Test fun `one line per app and day, shared ids marked and zeroes left out`() {
        val lines = DataUseRules.days(
            listOf(block(0, 100), block(2, 50, 5), block(26, 7), block(0, 9, uid = 20), block(0, 0, uid = 30), block(0, 4, uid = -4)),
            mapOf(10 to listOf("a"), 20 to listOf("x", "y"), 30 to listOf("quiet")), ordinary, ZoneOffset.UTC,
        )
        assertEquals(listOf(day0 to "a", day0.plusDays(1) to "a", day0 to "x", day0 to "y"), lines.map { it.day to it.packageName })
        assertEquals(DataUse(150, 5, 150, 5), lines[0].use)
        assertEquals(listOf(0, 0, 1, 1), lines.map { it.sharedWith })
        val brisbane = DataUseRules.days(listOf(block(14, 1)), mapOf(10 to listOf("a")), null, ZoneId.of("Australia/Brisbane"))
        assertEquals(day0.plusDays(1), brisbane.single().day, "the phone's own midnight")
        assertNull(brisbane.single().use.sentScreenOffBytes)
    }

    private fun line(day: Int, sent: Long, off: Long? = null, pkg: String = "a") = DataDay(day0.plusDays(day.toLong()), pkg, DataUse(sent, 0, off, null))

    @Test fun `checking twice doesn't count twice and the fuller count stays`() {
        val morning = DataUseFile().with(listOf(line(0, 100)))
        val evening = morning.with(listOf(line(0, 100))).with(listOf(line(0, 500)))
        assertEquals(500L, evening.days.single().use.sentBytes)
        assertEquals(500L, evening.with(listOf(line(0, 20))).days.single().use.sentBytes, "Android lost its counts")
    }

    @Test fun `a split that was known isn't lost when it can't be told later`() {
        assertEquals(DataUse(200, 0, 60, null), DataUseFile(listOf(line(0, 100, 60))).with(listOf(line(0, 200))).days.single().use)
    }

    @Test fun `a later look that can tell less takes nothing away`() {
        val f = DataUseFile().with(listOf(line(0, 1000, 300)))
        for (later in listOf(100L, 0L, null)) assertEquals(300L, f.with(listOf(line(0, 1000, later))).days.single().use.sentScreenOffBytes, "$later")
        assertEquals(400L, f.with(listOf(line(0, 1000, 400))).days.single().use.sentScreenOffBytes)
        assertNull(DataUseFile().with(listOf(line(0, 100, 0))).with(listOf(line(0, 200))).days.single().use.sentScreenOffBytes, "none of the first 100 says nothing about the rest")
    }

    @Test fun `ninety days are kept and removed apps with them`() {
        var f = DataUseFile().with(listOf(line(0, 1, pkg = "gone")))
        for (d in 0 until 90) f = f.with(listOf(line(d, 1)))
        assertEquals(90, f.of("a").size)
        assertEquals(1, f.of("gone").size)
        f = f.with(listOf(line(90, 1)))
        assertEquals(90, f.of("a").size)
        assertEquals(0, f.of("gone").size)
        assertEquals(day0.plusDays(90), f.days.first().day)
    }

    @Test fun `a clock that jumps ahead or back erases nothing`() {
        val f = DataUseFile().with((0 until 30).map { line(it, 5) })
        assertEquals(31, f.with(listOf(line(4000, 1))).days.size)
        assertEquals(31, f.with(listOf(line(-4000, 1))).days.size)
    }

    @Test fun `the file comes back as it was and a damaged one isn't empty`() {
        val f = DataUseFile().with(listOf(line(0, 100, 60), line(1, 3), line(1, 4, 0, "b")))
        assertEquals(f, assertIs<Reading.Read<DataUseFile>>(DataUseFile.decode(f.encode())).value)
        assertEquals(DataUseFile(), assertIs<Reading.Read<DataUseFile>>(DataUseFile.decode(DataUseFile().encode())).value)
        for (bad in listOf("", "x", f.encode() + "\nmore", f.encode().dropLast(1), f.encode().replace("2025-10-10", "2025-99-10"), f.encode().replace("days 1", "days 2")))
            assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, assertIs<Reading.NotRead>(DataUseFile.decode(bad), bad).why)
    }

    @Test fun `sent and received reach the report by user id`() {
        val report = ServiceTimeline.build(listOf(UsageEvent(t0, APP_FRONT, "a"), UsageEvent(t0, APP_FRONT, "gone")), t0 + hour)
        val r = ServiceTimeline.withDataUse(report, mapOf(10 to DataUse(3, 4, 1, null), 20 to DataUse(1, 1), -4 to DataUse(9, 9)), mapOf(10 to listOf("a"), 20 to listOf("x", "y")))
        fun app(p: String) = r.apps.single { it.packageName == p }
        assertEquals(DataUse(3, 4, 1, null) to 7L, app("a").data to app("a").dataBytes)
        assertEquals(1, app("x").dataSharedWith)
        assertNull(app("gone").data, "which id was its own isn't known")
    }

    @Test fun `apps in front are those that haven't left`() {
        fun e(k: UsageKind, p: String, c: String = "A") = UsageEvent(t0, k, p, c)
        assertEquals(setOf("b"), ServiceTimeline.inFront(listOf(e(APP_FRONT, "a"), e(APP_LEFT, "a"), e(APP_FRONT, "b"), e(APP_FRONT, "b", "B"), e(APP_LEFT, "b"))))
        assertEquals(setOf("a", "b"), ServiceTimeline.inFront(listOf(e(APP_FRONT, "a"), e(APP_FRONT, "b"))), "split screen")
        assertEquals(emptySet(), ServiceTimeline.inFront(listOf(e(APP_FRONT, "a"), e(SCREEN_OFF, ""))))
    }

    @Test fun `the words keep sent and received apart and never turn unknown into none`() {
        val mb = 1_000_000L
        assertEquals("Sent 3 MB, received 40 MB", DataUseWords.total(DataUse(3 * mb, 40 * mb)))
        assertEquals("Sent nothing, received 40 MB, counted together with 1 other app", DataUseWords.total(DataUse(0, 40 * mb), 1))
        assertEquals("With the screen off, at least about: sent 2 MB. How much was received with the screen off couldn't be told", DataUseWords.screenOff(DataUse(3 * mb, 40 * mb, 2 * mb, null)))
        assertTrue("couldn't be told" in DataUseWords.screenOff(DataUse(3, 4))!!)
        assertEquals("All of it while the screen was in use", DataUseWords.screenOff(DataUse(3, 4, 0, 0)))
        assertNull(DataUseWords.screenOff(DataUse(0, 0, 0, 0)))
        for (why in WhyNot.entries) assertTrue("ouldn't" in DataUseWords.removedApps(Reading.NotRead(why)))
        assertTrue("usage access" in DataUseWords.removedApps(Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS)))
        assertTrue("sent 3 MB, received nothing" in DataUseWords.removedApps(Reading.Read(DataUse(3 * mb, 0))))
        assertEquals("Today so far: sent 3 MB, received nothing", DataUseWords.day(DataDay(day0, "a", DataUse(3 * mb, 0)), day0))
        val all = listOf(DataUseWords.MEANING, DataUseWords.LIMITS, DataUseWords.NOT_READ).joinToString()
        assertFalse("spyware" in all)
    }

    @Test fun `an app's lines on its own page use the split when there is one`() {
        val app = AppProfile("a", "A")
        val report = BackgroundReport(t0, t0 + hour, emptyList())
        val lines = BackgroundWords.recorded(app, AppActivity("a", dataBytes = 5_000_000, data = DataUse(3_000_000, 2_000_000, 1_000_000, 0)), report, ZoneOffset.UTC)
        assertEquals(listOf("Sent 3 MB, received 2 MB", "With the screen off, at least about: sent 1 MB"), lines)
    }
}
