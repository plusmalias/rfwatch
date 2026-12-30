package com.rfwatch.app.ui.screens

import android.content.Context
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.discreet.PinGuard
import com.rfwatch.app.discreet.isEasyPin
import com.rfwatch.app.discreet.pinDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.rfwatch.app.ui.theme.ConsoleMuted

/** Discreet mode on its own page. */
@Composable
fun DiscreetScreen(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DiscreetCard()
        StillVisibleCard()
    }
}

/** PIN, disguise, neutral notifications and shake to hide. Also shown in Settings. */
@OptIn(ExperimentalLayoutApi::class)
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
    var saving by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val missed = remember { discreet.missedBeforeUnlock(context) }
    val scope = rememberCoroutineScope()
    // MainActivity re-applies this on every start; set it here too so the very next Recents preview is already blocked.
    LaunchedEffect(hasPin, disguise, neutral) {
        context.findActivity()?.let(discreet::nameInRecents)
        if (hasPin || disguise || neutral || discreet.lockEnabled(context)) {
            context.findActivity()?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    SettingsCard("Discreet mode") {
        Text(
            if (BuildConfig.ALLOW_DISGUISED_ICON) {
                "For when someone else may look at your phone. With a PIN set, opening the app shows a working calculator: " +
                    "type the PIN and press = to get in. Screenshots and the Recents preview are blocked while a PIN, the disguise or neutral notifications are on."
            } else {
                "Optional privacy controls: lock the app with a PIN and keep notifications neutral. With a PIN set, the lock screen is a working calculator — " +
                    "type the PIN and press = to get in. Screenshots and Recents previews are blocked while a PIN or neutral notifications are on."
            },
            fontSize = 12.sp,
            color = ConsoleMuted,
        )
        OutlinedTextField(
            value = pinInput,
            onValueChange = { v -> pinInput = pinDigits(v) },
            label = { Text(if (hasPin) "New PIN (4–12 digits)" else "Set a PIN (4–12 digits)") },
            supportingText = if (isEasyPin(pinInput)) ({ Text("Easy to guess. Pick digits that don't run in a row.") }) else null,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        if (pinInput.isNotEmpty()) {
            OutlinedTextField(
                value = pinRepeat,
                onValueChange = { v -> pinRepeat = pinDigits(v) },
                label = { Text("Repeat the PIN") },
                supportingText = if (pinRepeat.length >= pinInput.length && pinRepeat != pinInput) ({ Text("The PINs don't match") }) else null,
                isError = pinRepeat.length >= pinInput.length && pinRepeat != pinInput,
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !saving && pinInput.length >= 4 && pinInput == pinRepeat,
                onClick = {
                    val pin = pinInput
                    saving = true
                    scope.launch {
                        // Finishes even if the page is left. The app must not say "saved" for a PIN that will be gone after a restart.
                        val saved = withContext(NonCancellable + Dispatchers.Default) { discreet.setPin(context, pin) }
                        saving = false
                        hasPin = discreet.hasPin(context)
                        if (saved) { pinInput = ""; pinRepeat = "" }
                        note = if (saved) "PIN saved. Try it once now: leave the app for a minute, then type it and press =." else NOT_SAVED
                    }
                },
            ) { Text("Save PIN") }
            if (hasPin) {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        note = if (discreet.setPin(context, null)) "PIN removed." else NOT_SAVED
                        hasPin = discreet.hasPin(context)
                        if (disguise) {
                            discreet.setDisguised(context, false)
                            disguise = false
                        }
                    },
                ) { Text("Remove PIN") }
            }
        }
        note?.let { Text(it, fontSize = 13.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        Text(
            "If you forget the PIN it can't be reset, and clearing or removing the app deletes everything it saved. " +
                "\"Lock with phone PIN / pattern\" in Settings adds a second way in, also for anyone who can unlock this phone. " +
                "After ${PinGuard.FREE} wrong tries the PIN only works again after a minute. The calculator can't show that: wait a minute, then type it again.",
            fontSize = 12.sp,
            color = ConsoleMuted,
        )
        if (missed > 0) {
            Text(
                "Before the PIN was last typed right, $missed other number${if (missed == 1) " was" else "s were"} tried. " +
                    "That can be a typing mistake, someone using the calculator, or someone guessing.",
                fontSize = 12.sp,
            )
        }
        if (BuildConfig.ALLOW_DISGUISED_ICON) {
            SettingsToggleRow(
                title = "Disguise as \"Calculator\"",
                subtitle = if (hasPin) "Your apps show a Calculator icon instead of RFWatch. Locks every time you leave." else "Set a PIN first so you can get back in.",
                checked = disguise,
                enabled = hasPin || disguise,
                onCheckedChange = { discreet.setDisguised(context, it); disguise = it },
            )
        }
        SettingsToggleRow(
            title = "Neutral notifications",
            subtitle = "Alerts say only \"Reminder · Open the app for details\", and nothing is spoken. Android still prints the name RFWatch above them. Always on while disguised.",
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

private const val NOT_SAVED = "The phone couldn't save that change, so don't rely on it. Free some storage and try again."

/** Where someone holding this phone can still see the app. Kept next to the switches, so nobody relies on more than they do. */
@Composable
private fun StillVisibleCard() {
    SettingsCard("What can still give it away") {
        Text("This hides the app from a quick look. It doesn't hide it from someone who searches the phone.", fontSize = 13.sp)
        stillVisible(BuildConfig.ALLOW_DISGUISED_ICON).forEach { Text("• $it", fontSize = 12.sp, color = ConsoleMuted) }
    }
}

internal fun stillVisible(disguise: Boolean): List<String> = listOfNotNull(
    "Android's own Settings (apps, battery, permissions, location use) list it as RFWatch" + if (disguise) ", also while it is disguised." else ".",
    "Notifications have the name RFWatch above them, and one stays there while monitoring is on. Turning notifications off in Android's settings hides them, but then you get no alerts either.",
    "A widget or quick-settings tile you added stays where it is. " + if (disguise) "In discreet mode they say Calculator." else "With neutral notifications on they say Calculator.",
    "Reports you shared or saved are ordinary files. A PIN or a wipe here doesn't touch them, or the app you sent them with.",
    "The PIN keeps people out of the app's screens. It doesn't protect against someone who connects this phone to a computer with special tools, or against spyware that records the screen or what you type.",
)
