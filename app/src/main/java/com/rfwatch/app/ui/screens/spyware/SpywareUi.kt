package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.Advice
import com.rfwatch.core.cs.spy.AppActivity
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.DeepReport
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HealthState
import com.rfwatch.core.cs.spy.IconState
import com.rfwatch.core.cs.spy.InstallSource
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.NotChecked
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.RunningService
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.SelfWake
import com.rfwatch.core.cs.spy.SensorKind
import com.rfwatch.core.cs.spy.SensorUse
import com.rfwatch.core.cs.spy.ServiceRun
import com.rfwatch.core.cs.spy.ThreatCategory
import com.rfwatch.core.cs.spy.TrackerHit
import com.rfwatch.core.cs.spy.VerdictLevel
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.isUnwanted
import com.rfwatch.core.cs.spy.valueOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * What the spyware tab shows, worked out from a ScanReport. No Android and no Compose here, so it can be
 * tested, and so 400 apps are sorted once per scan and not while scrolling.
 */

/** KNOWN is the only one drawn in red. */
enum class Tone { PLAIN, LOOK, KNOWN }

enum class ResultKind { KNOWN, LOOK, NONE_KNOWN, NO_RESULT }

sealed class SpywarePage(val key: String) {
    data object Home : SpywarePage("home")
    data object LookAt : SpywarePage("look")
    data object AllApps : SpywarePage("all")
    data class App(val packageName: String) : SpywarePage("app:$packageName")
    data object Running : SpywarePage("running")
    data object Trackers : SpywarePage("trackers")
    data object Health : SpywarePage("health")
    data object Changes : SpywarePage("changes")
    data object Since : SpywarePage("since")
    data object Deep : SpywarePage("deep")
    data object Links : SpywarePage("links")
    data object Facts : SpywarePage("facts")
    data object Safety : SpywarePage("safety")
    data object Gaps : SpywarePage("gaps")
    data object More : SpywarePage("more")
    data object Paired : SpywarePage("paired")
    data object Data : SpywarePage("data")
    data object Diary : SpywarePage("diary")
    data object Noticed : SpywarePage("noticed")
    data object Look : SpywarePage("yourself")
}

data class StepDone(val step: ScanStep, val count: Int)

sealed interface ScanState {
    data class Idle(val lastScanMs: Long?) : ScanState
    /** [total] 0: not known yet. */
    data class Running(val step: ScanStep, val done: Int, val total: Int, val finished: List<StepDone>) : ScanState
    data object Stopped : ScanState
    data class Failed(val why: WhyNot) : ScanState
    data object Done : ScanState
}

/** Folds one progress call into the state. A step is finished once a different one is reported. */
fun ScanState.advance(step: ScanStep, done: Int, total: Int): ScanState.Running {
    val was = this as? ScanState.Running ?: return ScanState.Running(step, done, total, emptyList())
    if (was.step == step) return was.copy(done = done, total = total)
    val finished = (was.finished + StepDone(was.step, maxOf(was.total, was.done))).filter { it.step != step }.distinctBy { it.step }
    return ScanState.Running(step, done, total, finished)
}

enum class AppFilter { TO_LOOK_AT, NOT_FROM_STORE, NO_ICON, NEW, READS_SCREEN, READS_NOTIFICATIONS, HARD_TO_REMOVE, MIC, CAMERA, LOCATION, MESSAGES, DRAWS_OVER, SEES_APPS, INSTALLS_APPS, STARTS_ITSELF, MINE, BUILT_IN }

enum class AppSort { IMPORTANT, NAME, NEWEST }

data class AppRow(
    val packageName: String,
    val label: String,
    val note: String?,
    val tone: Tone,
    val flags: Set<AppFilter>,
    val installedMs: Long,
    val score: Int,
)

val AppReport.tone: Tone
    get() = when (verdict.level) {
        VerdictLevel.KNOWN_SPYWARE -> Tone.KNOWN
        VerdictLevel.KNOWN_DUAL_USE, VerdictLevel.LOOK -> Tone.LOOK
        VerdictLevel.ORDINARY -> Tone.PLAIN
    }

/**
 * The match that decided the verdict. The scorer sets a name match aside when the app has its real maker's signature; the
 * verdict is then softer than the match, and showing that match as the answer would accuse a real app. An add-on file is never
 * the answer: honest apps can share one.
 */
