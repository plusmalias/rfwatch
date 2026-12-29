package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.DumpParsers
import com.rfwatch.core.cs.spy.DumpResult
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Runs real programs: small scripts standing in for dumpsys, with real pipes, floods and hangs. */
class DumpRunnerTest {
    @get:Rule val folder = TemporaryFolder()

    private fun tool(body: String): String = File(folder.root, "dumpsys").apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }.path

    private fun collect(runner: DumpRunner, vararg args: String): DumpResult<List<String>> =
        runBlocking { runner.dump(args.toList()) { DumpResult(Reading.Read(it.toList())) } }

    private fun <T> DumpResult<T>.value() = (reading as Reading.Read<T>).value

    @Test fun `arguments arrive as given and are never run by a shell`() {
        val marker = File(folder.root, "ran")
        val r = collect(DumpRunner(tool("for a in \"$@\"; do echo \"\$a\"; done")), "appops", "; touch ${marker.path}", "\$(touch ${marker.path})")
        assertEquals(listOf("-t", "20", "appops", "; touch ${marker.path}", "\$(touch ${marker.path})"), r.value())
        assertFalse(marker.exists())
    }

    @Test fun `errors are read too, so a refused lookup is a reason`() {
        val r = runBlocking { DumpRunner(tool("echo \"Can't find service: media_projection\" >&2; exit 20")).dump(listOf("media_projection")) { DumpParsers.screenCapture(it) } }
        assertEquals(WhyNot.ANDROID_HIDES_IT, (r.reading as Reading.NotRead).why)
    }

    @Test fun `a flood of errors doesn't hang it`() {
        val r = collect(DumpRunner(tool("i=0; while [ \$i -lt 20000 ]; do echo 'an error line that is long enough' >&2; i=\$((i+1)); done; echo done")), "x")
        assertEquals("done", r.value().last())
    }

    @Test fun `the time limit keeps what came first`() {
        val program = tool("[ \"\$1\" = warm-up ] && exit 0; echo 'Media Projection: '; echo null; exec sleep 60")
        // macOS checks a new script the first time it runs, which alone can take longer than this time limit.
        assertEquals(0, ProcessBuilder(program, "warm-up").start().waitFor())
        val from = System.nanoTime()
        val runner = DumpRunner(program, timeLimitMs = 500)
        val r = runBlocking { runner.dump(listOf("media_projection")) { DumpParsers.screenCapture(it) } }
        assertEquals(DumpResult(Reading.Read(emptyList()), WhyNot.TIMED_OUT), r)
        val silent = runBlocking { DumpRunner(tool("exec sleep 60"), timeLimitMs = 500).dump(listOf("alarm")) { DumpParsers.alarms(it) } }
        assertEquals(WhyNot.TIMED_OUT, (silent.reading as Reading.NotRead).why)
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - from) < 20)
    }

    @Test fun `a program that Android kills half way didn't finish`() {
        val body = "echo 'Media Projection: '; echo null; "
        fun run(end: String) = runBlocking { DumpRunner(tool(body + end)).dump(listOf("media_projection")) { DumpParsers.screenCapture(it) } }
        assertEquals(DumpResult(Reading.Read(emptyList()), WhyNot.FAILED), run("kill -9 $$"))
        assertEquals(DumpResult(Reading.Read(emptyList<String>())), run("exit 0"))
        // A parser that has all it needs stops reading, and the kill that follows is ours.
        val early = runBlocking { DumpRunner(tool("exec yes 'Media Projection: null'")).dump(listOf("x")) { lines -> DumpResult(Reading.Read(lines.first())) } }
        assertEquals(DumpResult(Reading.Read("Media Projection: null")), early)
    }

    @Test fun `lines come out whole wherever a read happens to stop`() {
        // Longer than one read, no two lines the same length, with letters that take several bytes.
        val lines = (0 until 3_000).map { i -> "$i " + "\u00e9\u4f60".repeat(i % 97) }
        val text = File(folder.root, "text").apply { writeText(lines.joinToString("\r\n") + "\n\nlast, with no line break") }
        assertEquals(lines + listOf("", "last, with no line break"), collect(DumpRunner(tool("cat '${text.path}'")), "x").value())
    }

    @Test fun `too much output, and one endless line, are cut`() {
        val r = collect(DumpRunner(tool("exec yes abcdefg"), maxBytes = 100_000), "x")
        assertEquals(WhyNot.FAILED, r.cutShort)
        assertTrue(r.value().size in 12_000..15_000)
        val line = collect(DumpRunner(tool("exec cat /dev/zero"), maxBytes = 1_000_000), "x")
        assertEquals(WhyNot.FAILED, line.cutShort)
        assertTrue(line.value().all { it.length <= 16 * 1024 })
    }

    @Test fun `Stop kills the program at once`() = runBlocking {
        val pid = File(folder.root, "pid")
        val runner = DumpRunner(tool("echo $$ > ${pid.path}; exec sleep 60"))
        val job = launch { runner.dump(listOf("alarm")) { DumpParsers.alarms(it) } }
        while (!pid.exists() || pid.readText().isBlank()) delay(20)
        val from = System.nanoTime()
        job.cancelAndJoin()
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - from) < 10)
        fun alive() = ProcessBuilder("/bin/sh", "-c", "kill -0 ${pid.readText().trim()} 2>/dev/null").start().waitFor() == 0
        var tries = 0
        while (alive() && tries++ < 100) delay(20)
        assertFalse(alive())
    }

    @Test fun `a missing tool or a parser that breaks is a failure, not a crash`() {
        assertEquals(WhyNot.FAILED, (collect(DumpRunner(folder.root.path + "/none"), "x").reading as Reading.NotRead).why)
        val r = runBlocking { DumpRunner(tool("echo com.example.secret")).dump<Int>(listOf("x")) { error("broke on " + it.first()) } }
        assertEquals(Reading.NotRead(WhyNot.FAILED, "IllegalStateException"), r.reading)
    }
}
