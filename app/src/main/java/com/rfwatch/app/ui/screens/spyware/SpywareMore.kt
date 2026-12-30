package com.rfwatch.app.ui.screens.spyware

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.PairedWords
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SensorDiaryEntry
import com.rfwatch.core.cs.spy.SensorDiaryWords
import com.rfwatch.core.cs.spy.WatchKind
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull

/** Reads this page's part when it opens, and again when the person comes back from Settings. */
@Composable
private fun OnShow(vm: SpywareViewModel, load: () -> Unit) = LifecycleResumeEffect(vm) { load(); onPauseOrDispose { } }

// ---- Paired devices --------------------------------------------------------------------------

@Composable
internal fun PairedPage(vm: SpywareViewModel) {
    val read by vm.paired.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    OnShow(vm, vm::loadPaired)
    // Without a reader of its own, what the last scan found is still worth showing.
    val r = read ?: view?.report?.paired
    val since = rememberFor(r) { vm.parts.paired?.let { p -> runCatching { p.compared() }.getOrDefault(Reading.NotRead(WhyNot.FAILED)) } }
    PageList(vm, SpywarePage.Paired) {
        if (r == null) block("wait") { Note(if (vm.parts.paired == null) SpywareWords.SCAN_FIRST else SpywareWords.CHECKING) }
        else {
            block("opening") { OpeningCard(pairedOpening(r)) { go -> vm.go(go, vm::loadPaired) } }
            if (r is Reading.Read && r.value.isNotEmpty() && since != null) block("since") { Note(PairedWords.compared(since, times.nowMs, times.zone)) }
            // Said before the list, because the next thing someone does after a strange name is to remove it.
            block("careful") { Note(SpywareWords.PAIRED_CAREFUL, color = WarnAmber) }
            group("device", r.valueOrNull().orEmpty().inOrder(), { it.id }) { PairedRow(vm, it, times) }
        }
        block("how") { HowThisWorks { Lines(SpywareWords.PAIRED_HOW) } }
    }
}

@Composable
private fun PairedRow(vm: SpywareViewModel, d: PairedDevice, times: Times) {
    val say = LocalSay.current
    val name = d.shownName()
    Column {
        InfoRow(name, SpywareWords.pairedNote(d, times), if (d.isUnknownNew()) Tone.LOOK else Tone.PLAIN)
        if (vm.parts.paired != null) LineButton(
            if (d.mine) SpywareWords.UNMARK else SpywareWords.THIS_IS_MINE,
            Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp).semantics { contentDescription = if (d.mine) SpywareWords.unmarkForReader(name) else SpywareWords.mineForReader(name) },
        ) { vm.setPairedMine(d.id, !d.mine) { saved -> if (!saved) say(SpywareWords.NOT_SAVED) } }
    }
}

// ---- Data sent and received ------------------------------------------------------------------

@Composable
internal fun DataPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    val v = view
    val rows = remember(v) { v?.let(::dataRows) }
    PageList(vm, SpywarePage.Data) {
        if (v == null) { block("none") { Note(SpywareWords.SCAN_FIRST) }; return@PageList }
        block("opening") { OpeningCard(dataOpening(v, rows, vm.parts.deep != null), vm::go) }
        if (rows != null) {
            group("app", rows.apps, { it.packageName }) { d ->
                NavRow(d.label, SpywareWords.data(d), tone = d.tone, lead = { AppTile(d.packageName, d.label, d.tone) }) { vm.open(SpywarePage.App(d.packageName)) }
            }
            heading("removed-title", SpywareWords.REMOVED_APPS)
            block("removed") {
                when (val gone = rows.removed) {
                    is Reading.NotRead -> Note(SpywareWords.activityNotRead(gone.why), color = WarnAmber)
                    is Reading.Read -> Note(if (gone.value.sentBytes + gone.value.receivedBytes == 0L) SpywareWords.REMOVED_NONE else "${SpywareWords.dataUse(gone.value)} ${SpywareWords.REMOVED_LINE}")
                }
            }
        }
        block("how") {
            HowThisWorks {
                v.report.background.valueOrNull()?.let { Lines(listOf(SpywareWords.period(it.fromMs, times))) }
                Lines(SpywareWords.DATA_HOW)
            }
        }
    }
}