val AppReport.mainMatch get() = matches.filter { !it.addOn }.filter {
    val c = it.family.category
    when (verdict.level) {
        VerdictLevel.KNOWN_SPYWARE -> it.strength == MatchStrength.STRONG && !c.honest && !c.isUnwanted
        VerdictLevel.KNOWN_DUAL_USE -> c.honest
        VerdictLevel.LOOK, VerdictLevel.ORDINARY -> it.strength == MatchStrength.WEAK || c.isUnwanted
    }
}.minWithOrNull(compareBy({ it.strength != MatchStrength.STRONG }, { it.family.category.honest }, { it.family.category.isUnwanted }))

/**
 * "Yes, it's mine" is never offered for something made to spy or steal: the person holding the phone may
 * not be the person who owns it, and stalkerware must never end up on a trusted list.
 */
val AppReport.canBeMine: Boolean
    get() = verdict.level != VerdictLevel.KNOWN_SPYWARE && verdict.level != VerdictLevel.ORDINARY &&
        matches.none { it.strength == MatchStrength.STRONG && !it.family.category.honest }

private const val DAY_MS = 86_400_000L
const val NEW_DAYS = 30
const val STALE_DAYS = 7

fun AppProfile.isBuiltIn() = isSystem || install.source == InstallSource.BUILT_IN

private fun AppProfile.granted(vararg names: String) = names.any { "android.permission.$it" in granted }

fun flagsOf(r: AppReport, mine: Boolean, startsItself: Boolean, nowMs: Long): Set<AppFilter> = buildSet {
    val a = r.app
    if (r.tone != Tone.PLAIN && !mine) add(AppFilter.TO_LOOK_AT)
    if (mine) add(AppFilter.MINE)
    if (a.install.source == InstallSource.FILE || a.install.source == InstallSource.COMPUTER) add(AppFilter.NOT_FROM_STORE)
    if (a.icon != IconState.VISIBLE && !a.isBuiltIn()) add(AppFilter.NO_ICON)
    if (!a.isBuiltIn() && a.install.firstInstallMs > 0 && nowMs - a.install.firstInstallMs < NEW_DAYS * DAY_MS) add(AppFilter.NEW)
    if (a.has(Power.ACCESSIBILITY)) add(AppFilter.READS_SCREEN)
    if (a.has(Power.NOTIFICATIONS)) add(AppFilter.READS_NOTIFICATIONS)
    if (a.has(Power.DEVICE_ADMIN) || a.has(Power.DEVICE_OWNER) || a.has(Power.PROFILE_OWNER)) add(AppFilter.HARD_TO_REMOVE)
    if (a.granted("RECORD_AUDIO")) add(AppFilter.MIC)
    if (a.granted("CAMERA")) add(AppFilter.CAMERA)
    if (a.granted("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION")) add(AppFilter.LOCATION)
    if (a.granted("READ_SMS", "RECEIVE_SMS") || a.has(Power.DEFAULT_SMS)) add(AppFilter.MESSAGES)
    if (a.has(Power.OVERLAY)) add(AppFilter.DRAWS_OVER)
    if (a.has(Power.USAGE_ACCESS)) add(AppFilter.SEES_APPS)
    if (a.has(Power.INSTALL_APPS)) add(AppFilter.INSTALLS_APPS)
    if (startsItself) add(AppFilter.STARTS_ITSELF)
    if (a.isBuiltIn()) add(AppFilter.BUILT_IN)
}

private val importantFirst = compareBy<AppRow>({ -it.tone.ordinal }, { AppFilter.MINE in it.flags }, { -it.score }, { it.label.lowercase() }, { it.packageName })

private const val NAME_LENGTH = 60
private const val MARKS_IN_A_ROW = 4
/** Enough for any sentence of ours, with a name or two inside. */
const val SENTENCES = 600
/** Letters by Unicode's rules, but drawn as nothing. */
private val BLANKS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)

/**
 * Text that an app, or someone who set up the phone, wrote: made into one line, with nothing invisible, nothing that turns
 * the line around and no end that never comes. Otherwise a name could push the safety card off the screen, or leave a row
 * without one. Empty when there is nothing to see.
 */
