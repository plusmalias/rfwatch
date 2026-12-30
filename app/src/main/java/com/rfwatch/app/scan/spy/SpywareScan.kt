package com.rfwatch.app.scan.spy

import com.rfwatch.app.ui.screens.spyware.SpywareScanner
import com.rfwatch.core.cs.spy.AddressMatch
import com.rfwatch.core.cs.spy.AppIdentity
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.BootReport
import com.rfwatch.core.cs.spy.BootState
import com.rfwatch.core.cs.spy.ChangeReport
import com.rfwatch.core.cs.spy.DbInfo
import com.rfwatch.core.cs.spy.DeepReport
import com.rfwatch.core.cs.spy.Evidence
import com.rfwatch.core.cs.spy.EvidenceGroup
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.HealthMemory
import com.rfwatch.core.cs.spy.IndicatorMatch
import com.rfwatch.core.cs.spy.LeftBehind
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.NotChecked
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.SpyScorer
import com.rfwatch.core.cs.spy.SpyVerdict
import com.rfwatch.core.cs.spy.VerdictLevel
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.isUnwanted
import com.rfwatch.core.cs.spy.valueOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/** What [SpywareScan] joins together. Functions, so the order and the failures can be tested without a phone. */
class SpywareScanParts(
    val apps: suspend (onProgress: (ScanStep, Int, Int) -> Unit) -> Reading<List<AppProfile>>,
    /** Asked after [apps]: what that read had to leave out. */
    val appGaps: () -> List<Gap> = { emptyList() },
    /** Null when the bundled list can't be opened or fails its own test. */
    val list: suspend () -> DbInfo?,
    val match: (AppProfile) -> List<IndicatorMatch>,
    /** Given the whole list first, because what came with the phone helps to tell who made the rest. */
    val identifier: (List<AppProfile>) -> (AppProfile) -> AppIdentity,
    val judge: (AppProfile, List<IndicatorMatch>, AppIdentity, Long) -> SpyVerdict = SpyScorer::assess,
    /** Listed internet addresses in the code of each app, by package name. Apps it had no time for are NotRead. */
    val addresses: suspend (List<AppProfile>, onProgress: (Int, Int) -> Unit) -> Map<String, Reading<List<AddressMatch>>> = { _, _ -> emptyMap() },
    /** How the phone started, asked before judging because it decides how far built-in apps are trusted. */
    val startUp: suspend () -> Reading<BootReport> = { Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE) },
    /** Null: this edition or phone has no such part. */
    val paired: (suspend () -> Reading<List<PairedDevice>>)? = null,
    val background: suspend (nowMs: Long) -> Reading<BackgroundReport>,
    val deep: suspend (nowMs: Long) -> Reading<DeepReport>,
    val health: suspend (List<AppProfile>) -> List<HealthCheck>,
    val changes: suspend (List<AppProfile>, List<HealthCheck>, Long) -> Reading<ChangeReport>,
    /** Writes the check to the event log. */
    val log: suspend (ScanReport) -> Unit = {},
    /** Runs what saves to disk, unless everything is being wiped. False: it didn't run. */
    val save: suspend (suspend () -> Unit) -> Boolean = { it(); true },
    val now: () -> Long = System::currentTimeMillis,
    /** The length of a second when a part's time limit is counted. For tests. */
    val secondMs: Long = 1_000,
)

/**
 * The whole spyware check. Only a missing app list ends it. Anything else that fails becomes a [Gap], so the
 * result says "partly checked" instead of quietly looking better than it is.
 */
class SpywareScan(private val parts: SpywareScanParts) : SpywareScanner {

    private val last = AtomicReference<ScanReport?>()
    private val _wipes = MutableStateFlow(0)

    /** Goes up by one at every wipe, so the screens can drop what they hold too. */
    val wipes: StateFlow<Int> = _wipes

    override fun lastReport(): ScanReport? = last.get()

    /** For "wipe everything". A scan that is still running then saves nothing and ends. */
    fun forget() { _wipes.update { it + 1 }; last.set(null) }

    /** The owner said a change was theirs: the report kept here stops asking too. One already wiped stays gone. */
    fun wasMe(checkId: String) { last.updateAndGet { r -> r?.let { HealthMemory.wasMe(it, checkId) } } }

    private class Wiped : Exception()

    override suspend fun scan(onProgress: (step: ScanStep, done: Int, total: Int) -> Unit): Reading<ScanReport> = try {
        check(onProgress)
    } catch (_: Wiped) {
        // An answer, not a cancellation: nobody stopped the scan, and a screen that waits for it would wait for ever.
        Reading.NotRead(WhyNot.FAILED, "Everything was wiped during the scan.")
    }