// ---- Mic, camera and location diary ----------------------------------------------------------

private const val SPANS_SHOWN = 5

@Composable
internal fun DiaryPage(vm: SpywareViewModel) {
    val read by vm.diary.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    OnShow(vm, vm::loadDiary)
    val r = read
    val notSaved = rememberFor(r) { vm.parts.diary?.let { d -> runCatching { d.notSaved() }.getOrDefault(Reading.NotRead(WhyNot.FAILED)) } }
    PageList(vm, SpywarePage.Diary) {
        if (r == null) block("wait") { Note(SpywareWords.CHECKING) }
        else {
            block("opening") { OpeningCard(diaryOpening(r)) { go -> vm.go(go, vm::loadDiary) } }
            // Both in view: without them, an empty list would look like a clean one.
            block("location") { Note(SensorDiaryWords.LOCATION_LIMIT, color = WarnAmber) }
            if (r is Reading.Read) SensorDiaryWords.notSaved(notSaved)?.let { block("not-saved") { Note(it, color = WarnAmber) } }
            val diary = r.valueOrNull()
            val watched = diary?.watched.orEmpty().filter { it.last > it.first }.sortedByDescending { it.first }
            if (watched.isNotEmpty()) {
                heading("watched-title", SpywareWords.WATCHED_TITLE)
                block("watched") {
                    Panel {
                        Lines(watched.take(SPANS_SHOWN).map { SpywareWords.span(it.first, it.last, times) }, Color.Unspecified)
                        val more = watched.drop(SPANS_SHOWN)
                        if (more.isNotEmpty()) Fold(SpywareWords.earlierTimes(more.size), side = 0.dp) { Lines(more.map { SpywareWords.span(it.first, it.last, times) }) }
                    }
                }
            }
            val entries = diary?.entries.orEmpty().sortedByDescending { it.startMs }
            if (entries.isNotEmpty()) heading("used-title", SpywareWords.IN_USE_TITLE)
            // Two entries can be alike in every field, so the place in the list is the key.
            group("entry", entries.withIndex().toList(), { "${it.index}" }) { (_, e) -> DiaryRow(vm, view, e, times) }
        }
        block("how") { HowThisWorks { Lines(SpywareWords.DIARY_HOW) } }
    }
}

@Composable
private fun DiaryRow(vm: SpywareViewModel, v: ReportView?, e: SensorDiaryEntry, times: Times) {
    val app = e.likelyApp
    val note = SpywareWords.diary(e, app?.let { v?.labelOf(it) ?: tidy(it) }, times)
    val tone = if (e.screenOn == false && !e.duringCall) Tone.LOOK else Tone.PLAIN
    if (app != null && v?.app(app) != null) NavRow(SpywareWords.sensorName(e.what), note, tone = tone) { vm.open(SpywarePage.App(app)) }
    else InfoRow(SpywareWords.sensorName(e.what), note, tone)
}

// ---- Noticed while monitoring ----------------------------------------------------------------