fun tidy(raw: String, max: Int = NAME_LENGTH): String {
    val out = StringBuilder()
    var shown = 0
    var marks = 0
    var i = 0
    while (i < raw.length) {
        val c = raw.codePointAt(i)
        i += Character.charCount(c)
        val type = Character.getType(c)
        val space = Character.isWhitespace(c) || Character.isSpaceChar(c) || c in BLANKS || type == Character.CONTROL.toInt()
        val mark = type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()
        marks = if (mark) marks + 1 else 0
        when {
            space -> { if (out.isNotEmpty() && out.last() != ' ') out.append(' '); continue }
            // Joiners shape letters in several scripts and join emoji.
            c == 0x200C || c == 0x200D -> { if (out.isNotEmpty()) out.appendCodePoint(c); continue }
            type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt() || type == Character.UNASSIGNED.toInt() || marks > MARKS_IN_A_ROW -> continue
        }
        if (shown++ == max) return out.append('…').toString()
        out.appendCodePoint(c)
    }
    return out.trim().toString()
}

/** An app's name as the tab shows it, or its package when the name can't be seen. */
fun nameOf(label: String, packageName: String): String = tidy(label).ifEmpty { packageName }

/** One finished report, sorted and counted once. */
class ReportView(val report: ScanReport, val mine: Set<String>, nowMs: Long, startsItself: (AppProfile) -> Boolean = PlainActivity::canStartItself) {
    private val byPackage = report.apps.associateBy { it.app.packageName }
    fun app(packageName: String): AppReport? = byPackage[packageName]
    private val names = byPackage.mapValues { nameOf(it.value.app.label, it.key) }
    fun labelOf(packageName: String): String = names[packageName] ?: packageName

    val rows: List<AppRow> = byPackage.values.map { r ->
        AppRow(
            r.app.packageName, labelOf(r.app.packageName), SpywareWords.rowNote(r), r.tone,
            flagsOf(r, r.app.packageName in mine && r.canBeMine, startsItself(r.app), nowMs), r.app.install.firstInstallMs, r.verdict.score,
        )
    }.sortedWith(importantFirst)

    val known = rows.filter { it.tone == Tone.KNOWN }
    /** Worth a look and not marked as theirs. Excludes [known]. */
    val toLookAt = rows.filter { it.tone == Tone.LOOK && AppFilter.MINE !in it.flags }
    val marked = rows.filter { AppFilter.MINE in it.flags }
    val filterCounts: Map<AppFilter, Int> = AppFilter.entries.associateWith { f -> rows.count { f in it.flags } }

    val kind: ResultKind = when {
        known.isNotEmpty() -> ResultKind.KNOWN
        report.apps.isEmpty() || report.partlyChecked -> ResultKind.NO_RESULT
        toLookAt.isNotEmpty() -> ResultKind.LOOK
        else -> ResultKind.NONE_KNOWN
    }

    /** What this scan didn't check, each thing once. */
    val gaps: List<Gap> = NotChecked.all(report)

    /** Apps where some file or record couldn't be read. */
    val partlyReadApps: Int = report.gaps.filter { it.isFailure }.flatMap { it.packages }.toSet().size

    val healthToLookAt: Int = report.health.count { it.state == HealthState.LOOK || it.state == HealthState.RISK }
    val healthChecked: Int = report.health.count { it.state != HealthState.COULD_NOT_CHECK }

    /** Android 8 and 9 keep no record of what ran in the background, so an empty list there says nothing. */
    val runsRecorded: Boolean = report.background.valueOrNull()?.gaps.orEmpty().none { it.why == WhyNot.ANDROID_TOO_OLD }

    /** Apps with a recorded background run. Null: not read, or this Android doesn't record it. */
    val seenRunning: Int? = if (runsRecorded) report.background.valueOrNull()?.apps?.count { it.runs.isNotEmpty() } else null
}

/** What a person can do about something that wasn't checked: try again, switch something on, wait for the next scan, or nothing. */
enum class GapKind { FAILED, OPTIONAL, LATER, NEVER }

fun gapKind(g: Gap): GapKind = when {
    g.isFailure || g.why == WhyNot.PHONE_LOCKED -> GapKind.FAILED
    g.why == WhyNot.NEEDS_USAGE_ACCESS || g.why == WhyNot.NEEDS_DEEP_SCAN || g.why == WhyNot.NEEDS_PERMISSION ||
        g.why == WhyNot.BLUETOOTH_OFF -> GapKind.OPTIONAL
    g.why == WhyNot.FIRST_SCAN -> GapKind.LATER
    else -> GapKind.NEVER
}

