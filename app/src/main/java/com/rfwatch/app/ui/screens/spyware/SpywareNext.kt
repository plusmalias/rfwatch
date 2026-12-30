package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.DataUse
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HealthState
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SensorDiary
import com.rfwatch.core.cs.spy.WatchKind
import com.rfwatch.core.cs.spy.WatchNote
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull

/*
 * How each page opens, what the first page lists, and the rows of the newer pages. No Android and no Compose here, so all of
 * it can be tested. A part that wasn't read always opens with "Not checked", in amber, never like a page with nothing on it.
 */

/** Where the next step leads. */
sealed interface Go {
    data class Page(val page: SpywarePage) : Go
    data object Scan : Go
    /** Reads this page's part again. */
    data object Again : Go
}

/** The top of a page: one result and one next step. [go] null: [next] is something for the person to do, not a button. */
data class Opening(val line: String, val next: String, val go: Go? = null, val tone: Tone = Tone.PLAIN, /** A limit that must be read with the result. */ val also: String? = null)

/** [canSwitchOn]: there is a page that shows how to turn on usage access and the deep scan. */
fun notCheckedOpening(why: WhyNot, canSwitchOn: Boolean = false, again: Go = Go.Again, line: String = SpywareWords.activityNotRead(why)): Opening {
    val (next, go) = when (why) {
        WhyNot.NEEDS_USAGE_ACCESS, WhyNot.NEEDS_DEEP_SCAN -> if (canSwitchOn) SpywareWords.SHOW_ME_HOW to Go.Page(SpywarePage.Deep) else SpywareWords.NEXT_ALLOW to null
        WhyNot.NEEDS_PERMISSION -> SpywareWords.NEXT_ALLOW to null
        WhyNot.BLUETOOTH_OFF -> SpywareWords.NEXT_BLUETOOTH to null
        WhyNot.PHONE_LOCKED -> SpywareWords.NEXT_UNLOCK to null
        WhyNot.FIRST_SCAN -> SpywareWords.SCAN to Go.Scan
        WhyNot.FAILED, WhyNot.TIMED_OUT, WhyNot.FORMAT_NOT_RECOGNISED -> (if (again == Go.Scan) SpywareWords.SCAN_AGAIN else SpywareWords.TRY_AGAIN) to again
        WhyNot.ANDROID_HIDES_IT, WhyNot.ANDROID_TOO_OLD, WhyNot.NOT_ON_THIS_PHONE -> SpywareWords.LOOK_YOURSELF to Go.Page(SpywarePage.Look)
    }
    return Opening(line, next, go, Tone.LOOK)
}

fun lookAtOpening(v: ReportView): Opening {
    val partly = SpywareWords.SOME_FAILED.takeIf { v.report.partlyChecked }
    val first = v.toLookAt.firstOrNull()
    return when {
        v.known.isNotEmpty() -> Opening(SpywareWords.knownCount(v.known.size), SpywareWords.NEXT_READ_FIRST, tone = Tone.KNOWN, also = partly)
        first != null -> Opening(SpywareWords.lookCount(v.toLookAt.size), SpywareWords.startWith(first.label), Go.Page(SpywarePage.App(first.packageName)), Tone.LOOK, SpywareWords.knownNone(v))
        v.gaps.isNotEmpty() -> Opening(SpywareWords.knownNone(v), SpywareWords.SEE_NOT_CHECKED, Go.Page(SpywarePage.Gaps), if (v.report.partlyChecked) Tone.LOOK else Tone.PLAIN)
        else -> Opening(SpywareWords.knownNone(v), SpywareWords.SHOW_ALL, Go.Page(SpywarePage.AllApps))
    }
}

fun runningOpening(v: ReportView, canSwitchOn: Boolean): Opening {
    val background = v.report.background
    if (background is Reading.NotRead) return notCheckedOpening(background.why, canSwitchOn, Go.Scan)
    val ran = v.seenRunning ?: return notCheckedOpening(WhyNot.ANDROID_TOO_OLD, canSwitchOn)
    val partly = SpywareWords.PART_MISSING.takeIf { background.valueOrNull()?.gaps.orEmpty().any(Gap::isFailure) }
    val first = runningApps(v, showBuiltIn = false).firstOrNull { it.tone != Tone.PLAIN }
    return when {
        first != null -> Opening("${SpywareWords.runningNote(v)}.", SpywareWords.startWith(first.label), Go.Page(SpywarePage.App(first.packageName)), first.tone, partly)
        ran > 0 -> Opening("${SpywareWords.runningNote(v)}.", SpywareWords.NEXT_KNOW_APPS, also = partly)
        else -> Opening("${SpywareWords.runningNote(v)}.", SpywareWords.NEXT_AGAIN, also = partly)
    }
}

