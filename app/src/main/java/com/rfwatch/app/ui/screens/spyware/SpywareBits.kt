package com.rfwatch.app.ui.screens.spyware

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.rfwatch.app.ui.screens.rememberTickingNow
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsolePanelRaised
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.Power
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Small pieces shared by the spyware pages. Nothing here opens a dialog or menu that names an app: those are
 * separate windows, which the tab's guard against screen-reading apps does not cover.
 */

/** True when a line holds little text, from a narrow phone or a large font: things then stack. */
internal val LocalTight = compositionLocalOf { false }
internal val LocalTimes = compositionLocalOf { Times(0L) }
/** Shows a short message at the bottom of the tab. */
internal val LocalSay = staticCompositionLocalOf<(String) -> Unit> { {} }

private val CORNER = 12.dp

/** Red is kept for a strong match with known spyware. */
internal fun Tone.color(): Color = when (this) {
    Tone.KNOWN -> DangerRed
    Tone.LOOK -> WarnAmber
    Tone.PLAIN -> ConsoleMuted
}

@Composable
internal fun rememberTimes(): Times {
    val context = LocalContext.current
    val now = rememberTickingNow(30_000)
    return remember(now) { Times(now, h24 = DateFormat.is24HourFormat(context)) }
}

/**
 * What [ask] answers, off the main thread, and again each time the person comes back to this page: they may have been to
 * Settings or a computer. [before] until the first answer, and when there is none.
 */
@Composable
internal fun <T> rememberAsked(before: T, ask: () -> T): T {
    var visits by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { visits++; onPauseOrDispose { } }
    val answer by produceState(before, visits) { if (visits > 0) value = withContext(Dispatchers.IO) { runCatching(ask).getOrDefault(before) } }
    return answer
}

/** Asked again, off the main thread, each time [key] changes. Null until there is an answer, or when there is none. */
@Composable
internal fun <T : Any> rememberFor(key: Any?, ask: () -> T?): T? {
    val answer by produceState<T?>(null, key) { value = withContext(Dispatchers.IO) { runCatching(ask).getOrNull() } }
    return answer
}

// ---- Lists -----------------------------------------------------------------------------------

@Composable
internal fun rememberSpot(vm: SpywareViewModel, page: SpywarePage): LazyListState {
    val start = remember(page.key) { vm.spot(page.key) }
    val state = rememberLazyListState(start.index, start.offset)
    DisposableEffect(page.key) {
        onDispose { vm.keepSpot(page.key, ScrollSpot(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)) }
    }
    return state
}

@Composable
internal fun PageList(vm: SpywareViewModel, page: SpywarePage, state: LazyListState = rememberSpot(vm, page), content: LazyListScope.() -> Unit) =
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 24.dp), content = content)

/** One item with the usual space above it. */
internal fun LazyListScope.block(key: String, content: @Composable () -> Unit) =
    item(key = key, contentType = key.substringBefore(':')) { Box(Modifier.padding(top = 10.dp)) { content() } }

internal fun LazyListScope.heading(key: String, text: String) = block(key) { SectionTitle(text) }

/** Rows drawn as one card, but each its own list item, so a long list stays quick. */
internal fun <T> LazyListScope.group(name: String, rows: List<T>, key: (T) -> String, content: @Composable (T) -> Unit) =
    itemsIndexed(rows, key = { _, r -> "$name/${key(r)}" }, contentType = { _, _ -> name }) { i, r ->
        Box(Modifier.padding(top = if (i == 0) 10.dp else 0.dp).cardPart(i == 0, i == rows.lastIndex)) { content(r) }
    }

/** This row's part of a card outline: rounded only where the card ends, one line between rows. */
internal fun Modifier.cardPart(first: Boolean, last: Boolean): Modifier {
    val top = if (first) CORNER else 0.dp
    val bottom = if (last) CORNER else 0.dp
    return fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(ConsolePanel).drawBehind {
        val line = 1.dp.toPx()
        val r = CORNER.toPx()
        // Drawn past the edges that have neighbours; the clip leaves only the sides.
        val from = if (first) 0f else -2 * r
        val to = if (last) size.height else size.height + 2 * r
        drawRoundRect(ConsoleOutline, Offset(line / 2, from + line / 2), Size(size.width - line, to - from - line), CornerRadius(r), Stroke(line))
        if (!first) drawLine(ConsoleOutline, Offset(0f, 0f), Offset(size.width, 0f), line)
    }
}

