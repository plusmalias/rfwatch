package com.rfwatch.app.scan.spy

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.ui.screens.spyware.DiaryPart
import com.rfwatch.core.cs.spy.DiaryFile
import com.rfwatch.core.cs.spy.DiaryRules
import com.rfwatch.core.cs.spy.DiarySighting
import com.rfwatch.core.cs.spy.LiveSensorsNow
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SensorDiary
import com.rfwatch.core.cs.spy.SensorKind
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the diary asks this phone, so that the rest can be tested without one. */
internal interface DiaryPhone {
    /** [on] gets every look at the sensors, one after another, on any thread. Returns how to stop. */
    fun watch(on: (LiveSensorsNow) -> Unit): () -> Unit
    fun screenOn(): Boolean?
    fun inCall(): Boolean
    /** A screen of RF Watch is in front. */
    fun ownScreen(): Boolean
    /** Null when it can't be told. Slow. */
    fun likelyApp(kind: SensorKind, screenOn: Boolean?): String?
}

/**
 * Keeps the diary of the microphone, camera and location while monitoring runs. It only listens and opens none of them.
 *
 * Make one and share it. [start] and [stop] return at once and never throw, so nothing here can end monitoring.
 */
class SensorDiaryKeeper internal constructor(
    private val phone: DiaryPhone,
    private val kept: KeptFile<DiaryFile>,
    /** One thread, so that looks are handled in the order they were made. */
    private val live: Executor,
    /** Another one: finding the likely app reads all of Android's records. */
    private val slow: Executor,
    private val now: () -> Long = System::currentTimeMillis,
    private val steady: () -> Long = SystemClock::elapsedRealtime,
) : DiaryPart {

    constructor(context: Context, background: BackgroundReader, remember: () -> Boolean) : this(
        AndroidDiaryPhone(context.applicationContext, background),
        KeptFile(context.applicationContext, "spyware_diary", remember, ::DiaryFile, DiaryFile::encode, DiaryFile::decode, join = { inMemory, saved -> inMemory.after(saved) }),
        live = oneThread("sensor-diary"),
        slow = oneThread("sensor-diary-app"),
    )

    private val lock = Any()
    /** Goes up at every start and stop, so that a look that comes late is left out. */
    private var run = 0
    private var stopWatching: (() -> Unit)? = null
    private var on = false
    /** Only for [live]. On the steady clock. */
    private var savedAt: Long? = null

    /** Call when monitoring starts. Again while it runs does nothing. */
    fun start() {
        quietly {
            val mine = synchronized(lock) { if (on) return; on = true; ++run }
            val stop = phone.watch { quietly { look(mine, it) } }
            val late = synchronized(lock) { if (run == mine) { stopWatching = stop; false } else true }
            if (late) stop()
        }
    }

    /** Call when monitoring stops. */
    fun stop() {
        quietly {
            val stop = synchronized(lock) {
                if (!on) return
                on = false
                run++
                val ticket = kept.ticket
                later(live) { kept.update(ticket) { it.stopped() } }
                stopWatching.also { stopWatching = null }
            }
            stop?.invoke()
        }
    }

    private fun look(mine: Int, n: LiveSensorsNow) {
        val own = phone.ownScreen()
        val s = DiarySighting(
            now(), steady(), DiaryRules.use(SensorKind.MICROPHONE, n.microphone, own), DiaryRules.use(SensorKind.CAMERA, n.camera, own), DiaryRules.use(SensorKind.LOCATION, n.location, own),
            phone.screenOn(), phone.inCall(),
        )
        synchronized(lock) {
            if (run != mine) return
            val ticket = kept.ticket
            later(live) { write(ticket, s) }
        }
    }

    private fun write(ticket: Int, s: DiarySighting) {
        var before = DiaryFile()
        // Now and then also when nothing happened: if Android ends RF Watch, the diary still knows how long it was watching.
        val due = savedAt.let { it == null || s.steadyMs - it >= SAVE_MS }
        val after = kept.update(ticket, save = { old, new -> (due || new.uses != old.uses).also { if (it) savedAt = s.steadyMs } }) { before = it; it.seen(s) } ?: return
        for ((kind, going) in after.going) if (before.going[kind]?.startMs != going.startMs) later(slow) {
            // Android only says what runs now. Asked late, that could be an app that had nothing to do with it.
            if (steady() - s.steadyMs in 0..LATE_MS) phone.likelyApp(kind, s.screenOn)?.let { app -> kept.update(ticket) { it.withLikely(kind, going.startMs, app) } }
        }
    }

    override suspend fun read(): Reading<SensorDiary> = withContext(Dispatchers.IO) {
        val diary = kept.current().toDiary()
        // What was seen since the app started is worth showing, whatever became of the file.
        if (diary.entries.isEmpty()) kept.problem()?.let { return@withContext it }
        Reading.Read(diary)
    }

    /** Why the diary may be incomplete or not outlast this run of the app. Null: it is saved. Off the main thread. */
    override fun notSaved(): Reading.NotRead? = kept.problem()

    /** For "delete everything" and for switching remembering off. Looks already on their way are dropped, and it watches on from now. False if something is left. */
    fun wipe(): Boolean = kept.wipe()

    private fun later(on: Executor, work: () -> Unit) = quietly { on.execute { quietly(work) } }

    /** Errors too: a class the phone's maker left out must not end monitoring. */
    private inline fun quietly(work: () -> Unit) {
        try { work() } catch (e: Throwable) { runCatching { android.util.Log.w("RFWatchDiary", "skipped: ${e.javaClass.simpleName}") } }
    }

    internal companion object {
        const val SAVE_MS = 15 * 60_000L
        const val LATE_MS = 5_000L

        /** Null in the Play edition, which shows no diary, and whenever it can't be made: monitoring must go on without it. */
        fun of(context: Context): SensorDiaryKeeper? = try {
            if (BuildConfig.ALLOW_STALKERWARE_SCAN) (context.applicationContext as RfWatchApp).container.spyware.parts.diary as? SensorDiaryKeeper else null
        } catch (_: Throwable) {
            null
        }

        private fun oneThread(name: String): Executor =
            ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue(), ThreadFactory { Thread(it, name).apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } })
                .apply { allowCoreThreadTimeOut(true) }
    }
}

private class AndroidDiaryPhone(private val context: Context, private val background: BackgroundReader) : DiaryPhone {

    override fun watch(on: (LiveSensorsNow) -> Unit): () -> Unit {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            try {
                LiveSensors(context).forDiary().collect { on(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Without this it would end the app, and monitoring with it.
                android.util.Log.w("RFWatchDiary", "can't watch: ${e.javaClass.simpleName}")
            }
        }
        return { scope.cancel() }
    }

    override fun screenOn(): Boolean? = runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull()

    override fun inCall(): Boolean = runCatching {
        context.getSystemService(AudioManager::class.java)?.mode.let { it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION }
    }.getOrDefault(false)

    override fun ownScreen(): Boolean = runCatching {
        ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }.getOrDefault(true)

    override fun likelyApp(kind: SensorKind, screenOn: Boolean?): String? {
        val running = background.runningNow(System.currentTimeMillis()) ?: return null
        val pm = context.packageManager
        return DiaryRules.likely(kind, running, screenOn, context.packageName) { pkg -> permissions(kind).any { pm.checkPermission(it, pkg) == PackageManager.PERMISSION_GRANTED } }
    }

    private fun permissions(kind: SensorKind) = when (kind) {
        SensorKind.MICROPHONE -> listOf(Manifest.permission.RECORD_AUDIO)
        SensorKind.CAMERA -> listOf(Manifest.permission.CAMERA)
        else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
}