fun healthOpening(v: ReportView): Opening {
    val all = v.report.health
    val first = all.firstOrNull { it.state == HealthState.RISK } ?: all.firstOrNull { it.state == HealthState.LOOK }
    return when {
        all.isEmpty() || v.healthChecked == 0 -> Opening(SpywareWords.HEALTH_NONE, SpywareWords.SCAN_AGAIN, Go.Scan, Tone.LOOK)
        v.known.isNotEmpty() -> Opening(if (first != null) SpywareWords.healthLook(v) else SpywareWords.healthFine(v), SpywareWords.NEXT_READ_FIRST, tone = Tone.LOOK)
        first != null -> Opening(SpywareWords.healthLook(v), SpywareWords.nextStartWith(first.title), tone = Tone.LOOK)
        v.healthChecked < all.size -> Opening(SpywareWords.healthFine(v), SpywareWords.SEE_NOT_CHECKED, Go.Page(SpywarePage.Gaps))
        else -> Opening(SpywareWords.healthFine(v), SpywareWords.NEXT_AGAIN)
    }
}

fun changesOpening(v: ReportView, t: Times): Opening = when (val r = v.report.changes) {
    is Reading.NotRead -> if (r.why == WhyNot.NEEDS_PERMISSION) Opening(SpywareWords.changesNotRead(r), SpywareWords.NEXT_REMEMBER, tone = Tone.LOOK)
        else notCheckedOpening(r.why, again = Go.Scan, line = SpywareWords.changesNotRead(r))
    is Reading.Read -> {
        val since = r.value.sinceMs
        val look = r.value.changes.any { it.level == com.rfwatch.core.cs.spy.ChangeLevel.LOOK_NOW }
        when {
            since == null -> Opening(SpywareWords.FIRST_SCAN_LONG, SpywareWords.NEXT_AGAIN)
            r.value.changes.isEmpty() -> Opening("${SpywareWords.NOTHING_CHANGED} ${SpywareWords.since(since, t)}.", SpywareWords.NEXT_AGAIN)
            else -> Opening("${SpywareWords.changesNote(r, t)}. ${SpywareWords.since(since, t)}.", SpywareWords.NEXT_YOUR_CHANGES, tone = if (look) Tone.LOOK else Tone.PLAIN)
        }
    }
}

// ---- What wasn't checked, and what only the person can look at -------------------------------

/** Something to look at by hand. [id] is what the date is kept under; it never holds the name of an app. */
data class LookItem(val id: String, val title: String, val why: String, val steps: List<String>, /** The apps it is about, by name. */ val about: String? = null)

/** A limit of Android as something to look at by hand. Phone health says itself where to look. */
fun lookItem(g: Gap, v: ReportView): LookItem {
    val byHand = v.report.health.firstOrNull { it.title.equals(g.what, ignoreCase = true) && it.state == HealthState.COULD_NOT_CHECK }?.meaning?.let { tidy(it, SENTENCES) }?.ifEmpty { null }
    val steps = when {
        byHand != null -> listOf(byHand, SpywareWords.STEP_KNOW)
        g.packages.isNotEmpty() -> SpywareWords.STEPS_APPS
        g.what in RUNNING -> SpywareWords.STEPS_RUNNING
        else -> SpywareWords.STEPS_OTHER
    }
    val about = g.packages.distinct().takeIf { it.isNotEmpty() }?.let { SpywareWords.names(it.map(v::labelOf)) }
    return LookItem("gap:${g.what}", g.what, "${SpywareWords.why(g.why)}.", steps, about)
}

/** One list: what this scan couldn't see, then what no scan can. */
fun lookYourself(v: ReportView): List<LookItem> = v.gaps.filter { gapKind(it) == GapKind.NEVER }.map { lookItem(it, v) } + SpywareWords.LOOK_ITEMS

private val RUNNING = setOf(com.rfwatch.core.cs.spy.NotChecked.BACKGROUND) + SpywareWords.GAPS_ABOUT_RUNNING

