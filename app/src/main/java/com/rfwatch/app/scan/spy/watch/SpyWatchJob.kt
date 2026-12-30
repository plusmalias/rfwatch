package com.rfwatch.app.scan.spy.watch

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

internal interface DailyJob {
    /** Makes sure it is planned. One that is already planned is left alone: planning it again would start the wait anew. */
    fun keep()
    fun cancel()
}

/** Android starts this about once a day, also after a restart of the phone. It does nothing unless monitoring is running. */
class SpyWatchJob : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        val watch = SpyWatch.of(this) ?: return false
        watch.runDaily { jobFinished(params, false) }
        return true
    }

    /** Out of time. What is still running may finish; tomorrow is soon enough for another try. */
    override fun onStopJob(params: JobParameters): Boolean = false

    internal class Schedule(private val context: Context) : DailyJob {
        private val jobs: JobScheduler? get() = context.getSystemService(JobScheduler::class.java)

        override fun keep() {
            val planned = jobs?.getPendingJob(ID)
            if (planned != null && planned.isPersisted && planned.intervalMillis == DAY_MS) return
            jobs?.schedule(
                JobInfo.Builder(ID, ComponentName(context, SpyWatchJob::class.java))
                    // In the last hours of each day, so that two can't come right after each other.
                    .setPeriodic(DAY_MS, 6 * 3600_000L)
                    .setPersisted(true)
                    .build(),
            )
        }

        override fun cancel() { jobs?.cancel(ID) }
    }

    private companion object {
        const val ID = 4244
        const val DAY_MS = 24 * 3600_000L
    }
}
