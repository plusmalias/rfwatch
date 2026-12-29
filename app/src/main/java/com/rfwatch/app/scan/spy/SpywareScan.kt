package com.rfwatch.app.scan.spy

import com.rfwatch.app.ui.screens.spyware.SpywareScanner
import com.rfwatch.core.cs.spy.AppIdentity
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.ChangeReport
import com.rfwatch.core.cs.spy.DbInfo
import com.rfwatch.core.cs.spy.DeepReport
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.HealthMemory
import com.rfwatch.core.cs.spy.IndicatorMatch
import com.rfwatch.core.cs.spy.NotChecked
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.SpyScorer
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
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
    val background: suspend (nowMs: Long) -> Reading<BackgroundReport>,
    val deep: suspend (nowMs: Long) -> Reading<DeepReport>,
    val health: suspend (List<AppProfile>) -> List<HealthCheck>,
    val changes: suspend (List<AppProfile>, List<HealthCheck>, Long) -> Reading<ChangeReport>,
    /** Writes the check to the event log. */
    val log: suspend (ScanReport) -> Unit = {},
    /** Runs what saves to disk, unless everything is being wiped. False: it didn't run. */
    val save: suspend (suspend () -> Unit) -> Boolean = { it(); true },
    val now: () -> Long = System::currentTimeMillis,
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

    override suspend fun scan(onProgress: (step: ScanStep, done: Int, total: Int) -> Unit): Reading<ScanReport> = withContext(Dispatchers.Default) {
        val at = parts.now()
        val before = _wipes.value
        onProgress(ScanStep.APP_LIST, 0, 0)
        val apps = when (val r = attempt { parts.apps(onProgress) }) {
            is Reading.NotRead -> return@withContext r
            is Reading.Read -> r.value
        }
        if (apps.isEmpty()) return@withContext Reading.NotRead(WhyNot.FAILED, "Android returned an empty app list.")
        val gaps = ArrayList(parts.appGaps())

        onProgress(ScanStep.KNOWN_SPYWARE, 0, apps.size)
        val list = orNull { parts.list() }
        if (list == null) gaps += Gap("The list of known spyware", WhyNot.FAILED)
        val unmatched = ArrayList<String>()
        val identify = orNull { parts.identifier(apps) } ?: { AppIdentity() }
        val judged = apps.mapIndexed { i, app ->
            coroutineContext.ensureActive()
            val matches = if (list == null) emptyList() else orNull { parts.match(app) } ?: emptyList<IndicatorMatch>().also { unmatched += app.packageName }
            val identity = orNull { identify(app) } ?: AppIdentity()
            onProgress(ScanStep.KNOWN_SPYWARE, i + 1, apps.size)
            AppReport(app, identity, matches, SpyScorer.assess(app, matches, identity, at))
        }
        if (unmatched.isNotEmpty()) gaps += Gap("Some apps against the list of known spyware", WhyNot.FAILED, unmatched)

        onProgress(ScanStep.WHATS_RUNNING, 0, 0)
        val (background, deep, health) = coroutineScope {
            val b = async { attempt { parts.background(at) } }
            // Not [at]: reading the apps can take a minute, and Android's "4 minutes ago" counts from now.
            val d = async { attempt { parts.deep(parts.now()) } }
            val h = async { orNull { parts.health(apps) } }
            val ran = b.await() to d.await()
            onProgress(ScanStep.PHONE_HEALTH, 0, 0)
            Triple(ran.first, ran.second, h.await())
        }
        gaps.addFailure(NotChecked.BACKGROUND, background)
        gaps += background.valueOrNull()?.gaps.orEmpty()
        gaps.addFailure(NotChecked.DEEP, deep)
        gaps += deep.valueOrNull()?.gaps.orEmpty()
        if (health == null) gaps += Gap(NotChecked.HEALTH, WhyNot.FAILED)

        val activity = background.valueOrNull()?.apps.orEmpty().associateBy { it.packageName }
        val used = deep.valueOrNull()?.sensorUse?.valueOrNull().orEmpty().groupBy { it.packageName }
        val reports = SpyScorer.withInstallers(judged).map { it.copy(activity = activity[it.app.packageName], sensorUse = used[it.app.packageName].orEmpty()) }

        onProgress(ScanStep.CHANGES, 0, 0)
        var changes: Reading<ChangeReport> = Reading.NotRead(WhyNot.FAILED)
        onlyIfNotWiped(before) { changes = attempt { parts.changes(apps, health.orEmpty(), at) } }
        // A saved scan that can't be read is replaced by this one and says so on its own row; nothing in this check was missed.
        if ((changes as? Reading.NotRead)?.why != WhyNot.FORMAT_NOT_RECOGNISED) gaps.addFailure(NotChecked.CHANGES, changes)

        val report = ScanReport(at, list ?: NO_LIST, reports, health.orEmpty(), background, deep, changes, gaps)
        onlyIfNotWiped(before) { orNull { parts.log(report) }; coroutineContext.ensureActive(); last.set(report) }
        Reading.Read(report)
    }

    private suspend fun onlyIfNotWiped(before: Int, block: suspend () -> Unit) {
        val ran = parts.save { if (_wipes.value == before) block() }
        if (!ran || _wipes.value != before) throw CancellationException("Everything was wiped during the scan")
    }

    private fun MutableList<Gap>.addFailure(what: String, r: Reading<*>) {
        if (r is Reading.NotRead) Gap(what, r.why).takeIf { it.isFailure }?.let { add(it) }
    }

    private inline fun <T> attempt(block: () -> Reading<T>): Reading<T> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
    }

    private inline fun <T> orNull(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** A total of 0 means the list couldn't be used, so nobody may read the result as "none found". */
        val NO_LIST = DbInfo("", emptyMap(), 0)
    }
}
