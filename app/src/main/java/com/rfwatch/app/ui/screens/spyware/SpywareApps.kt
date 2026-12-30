package com.rfwatch.app.ui.screens.spyware

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.Advice
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.CertCheck
import com.rfwatch.core.cs.spy.DataUseWords
import com.rfwatch.core.cs.spy.EvidenceGroup
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SafetyAdvice
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.TrackerSummary
import com.rfwatch.core.cs.spy.VerdictLevel
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull

// ---- Apps to look at -------------------------------------------------------------------------

@Composable
internal fun LookAtPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val v = view
    val open = { p: String -> vm.open(SpywarePage.App(p)) }
    PageList(vm, SpywarePage.LookAt) {
        if (v == null) { block("none") { Note(SpywareWords.SCAN_FIRST) }; return@PageList }
        block("opening") { OpeningCard(lookAtOpening(v), vm::go) }
        safety(vm, v)
        if (v.known.isNotEmpty()) {
            heading("known-title", SpywareWords.KNOWN_HEADING)
            group("known", v.known, { it.packageName }) { AppRowItem(it, onOpen = open) }
        }
        if (v.toLookAt.isEmpty()) block("look-none") { Note(SpywareWords.lookNone(v)) }
        else {
            heading("look-title", SpywareWords.LOOK_HEADING)
            block("look-line") { Note(SpywareWords.LOOK_LINE) }
            group("look", v.toLookAt, { it.packageName }) { AppRowItem(it, onOpen = open) }
        }
        // Always listed: someone else holding the phone could have marked it.
        if (v.marked.isNotEmpty()) {
            heading("mine-title", SpywareWords.MINE_HEADING)
            group("mine", v.marked, { it.packageName }) { AppRowItem(it, onOpen = open) }
        }
        block("all") { LineButton(SpywareWords.SHOW_ALL) { vm.openApps(null) } }
    }
}

// ---- All apps --------------------------------------------------------------------------------

@Composable
internal fun AllAppsPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val choices by vm.choices.collectAsStateWithLifecycle()
    val v = view
    val state = rememberSpot(vm, SpywarePage.AllApps)
    // A new choice starts at the top; coming back from an app doesn't.
    var shownFor by remember { mutableStateOf(choices) }
    LaunchedEffect(choices) { if (shownFor != choices) { shownFor = choices; state.scrollToItem(0) } }
    val rows = remember(v, choices) { v?.rows.orEmpty().shown(choices.filter, choices.query, choices.sort) }
    PageList(vm, SpywarePage.AllApps, state) {
        if (v == null) { block("none") { Note(SpywareWords.SCAN_FIRST) }; return@PageList }
        block("search") { SearchBox(choices.query) { q -> vm.choose { it.copy(query = q) } } }
        block("chips") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val some = AppFilter.entries.filter { (v.filterCounts[it] ?: 0) > 0 || it == choices.filter }
                items(some, key = { it.name }) { f ->
                    FilterChip(
                        selected = choices.filter == f, onClick = { vm.choose { it.copy(filter = if (it.filter == f) null else f) } },
                        label = { Text(SpywareWords.filterChip(f, v.filterCounts[f] ?: 0), fontSize = 14.sp) }, modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
        block("count") {
            val count = @Composable { Note(SpywareWords.someOf(rows.size, v.rows.size), Modifier.announced()) }
            val sort = @Composable {
                TextButton(onClick = { vm.choose { it.copy(sort = AppSort.entries[(it.sort.ordinal + 1) % AppSort.entries.size]) } }, Modifier.heightIn(min = 48.dp)) {
                    Text(SpywareWords.sort(choices.sort), fontSize = 14.sp, color = RadarCyan)
                }
            }
            if (LocalTight.current) Column { count(); sort() }
            else Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { count(); sort() }
        }
        if (rows.isEmpty()) block("empty") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Note(if (choices.query.isBlank()) SpywareWords.NOTHING_HERE else SpywareWords.NO_MATCH)
                LineButton(SpywareWords.SHOW_ALL) { vm.choose { ListChoices(sort = it.sort) } }
            }
        }
        group("app", rows, { it.packageName }) { AppRowItem(it) { p -> vm.open(SpywarePage.App(p)) } }
    }
}

@Composable
private fun SearchBox(query: String, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        query, onChange, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(SpywareWords.SEARCH) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = ConsoleMuted) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Close, contentDescription = SpywareWords.ERASE_SEARCH) }
        }),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
}

// ---- One app, in layers ----------------------------------------------------------------------

