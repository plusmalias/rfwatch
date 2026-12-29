package com.rfwatch.core.cs.spy

import java.time.ZoneId

/** Runs one `dumpsys` with these arguments and hands its lines to [parse]. */
interface DumpSource {
    suspend fun <T> dump(args: List<String>, parse: (Sequence<String>) -> DumpResult<T>): DumpResult<T>
}

/**
 * Which dumps to ask for on this version of Android, and how the answers fit together. One failing never
 * stops the rest. [clock] is read before each dump, because "3 hours ago" counts from when that dump ran.
 */
class DeepRead(
    private val source: DumpSource,
    private val sdk: Int,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long,
) {
    private val gaps = ArrayList<Gap>()

    suspend fun read(): DeepReport {
        gaps.clear()
        val (use, fromMs) = sensorUse()
        val now = clock()
        val running = source.dump(listOf("activity", "services")) { DumpParsers.services(it, now) }.orGap(RUNNING)
        val wakes = wakes()
        val capture = source.dump(listOf("media_projection")) { DumpParsers.screenCapture(it) }.orGap(CAPTURE)
        return DeepReport(use, running, wakes, capture, fromMs, gaps.toList())
    }

    private suspend fun appOps(vararg args: String): DumpResult<AppOpsDump> {
        val now = clock()
        return source.dump(listOf("appops", *args)) { DumpParsers.appOps(it, now, zone) }
    }

    private suspend fun sensorUse(): Pair<Reading<List<SensorUse>>, Long?> {
        val keepsHistory = sdk >= ANDROID_12
        val first = if (keepsHistory) appOps("--include-discrete", HISTORY_ROWS) else appOps()
        val why = (first.reading as? Reading.NotRead)?.why
        if (why == WhyNot.NEEDS_DEEP_SCAN || why == WhyNot.ANDROID_HIDES_IT) return first.orGap(USE).let { (it as Reading.NotRead) to null }

        val latest = first.reading.valueOrNull()?.latest
        var withHistory = first
        // Some builds of Android 16 only give the history when asked for it alone.
        if (keepsHistory && first.reading.valueOrNull()?.history == null) withHistory = appOps("--history", "--include-discrete", HISTORY_ROWS)
        val history = withHistory.reading.valueOrNull()?.history

        val uses = latest.orEmpty() + history.orEmpty()
        val cut = first.cutShort.takeIf { latest != null } ?: withHistory.cutShort.takeIf { history != null }
        if (cut != null) gaps += Gap("$USE (some of it)", cut)
        if (latest == null) gaps += Gap(LAST_USES, why ?: WhyNot.FORMAT_NOT_RECOGNISED)
        if (history != null) return Reading.Read(DumpParsers.join(uses)) to withHistory.reading.valueOrNull()?.historyFromMs

        gaps += Gap(HISTORY, if (keepsHistory) (withHistory.reading as? Reading.NotRead)?.why ?: WhyNot.FORMAT_NOT_RECOGNISED else WhyNot.ANDROID_TOO_OLD)
        // Without the history, the camera and audio services each keep a short log of their own.
        val now = clock()
        val camera = source.dump(listOf("media.camera")) { DumpParsers.camera(it, now, zone) }.orGap(RECENT_CAMERA).valueOrNull()
        val mic = if (sdk < ANDROID_10) null
        else source.dump(listOf("audio")) { DumpParsers.recordings(it, now, zone) }.orGap(RECENT_MIC).valueOrNull()
        if (latest == null && camera == null && mic == null) return Reading.NotRead(why ?: WhyNot.FORMAT_NOT_RECOGNISED) to null
        return Reading.Read(DumpParsers.join(uses + camera.orEmpty() + mic.orEmpty())) to null
    }

    private suspend fun wakes(): Reading<List<SelfWake>> {
        val jobs = source.dump(listOf("jobscheduler")) { DumpParsers.jobs(it) }.orGap(JOBS)
        val alarms = source.dump(listOf("alarm")) { DumpParsers.alarms(it) }.orGap(ALARMS)
        if (jobs is Reading.NotRead && alarms is Reading.NotRead) return jobs
        return Reading.Read(jobs.valueOrNull().orEmpty() + alarms.valueOrNull().orEmpty())
    }

    private fun <T> DumpResult<T>.orGap(what: String): Reading<T> {
        (reading as? Reading.NotRead)?.let { gaps += Gap(what, it.why) }
        cutShort?.let { gaps += Gap("$what (some of it)", it) }
        return reading
    }

    companion object {
        /** Most rows to ask for. About a week on a busy phone; [DeepReport.sensorUseFromMs] says how far it really went. */
        const val HISTORY_ROWS = "20000"
        private const val ANDROID_10 = 29
        private const val ANDROID_12 = 31

        private const val USE = "Who used the mic, camera, location and clipboard"
        private const val HISTORY = "The past week of mic, camera and location use"
        private const val LAST_USES = "Last use of the clipboard, messages, contacts and call log"
        private const val RECENT_CAMERA = "Recent camera use"
        private const val RECENT_MIC = "Recent mic use"
        private const val RUNNING = "What is running now"
        private const val JOBS = "Scheduled jobs"
        private const val ALARMS = "Alarms"
        private const val CAPTURE = "Who is recording the screen"
    }
}