@Composable
internal fun NoticedPage(vm: SpywareViewModel) {
    val state by vm.noticed.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    val say = LocalSay.current
    OnShow(vm, vm::loadNoticed)
    val n = state
    val v = view
    PageList(vm, SpywarePage.Noticed) {
        if (n == null) block("wait") { Note(SpywareWords.CHECKING) }
        else {
            block("opening") { OpeningCard(noticedOpening(n)) { go -> vm.go(go, vm::loadNoticed) } }
            // An app on the list can be noticed before any scan finds it, so the warning can't wait for one.
            if (v != null && v.known.isNotEmpty()) safety(vm, v)
            else if (n.listed() > 0) block("advice") { AdviceCard(SpywareWords.advice(AdviceKind.DONT_REMOVE_YET)) }
            val notes = n.notes.valueOrNull().orEmpty().sortedWith(compareBy({ it.kind != WatchKind.ON_THE_LIST }, { -it.atMs }))
            group("note", notes.withIndex().toList(), { "${it.index}" }) { (_, w) ->
                val packageName = w.packageName
                val name = if (w.label == null && packageName == null) SpywareWords.AN_APP else nameOf(w.label.orEmpty(), packageName.orEmpty())
                val tone = if (w.kind.isOrdinary()) Tone.PLAIN else Tone.LOOK
                if (packageName != null && v?.app(packageName) != null) NavRow(name, SpywareWords.noted(w, times), tone = tone, lead = { AppTile(packageName, name, tone) }) { vm.open(SpywarePage.App(packageName)) }
                else InfoRow(name, SpywareWords.noted(w, times), tone)
            }
            n.daily?.let { on ->
                block("daily") { RowCard(listOf({ SwitchRow(SpywareWords.DAILY, SpywareWords.DAILY_LINE, on) { want -> vm.setDaily(want) { saved -> if (!saved) say(SpywareWords.NOT_SAVED) } } })) }
            }
            block("last") { Note(SpywareWords.daily(n.daily, n.last, times), color = if (n.daily == null || n.last is Reading.NotRead) WarnAmber else Color.Unspecified) }
        }
        block("how") { HowThisWorks { Lines(SpywareWords.NOTICED_HOW) } }
    }
}

// ---- Look for yourself -----------------------------------------------------------------------

@Composable
internal fun LookPage(vm: SpywareViewModel) {
    val looked by vm.looked.collectAsStateWithLifecycle()
    OnShow(vm, vm::loadLooked)
    PageList(vm, SpywarePage.Look) {
        block("opening") { OpeningCard(lookOpening(SpywareWords.LOOK_ITEMS, looked), vm::go) }
        lookWarnings()
        lookItems(vm, "item", SpywareWords.LOOK_ITEMS, looked)
    }
}

/** Above every list of things to look at, never in a fold. */
internal fun LazyListScope.lookWarnings() = block("careful") {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Note(SpywareWords.LOOK_CAREFUL, color = WarnAmber)
        Note(SpywareWords.LOOK_OTHER_PHONE, color = WarnAmber)
    }
}

internal fun LazyListScope.lookItems(vm: SpywareViewModel, name: String, items: List<LookItem>, looked: Reading<Map<String, Long>>?) =
    group(name, items.withIndex().toList(), { "${it.index}" }) { (_, item) -> LookRow(vm, item, looked) }

@Composable
private fun LookRow(vm: SpywareViewModel, item: LookItem, looked: Reading<Map<String, Long>>?) {
    val say = LocalSay.current
    val times = LocalTimes.current
    // Its reason is on the row, so nobody has to open it to learn that it wasn't checked.
    Fold(item.title, listOfNotNull(item.why, lookedNote(item, looked, times)).joinToString("\n")) {
        item.about?.let { Lines(listOf(it)) }
        Lines(item.steps.mapIndexed(SpywareWords::numbered), Color.Unspecified)
        if (vm.looks != null) LineButton(SpywareWords.I_LOOKED, Modifier.padding(top = 4.dp).semantics { contentDescription = SpywareWords.lookedForReader(item.title) }) {
            vm.markLooked(item.id) { saved -> if (!saved) say(SpywareWords.NOT_SAVED) }
        }
    }
}

/** Null while nothing is known about dates. A date that couldn't be read isn't the same as never having looked. */
internal fun lookedNote(item: LookItem, looked: Reading<Map<String, Long>>?, t: Times): String? = when (looked) {
    null -> null
    is Reading.NotRead -> if (looked.why == WhyNot.NEEDS_PERMISSION) SpywareWords.LOOKED_NOT_KEPT else "${SpywareWords.LOOKED_NOT_READ}."
    is Reading.Read -> looked.value[item.id]?.let { SpywareWords.lastLooked(it, t) } ?: SpywareWords.NOT_LOOKED
}