fun gapsOpening(v: ReportView, canSwitchOn: Boolean): Opening {
    val kinds = v.gaps.groupBy(::gapKind)
    val line = SpywareWords.couldNotLine(v.gaps.size)
    val careful = if (v.report.partlyChecked) Tone.LOOK else Tone.PLAIN
    return when {
        v.gaps.isEmpty() -> Opening(SpywareWords.GAPS_NONE, SpywareWords.NEXT_LOOK)
        GapKind.FAILED in kinds -> Opening(line, SpywareWords.SCAN_AGAIN, Go.Scan, careful)
        canSwitchOn && kinds[GapKind.OPTIONAL].orEmpty().any(::needsDeepPage) -> Opening(line, SpywareWords.SHOW_ME_HOW, Go.Page(SpywarePage.Deep), careful)
        else -> Opening(line, SpywareWords.NEXT_LOOK, tone = careful)
    }
}

fun needsDeepPage(g: Gap) = g.why == WhyNot.NEEDS_USAGE_ACCESS || g.why == WhyNot.NEEDS_DEEP_SCAN

/** Never looked at first, then the one looked at longest ago. */
fun lookOpening(items: List<LookItem>, looked: Reading<Map<String, Long>>?): Opening {
    val dates = looked?.valueOrNull() ?: return Opening(SpywareWords.lookNote(items.size) + ".", SpywareWords.nextStartWith(items.first().title))
    val next = items.minBy { dates[it.id] ?: 0L }
    return Opening(SpywareWords.lookedCount(items.count { it.id in dates }, items.size), SpywareWords.nextStartWith(next.title))
}

// ---- The first page --------------------------------------------------------------------------

/** The order of the first page. */
enum class HomePart { APPS, DID, CONNECTIONS, PHONE, LOOK }

/**
 * What the first page lists. [done]: a finished scan is on screen. Without one, only pages that need no scan are listed. An edition
 * that can't list apps gets nothing that names or counts them, whatever parts it was given.
 */
fun homeParts(parts: SpywareParts, view: ReportView?, done: Boolean): List<Pair<HomePart, List<SpywarePage>>> {
    val apps = parts.canListApps
    val scanned = apps && done && view != null
    return listOf(
        HomePart.APPS to listOfNotNull(SpywarePage.LookAt.takeIf { scanned }, SpywarePage.Trackers.takeIf { scanned && parts.trackers != null }),
        HomePart.DID to listOfNotNull(SpywarePage.Running.takeIf { scanned }, SpywarePage.Data.takeIf { scanned }, SpywarePage.Diary.takeIf { apps && parts.diary != null }),
        HomePart.CONNECTIONS to listOfNotNull(
            SpywarePage.Paired.takeIf { parts.paired != null || view?.report?.paired != null }, SpywarePage.Links.takeIf { parts.links != null },
        ),
        HomePart.PHONE to listOfNotNull(SpywarePage.Health.takeIf { scanned }, SpywarePage.Changes.takeIf { scanned }, SpywarePage.Noticed.takeIf { apps && parts.watch != null }),
        HomePart.LOOK to listOf(SpywarePage.Look),
    ).filter { it.second.isNotEmpty() }
}

// ---- Paired devices --------------------------------------------------------------------------

fun PairedDevice.isUnknownNew() = isNew && !mine

/** New ones first, then those nobody marked. */
fun List<PairedDevice>.inOrder() = sortedWith(compareBy({ !it.isUnknownNew() }, { it.mine }, { -it.firstSeenMs }, { it.id }))

/** Whoever holds the device chose its name. */
fun PairedDevice.shownName(): String = tidy(name.orEmpty()).ifEmpty { SpywareWords.NO_NAME }

fun pairedOpening(r: Reading<List<PairedDevice>>): Opening = when (r) {
    is Reading.NotRead -> notCheckedOpening(r.why)
    is Reading.Read -> {
        val new = r.value.count { it.isUnknownNew() }
        val unmarked = r.value.count { !it.mine }
        when {
            r.value.isEmpty() -> Opening(SpywareWords.PAIRED_NONE, SpywareWords.NEXT_AGAIN)
            new > 0 -> Opening("${SpywareWords.pairedNew(new)}.", SpywareWords.NEXT_KNOW_NEW, tone = Tone.LOOK)
            unmarked > 0 -> Opening(SpywareWords.pairedUnmarked(unmarked), SpywareWords.NEXT_MARK)
            else -> Opening(SpywareWords.pairedAllMine(r.value.size), SpywareWords.NEXT_AGAIN)
        }
    }
}

