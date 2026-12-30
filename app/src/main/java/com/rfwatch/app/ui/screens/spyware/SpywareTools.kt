package com.rfwatch.app.ui.screens.spyware

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanelRaised
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.GuideStep
import com.rfwatch.core.cs.spy.LinkCheck
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.VerdictLevel
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// ---- Deep scan -------------------------------------------------------------------------------

private data class DeepAnswers(val usage: Boolean, val ready: Boolean, val makerNote: String?)

/** Two optional extras. Each says what it adds and what trace it leaves before how to turn it on. */
@Composable
internal fun DeepPage(vm: SpywareViewModel) {
    val deep = vm.parts.deep
    val context = LocalContext.current
    val say = LocalSay.current
    val asked = rememberAsked<DeepAnswers?>(null) {
        DeepAnswers(runCatching { deep?.hasUsageAccess() }.getOrNull() == true, runCatching { deep?.isReady() }.getOrNull() == true, runCatching { deep?.makerNote }.getOrNull())
    }
    var computer by rememberSaveable { mutableIntStateOf(0) }

    PageList(vm, SpywarePage.Deep) {
        if (deep == null) return@PageList
        asked?.let { block("opening") { OpeningCard(deepOpening(it.usage, it.ready), vm::go) } }
        block("careful") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Note(SpywareWords.DEEP_CAREFUL, color = WarnAmber)
                Note(SpywareWords.USAGE_CAREFUL, color = WarnAmber)
            }
        }
        val (usage, ready, makerNote) = asked ?: return@PageList
        block("ways") {
            RowCard(listOf(
                {
                    Fold(SpywareWords.USAGE, if (usage) SpywareWords.ON else SpywareWords.USAGE_NOTE, open = !usage) {
                        Lines(listOf(SpywareWords.USAGE_LINE))
                        LineButton(SpywareWords.OPEN_SETTINGS) { if (!context.tryStart(deep.usageAccessIntent())) say(SpywareWords.SETTINGS_FAILED) }
                    }
                },
                {
                    Fold(SpywareWords.COMPUTER, if (ready) SpywareWords.ON else SpywareWords.COMPUTER_NOTE) {
                        Lines(listOf(deep.whatItDoes))
                        if (!ready) {
                            Text(SpywareWords.BEFORE, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Lines(deep.beforeYouStart)
                            if (deep.computers.size > 1) {
                                Text(SpywareWords.WHICH_COMPUTER, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Choices { deep.computers.forEachIndexed { i, name -> Choice(name, i == computer) { computer = i } } }
                            }
                            Guide(remember(computer) { deep.setUp(computer) })
                            makerNote?.let { Lines(listOf(it), WarnAmber) }
                        }
                    }
                },
            ))
        }
        if (usage || ready) {
            block("undo") {
                RowCard(listOf({
                    Fold(SpywareWords.UNDO) {
                        if (usage) Lines(listOf(SpywareWords.UNDO_USAGE))
                        if (ready) Guide(remember(computer) { deep.undo(computer) })
                    }
                }))
            }
        }
    }
}

