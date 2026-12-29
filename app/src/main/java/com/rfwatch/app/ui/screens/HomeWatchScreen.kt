package com.rfwatch.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.OkGreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Home watch on its own page. */
@Composable
fun HomeWatchScreen(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomeWatchCard()
    }
}

/** Set, move or clear Home and see how much has been learned. Also shown in Settings. */
@Composable
internal fun HomeWatchCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { (context.applicationContext as RfWatchApp).container.repository }
    val home by repo.homeStatus.collectAsState()
    var homeMessage by remember { mutableStateOf<String?>(null) }
    var confirmClearHome by remember { mutableStateOf(false) }
    var clearHomeFailed by remember { mutableStateOf(false) }

    SettingsCard("Home watch") {
        Text(
            if (!home.isSet) {
                "Set Home while you're there. RFWatch learns the devices normally around it, then alerts when a new tracker, GPS tracker, camera, drone, police device or Wi-Fi network keeps showing up at home."
            } else if (!home.mature) {
                "Learning: ${home.visitsLearned} of ${com.rfwatch.core.cs.Baseline.MIN_SESSIONS} home visits (20+ min each) recorded. Alerts start after that." +
                    (if (home.inside) " You're home now." else "")
            } else {
                "Watching: ${home.visitsLearned} home visits learned." + (if (home.inside) " You're home now." else "")
            },
            fontSize = 12.sp,
            color = ConsoleMuted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    scope.launch {
                        homeMessage = when (com.rfwatch.app.ui.historyOrNull { repo.setHomeHere() }) {
                            true -> "Home set here."
                            false -> "Need a GPS fix (±100 m) — go outside or wait a moment."
                            null -> "Home was not changed: it couldn't be saved. Check that the phone has free storage."
                        }
                    }
                },
            ) {
                Text(if (home.isSet) "Move Home here" else "Set Home here")
            }
            if (home.isSet) {
                TextButton(onClick = { confirmClearHome = true }) {
                    Text("Clear Home")
                }
            }
        }
        homeMessage?.let { Text(it, fontSize = 12.sp, color = OkGreen) }
    }

    if (confirmClearHome) {
        AlertDialog(
            onDismissRequest = { confirmClearHome = false },
            title = { Text("Clear Home?") },
            text = { Text("RFWatch forgets the devices it learned here and stops home alerts until it has learned again.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearHome = false
                        homeMessage = null
                        scope.launch {
                            withContext(NonCancellable) {
                                try {
                                    repo.clearHome()
                                    homeMessage = "Home cleared."
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    android.util.Log.e("RFWatchHome", "clear home failed", e)
                                    if (scope.isActive) clearHomeFailed = true
                                    else android.widget.Toast.makeText(context.applicationContext, CLEAR_HOME_FAILED, android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    },
                ) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClearHome = false }) { Text("Cancel") } },
        )
    }

    if (clearHomeFailed) {
        AlertDialog(
            onDismissRequest = { clearHomeFailed = false },
            title = { Text("Home was not fully cleared") },
            text = { Text(CLEAR_HOME_FAILED) },
            confirmButton = { TextButton(onClick = { clearHomeFailed = false; confirmClearHome = true }) { Text("Try again") } },
            dismissButton = { TextButton(onClick = { clearHomeFailed = false }) { Text("Close") } },
        )
    }
}

private const val CLEAR_HOME_FAILED = "Clearing Home did not finish. Your home location and the devices learned there may still be saved on this phone."