/** A short fixed list as one card. */
@Composable
internal fun RowCard(rows: List<@Composable () -> Unit>) = Column {
    rows.forEachIndexed { i, row -> Box(Modifier.cardPart(i == 0, i == rows.lastIndex)) { row() } }
}

// ---- Text ------------------------------------------------------------------------------------

@Composable
internal fun SectionTitle(text: String) =
    Text(text, Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp).semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ConsoleMuted)

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier, color: Color = ConsoleMuted) =
    Text(text, modifier.padding(horizontal = 4.dp), fontSize = 14.sp, lineHeight = 20.sp, color = color)

// ---- Cards and rows --------------------------------------------------------------------------

@Composable
internal fun Panel(border: Color = ConsoleOutline, fill: Color = ConsolePanel, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().background(fill, RoundedCornerShape(CORNER)).border(1.dp, border, RoundedCornerShape(CORNER)).padding(14.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp), content = content,
)

@Composable
internal fun IconTile(icon: ImageVector, tint: Color) = Box(
    Modifier.size(40.dp).background(tint.copy(alpha = 0.14f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center,
) { Icon(icon, contentDescription = null, tint = tint) }

/** A row that opens something. Read out as one item: title, note, number. */
@Composable
internal fun NavRow(
    title: String,
    note: String? = null,
    count: String? = null,
    tone: Tone = Tone.PLAIN,
    lead: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val tight = LocalTight.current
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = SpywareWords.OPEN_ACTION, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        lead?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (!note.isNullOrBlank()) Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = tone.color(), maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (count != null && tight) Text(count, fontSize = 13.sp, color = ConsoleMuted)
        }
        if (count != null && !tight) Text(count, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, tint = ConsoleMuted)
    }
}

@Composable
internal fun AppRowItem(row: AppRow, note: String? = row.note, onOpen: (String) -> Unit) =
    NavRow(row.label, note, tone = row.tone, lead = { AppTile(row.packageName, row.label, row.tone) }) { onOpen(row.packageName) }

/** What a screen reader says of something that opens in place: a button, a heading to jump to, and whether it is open. */
internal fun SemanticsPropertyReceiver.foldState(open: Boolean) {
    role = Role.Button
    heading()
    stateDescription = if (open) SpywareWords.OPEN_FOR_READER else SpywareWords.CLOSED_FOR_READER
}

