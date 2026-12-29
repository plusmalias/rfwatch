package com.rfwatch.app.ui.screens.spyware

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.BackgroundWords
import com.rfwatch.core.cs.spy.DeepPart
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.TrackerSummary
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Choices(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }

@Composable
internal fun Choice(text: String, on: Boolean, onClick: () -> Unit) =
    FilterChip(on, onClick, { Text(text, fontSize = 14.sp) }, Modifier.heightIn(min = 48.dp))

// ---- What's running --------------------------------------------------------------------------

/** NOW and WAKES come from the deep scan only. */
private enum class By { TIME, APP, NOW, WAKES }

/** What Android recorded, newest first. "Running" is only said of what was recorded, never of what an app could do. */
@Composable
internal fun RunningPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    var by by rememberSaveable { mutableStateOf(By.TIME) }
    var filter by rememberSaveable { mutableStateOf(TimelineFilter.ALL) }
    var builtIn by rememberSaveable { mutableStateOf(false) }
    val v = view
    val zone = times.zone
    val timeline = remember(v, filter, builtIn, zone) { v?.let { timeline(it, filter, builtIn, zone) } }
    val apps = remember(v, builtIn) { v?.let { runningApps(it, builtIn) }.orEmpty() }
    val open = { p: String -> vm.open(SpywarePage.App(p)) }

    PageList(vm, SpywarePage.Running) {
        vm.parts.live?.let { part -> block("live") { LiveCard(part) } }
        if (v == null) { block("none") { Note(SpywareWords.SCAN_FIRST) }; return@PageList }
        val captured = v.report.deep.valueOrNull()?.screenCapture?.valueOrNull().orEmpty().distinct()
        if (captured.isNotEmpty()) {
            heading("capture-title", SpywareWords.SCREEN_CAPTURED)
            group("capture", captured, { it }) { p ->
                NavRow(v.labelOf(p), v.app(p)?.let(SpywareWords::rowNote), tone = v.app(p)?.tone ?: Tone.PLAIN, lead = { AppTile(p, v.labelOf(p), v.app(p)?.tone ?: Tone.PLAIN) }) { open(p) }
            }
        }

        val background = v.report.background
        if (background is Reading.NotRead) {
            block("no-access") {
                Panel {
                    val access = background.why == WhyNot.NEEDS_USAGE_ACCESS
                    Text(if (access) SpywareWords.HIDDEN_BY_ANDROID else SpywareWords.title(SpywarePage.Gaps), Modifier.semantics { heading() }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Lines(listOf(if (access) SpywareWords.TURN_ON_USAGE else SpywareWords.activityNotRead(background.why)))
                    if (access && vm.parts.deep != null) MainButton(SpywareWords.SHOW_ME_HOW) { vm.open(SpywarePage.Deep) }
                }
            }
            val able = canStartThemselves(v)
            heading("able-title", SpywareWords.canStart(able.size))
            block("able-line") { Note(SpywareWords.CAN_START_LINE) }
            group("able", able, { it.packageName }) { AppRowItem(it, onOpen = open) }
        } else if (background is Reading.Read) {
            block("period") { Note(SpywareWords.period(background.value.fromMs, times)) }
            if (background.value.clockChanged) block("clock") { Note("${BackgroundWords.CLOCK_CHANGED}.", color = WarnAmber) }
            if (!v.runsRecorded) block("no-runs") { Note(SpywareWords.RUNS_NOT_RECORDED, color = WarnAmber) }
        }

        // The deep scan can have records of its own when usage access is off.
        val deep = v.report.deep.valueOrNull()
        val sensors = deep?.sensorUse?.valueOrNull() != null
        val ways = buildList {
            if (background is Reading.Read || sensors) add(By.TIME)
            if (background is Reading.Read) add(By.APP)
            if (deep != null) { add(By.NOW); add(By.WAKES) }
        }
        val way = if (by in ways) by else ways.firstOrNull()
        if (ways.size > 1) block("how") {
            Choices {
                ways.forEach { w ->
                    val text = when (w) { By.TIME -> SpywareWords.BY_TIME; By.APP -> SpywareWords.BY_APP; By.NOW -> SpywareWords.NOW; By.WAKES -> SpywareWords.WAKES }
                    Choice(text, w == way) { by = w }
                }
            }
        }
        val builtInButton = { block("built-in") { LineButton(if (builtIn) SpywareWords.HIDE_BUILT_IN else SpywareWords.SHOW_BUILT_IN_APPS) { builtIn = !builtIn } } }
        when (way) {
            null -> Unit
            By.NOW, By.WAKES -> {
                val read = if (way == By.NOW) deep?.running else deep?.wakes
                if (read is Reading.NotRead) block("deep-not-read") { Note(SpywareWords.activityNotRead(read.why)) } else {
                    if ((if (way == By.NOW) DeepPart.RUNNING else DeepPart.WAKES) in deep?.incomplete.orEmpty()) block("part-missing") { Note(SpywareWords.PART_MISSING, color = WarnAmber) }
                    val rows = if (way == By.NOW) runningNow(v, deep?.running?.valueOrNull().orEmpty(), builtIn) else selfWakers(v, deep?.wakes?.valueOrNull().orEmpty(), builtIn)
                    if (rows.isEmpty()) block("empty") { Note(SpywareWords.NO_RUNS) }
                    group("deep", rows, { it.packageName }) { a ->
                        NavRow(a.label, if (way == By.NOW) SpywareWords.runningNow(a, times) else SpywareWords.wakes(a), tone = a.tone, lead = { AppTile(a.packageName, a.label, a.tone) }) { open(a.packageName) }
                    }
                    builtInButton()
                }
            }
            By.APP -> {
                if (apps.isEmpty()) block("empty") { Note(SpywareWords.NO_RUNS) }
                group("ran", apps, { it.packageName }) { a ->
                    NavRow(a.label, SpywareWords.runningApp(a), tone = a.tone, lead = { AppTile(a.packageName, a.label, a.tone) }) { open(a.packageName) }
                }
                builtInButton()
            }
            By.TIME -> {
                block("filters") {
                    Choices {
                        TimelineFilter.entries.filter { sensors || it != TimelineFilter.SENSORS }
                            .forEach { f -> Choice(SpywareWords.timelineFilter(f), filter == f) { filter = f } }
                    }
                }
                if (sensors && filter == TimelineFilter.SENSORS) block("sensor-period") { Note(SpywareWords.sensorPeriod(deep?.sensorUseFromMs, times)) }
                if (sensors && DeepPart.SENSOR_USE in deep?.incomplete.orEmpty()) block("part-missing") { Note(SpywareWords.PART_MISSING, color = WarnAmber) }
                val t = timeline ?: return@PageList
                if (t.items.isEmpty()) block("empty") { Note(SpywareWords.NO_RUNS) }
                // One card for each day.
                t.items.days().forEach { (day, entries) ->
                    heading(day.key, times.day(day.date))
                    group("run", entries, { it.key }) { item ->
                        when (item) {
                            is TimelineItem.Run -> NavRow(item.label, SpywareWords.run(item.run, day.date, times), tone = item.tone, lead = { AppTile(item.run.packageName, item.label, item.tone) }) { open(item.run.packageName) }
                            is TimelineItem.Use -> NavRow(item.label, SpywareWords.use(item.use, day.date, times), tone = item.tone, lead = { AppTile(item.use.packageName, item.label, item.tone) }) { open(item.use.packageName) }
                            is TimelineItem.Day -> Unit
                        }
                    }
                }
                if (t.builtInHidden > 0 || builtIn) block("built-in") {
                    LineButton(if (builtIn) SpywareWords.HIDE_BUILT_IN else SpywareWords.showBuiltIn(t.builtInHidden)) { builtIn = !builtIn }
                }
            }
        }
        block("limits") { RowCard(listOf({ Fold(SpywareWords.CANT_SHOW) { Lines(SpywareWords.CANT_SHOW_LINES) } })) }
    }
}

