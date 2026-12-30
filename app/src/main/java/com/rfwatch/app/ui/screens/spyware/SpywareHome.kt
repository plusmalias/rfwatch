package com.rfwatch.app.ui.screens.spyware

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.Advice
import com.rfwatch.core.cs.spy.ChangeLevel
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.valueOrNull

@Composable
internal fun HomePage(vm: SpywareViewModel, saveRecord: ((ScanReport) -> Unit)?) {
    val scan by vm.scan.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val trackers by vm.trackers.collectAsStateWithLifecycle()
    val paired by vm.paired.collectAsStateWithLifecycle()
    val noticed by vm.noticed.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    // Something noticed while monitoring must show here without a tap, also before the first scan.
    LifecycleResumeEffect(vm) { vm.loadPaired(); vm.loadNoticed(); onPauseOrDispose { } }
    PageList(vm, SpywarePage.Home) {
        val v = view
        if (!vm.parts.canListApps) block("result") {
            Panel { Lines(listOf(SpywareWords.NO_APP_LIST), Color.Unspecified); Lines(listOf(SpywareWords.NO_APP_LIST_WHY)) }
        } else when (val s = scan) {
            is ScanState.Idle -> {
                block("result") { StartCard(s.lastScanMs, vm::startScan) }
                block("checks") { RowCard(listOf({ Fold(SpywareWords.WHAT_IT_CHECKS) { Lines(SpywareWords.WHAT_IT_CHECKS_LINES) } })) }
            }
            is ScanState.Running -> {
                block("result") { ProgressCard(s, vm::stopScan) }
                block("leave") { Note(SpywareWords.KEEPS_GOING) }
            }
            ScanState.Stopped -> block("result") {
                MessageCard(SpywareWords.STOPPED, listOf(SpywareWords.STOPPED_LINE), WarnAmber, SpywareWords.SCAN_AGAIN, vm::startScan)
            }
            is ScanState.Failed -> block("result") {
                MessageCard(SpywareWords.NO_RESULT, SpywareWords.noResult(s.why), WarnAmber, SpywareWords.TRY_AGAIN, vm::startScan)
            }
            ScanState.Done -> if (v != null) {
                block("result") { ResultCard(v, times, vm::startScan, saveRecord?.takeIf { v.known.isNotEmpty() }?.let { save -> { save(v.report) } }) }
                if (v.gaps.isNotEmpty()) block("gaps") {
                    RowCard(listOf({ NavRow(SpywareWords.couldNotCheck(v.gaps.size)) { vm.open(SpywarePage.Gaps) } }))
                }
                safety(vm, v)
                group("known", v.known, { it.packageName }) { AppRowItem(it) { p -> vm.open(SpywarePage.App(p)) } }
            }
        }
        // Beside the result, not only in its row below: the last scan can be older than what was noticed.
        noticed?.takeIf { vm.parts.canListApps && it.listed() > 0 }?.let { n ->
            block("listed") { RowCard(listOf({ NavRow(SpywareWords.noticedListed(n.listed()), SpywareWords.title(SpywarePage.Noticed), tone = Tone.LOOK) { vm.open(SpywarePage.Noticed) } })) }
        }
        if (scan != ScanState.Done && scan !is ScanState.Running && v != null) block("last") {
            RowCard(listOf({ NavRow(SpywareWords.lastScan(v.report.atMs, times), onClick = vm::showLastReport) }))
        }
        val notes = HomeNotes(trackers, paired, noticed)
        if (scan !is ScanState.Running) homeParts(vm.parts, view, scan == ScanState.Done).forEach { (part, pages) ->
            heading("part:$part", SpywareWords.homePart(part))
            block("rows:$part") { RowCard(pages.map { p -> { HomeRow(vm, p, v, notes) } }) }
        }
        block("rest") {
            RowCard(
                listOf(
                    { NavRow(SpywareWords.title(SpywarePage.Safety)) { vm.open(SpywarePage.Safety) } },
                    { NavRow(SpywareWords.title(SpywarePage.More)) { vm.open(SpywarePage.More) } },
                ),
            )
        }
    }
}