/** Opens in place. Closed to begin with unless it holds what the person came for. Never put a warning about someone's safety in one. */
@Composable
internal fun Fold(title: String, note: String? = null, tone: Tone = Tone.PLAIN, open: Boolean = false, side: Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) {
    var shown by rememberSaveable(title) { mutableStateOf(open) }
    Column(Modifier.fillMaxWidth()) {
        FoldBar(title, shown, note, tone, side) { shown = !shown }
        AnimatedVisibility(shown) {
            Column(Modifier.fillMaxWidth().padding(start = side, end = side, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

/** The part of a fold that is tapped, for a page whose folded part is many list items. */
@Composable
internal fun FoldBar(title: String, shown: Boolean, note: String? = null, tone: Tone = Tone.PLAIN, side: Dp = 12.dp, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth()
        .clickable(onClickLabel = foldAction(shown), role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { foldState(shown) }
        .heightIn(min = 52.dp).padding(horizontal = side, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (!note.isNullOrBlank()) Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = tone.color())
    }
    Icon(if (shown) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = ConsoleMuted)
}

/** What a screen reader says a double tap will do. */
internal fun foldAction(open: Boolean) = if (open) SpywareWords.CLOSE_ACTION else SpywareWords.SHOW_ACTION

/** The one fold at the end of a page, for its limits and readings. */
@Composable
internal fun HowThisWorks(content: @Composable ColumnScope.() -> Unit) = RowCard(listOf({ Fold(SpywareWords.HOW, content = content) }))

/** The first thing on a page: one result and one next step. */
@Composable
internal fun OpeningCard(o: Opening, onGo: (Go) -> Unit) = Panel(if (o.tone == Tone.PLAIN) ConsoleOutline else o.tone.color().copy(alpha = 0.6f)) {
    Column(Modifier.announced(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            o.line, Modifier.semantics { heading() }, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
            color = if (o.tone == Tone.KNOWN) DangerRed else Color.Unspecified,
        )
        o.also?.let { Lines(listOf(it)) }
        if (o.go == null) Lines(listOf(SpywareWords.next(o.next)), Color.Unspecified)
    }
    o.go?.let { go -> LineButton(o.next, Modifier.padding(top = 8.dp)) { onGo(go) } }
}

/** What the next step does on every page. [again] reads that page's part again. */
internal fun SpywareViewModel.go(go: Go, again: () -> Unit = {}) = when (go) {
    is Go.Page -> if (go.page == SpywarePage.AllApps) openApps(null) else open(go.page)
    Go.Scan -> { while (back()) Unit; startScan() }
    Go.Again -> again()
}

@Composable
internal fun Lines(lines: List<String>, color: Color = ConsoleMuted) =
    lines.forEach { Text(it, fontSize = 14.sp, lineHeight = 20.sp, color = color) }

/** Names above values, so long hashes and large fonts both fit. [plain]: the name is a small heading and the text matters as much. */
@Composable
internal fun Facts(facts: List<Pair<String, String>>, mono: Boolean = false, plain: Boolean = false) = SelectionContainer {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        facts.forEach { (name, value) ->
            Column {
                if (plain) Text(name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) else Text(name, fontSize = 13.sp, color = ConsoleMuted)
                Text(value, fontSize = if (plain) 14.sp else 13.sp, lineHeight = 20.sp, color = ConsoleText, fontFamily = if (mono) FontFamily.Monospace else null)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Words(words: List<String>) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    words.forEach {
        Text(it, Modifier.background(ConsolePanelRaised, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 14.sp)
    }
}

// ---- Buttons ---------------------------------------------------------------------------------

@Composable
internal fun MainButton(text: String, modifier: Modifier = Modifier, big: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, modifier.fillMaxWidth().heightIn(min = if (big) 64.dp else 48.dp), enabled = enabled,
) { Text(text, fontSize = if (big) 18.sp else 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }

@Composable
internal fun LineButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = OutlinedButton(
    onClick, modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled, border = BorderStroke(1.dp, ConsoleOutline),
    colors = ButtonDefaults.outlinedButtonColors(contentColor = RadarCyan),
) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }

/** Side by side, or stacked when there's no room for both. */
@Composable
internal fun SideBySide(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (LocalTight.current) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { first(Modifier); second(Modifier) }
    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { first(Modifier.weight(1f)); second(Modifier.weight(1f)) }
}

/** Read out when it appears, without moving the reader's place. */
internal fun Modifier.announced() = semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }

// ---- App icons -------------------------------------------------------------------------------

private val icons = LruCache<String, Bitmap>(160)

/** The app's own icon, which is how people recognise it. A letter until it loads, or when it has none. */
@Composable
internal fun AppTile(packageName: String, label: String, tone: Tone) {
    val context = LocalContext.current.applicationContext
    val icon by produceState(icons.get(packageName), packageName) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(96, 96) }.getOrNull()
        }?.also { icons.put(packageName, it) }
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.size(40.dp).background(tone.color().copy(alpha = 0.14f), shape)
            .then(if (tone == Tone.PLAIN) Modifier else Modifier.border(1.dp, tone.color().copy(alpha = 0.6f), shape))
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val shown = icon
        if (shown != null) Image(shown.asImageBitmap(), contentDescription = null, Modifier.size(32.dp))
        else Text(label.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = tone.color())
    }
}

// ---- Opening Settings ------------------------------------------------------------------------

internal fun Context.tryStart(intent: Intent): Boolean =
    runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

/** Enough to be useful on any phone, until the fuller lists of pages are wired in. */
internal class PlainSettings(private val context: Context) : SettingsPart {
    override fun openInfo(pkg: String) = context.tryStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))

    override fun openPower(pkg: String, power: Power) = when (power) {
        Power.ACCESSIBILITY -> context.tryStart(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        Power.DEVICE_ADMIN -> context.tryStart(Intent(Settings.ACTION_SECURITY_SETTINGS))
        else -> false
    } || openInfo(pkg)

    override fun hasPage(check: HealthCheck) = check.opens != null

    /** [HealthCheck.opens] is an intent action, or a component written as "package/class". */
    override fun openCheck(check: HealthCheck): Boolean {
        val opens = check.opens ?: return false
        val exact = if ('/' in opens) ComponentName.unflattenFromString(opens)?.let { Intent().setComponent(it) } else Intent(opens)
        return (exact != null && context.tryStart(exact)) || context.tryStart(Intent(Settings.ACTION_SETTINGS))
    }
}

@Composable
internal fun settingsOf(vm: SpywareViewModel): SettingsPart {
    val context = LocalContext.current
    return vm.parts.settings ?: remember(context) { PlainSettings(context) }
}
