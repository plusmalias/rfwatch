package com.rfwatch.app.ui.screens.spyware

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.core.cs.spy.AppChange
import com.rfwatch.core.cs.spy.ChangeLevel
import com.rfwatch.core.cs.spy.ChangeType
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.HealthMemory
import com.rfwatch.core.cs.spy.HealthState
import com.rfwatch.core.cs.spy.InstallSource
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.WhyNot
import java.time.LocalDate
import java.time.ZoneOffset

// ---- Phone health ----------------------------------------------------------------------------

/** Settings worth a look are amber at most: red is kept for known spyware. */
@Composable
internal fun HealthPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val settings = settingsOf(vm)
    val v = view
    PageList(vm, SpywarePage.Health) {
        val all = v?.report?.health.orEmpty()
        if (v == null || all.isEmpty()) { block("none") { Note(if (v == null) SpywareWords.SCAN_FIRST else SpywareWords.HEALTH_NONE) }; return@PageList }
        // Its buttons open the settings where a spyware app's access is switched off, which its owner can notice.
        safety(vm, v)
        block("sum") { Note(SpywareWords.healthSummary(v)) }
        val look = all.filter { it.state == HealthState.RISK } + all.filter { it.state == HealthState.LOOK }
        if (look.isNotEmpty()) {
            heading("look-title", SpywareWords.HEALTH_LOOK)
            block("careful") { Note(SpywareWords.HEALTH_CAREFUL) }
        }
        listOf(
            "look" to look, "good" to all.filter { it.state == HealthState.GOOD }, "not" to all.filter { it.state == HealthState.COULD_NOT_CHECK },
        ).forEach { (name, checks) ->
            if (checks.isNotEmpty() && name != "look") heading("$name-title", if (name == "good") SpywareWords.HEALTH_GOOD else SpywareWords.HEALTH_NOT)
            group(name, checks, { it.id }) { c -> HealthRow(vm, v, c, settings) }
        }
    }
}

@Composable
private fun HealthRow(vm: SpywareViewModel, v: ReportView, c: HealthCheck, settings: SettingsPart) {
    val say = LocalSay.current
    Fold(c.title, tidy(c.found, SENTENCES), if (c.state == HealthState.LOOK || c.state == HealthState.RISK) Tone.LOOK else Tone.PLAIN) {
        Lines(listOf(tidy(c.meaning, SENTENCES)).filter { it.isNotEmpty() })
        if (c.packages.isNotEmpty()) RowCard(c.packages.distinct().take(20).map { p ->
            { NavRow(v.labelOf(p), v.app(p)?.let(SpywareWords::rowNote), tone = v.app(p)?.tone ?: Tone.PLAIN, lead = { AppTile(p, v.labelOf(p), v.app(p)?.tone ?: Tone.PLAIN) }) { vm.open(SpywarePage.App(p)) } }
        })
        if (settings.hasPage(c)) LineButton(SpywareWords.OPEN_SETTINGS) { if (!settings.openCheck(c)) say(SpywareWords.SETTINGS_FAILED) }
        if (vm.parts.memory != null && HealthMemory.asksWasItYou(c)) LineButton(SpywareWords.WAS_ME) {
            vm.thatWasMe(c.id) { saved -> say(if (saved) SpywareWords.WAS_ME_SAVED else SpywareWords.NOT_SAVED) }
        }
    }
}

// ---- What changed ----------------------------------------------------------------------------

@Composable
internal fun ChangesPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val memory by vm.memory.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    val say = LocalSay.current
    LaunchedEffect(view) { vm.loadMemory() }
    val v = view
    PageList(vm, SpywarePage.Changes) {
        when (val r = v?.report?.changes) {
            null -> block("none") { Note(SpywareWords.SCAN_FIRST) }
            is Reading.NotRead -> block("not-read") { Note(SpywareWords.changesNotRead(r)) }
            is Reading.Read -> {
                val since = r.value.sinceMs
                if (since == null) block("first") { Note(SpywareWords.FIRST_SCAN_LONG) }
                else {
                    block("since") { Note(SpywareWords.since(since, times)) }
                    if (r.value.changes.isEmpty()) block("nothing") { Note(SpywareWords.NOTHING_CHANGED, color = Color.Unspecified) }
                    // Worth a look first within each kind.
                    changes(vm, v, "now", changeGroups(r.value.changes), times)
                }
            }
        }
        val now = (v?.report?.changes as? Reading.Read)?.value?.changes.orEmpty().toSet()
        val earlier = (memory?.earlier as? Reading.Read)?.value.orEmpty().filterNot { it in now }
        if (earlier.isNotEmpty() && v != null) {
            heading("earlier-title", SpywareWords.EARLIER_CHANGES)
            changeRows(vm, v, "earlier", earlier, times, dated = true)
        }
        memory?.let { m ->
            block("remember") { RowCard(listOf({ SwitchRow(SpywareWords.REMEMBER, SpywareWords.REMEMBER_LINE, m.remember, vm::setRemember) })) }
            if (m.remember) block("forget") { LineButton(SpywareWords.FORGET) { vm.forgetScans { gone -> say(if (gone) SpywareWords.FORGOTTEN else SpywareWords.NOT_FORGOTTEN) } } }
        }
    }
}