/** One row of the first page, with what is known of it so far. */
@Composable
private fun HomeRow(vm: SpywareViewModel, page: SpywarePage, v: ReportView?, home: HomeNotes) {
    val times = LocalTimes.current
    val changed = v?.report?.changes?.valueOrNull()?.changes.orEmpty().any { it.level == ChangeLevel.LOOK_NOW }
    var count: String? = null
    var tone = Tone.PLAIN
    val note: String?
    val icon: ImageVector
    when (page) {
        SpywarePage.LookAt -> {
            val look = (v?.known?.size ?: 0) + (v?.toLookAt?.size ?: 0)
            count = look.toString(); icon = Icons.Filled.Apps; note = SpywareWords.markedNote(v?.marked?.size ?: 0)
            tone = if (v?.known?.isNotEmpty() == true) Tone.KNOWN else if (look > 0) Tone.LOOK else Tone.PLAIN
        }
        SpywarePage.Trackers -> {
            icon = Icons.Filled.TravelExplore; note = SpywareWords.trackersNote(home.trackers)
            if ((home.trackers as? TrackerState.Done)?.apps?.any { it.tier == TrackerTier.WORTH_A_LOOK } == true) tone = Tone.LOOK
        }
        SpywarePage.Running -> { icon = Icons.Filled.Timeline; note = v?.let(SpywareWords::runningNote) }
        SpywarePage.Data -> { icon = Icons.Filled.SwapVert; note = v?.let { dataNote(it, remember(it) { dataRows(it) }) } }
        SpywarePage.Diary -> { icon = Icons.Filled.Mic; note = SpywareWords.TAP_TO_SEE }
        SpywarePage.Paired -> {
            val read = home.paired ?: v?.report?.paired
            icon = Icons.Filled.Bluetooth; note = pairedNote(read)
            if (read?.valueOrNull().orEmpty().any { it.isUnknownNew() }) tone = Tone.LOOK
        }
        SpywarePage.Links -> { icon = Icons.Filled.Link; note = null }
        SpywarePage.Health -> { icon = Icons.Filled.PhoneAndroid; note = v?.let(SpywareWords::healthNote); if ((v?.healthToLookAt ?: 0) > 0) tone = Tone.LOOK }
        SpywarePage.Changes -> { icon = Icons.Filled.History; note = v?.let { SpywareWords.changesNote(it.report.changes, times) }; if (changed) tone = Tone.LOOK }
        SpywarePage.Noticed -> {
            icon = Icons.Filled.Notifications; note = noticedNote(home.noticed)
            if (home.noticed?.let { noticedOpening(it).tone } == Tone.LOOK) tone = Tone.LOOK
        }
        else -> { icon = Icons.Filled.Visibility; note = SpywareWords.lookNote(SpywareWords.LOOK_ITEMS.size) }
    }
    val tint = when (tone) { Tone.KNOWN -> DangerRed; Tone.LOOK -> WarnAmber; Tone.PLAIN -> if (count == null) RadarCyan else ConsoleMuted }
    // The section is called the same as its only row, so that row says what is behind it instead.
    if (page == SpywarePage.Look) NavRow(note.orEmpty(), lead = { IconTile(icon, tint) }) { vm.open(page) }
    else NavRow(SpywareWords.title(page), note, count, tone = if (page == SpywarePage.LookAt) Tone.PLAIN else tone, lead = { IconTile(icon, tint) }) { vm.open(page) }
}

/** What the first page knows besides the scan. */
private class HomeNotes(val trackers: TrackerState, val paired: Reading<List<PairedDevice>>?, val noticed: Noticed?)