@Composable
internal fun AppPage(vm: SpywareViewModel, page: SpywarePage.App, saveRecord: ((ScanReport) -> Unit)?) {
    val view by vm.view.collectAsStateWithLifecycle()
    val trackers by vm.trackers.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    val v = view
    val r = v?.app(page.packageName)
    val here = rememberAsked(true) { vm.parts.stillInstalled(page.packageName) }

    PageList(vm, page) {
        if (v == null || r == null) { block("missing") { Note(SpywareWords.NOT_IN_SCAN) }; return@PageList }
        val row = v.rows.first { it.packageName == page.packageName }
        val mine = AppFilter.MINE in row.flags

        // What it is
        block("top") { AppTop(row, r, here) }
        val advice = vm.parts.advice.onPage(r, here)
        if (advice != null || here && r.canBeMine) block("advice") {
            if (here && r.canBeMine) Yours(vm, advice, r.verdict.level == VerdictLevel.KNOWN_DUAL_USE, mine, page.packageName) else if (advice != null) AdviceCard(advice)
        }

        // Why it's listed
        val good = r.verdict.evidence.filter { it.group == EvidenceGroup.REASSURING }
        val why = r.verdict.evidence - good.toSet()
        if (why.isNotEmpty()) {
            heading("why-title", if (row.tone == Tone.PLAIN) SpywareWords.WHAT_WE_SAW else SpywareWords.WHY_LISTED)
            block("why") { RowCard(why.map { e -> { Text(tidy(e.text, SENTENCES), Modifier.padding(horizontal = 12.dp, vertical = 10.dp), fontSize = 15.sp, lineHeight = 21.sp) } }) }
        }

        // What it can do
        heading("can-title", SpywareWords.CAN_DO)
        block("can") {
            val can = remember(r) { SpywareWords.canDo(r.app) }
            if (can.isEmpty()) Note(SpywareWords.canDoNothing(r.app, v.report.gaps)) else Words(can)
        }
        block("folds") {
            val background = v.report.background
            val folds = buildList<@Composable () -> Unit> {
                val off = SpywareWords.offNow(r.app)
                if (off.isNotEmpty()) add { Fold(SpywareWords.OFF_NOW) { Lines(off) } }
                val unread = SpywareWords.powersNotRead(r.app)
                if (unread.isNotEmpty()) add { Fold(SpywareWords.POWERS_NOT_READ) { Lines(unread) } }
                if (good.isNotEmpty()) add { Fold(SpywareWords.IN_ITS_FAVOUR) { Lines(good.map { it.text }) } }
                add {
                    Fold(SpywareWords.ACTIVITY) {
                        Lines(r.lastUses(v.report.deep).map { SpywareWords.use(it, null, times) })
                        if (background is Reading.Read && !v.runsRecorded) Lines(listOf(SpywareWords.RUNS_NOT_RECORDED))
                        when (background) {
                            is Reading.Read -> Lines(vm.parts.activity.recorded(r.app, r.activityOr(background), background.value))
                            is Reading.NotRead -> Lines(listOf(SpywareWords.activityNotRead(background.why)))
                        }
                    }
                }
                vm.parts.dataDays?.let { part ->
                    add {
                        Fold(SpywareWords.DATA_DAYS) {
                            val days = rememberFor(r) { runCatching { part.days(page.packageName) }.getOrDefault(Reading.NotRead(WhyNot.FAILED)) }
                            if (days == null) Note(SpywareWords.CHECKING)
                            else Lines(days.valueOrNull().orEmpty().map { DataUseWords.day(it, times.today) } + DataUseWords.days(days))
                        }
                    }
                }
                val alone = vm.parts.activity.allowed(r.app)
                if (alone.isNotEmpty()) add { Fold(SpywareWords.BY_ITSELF) { Lines(alone) } }
                add { Fold(SpywareWords.ORIGIN) { Lines(SpywareWords.originLines(r.app.install, r.app.isBuiltIn(), times)) } }
                (trackers as? TrackerState.Done)?.takeIf { page.packageName !in it.notRead && !r.app.isBuiltIn() }?.let { t ->
                    val found = t.apps.firstOrNull { it.packageName == page.packageName }
                    add { Fold(SpywareWords.TRACKERS_INSIDE, found?.let(SpywareWords::trackedApp)) {
                        TrackerLines(found)
                        Lines(listOf(TrackerSummary.LIMITS))
                        // Who made the lists is credited there.
                        LineButton(SpywareWords.ABOUT_TRACKERS) { vm.open(SpywarePage.Trackers) }
                    } }
                }
                r.mainMatch?.family?.takeIf { r.verdict.level != VerdictLevel.ORDINARY }?.let { f ->
                    val about = SpywareWords.aboutLines(f)
                    if (about.isNotEmpty()) add { Fold(SpywareWords.about(f)) { Facts(about) } }
                }
                add { Fold(SpywareWords.TECHNICAL) { Facts(SpywareWords.technical(r), mono = true) } }
            }
            RowCard(folds)
        }
        block("buttons") { AppButtons(vm, r.app, here, saveRecord?.takeIf { row.tone != Tone.PLAIN }?.let { s -> { s(v.report) } }) }
    }
}