    private suspend fun check(onProgress: (step: ScanStep, done: Int, total: Int) -> Unit): Reading<ScanReport> = withContext(Dispatchers.Default) {
        val at = parts.now()
        val before = _wipes.value
        onProgress(ScanStep.APP_LIST, 0, 0)
        val found = when (val r = attempt { parts.apps(onProgress) }) {
            is Reading.NotRead -> return@withContext r
            is Reading.Read -> r.value
        }
        if (found.isEmpty()) return@withContext Reading.NotRead(WhyNot.FAILED, "Android returned an empty app list.")
        val gaps = ArrayList(parts.appGaps())

        onProgress(ScanStep.KNOWN_SPYWARE, 0, found.size)
        val list = orNull { parts.list() }
        if (list == null) gaps += Gap("The list of known spyware", WhyNot.FAILED)
        val verified = within(20) { parts.startUp() }.valueOrNull()?.let { it.state == BootState.VERIFIED && it.locked } == true
        // Without a list there is nothing to look the addresses up in.
        val addresses = if (list == null) null else orNull { parts.addresses(found) { done, total -> onProgress(ScanStep.KNOWN_SPYWARE, done, total) } }
        if (list != null && addresses == null) gaps += Gap(NotChecked.ADDRESSES, WhyNot.FAILED)
        addresses.orEmpty().entries.mapNotNull { (pkg, r) -> (r as? Reading.NotRead)?.let { it.why to pkg } }.groupBy({ it.first }, { it.second })
            .forEach { (why, packages) -> gaps += Gap(NotChecked.ADDRESSES, why, packages) }
        val apps = found.map { a -> a.copy(startVerified = verified && a.isSystem, addresses = addresses?.get(a.packageName) ?: a.addresses) }
        /** Hidden and removed apps are judged, but the other parts compare and count what is really installed. */
        val installed = apps.filter { it.leftBehind == null }
        val unmatched = ArrayList<String>()
        val unknown = ArrayList<String>()
        val unjudged = ArrayList<String>()
        val identify = orNull { parts.identifier(apps) }
        if (identify == null) gaps += Gap("What these apps are, and whether one copies another", WhyNot.FAILED)
        val judged = apps.mapIndexed { i, app ->
            coroutineContext.ensureActive()
            val matches = if (list == null) emptyList() else orNull { parts.match(app) } ?: emptyList<IndicatorMatch>().also { unmatched += app.packageName }
            val identity = if (identify == null) AppIdentity() else orNull { identify(app) } ?: AppIdentity().also { unknown += app.packageName }
            val verdict = orNull { parts.judge(app, matches, identity, at) } ?: notJudged(app, matches).also { unjudged += app.packageName }
            onProgress(ScanStep.KNOWN_SPYWARE, i + 1, apps.size)
            AppReport(app, identity, matches, verdict)
        }
        if (unmatched.isNotEmpty()) gaps += Gap("Some apps against the list of known spyware", WhyNot.FAILED, unmatched)
        if (unknown.isNotEmpty()) gaps += Gap("What these apps are, and whether one copies another", WhyNot.FAILED, unknown)
        if (unjudged.isNotEmpty()) gaps += Gap("Everything these apps can do", WhyNot.FAILED, unjudged)

        onProgress(ScanStep.WHATS_RUNNING, 0, 0)
        val (background, deep, healthRead) = coroutineScope {
            val b = async { within(60) { parts.background(at) } }
            // Not [at]: reading the apps can take a minute, and Android's "4 minutes ago" counts from now.
            val d = async { within(DEEP_S) { parts.deep(parts.now()) } }
            val h = async { within(60) { Reading.Read(parts.health(installed)) } }
            val ran = b.await() to d.await()
            onProgress(ScanStep.PHONE_HEALTH, 0, 0)
            Triple(ran.first, ran.second, h.await())
        }
        gaps.addFailure(NotChecked.BACKGROUND, background)
        gaps += background.valueOrNull()?.gaps.orEmpty()
        gaps.addFailure(NotChecked.DEEP, deep)
        gaps += deep.valueOrNull()?.gaps.orEmpty()
        gaps.addFailure(NotChecked.HEALTH, healthRead)
        val health = healthRead.valueOrNull().orEmpty()

        val paired = parts.paired?.let { within(20) { it() } }
        if (paired != null) gaps.addFailure(NotChecked.PAIRED, paired)

        val activity = background.valueOrNull()?.apps.orEmpty().associateBy { it.packageName }
        val used = deep.valueOrNull()?.sensorUse?.valueOrNull().orEmpty().groupBy { it.packageName }
        val linked = orNull { SpyScorer.withInstallers(judged) }
        if (linked == null) gaps += Gap("Which app installed which", WhyNot.FAILED)
        val reports = (linked ?: judged).map { it.copy(activity = activity[it.app.packageName], sensorUse = used[it.app.packageName].orEmpty()) }

        onProgress(ScanStep.CHANGES, 0, 0)
        var changes: Reading<ChangeReport> = Reading.NotRead(WhyNot.FAILED)
        onlyIfNotWiped(before) { changes = within(30) { parts.changes(installed, health, at) } }
        // A saved scan that can't be read is replaced by this one and says so on its own row; nothing in this check was missed.
        if ((changes as? Reading.NotRead)?.why != WhyNot.FORMAT_NOT_RECOGNISED) gaps.addFailure(NotChecked.CHANGES, changes)

        val report = ScanReport(at, list ?: NO_LIST, reports, health, background, deep, changes, gaps, paired)
        onlyIfNotWiped(before) { orNull { parts.log(report) }; coroutineContext.ensureActive(); last.set(report) }
        Reading.Read(report)
    }