fun pairedNote(r: Reading<List<PairedDevice>>?): String = when (r) {
    null -> SpywareWords.TAP_TO_SEE
    is Reading.NotRead -> SpywareWords.activityNotRead(r.why)
    is Reading.Read -> r.value.count { it.isUnknownNew() }.let { if (it > 0) SpywareWords.pairedNew(it) else if (r.value.isEmpty()) SpywareWords.PAIRED_NONE else SpywareWords.pairedCount(r.value.size) }
}

// ---- Data sent and received ------------------------------------------------------------------

/** [use] null: only the [total] was read. [tone] is what the scan says of the app; how much data it used never changes it. */
data class AppData(val packageName: String, val label: String, val tone: Tone, val total: Long, val use: DataUse?, val sharedWith: Int)

data class DataRows(val apps: List<AppData>, val notRead: Int, val removed: Reading<DataUse>)

/** Most sent first, because what leaves the phone is what matters here. Null: Android's records weren't read at all. */
fun dataRows(v: ReportView): DataRows? {
    val background = v.report.background.valueOrNull() ?: return null
    // Built-in apps are listed too: a total that leaves them out without a word would be wrong.
    val (read, not) = background.apps.partition { it.data != null || it.dataBytes != null }
    val rows = read.map { a ->
        val use = a.data
        AppData(a.packageName, v.labelOf(a.packageName), v.app(a.packageName)?.tone ?: Tone.PLAIN, a.dataBytes ?: (use!!.sentBytes + use.receivedBytes), use, a.dataSharedWith)
    }.filter { it.total > 0 || it.use.let { u -> u != null && u.sentBytes + u.receivedBytes > 0 } }
    return DataRows(rows.sortedWith(compareBy({ it.use == null }, { -(it.use?.sentBytes ?: it.total) }, { it.label.lowercase() }, { it.packageName })), not.size, background.removedApps)
}

fun dataOpening(v: ReportView, rows: DataRows?, canSwitchOn: Boolean): Opening {
    val background = v.report.background
    if (rows == null) return notCheckedOpening((background as? Reading.NotRead)?.why ?: WhyNot.FAILED, canSwitchOn, Go.Scan)
    val missing = rows.notRead.takeIf { it > 0 }?.let(SpywareWords::dataNotRead)
    val top = rows.apps.firstOrNull()
    // Every app without an answer is a failure, not a phone that uses no data.
    if (top == null && rows.notRead > 0) return notCheckedOpening(background.dataWhy(), canSwitchOn, Go.Scan)
    return if (top == null) Opening(SpywareWords.DATA_NONE, SpywareWords.NEXT_AGAIN)
    else Opening(if (top.use != null) SpywareWords.dataMost(top.label) else SpywareWords.dataUsedMost(top.label), SpywareWords.NEXT_DATA, also = missing)
}

private fun Reading<com.rfwatch.core.cs.spy.BackgroundReport>.dataWhy(): WhyNot =
    valueOrNull()?.gaps.orEmpty().firstOrNull { it.what == SpywareWords.GAP_DATA }?.why ?: WhyNot.FAILED

fun dataNote(v: ReportView, rows: DataRows?): String {
    if (rows == null) return SpywareWords.activityNotRead((v.report.background as? Reading.NotRead)?.why ?: WhyNot.FAILED)
    val top = rows.apps.firstOrNull() ?: return if (rows.notRead > 0) SpywareWords.activityNotRead(v.report.background.dataWhy()) else SpywareWords.DATA_NONE
    return if (top.use != null) SpywareWords.dataMost(top.label) else SpywareWords.dataUsedMost(top.label)
}

// ---- Mic, camera and location diary ----------------------------------------------------------

fun diaryOpening(r: Reading<SensorDiary>): Opening = when {
    r is Reading.NotRead -> if (r.why == WhyNot.NEEDS_PERMISSION) Opening("${SpywareWords.whyRemembered(r.why)}.", SpywareWords.NEXT_REMEMBER_THERE, tone = Tone.LOOK) else notCheckedOpening(r.why)
    r is Reading.Read && r.value.entries.isEmpty() ->
        if (r.value.watched.none { it.last > it.first }) Opening(SpywareWords.DIARY_NOT_WATCHING, SpywareWords.NEXT_MONITOR, tone = Tone.LOOK)
        else Opening(SpywareWords.DIARY_NONE, SpywareWords.NEXT_AGAIN, also = SpywareWords.WATCHED_ONLY)
    r is Reading.Read -> {
        val unexplained = r.value.entries.any { it.screenOn == false && !it.duringCall }
        Opening(SpywareWords.diaryCount(r.value.entries.size), if (unexplained) SpywareWords.NEXT_SCREEN_OFF else SpywareWords.NEXT_KNOW_TIMES, tone = if (unexplained) Tone.LOOK else Tone.PLAIN,
            also = if (r.value.watched.any { it.last > it.first }) SpywareWords.WATCHED_ONLY else SpywareWords.WATCHED_UNKNOWN)
    }
    else -> notCheckedOpening(WhyNot.FAILED)
}