@Composable
private fun AppTop(row: AppRow, r: AppReport, here: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AppTile(row.packageName, row.label, row.tone)
        Column(Modifier.weight(1f)) {
            Text(row.label, Modifier.semantics { heading() }, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
            row.note?.let { Text(it, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = row.tone.color()) }
        }
    }
    if (!here) Note(SpywareWords.NO_LONGER_INSTALLED, color = WarnAmber)
    Note(SpywareWords.whatItIs(r) ?: SpywareWords.UNKNOWN_APP, color = Color.Unspecified)
    r.identity.imitates?.let { Note(it, color = WarnAmber) }
    if (r.identity.cert == CertCheck.DIFFERENT) Note(SpywareWords.CERT_DIFFERENT, color = WarnAmber)
}

/** The question for honest apps that get misused, and for unusual ones. Never asked about something made to spy. */
@Composable
private fun Yours(vm: SpywareViewModel, advice: Advice?, ask: Boolean, mine: Boolean, packageName: String) {
    val notSaved by vm.notSaved.collectAsStateWithLifecycle()
    var unsure by rememberSaveable { mutableStateOf(false) }
    if (mine) Panel {
        Text(SpywareWords.MINE_HEADING, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Lines(listOf(SpywareWords.MARKED_LINE))
        LineButton(SpywareWords.UNMARK, Modifier.padding(top = 8.dp)) { vm.setMine(packageName, false) }
    } else AdviceCard(advice ?: Advice(if (ask) SpywareWords.DID_YOU else SpywareWords.DO_YOU_KNOW, SpywareWords.QUESTION_LINE, warning = SafetyAdvice.CAN_ALERT)) {
        if (unsure) Text(SpywareWords.NOT_SURE_LINE, Modifier.announced(), fontSize = 14.sp, lineHeight = 20.sp)
        if (notSaved) Text(SpywareWords.NOT_SAVED, Modifier.announced(), fontSize = 14.sp, color = WarnAmber)
        Column(Modifier.padding(top = 8.dp)) {
            val yes = @Composable { m: Modifier -> LineButton(SpywareWords.YES_MINE, m, enabled = vm.parts.memory != null) { vm.setMine(packageName, true) } }
            if (unsure) yes(Modifier) else SideBySide(yes) { LineButton(SpywareWords.NOT_SURE, it) { unsure = true } }
        }
    }
}

@Composable
private fun AppButtons(vm: SpywareViewModel, app: AppProfile, here: Boolean, onSave: (() -> Unit)?) {
    val settings = settingsOf(vm)
    val say = LocalSay.current
    fun result(opened: Boolean) { if (!opened) say(SpywareWords.SETTINGS_FAILED) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val info = @Composable { m: Modifier -> LineButton(SpywareWords.APP_IN_SETTINGS, m, enabled = here) { result(settings.openInfo(app.packageName)) } }
        if (onSave == null) info(Modifier) else SideBySide({ LineButton(SpywareWords.SAVE_RECORD, it, onClick = onSave) }, info)
        if (here && app.has(Power.ACCESSIBILITY)) LineButton(SpywareWords.ACCESSIBILITY_SETTINGS) { result(settings.openPower(app.packageName, Power.ACCESSIBILITY)) }
        if (here && app.has(Power.DEVICE_ADMIN)) LineButton(SpywareWords.ADMIN_SETTINGS) { result(settings.openPower(app.packageName, Power.DEVICE_ADMIN)) }
    }
}

@Composable
internal fun TrackerLines(found: TrackedApp?) {
    if (found == null) { Lines(listOf(SpywareWords.NO_TRACKERS)); return }
    if (found.canSeeLocation && found.hits.any { it.category.startsWith("location") }) Lines(listOf(SpywareWords.SEES_LOCATION_TOO), WarnAmber)
    Facts(found.hits.map { it.name to SpywareWords.tracker(it) })
}