    private suspend fun onlyIfNotWiped(before: Int, block: suspend () -> Unit) {
        val ran = parts.save { if (_wipes.value == before) block() }
        if (!ran || _wipes.value != before) throw Wiped()
    }

    /** One app that breaks the scoring mustn't pass as ordinary, or hide what the list says about it. */
    private fun notJudged(app: AppProfile, matches: List<IndicatorMatch>): SpyVerdict {
        val sure = matches.filter { it.strength == MatchStrength.STRONG }.map { it.family }
        val spyware = sure.firstOrNull { !it.category.honest && !it.category.isUnwanted }
        // Adware and the like stay amber here too, and come before an app sold openly.
        val unwanted = sure.firstOrNull { it.category.isUnwanted }
        val found = (spyware ?: unwanted ?: sure.firstOrNull())?.let { Evidence(EvidenceGroup.KNOWN_MATCH, "It matches ${it.name} on the list of apps RF Watch knows.", 0) }
        return SpyVerdict(
            // Nothing of a removed app can run, so it is never an alarm.
            level = if (app.leftBehind == LeftBehind.REMOVED) VerdictLevel.LOOK else if (spyware != null) VerdictLevel.KNOWN_SPYWARE else if (unwanted == null && found != null) VerdictLevel.KNOWN_DUAL_USE else VerdictLevel.LOOK,
            score = 0,
            headline = if (found != null) "On the list of known apps" else "Couldn't be checked fully",
            evidence = listOfNotNull(found, Evidence(EvidenceGroup.ORIGIN, "RF Watch couldn't finish checking this app. That doesn't mean something is wrong with it.", 0)),
        )
    }

    /**
     * Runs one part on its own, so that one stuck inside Android can't keep the rest of the result from the person: the scan goes
     * on and the stray call ends unseen. Counted second by second, because Android may freeze this app for a while in the background.
     */
    private suspend fun <T> within(seconds: Int, part: suspend () -> Reading<T>): Reading<T> {
        val work = CoroutineScope(Dispatchers.Default).async { attempt { part() } }
        try {
            repeat(seconds) { if (withTimeoutOrNull(parts.secondMs) { work.join() } != null) return work.await() }
            return Reading.NotRead(WhyNot.TIMED_OUT)
        } finally {
            work.cancel()
        }
    }

    private fun MutableList<Gap>.addFailure(what: String, r: Reading<*>) {
        if (r is Reading.NotRead) Gap(what, r.why).takeIf { it.isFailure }?.let { add(it) }
    }

    /** Errors as well as exceptions: a class the phone's maker left out, or a file that eats the memory, costs one part. */
    private suspend inline fun <T> attempt(block: () -> Reading<T>): Reading<T> = try {
        block()
    } catch (e: Throwable) {
        // A part's own time limit looks like a cancellation too. Only a scan that was really stopped ends here.
        coroutineContext.ensureActive()
        Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
    }

    private suspend inline fun <T> orNull(block: () -> T?): T? = try {
        block()
    } catch (_: Throwable) {
        coroutineContext.ensureActive()
        null
    }

    companion object {
        /** It runs up to eight programs, each with a limit of its own. */
        private const val DEEP_S = 240

        /** A total of 0 means the list couldn't be used, so nobody may read the result as "none found". */
        val NO_LIST = DbInfo("", emptyMap(), 0)
    }
}
