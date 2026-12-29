package com.rfwatch.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.View
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rfwatch.app.export.EvidenceExporter
import com.rfwatch.app.scan.spy.RecordFiles
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.spy.RecordScope
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.SpywareRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens "Save a record" for a finished check. */
internal class RecordSaver(private val model: SaveRecordModel) {
    fun open(report: ScanReport) = model.open(report)
}

/** Outlives the screen: opening the file picker can lock the app, which takes the screen away until it is unlocked. */
internal class SaveRecordModel : ViewModel() {
    sealed interface Step {
        data object Closed : Step
        data object Choose : Step
        data object Working : Step
        /** [hash] is null only if the page lost its closing part, which would be a bug. */
        data class Done(val hash: String?, val shared: Boolean) : Step
        data class Failed(val text: String) : Step
    }

    var step by mutableStateOf<Step>(Step.Closed)
        private set
    var scope by mutableStateOf(RecordScope.FINDINGS)
    private var report: ScanReport? = null

    fun open(report: ScanReport) {
        if (step == Step.Working) return
        this.report = report
        scope = RecordScope.FINDINGS
        step = Step.Choose
    }

    fun close() {
        if (step == Step.Working) return
        step = Step.Closed
        report = null
    }

    fun failed(text: String) { step = Step.Failed(text) }

    /** The picker's answer. Null: the person backed out, so the choices stay open. */
    fun picked(context: Context, uri: Uri?) {
        uri ?: return
        val app = context.applicationContext
        val report = report
        step = Step.Working
        viewModelScope.launch {
            // Once a place is chosen, leaving the screen must not leave half a file there.
            step = withContext(NonCancellable + Dispatchers.IO) {
                if (report == null) { // Android closed the app while the picker was open
                    RecordFiles.deleteIfEmpty(app, uri)
                    Step.Failed("The app was closed while you were choosing, so nothing was saved. Scan again, then save.")
                } else try {
                    val html = RecordFiles.html(report, scope)
                    RecordFiles.write(app, uri, html)
                    Step.Done(SpywareRecord.printedHash(html), shared = false)
                } catch (e: Exception) { // storage full, a cloud folder that is offline
                    Step.Failed("Couldn't save there, so there is no record yet. Try another place.")
                }
            }
        }
    }

    fun share(context: Context, start: (android.content.Intent) -> Unit) {
        val app = context.applicationContext
        val report = report ?: return
        step = Step.Working
        viewModelScope.launch {
            step = try {
                val html = withContext(Dispatchers.Default) { RecordFiles.html(report, scope) }
                start(EvidenceExporter.shareRecord(app, RecordFiles.fileName(System.currentTimeMillis()), html))
                Step.Done(SpywareRecord.printedHash(html), shared = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Step.Failed("Couldn't share, so nothing was sent.")
            }
        }
    }
}

/**
 * Call once at the top of a screen, not inside a dialog or an inner page. The picker's answer is held under a
 * fixed key and handed over when this comes back on screen, for example after unlocking.
 */
@Composable
internal fun rememberRecordSaver(): RecordSaver {
    val model: SaveRecordModel = viewModel()
    val context = LocalContext.current
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    var picker by remember { mutableStateOf<ActivityResultLauncher<String>?>(null) }
    DisposableEffect(registry, model) {
        val launcher = registry?.register("spyware-record", ActivityResultContracts.CreateDocument(RecordFiles.MIME)) { model.picked(context, it) }
        picker = launcher
        onDispose { launcher?.unregister(); picker = null }
    }
    if (model.step != SaveRecordModel.Step.Closed) {
        SaveRecordDialog(
            model,
            save = {
                try {
                    picker?.launch(RecordFiles.fileName(System.currentTimeMillis())) ?: throw ActivityNotFoundException()
                } catch (e: ActivityNotFoundException) {
                    model.failed("This phone has no file picker, so a place to save can't be chosen. Use Share instead.")
                }
            },
            share = { model.share(context) { context.startActivity(it) } },
        )
    }
    return remember(model) { RecordSaver(model) }
}

/** Shows no app names: a dialog is its own window, outside the tab's guard against apps that read the screen. */
@Composable
private fun SaveRecordDialog(model: SaveRecordModel, save: () -> Unit, share: () -> Unit) {
    val step = model.step
    AlertDialog(
        onDismissRequest = model::close,
        title = {
            GuardFromScreenReadingApps()
            Text(
                when (step) {
                    is SaveRecordModel.Step.Done -> if (step.shared) "Record made" else "Record saved"
                    is SaveRecordModel.Step.Failed -> "Nothing saved"
                    else -> "Save a record"
                },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (step) {
                    SaveRecordModel.Step.Closed -> Unit
                    SaveRecordModel.Step.Working -> { Text("Making the record"); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    is SaveRecordModel.Step.Failed -> Text(step.text)
                    is SaveRecordModel.Step.Done -> Done(step)
                    SaveRecordModel.Step.Choose -> Choices(model)
                }
            }
        },
        confirmButton = {
            when (step) {
                SaveRecordModel.Step.Choose -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = share) { Text("Share") }
                    Button(onClick = save) { Text("Save") }
                }
                SaveRecordModel.Step.Working, SaveRecordModel.Step.Closed -> Unit
                else -> Button(onClick = model::close) { Text("Done") }
            }
        },
        dismissButton = { if (step == SaveRecordModel.Step.Choose) TextButton(onClick = model::close) { Text("Cancel") } },
    )
}

@Composable
private fun Choices(model: SaveRecordModel) {
    Text("A page for police or a support worker: what was found, app details, dates and what couldn't be checked. It doesn't have your name or number.", fontSize = 14.sp)
    Column(Modifier.selectableGroup()) {
        listOf(
            RecordScope.FINDINGS to "Only what was found",
            RecordScope.EVERY_APP to "Every app. This shows all the apps you use.",
        ).forEach { (scope, label) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(model.scope == scope, role = Role.RadioButton) { model.scope = scope },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadioButton(model.scope == scope, onClick = null)
                Text(label, fontSize = 14.sp)
            }
        }
    }
    Text(
        "Anyone who can use this phone may find a saved file, and an app that watches the phone may copy it. A cloud folder may be shared. " +
            "Sharing can leave a copy too, such as in Sent mail. If that could put you at risk, take photos of the result with another phone instead.",
        fontSize = 14.sp, color = WarnAmber,
    )
}

@Composable
private fun Done(step: SaveRecordModel.Step.Done) {
    Text(if (step.shared) "Check that it arrived. If you closed the share list, nothing was sent." else "Open it once to check it, if you can do that in private.", fontSize = 14.sp)
    step.hash?.let {
        Text("Write this number down, or photograph it with another phone. It can show later that the file hasn't changed.", fontSize = 14.sp)
        SelectionContainer { Text(it.chunked(8).joinToString(" "), Modifier.padding(vertical = 4.dp), fontSize = 14.sp, fontFamily = FontFamily.Monospace) }
        Text("It's also at the end of the file.", fontSize = 13.sp, color = ConsoleMuted)
    }
}

/** From Android 14, only services that say they are accessibility tools can read this window. */
@Composable
private fun GuardFromScreenReadingApps() {
    val view = LocalView.current
    if (Build.VERSION.SDK_INT >= 34) DisposableEffect(view) {
        view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        onDispose { }
    }
}
