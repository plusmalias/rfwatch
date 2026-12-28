package com.rfwatch.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.core.data.RetentionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings grouped into clean rounded ConsolePanel cards while preserving every preference key
 * and Google Play build guard.
 */
@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("rfwatch_settings", Context.MODE_PRIVATE) }

    var retentionDays by remember {
        mutableFloatStateOf(prefs.getInt("retention_days", RetentionPolicy.DEFAULT_RETENTION_DAYS).toFloat())
    }
    var appLock by remember { mutableStateOf(prefs.getBoolean("app_lock", false)) }
    var confirmWipe by remember { mutableStateOf(false) }
    var wipeFailed by remember { mutableStateOf(false) }
    var lawAlerts by remember { mutableStateOf(prefs.getBoolean(AlertManager.PREF_LAW_ALERTS, true)) }
    var lawSpeak by remember { mutableStateOf(prefs.getBoolean(AlertManager.PREF_LAW_SPEAK, true)) }
    var emergencyAlerts by remember { mutableStateOf(prefs.getBoolean(AlertManager.PREF_EMERGENCY_ALERTS, true)) }
    var flashScreen by remember { mutableStateOf(prefs.getBoolean(AlertManager.PREF_FLASH_SCREEN, true)) }
    var flashTorch by remember { mutableStateOf(prefs.getBoolean(AlertManager.PREF_FLASH_TORCH, false)) }
    val scope = rememberCoroutineScope()

    val discreet = com.rfwatch.app.discreet.Discreet
    var disguise by remember { mutableStateOf(discreet.isDisguised(context)) }
    var neutral by remember { mutableStateOf(prefs.getBoolean(discreet.PREF_NEUTRAL_NOTIFICATIONS, false)) }
    var shake by remember { mutableStateOf(discreet.shakeToHide(context)) }
    var hasPin by remember { mutableStateOf(discreet.hasPin(context)) }
    var pinInput by remember { mutableStateOf("") }

    var pinRepeat by remember { mutableStateOf("") }
    var savedRetentionDays by remember { mutableIntStateOf(retentionDays.toInt()) }
    var confirmRetention by remember { mutableStateOf(false) }
    var purging by remember { mutableStateOf(false) }
    var purgeMessage by remember { mutableStateOf<String?>(null) }
    var confirmClearHome by remember { mutableStateOf(false) }
    var clearHomeFailed by remember { mutableStateOf(false) }
    // MainActivity re-applies this on every start; set it here too so the very next Recents preview is already blocked.
    LaunchedEffect(hasPin, disguise, neutral, appLock) {
        if (hasPin || disguise || neutral || discreet.lockEnabled(context)) {
            context.findActivity()?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    val repo = remember { (context.applicationContext as RfWatchApp).container.repository }
    val home by repo.homeStatus.collectAsState()
    var homeMessage by remember { mutableStateOf<String?>(null) }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(horizontal = 2.dp)) {
            Text("PREFERENCES", fontSize = 10.sp, color = OkGreen, letterSpacing = 1.3.sp)
            Text("Settings", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        }

        SettingsCard("Privacy & lock") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Data retention: ${retentionDays.toInt()} days", fontSize = 14.sp)
                Text(
                    "Sightings, alerts and log entries older than this are deleted automatically (checked every 6 h while monitoring is on). The device list and your mine / trusted marks are kept.",
                    fontSize = 12.sp,
                    color = ConsoleMuted,
                )
                Slider(
                    value = retentionDays,
                    onValueChange = { retentionDays = it },
                    onValueChangeFinished = {
                        val days = retentionDays.toInt()
                        // Shorter means older evidence gets deleted, so ask first.
                        if (days < savedRetentionDays) confirmRetention = true
                        else { savedRetentionDays = days; prefs.edit().putInt("retention_days", days).apply() }
                    },
                    valueRange = 1f..90f,
                    enabled = !purging,
                )
                (if (purging) "Deleting older records…" else purgeMessage)?.let { Text(it, fontSize = 12.sp, color = ConsoleMuted) }
            }
            HorizontalDivider(color = ConsoleOutline.copy(alpha = 0.6f))
            SettingsToggleRow(
                title = "Lock with phone PIN / pattern",
                subtitle = "Ask for your phone's PIN / pattern (or fingerprint, if the phone has one) to open RFWatch. " +
                    "The lock screen is a calculator: if you dismiss the prompt, tap the small dot below the keys to get it back.",
                checked = appLock,
                onCheckedChange = {
                    if (it && !discreet.canUseDeviceCredential(context)) {
                        android.widget.Toast.makeText(context, "Set a screen lock (PIN / pattern) on the phone first", android.widget.Toast.LENGTH_LONG).show()
                    } else {
                        appLock = it; prefs.edit().putBoolean("app_lock", it).apply()
                    }
                },
            )
        }

        // Unified Alerts section (combines alert triggers and alert style inside one card).
        SettingsCard("Alerts") {
            SettingsToggleRow(
                title = "Police equipment alerts",
                subtitle = "Live heads-up notification while possible law-enforcement radio signatures (Axon, agency vehicle routers, public-safety radios, ALPR) are nearby.",
                checked = lawAlerts,
                onCheckedChange = {
                    lawAlerts = it; prefs.edit().putBoolean(AlertManager.PREF_LAW_ALERTS, it).apply()
                },
            )
            SettingsToggleRow(
                title = "Speak police alerts",
                subtitle = "Say \"Possible police equipment…\" when an encounter starts.",
                checked = lawSpeak,
                enabled = lawAlerts,
                onCheckedChange = {
                    lawSpeak = it; prefs.edit().putBoolean(AlertManager.PREF_LAW_SPEAK, it).apply()
                },
            )
            SettingsToggleRow(
                title = "Ambulance / fire alerts",
                subtitle = "Alert when ambulance or fire-crew equipment is heard (defibrillators, stretchers, breathing apparatus, fire apparatus).",
                checked = emergencyAlerts,
                onCheckedChange = {
                    emergencyAlerts = it; prefs.edit().putBoolean(AlertManager.PREF_EMERGENCY_ALERTS, it).apply()
                },
            )
            HorizontalDivider(color = ConsoleOutline.copy(alpha = 0.6f))
            SettingsToggleRow(
                title = "Alert banner & border glow",
                subtitle = "Show a calm dismissible top banner with a subtle border glow while RFWatch is open.",
                checked = flashScreen,
                onCheckedChange = {
                    flashScreen = it; prefs.edit().putBoolean(AlertManager.PREF_FLASH_SCREEN, it).apply()
                },
            )
            SettingsToggleRow(
                title = "Flash torch on alerts",
                subtitle = "Strobe the camera flash LED for police, drone, follower and camera alerts — works with the screen off.",
                checked = flashTorch,
                onCheckedChange = {
                    flashTorch = it; prefs.edit().putBoolean(AlertManager.PREF_FLASH_TORCH, it).apply()
                },
            )
            OutlinedButton(
                onClick = {
                    (context.applicationContext as RfWatchApp).container.alertManager.raise(
                        com.rfwatch.core.alerts.AlertType.LAW_ENFORCEMENT_SIGNATURE,
                        "Test alert",
                        "This is a test — nothing was detected",
                        null,
                        0.0,
                    )
                },
            ) { Text("Test alert (sound, vibration, banner)") }
        }

        SettingsCard("Discreet mode") {
            Text(
                if (BuildConfig.ALLOW_DISGUISED_ICON) {
                    "For when your phone may be checked by someone else. With a PIN set, opening the app shows a working calculator — " +
                        "type the PIN and press = to get in. Screenshots and the Recents preview are blocked while any of these are on."
                } else {
                    "Optional privacy controls: lock the app with a PIN and keep notifications neutral. With a PIN set, the lock screen is a working calculator — " +
                        "type the PIN and press = to get in. Screenshots and Recents previews are blocked while enabled."
                },
                fontSize = 12.sp,
                color = ConsoleMuted,
            )
            OutlinedTextField(
                value = pinInput,
                onValueChange = { v -> pinInput = v.filter { it.isDigit() }.take(12) },
                label = { Text(if (hasPin) "New PIN (4–12 digits)" else "Set a PIN (4–12 digits)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
            if (pinInput.isNotEmpty()) {
                OutlinedTextField(
                    value = pinRepeat,
                    onValueChange = { v -> pinRepeat = v.filter { it.isDigit() }.take(12) },
                    label = { Text("Repeat the PIN") },
                    supportingText = if (pinRepeat.length >= pinInput.length && pinRepeat != pinInput) ({ Text("The PINs don't match") }) else null,
                    isError = pinRepeat.length >= pinInput.length && pinRepeat != pinInput,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = pinInput.length >= 4 && pinInput == pinRepeat,
                    onClick = { discreet.setPin(context, pinInput); pinInput = ""; pinRepeat = ""; hasPin = true },
                ) { Text("Save PIN") }
                if (hasPin) {
                    TextButton(
                        onClick = {
                            discreet.setPin(context, null)
                            hasPin = false
                            if (disguise) {
                                discreet.setDisguised(context, false)
                                disguise = false
                            }
                        },
                    ) { Text("Remove PIN") }
                }
            }
            if (BuildConfig.ALLOW_DISGUISED_ICON) {
                SettingsToggleRow(
                    title = "Disguise as \"Calculator\"",
                    subtitle = if (hasPin) "App drawer shows a Calculator icon instead of RFWatch; locks every time you leave." else "Set a PIN first so you can get back in.",
                    checked = disguise,
                    enabled = hasPin || disguise,
                    onCheckedChange = { discreet.setDisguised(context, it); disguise = it },
                )
            }
            SettingsToggleRow(
                title = "Neutral notifications",
                subtitle = "Alerts show only \"Reminder · Open the app for details\", no spoken alerts (always on while disguised).",
                checked = neutral || disguise,
                enabled = !disguise,
                onCheckedChange = { neutral = it; prefs.edit().putBoolean(discreet.PREF_NEUTRAL_NOTIFICATIONS, it).apply() },
            )
            SettingsToggleRow(
                title = "Shake to hide",
                subtitle = "A hard double shake closes RFWatch instantly and removes it from Recents (locks if a lock is set).",
                checked = shake,
                onCheckedChange = { shake = it; prefs.edit().putBoolean(discreet.PREF_SHAKE_HIDE, it).apply() },
            )
        }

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

        SettingsCard("Data") {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        try {
                            context.startActivity(repo.evidenceIntent(context, null))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.e("RFWatchExport", "export failed", e)
                            android.widget.Toast.makeText(context, "Export failed — nothing was shared", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                },
            ) { Text("Export all data (JSON / CSV / KML)") }
            OutlinedButton(
                onClick = { confirmWipe = true },
                enabled = !purging,
                border = BorderStroke(1.dp, DangerRed),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerRed),
            ) { Text("Wipe all data") }
        }

        Text(
            "Encrypted at rest with SQLCipher; the key is held in the Android Keystore. " +
                if (BuildConfig.FLAVOR == "mapsOnline") "Online map tiles use the network; scan records stay on-device." else "This offline build has no network permission.",
            fontSize = 11.sp,
            color = ConsoleMuted,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )
    }

    if (confirmRetention) {
        val days = retentionDays.toInt()
        val keepOld = { retentionDays = savedRetentionDays.toFloat(); confirmRetention = false }
        AlertDialog(
            onDismissRequest = keepOld,
            title = { Text("Keep only $days days?") },
            text = { Text("Sightings, alerts and log entries older than $days days will be permanently deleted. Export an evidence report first if you may need them.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        savedRetentionDays = days
                        prefs.edit().putInt("retention_days", days).apply()
                        confirmRetention = false
                        purging = true
                        scope.launch {
                            withContext(NonCancellable) {
                                purgeMessage = try {
                                    // Before the first scheduled purge there is no trusted date to check the clock against,
                                    // and with a wrong one everything would look old.
                                    val clockKnown = withContext(Dispatchers.IO) {
                                        context.getSharedPreferences("rfwatch_retention", Context.MODE_PRIVATE).contains("purge_clock")
                                    }
                                    if (clockKnown) purgeResultText(repo.purgeExpired()) else PURGE_LATER
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    android.util.Log.e("RFWatchDb", "purge failed", e)
                                    if (!scope.isActive) android.widget.Toast.makeText(context.applicationContext, PURGE_FAILED, android.widget.Toast.LENGTH_LONG).show()
                                    PURGE_FAILED
                                } finally {
                                    purging = false
                                }
                            }
                        }
                    },
                ) { Text("Delete older") }
            },
            dismissButton = { TextButton(onClick = keepOld) { Text("Keep $savedRetentionDays days") } },
        )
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

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Wipe all data?") },
            text = { Text("This permanently deletes every device, observation, alert and baseline. It cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        // Clear through the repository: deleting the file under an open Room
                        // connection left the live database (and the device cache) intact.
                        // NonCancellable: leaving the screen must not drop a wipe that is still waiting its turn.
                        scope.launch {
                            withContext(NonCancellable) {
                                try {
                                    repo.wipeAllData()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) { // e.g. storage full or a damaged database
                                    android.util.Log.e("RFWatchWipe", "wipe failed", e)
                                    if (scope.isActive) wipeFailed = true
                                    else android.widget.Toast.makeText(context.applicationContext, WIPE_FAILED, android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        confirmWipe = false
                    },
                ) { Text("Wipe") }
            },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Cancel") } },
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

    if (wipeFailed) {
        AlertDialog(
            onDismissRequest = { wipeFailed = false },
            title = { Text("Wipe did not finish") },
            text = { Text("$WIPE_FAILED If it fails again, clear the app's storage in Android Settings.") },
            confirmButton = { TextButton(onClick = { wipeFailed = false; confirmWipe = true }) { Text("Try again") } },
            dismissButton = { TextButton(onClick = { wipeFailed = false }) { Text("Close") } },
        )
    }
}

private const val CLEAR_HOME_FAILED = "Clearing Home did not finish. Your home location and the devices learned there may still be saved on this phone."
private const val WIPE_FAILED = "The wipe did not finish. Saved records may still be on this phone."

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = ConsolePanel,
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title.uppercase(), fontSize = 11.sp, color = OkGreen, letterSpacing = 1.3.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.sp, color = if (enabled) Color.Unspecified else ConsoleMuted)
            Text(subtitle, fontSize = 12.sp, color = ConsoleMuted)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}

private const val PURGE_LATER = "Period saved. Older records will be deleted once monitoring is running."
private const val PURGE_FAILED = "Period saved, but not all older records could be deleted. RF Watch tries again while monitoring is on."

/** The purge also returns 0 when it was skipped because the phone's date looks wrong, so 0 can't be called "all clear". */
internal fun purgeResultText(removed: Int): String =
    if (removed > 0) "$removed older record(s) deleted."
    else "Period saved. Nothing was deleted now: either no records are that old, or the phone's date looks wrong and they are kept until it can be trusted."
