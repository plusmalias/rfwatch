package com.rfwatch.app.ui.screens

import android.content.Context
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.ui.theme.ConsoleMuted

/** Discreet mode on its own page. */
@Composable
fun DiscreetScreen(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DiscreetCard()
    }
}

/** PIN, disguise, neutral notifications and shake to hide. Also shown in Settings. */
@Composable
internal fun DiscreetCard() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("rfwatch_settings", Context.MODE_PRIVATE) }
    val discreet = com.rfwatch.app.discreet.Discreet
    var disguise by remember { mutableStateOf(discreet.isDisguised(context)) }
    var neutral by remember { mutableStateOf(prefs.getBoolean(discreet.PREF_NEUTRAL_NOTIFICATIONS, false)) }
    var shake by remember { mutableStateOf(discreet.shakeToHide(context)) }
    var hasPin by remember { mutableStateOf(discreet.hasPin(context)) }
    var pinInput by remember { mutableStateOf("") }
    var pinRepeat by remember { mutableStateOf("") }
    // MainActivity re-applies this on every start; set it here too so the very next Recents preview is already blocked.
    LaunchedEffect(hasPin, disguise, neutral) {
        if (hasPin || disguise || neutral || discreet.lockEnabled(context)) {
            context.findActivity()?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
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
}
