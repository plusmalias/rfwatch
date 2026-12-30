package com.rfwatch.app.scan.spy.watch

import android.content.Context
import android.os.UserManager
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.scan.spy.KeystoreSeal
import com.rfwatch.app.scan.spy.ScanMemory
import com.rfwatch.app.scan.spy.SealedFile
import com.rfwatch.app.ui.screens.spyware.WatchPart
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppRules
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.IndicatorDb
import com.rfwatch.core.cs.spy.IndicatorMatch
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WatchFile
import com.rfwatch.core.cs.spy.WatchFinding
import com.rfwatch.core.cs.spy.WatchKey
import com.rfwatch.core.cs.spy.WatchKind
import com.rfwatch.core.cs.spy.WatchNote
import com.rfwatch.core.cs.spy.WatchRules
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

/** The apps as a scan reads them, without their files. [gaps]: what couldn't be read, so that it isn't taken for a change. */
class WatchedApps(val apps: List<AppProfile>, val gaps: List<Gap>)

/** What can be changed or refused by Android, so that the rest can be tested without a phone. */
internal class WatchPhoneParts(
    val phone: WatchPhone,
    val events: WatchEvents,
    val job: DailyJob,
    val settings: WatchSettings,
    /** Whether the list surely knows this app. */
    val onTheList: (AppProfile) -> Boolean,
    val readApps: suspend () -> Reading<WatchedApps>,
    val notice: () -> Unit,
    val clearNotice: () -> Unit,
)

/**
 * Notices changes on this phone while monitoring runs: apps, who signed them, and accessibility and notification access.
 * Once a day it also compares the phone with the last saved scan. Names stay in [notes]; the notice holds none.
 *
 * Make one and share it. Nothing here throws, and nothing starts where the edition can't list apps.
 */
