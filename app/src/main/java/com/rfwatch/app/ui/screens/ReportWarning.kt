package com.rfwatch.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** What someone should know before a report leaves the app. */
internal fun reportWarnings(oneDevice: Boolean): List<String> = listOf(
    if (oneDevice) "It holds private details: when and where this phone was near this device, which can include your home, and any name you gave it."
    else "It holds private details: when and where this phone was, which can include your home, names you gave devices, and phones and other devices of people near you. " +
        "Spyware checks made with older versions can name apps on this phone.",
    "It isn't locked. Anyone who gets the files can read them, so choose who gets them: for example police, a lawyer or a support service.",
    "If someone may be watching this phone, they may see what you send and where. Showing or handing it over in person can be safer.",
)

/** Shown before every report, whichever screen asked for it. */
@Composable
internal fun ReportWarning(oneDevice: Boolean, onMake: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (oneDevice) "Make a report about this device?" else "Make a report of everything saved?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                reportWarnings(oneDevice).forEach { Text(it) }
                Text("Nothing is sent until you choose where.")
            }
        },
        confirmButton = { TextButton(onClick = onMake) { Text("Make report") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** A long history takes a while, and without this the button seems to do nothing. */
@Composable
internal fun MakingReport() {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CircularProgressIndicator()
                Text("Making the report…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        },
    )
}