fun List<AppRow>.shown(filter: AppFilter?, query: String, sort: AppSort): List<AppRow> {
    val q = query.trim()
    val some = filter { r ->
        (filter == null || filter in r.flags) &&
            (q.isEmpty() || r.label.contains(q, ignoreCase = true) || r.packageName.contains(q, ignoreCase = true))
    }
    return when (sort) {
        AppSort.IMPORTANT -> some
        AppSort.NAME -> some.sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
        AppSort.NEWEST -> some.sortedByDescending { it.installedMs }
    }
}

/** Apps put on the phone at or after [fromMs], newest first. Built-in apps are left out: their dates mean nothing. */
fun ReportView.installedSince(fromMs: Long): List<AppRow> =
    rows.filter { AppFilter.BUILT_IN !in it.flags && it.installedMs >= fromMs }.sortedByDescending { it.installedMs }

/** Apps not built in whose install date Android didn't give. */
fun ReportView.withoutDate(): Int = rows.count { AppFilter.BUILT_IN !in it.flags && it.installedMs <= 0 }

// ---- Which safety card -----------------------------------------------------------------------

enum class AdviceKind { DONT_REMOVE_YET, KEEP_AS_IS, REMOVE }

/**
 * A remote access tool, or anything of unknown purpose, may have been put there by hand, so it gets the
 * careful advice. "Remove it" is only for things that steal from strangers.
 */
fun adviceKind(category: ThreatCategory): AdviceKind? = when (category) {
    ThreatCategory.STALKERWARE, ThreatCategory.RAT, ThreatCategory.OTHER -> AdviceKind.DONT_REMOVE_YET
    ThreatCategory.MERCENARY, ThreatCategory.STATE -> AdviceKind.KEEP_AS_IS
    ThreatCategory.BANKER, ThreatCategory.SPYLOAN, ThreatCategory.ADWARE, ThreatCategory.FRAUD, ThreatCategory.TROJAN,
    ThreatCategory.HACKTOOL -> AdviceKind.REMOVE
    ThreatCategory.PARENTAL, ThreatCategory.TRACKING, ThreatCategory.REMOTE_ACCESS -> null
}

fun adviceKind(r: AppReport): AdviceKind? =
    if (r.verdict.level != VerdictLevel.KNOWN_SPYWARE) null
    else r.mainMatch?.let { adviceKind(it.family.category) } ?: AdviceKind.DONT_REMOVE_YET

/** The short safety card. For a whole phone the most careful advice wins. */
object PlainAdvice : AdvicePart {
    override fun forApp(report: AppReport): Advice? = adviceKind(report)?.let(SpywareWords::advice)
    override fun forReport(report: ScanReport): Advice? {
        val all = report.known.mapNotNull(::adviceKind)
        return listOf(AdviceKind.KEEP_AS_IS, AdviceKind.DONT_REMOVE_YET, AdviceKind.REMOVE).firstOrNull { it in all }?.let(SpywareWords::advice)
    }
}

/**
 * What an app's own page says. Known spyware that is no longer there keeps its card: whoever put it there may notice, and
 * an app that something else hides from us looks removed too. Nothing is left to remove, so that part goes.
 */
fun AdvicePart.onPage(r: AppReport, here: Boolean): Advice? = when {
    here -> forApp(r)
    r.verdict.level == VerdictLevel.KNOWN_SPYWARE -> SpywareWords.gone(forApp(r)?.contacts.orEmpty())
    else -> null
}

object PlainActivity : ActivityPart {
    override fun recorded(app: AppProfile, activity: AppActivity?, report: BackgroundReport) = SpywareWords.recorded(activity, Times(report.toMs))
    override fun allowed(app: AppProfile) = SpywareWords.allowed(app)
    override fun canStartItself(app: AppProfile) = app.enabled && !app.stopped && app.selfStart.atBoot
}

// ---- Timeline --------------------------------------------------------------------------------

enum class TimelineFilter { SCREEN_OFF, SENSORS, ALL }

sealed interface TimelineItem {
    val key: String
    data class Day(val date: LocalDate) : TimelineItem { override val key get() = "day:$date" }
    data class Run(override val key: String, val run: ServiceRun, val label: String, val atMs: Long, val builtIn: Boolean, val tone: Tone) : TimelineItem
    data class Use(override val key: String, val use: SensorUse, val label: String, val builtIn: Boolean, val tone: Tone) : TimelineItem
}