class SpyWatch internal constructor(
    private val allowed: Boolean,
    private val parts: WatchPhoneParts,
    private val store: WatchStore,
    private val memory: ScanMemory,
    /** One thread, so that changes are handled in the order they happened. */
    private val live: Executor,
    /** Another one: reading all the apps takes a while, and a new app shouldn't have to wait for it. */
    private val slow: Executor,
    private val now: () -> Long = System::currentTimeMillis,
) : WatchPart {

    /** [memory]: the one the scans use, or a wipe there would go unnoticed here. */
    constructor(context: Context, memory: ScanMemory, readApps: suspend () -> Reading<WatchedApps>, notice: () -> Unit, clearNotice: () -> Unit) : this(
        allowed = BuildConfig.ALLOW_STALKERWARE_SCAN,
        parts = WatchPhoneParts(
            AndroidWatchPhone(context.applicationContext), AndroidWatchEvents(context.applicationContext), SpyWatchJob.Schedule(context.applicationContext),
            PrefsWatchSettings(context.applicationContext), { surelyListed(IndicatorDb.match(it)) }, readApps, notice, clearNotice,
        ),
        store = WatchStore(
            SealedFile({ File(context.noBackupFilesDir, "spyware_watch") }, KeystoreSeal("rfwatch_spyware_watch")),
            remember = { memory.remember },
            unlocked = { context.getSystemService(UserManager::class.java)?.isUserUnlocked != false },
            now = System::currentTimeMillis,
        ),
        memory = memory,
        live = oneThread("spy-watch", LIVE_PRIORITY),
        slow = oneThread("spy-watch-daily", Thread.MIN_PRIORITY),
    )

    private val running = AtomicBoolean(false)

    /** Also of apps removed since, because an app may be swapped for another by removing it first. */
    private val signed = ConcurrentHashMap<String, SignedApp>()

    // ---- Monitoring ------------------------------------------------------------------------------

    /** Call when monitoring starts. Again while it runs does nothing. */
    fun start() {
        if (!allowed || !running.compareAndSet(false, true)) return
        val ticket = store.ticket
        // Listening first: what happens while the starting point is read then waits in line instead of being missed.
        quietly { parts.events.start(::onEvent) }
        run(live) { startingPoint(ticket, save = true) }
        if (daily) keepDaily()
    }

    /** Call when monitoring stops. The daily job stays, so that it is still there after a restart; it does nothing meanwhile. */
    fun stop() {
        if (running.compareAndSet(true, false)) quietly { parts.events.stop() }
    }

    private fun onEvent(e: WatchEvent) {
        val ticket = store.ticket
        run(live) {
            when (e) {
                is WatchEvent.Added -> appArrived(ticket, e.packageName, isNew = true)
                is WatchEvent.Updated -> appArrived(ticket, e.packageName, isNew = false)
                is WatchEvent.Removed -> appLeft(ticket, e.packageName)
                WatchEvent.Accessibility -> services(ticket, WatchKind.ACCESSIBILITY_ON)
                WatchEvent.NotificationAccess -> services(ticket, WatchKind.NOTIFICATIONS_ON)
            }
        }
    }

    private fun startingPoint(ticket: Int, save: Boolean) {
        // Compared with what was on when monitoring last ran, so switching it on while monitoring was off is noticed too.
        services(ticket, WatchKind.ACCESSIBILITY_ON, save)
        services(ticket, WatchKind.NOTIFICATIONS_ON, save)
        parts.phone.signers().valueOrNull()?.forEach { (pkg, app) ->
            val before = signed[pkg]
            signed[pkg] = SignedApp(app.certs.ifEmpty { before?.certs.orEmpty() }, app.label ?: before?.label)
        }
    }

    private fun appArrived(ticket: Int, pkg: String, isNew: Boolean) {
        val read = parts.phone.app(pkg).valueOrNull()
        val app = read ?: AppProfile(pkg, signed[pkg]?.label ?: pkg)
        val listed = listed(app) || read != null && listed(parts.phone.withFile(read))
        val before = signed[pkg]
        tell(ticket) { file ->
            // It is back, so removing it once more is news too.
            val next = if (isNew) WatchRules.undone(file, WatchKind.APP_REMOVED, setOf(pkg)) else file
            next to WatchRules.notJustTold(WatchRules.appEvent(app, isNew, before?.certs, listed, file), file, now())
        }
        signed[pkg] = SignedApp(app.certSha256.ifEmpty { before?.certs.orEmpty() }, app.label)
    }

    private fun appLeft(ticket: Int, pkg: String) {
        val found = listOf(WatchFinding(WatchKey(WatchKind.APP_REMOVED, pkg), signed[pkg]?.label))
        tell(ticket) { file -> WatchRules.forgetting(file, pkg) to WatchRules.notJustTold(found, file, now()) }
    }

    private fun services(ticket: Int, kind: WatchKind, save: Boolean = true) {
        // Not readable is not "all off": what was on before stays the starting point.
        val on = (if (kind == WatchKind.ACCESSIBILITY_ON) parts.phone.accessibility() else parts.phone.notificationAccess()).valueOrNull() ?: return
        val packages = on.mapTo(HashSet()) { WatchRules.packageOf(it) }
        val labels = packages.associateWith { signed[it]?.label ?: parts.phone.label(it) }
        tell(ticket, save) { file ->
            val before = if (kind == WatchKind.ACCESSIBILITY_ON) file.accessibility else file.notificationAccess
            val next = if (kind == WatchKind.ACCESSIBILITY_ON) file.copy(accessibility = on) else file.copy(notificationAccess = on)
            if (before == null) return@tell next to emptyList()
            val off = before.mapTo(HashSet()) { WatchRules.packageOf(it) } - packages
            val new = (on - before).mapTo(LinkedHashSet()) { WatchRules.packageOf(it) }
            WatchRules.undone(next, kind, off) to WatchRules.notJustTold(new.map { WatchFinding(WatchKey(kind, it), labels[it]) }, file, now())
        }
    }

    /** A damaged list, or one app it can't take, must not hide that the app is new. */
    private fun listed(app: AppProfile): Boolean = try { parts.onTheList(app) } catch (_: Exception) { false }

    /** Saves and shows the notice together, or neither when everything was wiped meanwhile. */
    private fun tell(ticket: Int, save: Boolean = true, change: (WatchFile) -> Pair<WatchFile, List<WatchFinding>>) {
        var news = false
        store.update(ticket, save, then = { if (news) quietly { parts.notice() } }) { file ->
            val (next, found) = change(file)
            news = found.isNotEmpty()
            if (news) next.telling(found, now()) else next
        }
    }

    // ---- Once a day ------------------------------------------------------------------------------

    override var daily: Boolean
        get() = allowed && parts.settings.daily
        set(on) {
            if (!allowed) return
            parts.settings.daily = on
            if (!on) quietly { parts.job.cancel() } else if (running.get()) keepDaily()
        }

    private fun keepDaily() {
        quietly { parts.job.keep() }
        // The job may have come round while monitoring was off.
        val ticket = store.ticket
        run(slow) {
            val last = store.current().comparedMs
            if (last == null || now() < last || now() - last >= DUE_MS) compare(ticket)
        }
    }

    /** For the job. [done] is always called, on another thread. */
    internal fun runDaily(done: () -> Unit) {
        val ticket = store.ticket
        run(slow) { try { compare(ticket) } finally { done() } }
    }

    /** When the daily comparison last had an answer, or why it had none the last time it tried. Null: not tried yet. */
    override fun lastDaily(): Reading<Long>? = parts.settings.problem?.let { Reading.NotRead(it) } ?: store.current().comparedMs?.let { Reading.Read(it) }

    private fun compare(ticket: Int) {
        if (!daily || !running.get()) return
        memory.nothingToCompare()?.let { return couldNot(ticket, it) }
        val toldBefore = store.current().told
        val at = now()
        val read = when (val r = runBlocking { parts.readApps() }) {
            is Reading.NotRead -> return couldNot(ticket, r)
            is Reading.Read -> r.value
        }
        val apps = read.apps.filter { it.leftBehind == null }
        val report = when (val r = runBlocking { memory.compareOnly(apps, at, read.gaps) }) {
            is Reading.NotRead -> return couldNot(ticket, r)
            is Reading.Read -> r.value
        }
        val found = WatchRules.daily(report, apps, ::listed)
        if (!running.get() || !daily) return
        tell(ticket) { file ->
            WatchRules.stillTold(file, toldBefore, found, apps, iconsRead = read.gaps.none { it.what == AppRules.ICONS_GAP }).copy(comparedMs = at) to found.filter { it.key !in file.told }
        }
        store.update(ticket, then = { parts.settings.problem = null }) { it }
    }

    private fun couldNot(ticket: Int, r: Reading.NotRead) { store.update(ticket, save = false, then = { parts.settings.problem = r.why }) { it } }

    // ---- What was noticed ------------------------------------------------------------------------

    override fun notes(): Reading<List<WatchNote>> = if (allowed) store.notes() else Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE)

    /** For "delete everything" and for switching remembering off. Work still running then saves and shows nothing. False if something is left. */
    fun wipe(): Boolean {
        val gone = store.wipe()
        signed.clear()
        quietly { parts.settings.problem = null }
        quietly { parts.clearNotice() }
        // Monitoring goes on, so it needs a new starting point. Not saved until there is something new to save.
        if (running.get()) store.ticket.let { t -> run(live) { startingPoint(t, save = false) } }
        return gone
    }

    // ---- Never in the way of monitoring ----------------------------------------------------------

    private fun run(on: Executor, work: () -> Unit) = quietly { on.execute { quietly(work) } }

    /** Errors too: a class the phone's maker left out must not end monitoring. */
    private inline fun quietly(work: () -> Unit) {
        try { work() } catch (e: Throwable) { runCatching { android.util.Log.w("RFWatchSpyWatch", "skipped: ${e.javaClass.simpleName}") } }
    }

    internal companion object {
        /** For someone who only runs monitoring now and then, when the job keeps coming round at the wrong time. */
        const val DUE_MS = 20 * 3600_000L

        /** Android's usual level for background work. At the lowest one a busy phone kept a new app waiting for five minutes. */
        const val LIVE_PRIORITY = Thread.NORM_PRIORITY - 1

        /** Null in the Play edition, which can't list apps, and whenever it can't be made: monitoring must go on without it. */
        fun of(context: Context): SpyWatch? = try {
            if (BuildConfig.ALLOW_STALKERWARE_SCAN) (context.applicationContext as RfWatchApp).container.spyware.parts.watch as? SpyWatch else null
        } catch (_: Throwable) {
            null
        }

        fun surelyListed(matches: List<IndicatorMatch>) = matches.any { it.strength == MatchStrength.STRONG }

        private fun oneThread(name: String, level: Int): Executor =
            ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue(), ThreadFactory { Thread(it, name).apply { isDaemon = true; priority = level } })
                .apply { allowCoreThreadTimeOut(true) }
    }
}