/** Listens inside its own list row, not at the top of the page: scrolled out of sight, it stops listening. */
@Composable
private fun LiveCard(part: LivePart) {
    val live by remember(part) { part.now }.collectAsStateWithLifecycle(emptyList())
    if (live.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(SpywareWords.RIGHT_NOW)
        Panel {
            Lines(live.map { it.text }, Color.Unspecified)
            if (live.any { it.inUse }) Lines(listOf(SpywareWords.NOBODY_NAMED))
        }
    }
}

// ---- Hidden trackers -------------------------------------------------------------------------

/** Kept apart from the spyware result, never red: these companies are in ordinary apps. */
@Composable
internal fun TrackersPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val state by vm.trackers.collectAsStateWithLifecycle()
    val scan by vm.scan.collectAsStateWithLifecycle()
    // Opening the page is the request: no second button to press.
    LaunchedEffect(view == null, scan is ScanState.Running) { if (vm.trackers.value == TrackerState.NotRun) vm.lookForTrackers() }
    PageList(vm, SpywarePage.Trackers) {
        block("intro") { Note(TrackerSummary.INTRO) }
        when (val s = state) {
            TrackerState.NotRun, TrackerState.Failed -> block("start") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (view == null) Note(SpywareWords.SCAN_FIRST) else {
                        if (s == TrackerState.Failed) Note(SpywareWords.why(WhyNot.FAILED), color = WarnAmber)
                        MainButton(SpywareWords.TRACKERS_LOOK, enabled = scan !is ScanState.Running, onClick = vm::lookForTrackers)
                    }
                }
            }
            is TrackerState.Running -> block("wait") {
                Panel {
                    Text(SpywareWords.TRACKERS_NOW, Modifier.announced(), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(SpywareWords.count(s.done, s.total), fontSize = 14.sp, color = ConsoleMuted)
                    LinearProgressIndicator({ if (s.total == 0) 0f else (s.done.toFloat() / s.total).coerceIn(0f, 1f) }, trackColor = ConsoleOutline)
                    Lines(listOf(SpywareWords.TRACKERS_WAIT))
                }
            }
            is TrackerState.Done -> {
                block("sum") { Note(SpywareWords.trackersDone(s), Modifier.announced(), Color.Unspecified) }
                block("limits") { Note(TrackerSummary.LIMITS) }
                TrackerTier.entries.forEach { tier ->
                    val apps = s.apps.filter { it.tier == tier }
                    if (apps.isEmpty()) return@forEach
                    heading("tier:$tier", SpywareWords.trackerTier(tier))
                    group("tracked", apps, { it.packageName }) { a ->
                        Fold(a.label, SpywareWords.trackedApp(a), if (tier == TrackerTier.WORTH_A_LOOK) Tone.LOOK else Tone.PLAIN) {
                            TrackerLines(a)
                            LineButton(SpywareWords.APP_DETAILS) { vm.open(SpywarePage.App(a.packageName)) }
                        }
                    }
                }
                if (s.notRead.isNotEmpty()) block("not-read") {
                    RowCard(listOf({ Fold(SpywareWords.trackersNotRead(s.notRead.size)) { Lines(s.notRead.map { view?.labelOf(it) ?: it }.sorted()) } }))
                }
                // In the open: the lists' licences ask for it wherever results are shown.
                vm.parts.trackers?.credit?.ifBlank { null }?.let { c -> block("credit") { Note(c) } }
            }
        }
    }
}