private fun LazyListScope.changes(vm: SpywareViewModel, v: ReportView, name: String, groups: List<Pair<String, List<AppChange>>>, times: Times) =
    groups.forEach { (title, list) ->
        heading("$name:$title", title)
        changeRows(vm, v, "$name:$title", list, times, dated = false)
    }

/** The order of groups that matter equally. */
private val ORDER = listOf(ChangeType.INSTALLED, ChangeType.REINSTALLED, ChangeType.POWER_ON, ChangeType.PERMISSION_ON, ChangeType.REMOVED, ChangeType.PHONE_SETTING) + ChangeType.entries

/** The kind with the most serious change first, so a system update's long list can't push an app that hid its icon below it. */
internal fun changeGroups(changes: List<AppChange>): List<Pair<String, List<AppChange>>> =
    changes.sortedBy { it.level.ordinal }.groupBy { SpywareWords.changeGroup(it.type) }.toList()
        .sortedWith(compareBy({ g -> g.second.first().level.ordinal }, { g -> g.second.minOf { ORDER.indexOf(it.type) } }))

private fun LazyListScope.changeRows(vm: SpywareViewModel, v: ReportView, name: String, list: List<AppChange>, times: Times, dated: Boolean) {
    // Two changes can be alike in every field, so the place in the list is part of the key.
    group(name, list.withIndex().toList(), { "${it.index}:${it.value.packageName}" }) { (_, c) ->
        val tone = if (c.level == ChangeLevel.LISTED) Tone.PLAIN else Tone.LOOK
        val name = nameOf(c.label, c.packageName)
        val note = tidy(SpywareWords.change(c, times), SENTENCES).let { if (dated && c.type != ChangeType.INSTALLED) "${times.day(c.atMs)} · $it" else it }
        when {
            c.type == ChangeType.PHONE_SETTING -> InfoRow(c.label, note, tone)
            v.app(c.packageName) == null -> InfoRow(name, note, tone) { AppTile(c.packageName, name, Tone.PLAIN) }
            else -> NavRow(name, note, tone = tone, lead = { AppTile(c.packageName, name, v.app(c.packageName)?.tone ?: Tone.PLAIN) }) {
                vm.open(SpywarePage.App(c.packageName))
            }
        }
    }
}

/** A row with nothing behind it. */
@Composable
internal fun InfoRow(title: String, note: String?, tone: Tone = Tone.PLAIN, lead: (@Composable () -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    lead?.invoke()
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (!note.isNullOrBlank()) Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = tone.color())
    }
}

@Composable
private fun SwitchRow(title: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = ConsoleMuted)
    }
    Switch(on, onCheckedChange = null)
}

// ---- Installed since a day -------------------------------------------------------------------