data class Timeline(
    val items: List<TimelineItem>,
    /** Entries left out because the app came with the phone. */
    val builtInHidden: Int,
)

/** Newest first, with a heading per day. A run without a start is placed where the records begin. */
fun timeline(view: ReportView, filter: TimelineFilter, showBuiltIn: Boolean, zone: ZoneId): Timeline {
    val background = view.report.background.valueOrNull()
    val runs = if (filter == TimelineFilter.SENSORS || background == null) emptyList() else background.apps.flatMap { it.runs }
        .filter { filter != TimelineFilter.SCREEN_OFF || it.screenOffMs > 0 }
        .map { run -> (run.startMs ?: if (run.startUnclear) run.endMs ?: background.toMs else background.fromMs) to run }
    val uses = view.report.deep.valueOrNull()?.sensorUse?.valueOrNull().orEmpty()
        .filter { filter != TimelineFilter.SCREEN_OFF || it.state == com.rfwatch.core.cs.spy.UseState.BACKGROUND || it.state == com.rfwatch.core.cs.spy.UseState.SERVICE }

    fun builtIn(pkg: String) = view.app(pkg)?.app?.isBuiltIn() == true
    fun tone(pkg: String) = view.app(pkg)?.tone ?: Tone.PLAIN
    // Two records can be alike in every field, and a repeated key crashes a LazyColumn, so number them.
    val seen = HashMap<String, Int>()
    fun unique(k: String): String { val n = seen.merge(k, 1, Int::plus)!!; return if (n == 1) k else "$k#$n" }

    val all = runs.map { (at, r) ->
        at to TimelineItem.Run(unique("run:${r.packageName}:${r.service}:$at"), r, view.labelOf(r.packageName), at, builtIn(r.packageName), tone(r.packageName))
    } + uses.map { u ->
        u.atMs to TimelineItem.Use(unique("use:${u.packageName}:${u.what}:${u.atMs}"), u, view.labelOf(u.packageName), builtIn(u.packageName), tone(u.packageName))
    }
    // A built-in app that needs a look is never folded away.
    fun folded(i: TimelineItem) = when (i) {
        is TimelineItem.Run -> i.builtIn && i.tone == Tone.PLAIN
        is TimelineItem.Use -> i.builtIn && i.tone == Tone.PLAIN
        is TimelineItem.Day -> false
    }
    val kept = if (showBuiltIn) all else all.filterNot { folded(it.second) }
    val out = ArrayList<TimelineItem>(kept.size + 12)
    var day: LocalDate? = null
    kept.sortedByDescending { it.first }.forEach { (at, item) ->
        val d = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        if (d != day) { out += TimelineItem.Day(d); day = d }
        out += item
    }
    return Timeline(out, all.size - kept.size)
}

/** The timeline in days, each with its entries. */
fun List<TimelineItem>.days(): List<Pair<TimelineItem.Day, List<TimelineItem>>> {
    val out = ArrayList<Pair<TimelineItem.Day, MutableList<TimelineItem>>>()
    forEach { if (it is TimelineItem.Day) out += it to ArrayList() else out.last().second += it }
    return out
}

data class RunningApp(
    val packageName: String,
    val label: String,
    val tone: Tone,
    val runs: Int,
    val longestScreenOffMs: Long,
    val lastOpenedMs: Long?,
    val maybeRunning: Boolean,
    val dataBytes: Long?,
    /** Other apps counted in [dataBytes]. */
    val dataSharedWith: Int = 0,
)

/** One line per app that ran in the background, longest with the screen off first. */
fun runningApps(view: ReportView, showBuiltIn: Boolean): List<RunningApp> =
    view.report.background.valueOrNull()?.apps.orEmpty()
        .filter { it.runs.isNotEmpty() }
        .filter { showBuiltIn || view.app(it.packageName)?.let { a -> !a.app.isBuiltIn() || a.tone != Tone.PLAIN } != false }
        .map { a ->
            RunningApp(
                a.packageName, view.labelOf(a.packageName), view.app(a.packageName)?.tone ?: Tone.PLAIN, a.runs.size,
                // Services overlap, so adding them up would claim more time than passed.
                a.runs.maxOf { it.screenOffMs }, a.lastOpenedMs, a.runs.any { it.endMs == null }, a.dataBytes, a.dataSharedWith,
            )
        }
        .sortedWith(compareBy({ -it.tone.ordinal }, { -it.longestScreenOffMs }, { it.label.lowercase() }))

