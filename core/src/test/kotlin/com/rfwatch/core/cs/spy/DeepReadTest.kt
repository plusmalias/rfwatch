package com.rfwatch.core.cs.spy

import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeepReadTest {
    private val zone = ZoneId.of("UTC")
    private val now = LocalDateTime.parse("2026-12-28T12:00:00").atZone(zone).toInstant().toEpochMilli()

    private val latest = "AppOps Service state:\n  Uid u0a1:\n    Package a.b:\n      READ_CLIPBOARD (allow):\n        null=[\n          Access: [bg-s] 2026-12-28 11:00:00.000 (-1h0m0s0ms)\n        ]\n"
    private val history = "UID|PACKAGE_NAME|OP_NAME|ACCESS_TIME|DURATION|UID_STATE|OP_FLAGS\n1|a.b|CAMERA|2026-12-21 12:00:00.000|60000|bg|s\n"
    private val others = mapOf(
        "activity services" to "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)",
        "jobscheduler" to "Registered 1 jobs:\n  JOB #u0a1/1: 1 a.b/.J\n    Source: uid=u0a1 user=0 pkg=a.b",
        "alarm" to "Alarm Stats:\nu0a1:a.b 0 running, 0 wakeups:\n  0 0 wakes 2 alarms, last --:\n    *alarm*:X",
        "media_projection" to "Media Projection: \nnull",
        "media.camera" to "== Camera service events log (most recent at top): ==\n  12-28 11:00:00 : CONNECT device 0 client for package c.d (PID 1)",
        "audio" to "### Recording Activity\n  12-28 11:30:00:000 rec start riid:1 uid:1 session:1 src:MIC not silenced pack:e.f",
    )

    private class Fake(private val answers: Map<String, String>) : DumpSource {
        val asked = ArrayList<String>()
        override suspend fun <T> dump(args: List<String>, parse: (Sequence<String>) -> DumpResult<T>): DumpResult<T> {
            val key = args.joinToString(" ")
            asked += key
            return parse((answers[key] ?: "Can't find service: ${args[0]}").lineSequence())
        }
    }

    private fun read(sdk: Int, source: DumpSource): DeepReport {
        var out: Result<DeepReport>? = null
        suspend { DeepRead(source, sdk, zone) { now }.read() }.startCoroutine(Continuation(EmptyCoroutineContext) { out = it })
        return out!!.getOrThrow()
    }

    private val both = "appops --include-discrete 20000"
    private val alone = "appops --history --include-discrete 20000"

    @Test fun `one dump gives both on most phones`() {
        val source = Fake(others + (both to latest + "\n" + history))
        val r = read(34, source)
        assertEquals(listOf(both, "activity services", "jobscheduler", "alarm", "media_projection"), source.asked)
        assertEquals(listOf(SensorKind.CLIPBOARD, SensorKind.CAMERA), r.sensorUse.valueOrNull()!!.map { it.what })
        assertEquals(now - 7 * 86_400_000L, r.sensorUseFromMs)
        assertEquals(listOf("Scheduled job", "Alarm: X"), r.wakes.valueOrNull()!!.map { it.what })
        assertEquals(emptyList(), r.gaps)
    }

    @Test fun `history is asked for alone when the first answer leaves it out`() {
        val source = Fake(others + mapOf(both to latest, alone to history))
        val r = read(36, source)
        assertEquals(listOf(both, alone), source.asked.take(2))
        assertEquals(2, r.sensorUse.valueOrNull()!!.size)
        assertEquals(emptyList(), r.gaps)
    }

    @Test fun `Android 11 falls back to the camera and mic logs and says the week is missing`() {
        val source = Fake(others + ("appops" to latest))
        val r = read(30, source)
        assertEquals(listOf("appops", "media.camera", "audio"), source.asked.take(3))
        assertEquals(setOf("a.b", "c.d", "e.f"), r.sensorUse.valueOrNull()!!.map { it.packageName }.toSet())
        assertNull(r.sensorUseFromMs)
        assertEquals(listOf(WhyNot.ANDROID_TOO_OLD), r.gaps.map { it.why })
        assertFalse(r.gaps.any { it.isFailure })
    }

    @Test fun `a history in a new layout is a gap, not a quiet week`() {
        val r = read(37, Fake(others + mapOf(both to latest, alone to "History v9\n{json}")))
        assertEquals(3, r.sensorUse.valueOrNull()!!.size)
        assertTrue(r.gaps.single().let { it.isFailure && it.what.contains("week") })
    }

    @Test fun `a history with nothing in it at all is missing, not a quiet week`() {
        val r = read(34, Fake(others + mapOf(both to latest, alone to "Discrete accesses: \n  Largest chain id: 0")))
        assertEquals(setOf("a.b", "c.d", "e.f"), r.sensorUse.valueOrNull()!!.map { it.packageName }.toSet())
        assertNull(r.sensorUseFromMs)
        assertEquals(listOf(WhyNot.NOT_ON_THIS_PHONE), r.gaps.map { it.why })
    }

    @Test fun `the report says which parts are incomplete, so an empty list isn't read as none`() {
        val cut = "\n*** SERVICE 'x' DUMP TIMEOUT (20000ms) EXPIRED ***"
        assertEquals(emptySet(), read(34, Fake(others + (both to latest + "\n" + history))).incomplete)
        assertEquals(setOf(DeepPart.SENSOR_USE), read(34, Fake(others + (both to latest + "\n" + history + cut))).incomplete)
        val r = read(34, Fake(others + mapOf(both to latest + "\n" + history, "activity services" to others["activity services"] + cut, "alarm" to "new layout")))
        assertEquals(setOf(DeepPart.RUNNING, DeepPart.WAKES), r.incomplete)
        // The last use of everything is a full answer; how far back it goes is said by [DeepReport.sensorUseFromMs].
        assertEquals(emptySet(), read(30, Fake(others + ("appops" to latest))).incomplete)
    }

    @Test fun `without the grants every part says so, and nothing more is tried for the sensors`() {
        val no = "Permission Denial: can't dump it from pid=1, uid=2"
        val source = Fake((others.keys + both).associateWith { no })
        val r = read(34, source)
        listOf(r.sensorUse, r.running, r.wakes, r.screenCapture).forEach { assertEquals(WhyNot.NEEDS_DEEP_SCAN, (it as Reading.NotRead).why) }
        assertEquals(5, source.asked.size)
        assertFalse(r.gaps.any { it.isFailure })
    }

    @Test fun `one service failing leaves the rest`() {
        val r = read(34, Fake(others - "alarm" - "activity services" + (both to latest + "\n" + history)))
        assertEquals(WhyNot.ANDROID_HIDES_IT, (r.running as Reading.NotRead).why)
        assertEquals(1, r.wakes.valueOrNull()!!.size)
        assertEquals(setOf("What is running now", "Alarms"), r.gaps.map { it.what }.toSet())
    }

    // ---- Guide -----------------------------------------------------------------------------------------

    @Test fun `commands carry the real package name and profile`() {
        assertEquals(
            listOf("adb shell pm grant com.rfwatch.app android.permission.DUMP", "adb shell pm grant com.rfwatch.app android.permission.PACKAGE_USAGE_STATS"),
            DeepScanGuide.grantCommands("com.rfwatch.app"),
        )
        assertEquals("adb shell pm revoke --user 10 com.rfwatch.app android.permission.DUMP", DeepScanGuide.revokeCommands("com.rfwatch.app", user = 10)[0])
        listOf("", "a", "a.b; reboot", "a.b\nreboot", "a.\$(x)", "-r a.b").forEach { assertFailsWith<IllegalArgumentException>(it) { DeepScanGuide.grantCommands(it) } }
    }

    @Test fun `every guide ends by turning debugging off, and undoes the same two permissions`() {
        for (c in Computer.entries) {
            val steps = DeepScanGuide.setUp("com.rfwatch.app", c)
            assertEquals("Turn USB debugging off again", steps.last().title)
            val given = steps.flatMap { it.commands }.filter { "pm grant" in it }
            val undone = DeepScanGuide.undo("com.rfwatch.app", c).flatMap { it.commands }
            assertEquals(given, undone.map { it.replace("pm revoke", "pm grant") })
        }
        // The phone only asks once the computer has tried to talk to it, so the command comes first.
        val allow = DeepScanGuide.setUp("com.rfwatch.app", Computer.MAC).single { it.commands == listOf("./adb devices") }.text
        assertTrue(allow.indexOf("run this") in 0 until allow.indexOf("tap Allow") && "Run it again" in allow)
        val words = (DeepScanGuide.BEFORE_YOU_START + DeepScanGuide.WHAT_IT_DOES + DeepScanGuide.USAGE_SWITCHED_OFF + Computer.entries.flatMap { c ->
            (DeepScanGuide.setUp("a.b", c) + DeepScanGuide.undo("a.b", c)).flatMap { listOf(it.title, it.text) }
        } + listOf("xiaomi", "OPPO").mapNotNull(DeepScanGuide::makerNote)).joinToString(" ").lowercase()
        listOf("safe", "clean", "protected", "infected", "hacked", "threat", "—").forEach { assertFalse(it in words, it) }
        assertNull(DeepScanGuide.makerNote("Google"))
    }

    @Test fun `ready needs both, and usage access left on`() {
        assertTrue(DeepAccess(dump = true, usage = true).ready)
        assertFalse(DeepAccess(dump = true, usage = false).ready)
        assertFalse(DeepAccess(dump = true, usage = true, usageSwitchedOff = true).ready)
        assertFalse(DeepAccess(dump = true, usage = true, offered = false).ready)
    }
}
