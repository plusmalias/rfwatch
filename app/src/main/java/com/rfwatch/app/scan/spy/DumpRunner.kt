package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.DumpResult
import com.rfwatch.core.cs.spy.DumpSource
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs Android's own `dumpsys` as this app and streams its answer to a parser. The text is never kept, saved
 * or logged. Arguments go straight to the program, never through a shell. The limits are ours as well as
 * dumpsys's own (-t), because a stuck system service can hold up either.
 */
internal class DumpRunner(
    private val tool: String = "/system/bin/dumpsys",
    private val timeLimitMs: Long = 25_000,
    private val maxBytes: Long = 32L * 1024 * 1024,
) : DumpSource {

    override suspend fun <T> dump(args: List<String>, parse: (Sequence<String>) -> DumpResult<T>): DumpResult<T> = coroutineScope {
        val process = try {
            // Errors come in the same stream: read separately, a full error pipe could hang the other.
            ProcessBuilder(listOf(tool, "-t", OWN_LIMIT_S) + args).redirectErrorStream(true).start()
        } catch (e: IOException) {
            return@coroutineScope failed(e)
        } catch (e: SecurityException) {
            return@coroutineScope failed(e)
        }
        // Killing the program is what ends a blocked read, so time limit and Stop both go through here.
        var timedOut = false
        val watchdog = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            try {
                delay(timeLimitMs)
                timedOut = true
            } finally {
                process.destroyForcibly()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                runCatching { process.outputStream.close() }
                val lines = CappedLines(process.inputStream, maxBytes)
                val result = parse(lines.sequence())
                ensureActive()
                // Android kills a background app's programs when it wants the memory, and then the text just ends.
                val died = lines.hitEnd && !(process.waitFor(EXIT_WAIT_MS, TimeUnit.MILLISECONDS) && process.exitValue() == 0)
                ensureActive()
                val stopped = when {
                    timedOut -> WhyNot.TIMED_OUT
                    lines.hitCap || died -> WhyNot.FAILED
                    else -> null
                }
                val reading = result.reading
                when {
                    stopped == null -> result
                    // Nothing readable before we stopped it: the reason is the stop, not the layout.
                    reading is Reading.NotRead && reading.why == WhyNot.FORMAT_NOT_RECOGNISED -> DumpResult(Reading.NotRead(stopped, args.first()))
                    reading is Reading.NotRead -> result
                    else -> result.copy(cutShort = stopped)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
        } finally {
            watchdog.cancel()
            process.destroyForcibly()
            runCatching { process.inputStream.close() }
        }
    }

    /** Only the kind of error: its message could carry text from the dump. */
    private fun failed(e: Exception) = DumpResult<Nothing>(Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName))

    /** Lines as they arrive, up to a total size. One endless line is cut, not collected. */
    private class CappedLines(private val input: InputStream, private val maxBytes: Long) {
        var hitCap = false
            private set
        /** The parser read to the end, rather than stopping once it had all it needed. */
        var hitEnd = false
            private set

        fun sequence(): Sequence<String> = sequence {
            val buffer = ByteArray(16 * 1024)
            val line = java.io.ByteArrayOutputStream(256)
            var total = 0L
            while (true) {
                // Killed while waiting: on some versions that is an error rather than the end of the stream.
                val n = try { input.read(buffer) } catch (_: IOException) { -1 }
                if (n < 0) { hitEnd = true; break }
                total += n
                var from = 0
                while (from < n) {
                    // Whole stretches at a time: these reports run to megabytes.
                    var end = from
                    while (end < n && buffer[end] != NEW_LINE) end++
                    line.write(buffer, from, minOf(end - from, MAX_LINE - line.size()))
                    if (end == n) break
                    yield(line.toString("UTF-8").trimEnd('\r'))
                    line.reset()
                    from = end + 1
                }
                if (total >= maxBytes) { hitCap = true; return@sequence }
            }
            if (line.size() > 0) yield(line.toString("UTF-8"))
        }
    }

    private companion object {
        const val OWN_LIMIT_S = "20"
        const val EXIT_WAIT_MS = 2_000L
        const val MAX_LINE = 16 * 1024
        const val NEW_LINE = '\n'.code.toByte()
    }
}