@Composable
private fun Guide(steps: List<GuideStep>) = steps.forEachIndexed { i, s ->
    val clipboard = LocalClipboardManager.current
    val say = LocalSay.current
    Text(if (steps.size > 1) SpywareWords.numbered(i, s.title) else s.title, Modifier.padding(top = 4.dp), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Lines(listOf(s.text))
    if (s.commands.isNotEmpty()) {
        SelectionContainer {
            Column(Modifier.fillMaxWidth().background(ConsolePanelRaised, RoundedCornerShape(8.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.commands.forEach { Text(it, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace) }
            }
        }
        LineButton(SpywareWords.COPY) { clipboard.setText(AnnotatedString(s.commands.joinToString("\n"))); say(SpywareWords.COPIED) }
    }
}

// ---- Check a link or file --------------------------------------------------------------------

@Composable
internal fun LinksPage(vm: SpywareViewModel) {
    val state by vm.check.collectAsStateWithLifecycle()
    // Not saved with the screen: a pasted message can be private.
    var text by remember { mutableStateOf("") }
    // A fixed name, so the answer still finds its way back if the app locked while the file picker was open.
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    var pick by remember { mutableStateOf<ActivityResultLauncher<Array<String>>?>(null) }
    DisposableEffect(registry, vm) {
        val launcher = registry?.register("spyware-file", ActivityResultContracts.OpenDocument()) { if (it != null) vm.checkFile(it) }
        pick = launcher
        onDispose { launcher?.unregister(); pick = null }
    }
    val say = LocalSay.current
    PageList(vm, SpywarePage.Links) {
        if (state == CheckState.Empty) block("opening") { OpeningCard(Opening(SpywareWords.LINKS_OPENING, SpywareWords.NEXT_LINK), vm::go) }
        block("text") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    text, { text = it.take(LinkCheck.MAX_TEXT + 1) }, Modifier.fillMaxWidth(), label = { Text(SpywareWords.LINK_LABEL) }, maxLines = 6,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                MainButton(SpywareWords.CHECK, enabled = text.isNotBlank() && state != CheckState.Working) { vm.checkText(text) }
                LineButton(SpywareWords.PICK_FILE, enabled = state != CheckState.Working) {
                    // Many file apps give an APK a general type, so any file can be picked and the check says if it isn't one.
                    if (runCatching { pick!!.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "*/*")) }.isFailure) say(SpywareWords.NO_FILE_PICKER)
                }
            }
        }
        when (val s = state) {
            CheckState.Empty -> Unit
            CheckState.Working -> block("answer") { Note(SpywareWords.CHECKING, Modifier.announced()) }
            is CheckState.NotChecked -> block("answer") { Note(s.detail ?: SpywareWords.notChecked(s.why), Modifier.announced(), WarnAmber) }
            is CheckState.Answer -> {
                block("answer") { AnswerCard(s.answer) }
                if (s.answer.technical.isNotEmpty()) block("technical") {
                    RowCard(listOf({ Fold(SpywareWords.TECHNICAL) { SelectionContainer { Column { Lines(s.answer.technical) } } } }))
                }
            }
        }
        block("how") { HowThisWorks { Lines(listOf(SpywareWords.LINKS_LINE)) } }
    }
}

@Composable
private fun AnswerCard(a: CheckAnswer) {
    val color = when (a.level) {
        VerdictLevel.KNOWN_SPYWARE -> DangerRed
        VerdictLevel.KNOWN_DUAL_USE, VerdictLevel.LOOK -> WarnAmber
        VerdictLevel.ORDINARY -> null
    }
    Panel(color?.copy(alpha = 0.6f) ?: ConsoleOutline) {
        Column(Modifier.announced(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(a.title, Modifier.semantics { heading() }, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = color ?: Color.Unspecified)
            Lines(a.details)
            if (a.level == VerdictLevel.ORDINARY) Lines(listOf(SpywareWords.LINK_LIMIT))
        }
    }
}

// ---- About the list --------------------------------------------------------------------------

@Composable
internal fun FactsPage(vm: SpywareViewModel) {
    val db by vm.db.collectAsStateWithLifecycle()
    val test by vm.selfTest.collectAsStateWithLifecycle()
    val times = LocalTimes.current
    LaunchedEffect(Unit) { vm.loadDbInfo() }
    // They are in files inside the app.
    val sources = rememberAsked(emptyList()) { vm.parts.db?.sources().orEmpty() }
    PageList(vm, SpywarePage.Facts) {
        when (val r = db) {
            null -> Unit
            is Reading.NotRead -> block("none") { Note(SpywareWords.FACTS_NOT_READ, color = WarnAmber) }
            is Reading.Read -> {
                val d = r.value
                val made = runCatching { LocalDate.parse(d.builtOn) }.getOrNull()
                block("facts") {
                    Panel {
                        Text(SpywareWords.listMade(made, d.builtOn, times), fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                        Lines(listOf(SpywareWords.listTotal(d.total + d.websites, d.families)))
                        if (made != null && ChronoUnit.DAYS.between(made, times.today) > SpywareWords.LIST_OLD_DAYS) Lines(listOf(SpywareWords.LIST_OLD), WarnAmber)
                    }
                }
                val kinds = d.counts.entries.sortedByDescending { it.value }.map { (k, n) -> SpywareWords.listKind(k) to n } +
                    listOfNotNull((SpywareWords.LIST_WEBSITES to d.websites).takeIf { d.websites > 0 })
                block("kinds") { RowCard(kinds.map { (name, n) -> { InfoRow(name, SpywareWords.number(n)) } }) }
            }
        }
        block("test") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LineButton(SpywareWords.SELF_TEST, onClick = vm::testList)
                test?.let { ok -> Note(if (ok) SpywareWords.SELF_TEST_OK else SpywareWords.SELF_TEST_BAD, Modifier.announced(), if (ok) ConsoleMuted else WarnAmber) }
            }
        }
        if (sources.isNotEmpty()) block("sources") { RowCard(listOf({ Fold(SpywareWords.SOURCES) { Lines(sources) } })) }
    }
}