private val DAYS = listOf(7, 30, 90)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SincePage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    var days by rememberSaveable { mutableStateOf<Int?>(DAYS[0]) }
    var picked by rememberSaveable { mutableLongStateOf(0) } // day since 1970
    var picking by rememberSaveable { mutableStateOf(false) }
    val today = times.at(times.nowMs).toLocalDate()
    val from = days?.let { today.minusDays(it.toLong()) } ?: LocalDate.ofEpochDay(picked)
    val v = view
    val rows = remember(v, from, times.zone) { v?.installedSince(from.atStartOfDay(times.zone).toInstant().toEpochMilli()).orEmpty() }

    PageList(vm, SpywarePage.Since) {
        block("line") { Note(SpywareWords.SINCE_LINE) }
        if (v == null) { block("none") { Note(SpywareWords.SCAN_FIRST) }; return@PageList }
        block("days") {
            Choices {
                DAYS.forEach { d -> Choice(SpywareWords.lastDays(d), days == d) { days = d } }
                Choice(if (days == null) times.day(from) else SpywareWords.PICK_DATE, days == null) { picking = true }
            }
        }
        block("count") { Note(SpywareWords.sinceCount(rows.size, from, times), Modifier.announced(), Color.Unspecified) }
        group("app", rows, { it.packageName }) { row ->
            val source = v.app(row.packageName)?.app?.install?.source ?: InstallSource.UNKNOWN
            NavRow(row.label, listOfNotNull(SpywareWords.installed(row.installedMs, source, times), row.note).joinToString("\n"), tone = row.tone, lead = { AppTile(row.packageName, row.label, row.tone) }) {
                vm.open(SpywarePage.App(row.packageName))
            }
        }
        if (v.withoutDate() > 0) block("undated") { Note(SpywareWords.withoutDate(v.withoutDate())) }
        block("limit") { Note(SpywareWords.SINCE_LIMIT) }
    }

    // A window of its own, but it holds only dates.
    if (picking) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = from.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(enabled = state.selectedDateMillis != null, onClick = {
                    state.selectedDateMillis?.let { picked = Math.floorDiv(it, 86_400_000L); days = null }
                    picking = false
                }) { Text(SpywareWords.CHOOSE) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(SpywareWords.CANCEL) } },
        ) { DatePicker(state) }
    }
}

// ---- What couldn't be checked ----------------------------------------------------------------

@Composable
internal fun GapsPage(vm: SpywareViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val v = view
    PageList(vm, SpywarePage.Gaps) {
        if (v == null) block("none") { Note(SpywareWords.SCAN_FIRST) } else {
            val kinds = v.gaps.groupBy(::gapKind)
            if (v.gaps.isEmpty()) block("all") { Note(SpywareWords.GAPS_NONE) }
            GapKind.entries.forEach { k -> gaps(v, k, kinds[k].orEmpty(), if (vm.parts.deep == null) null else ({ vm.open(SpywarePage.Deep) })) }
        }
        // True of every scan by any app, so it isn't counted with the rest.
        heading("no-app-title", SpywareWords.NO_APP_CAN)
        block("no-app") { RowCard(SpywareWords.NO_APP_CAN_LINES.map { (what, why) -> { Fold(what) { Lines(listOf(why)) } } }) }
    }
}

private fun LazyListScope.gaps(v: ReportView, kind: GapKind, gaps: List<Gap>, openDeep: (() -> Unit)?) {
    if (gaps.isEmpty()) return
    heading("$kind-title", SpywareWords.gapKind(kind))
    group("$kind", gaps.withIndex().toList(), { "${it.index}" }) { (_, g) ->
        val why = SpywareWords.why(g.why)
        when {
            openDeep != null && (g.why == WhyNot.NEEDS_USAGE_ACCESS || g.why == WhyNot.NEEDS_DEEP_SCAN) -> NavRow(g.what, why, onClick = openDeep)
            g.packages.isEmpty() -> InfoRow(g.what, why)
            else -> Fold(g.what, why) { Lines(listOf(SpywareWords.names(g.packages.distinct().map(v::labelOf)))) }
        }
    }
}

// ---- Safety and More -------------------------------------------------------------------------

@Composable
internal fun SafetyPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Safety) {
    block("help") {
        Panel {
            Facts(SpywareWords.HELP.map { SpywareWords.contact(it) to it.about }, plain = true)
        }
    }
    block("steps") { Panel { Facts(SpywareWords.SAFETY_STEPS, plain = true) } }
    block("hide") { Note(SpywareWords.HIDE_EXPLAINED) }
}

@Composable
internal fun MorePage(vm: SpywareViewModel, saveRecord: ((ScanReport) -> Unit)?) {
    val view by vm.view.collectAsStateWithLifecycle()
    val v = view
    PageList(vm, SpywarePage.More) {
        block("rows") {
            RowCard(buildList {
                fun page(p: SpywarePage, count: String? = null, open: () -> Unit = { vm.open(p) }) = add { NavRow(SpywareWords.title(p), count = count, onClick = open) }
                if (v != null) {
                    page(SpywarePage.AllApps, v.rows.size.toString()) { vm.openApps(null) }
                    page(SpywarePage.Since)
                }
                if (vm.parts.links != null) page(SpywarePage.Links)
                if (vm.parts.deep != null) page(SpywarePage.Deep)
                if (v != null && saveRecord != null) add { NavRow(SpywareWords.SAVE_RECORD) { saveRecord(v.report) } }
                if (vm.parts.db != null) page(SpywarePage.Facts)
            })
        }
    }
}