@Composable
private fun Hero(border: Color, heading: String, headingColor: Color, lines: List<String>, content: @Composable () -> Unit) = Panel(border) {
    // One live region for heading and lines, so a reader hears the whole result once and nothing twice.
    Column(Modifier.announced(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(heading, Modifier.semantics { heading() }, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = headingColor)
        Lines(lines)
    }
    Column(Modifier.padding(top = 10.dp)) { content() }
}

@Composable
private fun StartCard(lastScanMs: Long?, onScan: () -> Unit) {
    val times = LocalTimes.current
    Hero(
        ConsoleOutline, SpywareWords.FIRST_HEADING, Color.Unspecified,
        listOfNotNull(SpywareWords.FIRST_LINE, lastScanMs?.let { SpywareWords.lastScan(it, times) }),
    ) { MainButton(SpywareWords.SCAN, big = true, onClick = onScan) }
}

@Composable
private fun MessageCard(heading: String, lines: List<String>, color: Color, button: String, onClick: () -> Unit) =
    Hero(color.copy(alpha = 0.5f), heading, color, lines) { MainButton(button, onClick = onClick) }

@Composable
private fun ResultCard(v: ReportView, times: Times, onScan: () -> Unit, onSave: (() -> Unit)?) {
    val words = SpywareWords.result(v, times)
    val (border, text) = when (v.kind) {
        ResultKind.KNOWN -> DangerRed.copy(alpha = 0.6f) to DangerRed
        ResultKind.LOOK -> WarnAmber.copy(alpha = 0.5f) to Color.Unspecified
        ResultKind.NONE_KNOWN -> ConsoleOutline to Color.Unspecified
        ResultKind.NO_RESULT -> WarnAmber.copy(alpha = 0.5f) to WarnAmber
    }
    Hero(border, words.heading, text, words.lines) {
        if (onSave == null) MainButton(SpywareWords.SCAN_AGAIN, onClick = onScan)
        else SideBySide({ LineButton(SpywareWords.SAVE_RECORD, it, onClick = onSave) }, { LineButton(SpywareWords.SCAN_AGAIN, it, onClick = onScan) })
    }
}

/** Real steps with real counts. Only the step name is read out: a count that changes many times a second is noise. */
@Composable
private fun ProgressCard(s: ScanState.Running, onStop: () -> Unit) = Panel {
    Text(
        SpywareWords.stepNow(s.step), Modifier.announced().semantics { heading() },
        fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold,
    )
    Text(SpywareWords.count(s.done, s.total), fontSize = 14.sp, color = ConsoleMuted)
    val bar = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    if (s.total > 0) LinearProgressIndicator({ (s.done.toFloat() / s.total).coerceIn(0f, 1f) }, bar, trackColor = ConsoleOutline)
    else LinearProgressIndicator(bar, trackColor = ConsoleOutline)
    ScanStep.entries.forEach { step ->
        val done = s.finished.firstOrNull { it.step == step }
        val now = step == s.step
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).semantics(mergeDescendants = true) {
                stateDescription = if (now) SpywareWords.NOW_FOR_READER else if (done != null) SpywareWords.DONE_FOR_READER else SpywareWords.LATER_FOR_READER
            },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val waiting = !now && done == null
            Icon(
                if (now) Icons.Filled.RadioButtonChecked else if (waiting) Icons.Filled.RadioButtonUnchecked else Icons.Filled.Check,
                contentDescription = null, Modifier.size(18.dp), tint = if (waiting) ConsoleMuted else RadarCyan,
            )
            Text(SpywareWords.step(step), Modifier.weight(1f), fontSize = 14.sp, color = if (waiting) ConsoleMuted else Color.Unspecified)
            if (done != null && done.count > 0) Text(done.count.toString(), fontSize = 14.sp, color = ConsoleMuted)
        }
    }
    LineButton(SpywareWords.STOP, Modifier.padding(top = 8.dp), onClick = onStop)
}

/** The safety card, on top of every page that names known spyware beside something to act on. */
internal fun LazyListScope.safety(vm: SpywareViewModel, v: ReportView) {
    val advice = if (v.known.isEmpty()) null else vm.parts.advice.forReport(v.report)
    if (advice != null) block("advice") { AdviceCard(advice) }
}

/**
 * Shown before anything that could be acted on. Numbers are plain text: a call from this phone stays in its
 * call list. [ask] holds the buttons when the card is a question.
 */
@Composable
internal fun AdviceCard(advice: Advice, ask: (@Composable () -> Unit)? = null) = Panel(WarnAmber.copy(alpha = 0.5f), WarnAmber.copy(alpha = 0.08f)) {
    Text(advice.heading, Modifier.semantics { heading() }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    Lines(listOf(advice.text), Color.Unspecified)
    // For a finding, the two numbers that matter most are in view. For a question they wait behind the tap.
    if (ask == null) Lines(advice.contacts.filter { c -> c.reach.any(Char::isDigit) }.map(SpywareWords::contact), Color.Unspecified)
    advice.warning?.let { Lines(listOf(it), Color.Unspecified) }
    ask?.invoke()
    if (advice.steps.isNotEmpty() || advice.contacts.isNotEmpty()) Fold(SpywareWords.WHAT_TO_DO, side = 0.dp) {
        Facts(advice.steps.map { it.title to it.text }, plain = true)
        Facts(advice.contacts.map { SpywareWords.contact(it) to it.about }, plain = true)
    }
    if (advice.removal.isNotEmpty()) Fold(SpywareWords.IF_YOU_REMOVE, side = 0.dp) { Facts(advice.removal.map { it.title to it.text }, plain = true) }
}