// ---- Noticed while monitoring ----------------------------------------------------------------

data class Noticed(val notes: Reading<List<WatchNote>>, /** Null: couldn't be read. */ val daily: Boolean?, val last: Reading<Long>?)

fun Noticed.listed(): Int = notes.valueOrNull().orEmpty().filter { it.kind == WatchKind.ON_THE_LIST }.distinctBy { it.packageName }.size

fun noticedOpening(n: Noticed): Opening = when (val r = n.notes) {
    is Reading.NotRead -> if (r.why == WhyNot.NEEDS_PERMISSION) Opening("${SpywareWords.whyRemembered(r.why)}.", SpywareWords.NEXT_REMEMBER_THERE, tone = Tone.LOOK)
        else notCheckedOpening(r.why, line = SpywareWords.changesNotRead(r))
    is Reading.Read -> when {
        n.listed() > 0 -> Opening(SpywareWords.noticedListed(n.listed()), SpywareWords.NEXT_READ_FIRST, tone = Tone.LOOK)
        r.value.isNotEmpty() -> Opening(SpywareWords.noticedCount(r.value.size), SpywareWords.NEXT_YOUR_CHANGES, tone = if (r.value.any { !it.kind.isOrdinary() }) Tone.LOOK else Tone.PLAIN)
        else -> Opening(SpywareWords.NOTICED_NONE, SpywareWords.NEXT_AGAIN)
    }
}

/** Apps come and go on every phone. The rest is worth a look. */
fun WatchKind.isOrdinary() = this == WatchKind.APP_ADDED || this == WatchKind.APP_REMOVED

fun noticedNote(n: Noticed?): String = when (val r = n?.notes) {
    null -> SpywareWords.TAP_TO_SEE
    is Reading.NotRead -> if (r.why == WhyNot.NEEDS_PERMISSION) SpywareWords.whyRemembered(r.why) else SpywareWords.activityNotRead(r.why)
    is Reading.Read -> if (n.listed() > 0) SpywareWords.noticedListed(n.listed()) else if (r.value.isEmpty()) SpywareWords.NOTICED_NONE else SpywareWords.noticedCount(r.value.size)
}

// ---- Hidden trackers -------------------------------------------------------------------------

/** Never red, and never without saying that this kind of check can miss some. */
fun trackersOpening(s: TrackerState.Done): Opening {
    val look = s.apps.filter { it.tier == TrackerTier.WORTH_A_LOOK }
    val line = SpywareWords.trackersDone(s)
    return when {
        s.checked == 0 -> Opening(line, SpywareWords.SCAN_AGAIN, Go.Scan, Tone.LOOK)
        look.isNotEmpty() -> Opening(line, SpywareWords.startWith(look.first().label), Go.Page(SpywarePage.App(look.first().packageName)), Tone.LOOK, SpywareWords.TRACKERS_MISSED)
        s.apps.isNotEmpty() -> Opening(line, SpywareWords.NEXT_KNOW_APPS, also = SpywareWords.TRACKERS_MISSED)
        else -> Opening(line, SpywareWords.NEXT_AGAIN, also = SpywareWords.TRACKERS_MISSED)
    }
}

// ---- Tools -----------------------------------------------------------------------------------

fun deepOpening(usage: Boolean, ready: Boolean): Opening {
    val line = if (usage && ready) SpywareWords.DEEP_BOTH else if (usage || ready) SpywareWords.DEEP_ONE else SpywareWords.DEEP_NONE
    return if (usage || ready) Opening(line, SpywareWords.SCAN_AGAIN, Go.Scan, also = SpywareWords.DEEP_LINE)
    else Opening(line, SpywareWords.NEXT_DEEP, also = SpywareWords.DEEP_LINE)
}

/** Apps without a date can't be placed, so their number is part of the answer. */
fun sinceOpening(line: String, count: Int, undated: Int) =
    Opening(line, if (count > 0) SpywareWords.NEXT_KNOW_APPS else SpywareWords.NEXT_AGAIN, also = undated.takeIf { it > 0 }?.let(SpywareWords::withoutDate))