/** One line per app for the deep scan's "now" and "wakes itself up" lists. */
data class DeepApp(val packageName: String, val label: String, val tone: Tone, val running: List<RunningService> = emptyList(), val wakes: List<SelfWake> = emptyList())

private fun <T> ReportView.deepApps(all: List<T>, showBuiltIn: Boolean, pkg: (T) -> String, row: (String, List<T>) -> DeepApp): List<DeepApp> =
    all.groupBy(pkg).filterKeys { p -> showBuiltIn || app(p).let { it == null || !it.app.isBuiltIn() || it.tone != Tone.PLAIN } }
        .map { (p, list) -> row(p, list) }.sortedWith(compareBy({ -it.tone.ordinal }, { it.label.lowercase() }, { it.packageName }))

/** What was running when the scan ran. */
fun runningNow(v: ReportView, running: List<RunningService>, showBuiltIn: Boolean): List<DeepApp> =
    v.deepApps(running, showBuiltIn, { it.packageName }) { p, l -> DeepApp(p, v.labelOf(p), v.app(p)?.tone ?: Tone.PLAIN, running = l) }

fun selfWakers(v: ReportView, wakes: List<SelfWake>, showBuiltIn: Boolean): List<DeepApp> =
    v.deepApps(wakes, showBuiltIn, { it.packageName }) { p, l -> DeepApp(p, v.labelOf(p), v.app(p)?.tone ?: Tone.PLAIN, wakes = l) }

/** Apps that can start without being opened, for phones where the records can't be read. */
fun canStartThemselves(view: ReportView): List<AppRow> =
    view.rows.filter { AppFilter.STARTS_ITSELF in it.flags && (AppFilter.BUILT_IN !in it.flags || it.tone != Tone.PLAIN) }

fun AppReport.activityOr(background: Reading<BackgroundReport>): AppActivity? =
    activity ?: background.valueOrNull()?.apps?.firstOrNull { it.packageName == app.packageName }

/** Last use of each sensor by one app, newest first. */
fun AppReport.lastUses(deep: Reading<DeepReport>): List<SensorUse> =
    (sensorUse.ifEmpty { deep.valueOrNull()?.sensorUse?.valueOrNull().orEmpty().filter { it.packageName == app.packageName } })
        .groupBy(SensorUse::what).values.map { same -> same.maxBy { it.atMs } }.sortedByDescending { it.atMs }

val sensorsThatWatch = setOf(SensorKind.MICROPHONE, SensorKind.CAMERA, SensorKind.LOCATION, SensorKind.SCREEN)

// ---- Trackers --------------------------------------------------------------------------------

sealed interface TrackerState {
    data object NotRun : TrackerState
    data object Failed : TrackerState
    data class Running(val done: Int, val total: Int) : TrackerState
    data class Done(val apps: List<TrackedApp>, val checked: Int, val notRead: Set<String>) : TrackerState
}

data class TrackedApp(val packageName: String, val label: String, val hits: List<TrackerHit>, val canSeeLocation: Boolean)

/** Ordinary services such as crash reports are counted, never shown as findings. */
enum class TrackerTier { WORTH_A_LOOK, ADVERTS, ORDINARY }

fun tierOf(hit: TrackerHit, canSeeLocation: Boolean): TrackerTier = when {
    hit.invasiveness >= 5 -> TrackerTier.WORTH_A_LOOK
    hit.invasiveness == 4 && hit.category.startsWith("location") && canSeeLocation -> TrackerTier.WORTH_A_LOOK
    hit.invasiveness >= 3 -> TrackerTier.ADVERTS
    else -> TrackerTier.ORDINARY
}

val TrackedApp.tier: TrackerTier? get() = hits.minOfOrNull { tierOf(it, canSeeLocation) }

fun trackedApp(app: AppProfile, hits: List<TrackerHit>) = TrackedApp(
    app.packageName, nameOf(app.label, app.packageName), hits.sortedWith(compareBy({ -it.invasiveness }, { it.name })),
    app.granted("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION"),
)

// ---- Link and file check ---------------------------------------------------------------------

sealed interface CheckState {
    data object Empty : CheckState
    data object Working : CheckState
    data class Answer(val answer: CheckAnswer) : CheckState
    /** [detail]: the reason in a full sentence, when there is a better one than [why]. */
    data class NotChecked(val why: WhyNot, val detail: String? = null) : CheckState
}
