package com.rfwatch.app.ui.onboarding

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.WarnAmber

/**
 * First-run onboarding with Google Play "prominent disclosure" pages.
 *
 * - Each permission page is shown in-app immediately before its system prompt and states what
 *   data is collected, why, and that it stays on this phone.
 * - Consent is only ever an explicit tap ("Continue" / the consent switch); Back and Home are not
 *   consent and never trigger a prompt.
 * - Every page has "Not now", which keeps the app usable in reduced mode.
 * - Background location is a separate, later, opt-in page shown only once foreground location is
 *   granted; on Android 11+ the request sends the user to system settings.
 *
 * [onFinished] is called after completion has been persisted ([OnboardingPrefs.markDone]).
 */
@Composable
fun OnboardingFlow(onFinished: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val planner = remember { OnboardingPermissions.planner(context) }
    var granted by remember { mutableStateOf(OnboardingPermissions.granted(context, planner)) }
    var pageName by rememberSaveable { mutableStateOf(planner.first(granted).name) }
    // Background-location request already made this session and not granted → offer app settings.
    var backgroundAsked by rememberSaveable { mutableStateOf(false) }
    var stalkerConsent by remember { mutableStateOf(StalkerwareConsent.isGranted(context)) }

    val page = OnboardingPage.valueOf(pageName)

    fun refresh() {
        granted = OnboardingPermissions.granted(context, planner)
    }

    fun advance() {
        refresh()
        pageName = planner.next(OnboardingPage.valueOf(pageName), granted).name
    }

    // Pick up changes made in system settings (background location, "Allow" from app info).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // One system prompt per disclosure page; whatever the user picks, move on (decline = reduced mode).
    val groupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        advance()
    }
    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refresh()
        if (ok) {
            OnboardingPrefs.setBackgroundDeclined(context, false)
            advance()
        } else {
            backgroundAsked = true
        }
    }

    // A permission page whose permissions were granted meanwhile (e.g. in system settings) moves on by itself.
    LaunchedEffect(page, granted) {
        if (planner.permissionsFor(page).isNotEmpty() && planner.isSatisfied(page, granted)) {
            if (page == OnboardingPage.BACKGROUND_LOCATION) OnboardingPrefs.setBackgroundDeclined(context, false)
            advance()
        }
    }

    val previous = planner.previous(page, granted)
    BackHandler(enabled = previous != null) { if (previous != null) pageName = previous.name }

    val (step, total) = planner.progress(page, granted)

    Surface(modifier.fillMaxSize(), color = ConsoleBackground) {
        when (page) {
            OnboardingPage.WELCOME -> SetupPage(
                step, total,
                title = "Welcome to RFWatch",
                primary = "Next", onPrimary = { advance() },
            ) {
                Para(
                    "RFWatch listens passively to the radio signals around you — Bluetooth, Wi-Fi and the mobile " +
                        "network — to help you spot trackers, hidden cameras and other devices that may be following " +
                        "or watching you.",
                )
                Bullet("Flags Bluetooth trackers (AirTag, SmartTag, Tile and others) that keep turning up wherever you go.")
                Bullet("Helps you hunt for a device by signal strength, sweep a room or a car, and check for stalkerware apps.")
                Bullet("Warns about unusual mobile-network behaviour that can indicate a fake cell tower.")
                Para(
                    "Everything RFWatch records stays on this phone in an encrypted database. There are no accounts, " +
                        "ads or analytics, and nothing is sent to us." + flavorNetworkNote(),
                )
            }

            OnboardingPage.LIMITS -> SetupPage(
                step, total,
                title = "What RFWatch can't do",
                primary = "I understand", onPrimary = { advance() },
            ) {
                Para("Please read this — no phone app can guarantee you are not being tracked.")
                Bullet("It only hears devices that are switched on and transmitting. Wired cameras, recorders and dormant GPS trackers that only use the mobile network can be invisible to it.")
                Bullet("Trackers change their addresses to stay private. RFWatch uses patterns over time, so detection can take a while and can miss things.")
                Bullet("Results are estimates. False alarms happen (a family member's earbuds, a neighbour's camera) and so do misses.")
                Bullet("Cell-tower and stalkerware checks are heuristics, not proof. A clean result does not mean your phone is clean.")
                Bullet("It is not a substitute for police, a specialist support service or a professional sweep.")
            }

            OnboardingPage.SAFETY -> SetupPage(
                step, total,
                title = "Your safety first",
                primary = "Next", onPrimary = { advance() },
            ) {
                Para(
                    "If someone may check your phone, they could notice a security app. RFWatch has a discreet " +
                        "mode: it can appear as \"Calculator\", unlock with a PIN typed into a working calculator, " +
                        "use neutral notification text, block screenshots and hide with a shake.",
                )
                Para("You can turn this on in Protect → Settings → Discreet mode at any time.", color = OkGreen)
                Para(
                    "Before removing a tracker or app, think about whether the person may notice, and consider " +
                        "exporting evidence first. A specialist service can help you plan.",
                )
                Spacer(Modifier.height(4.dp))
                Text("Australia", style = MaterialTheme.typography.labelSmall, color = ConsoleMuted)
                HelpLine(context, "Emergency", "000", danger = true)
                HelpLine(context, "1800RESPECT (domestic, family & sexual violence)", "1800 737 732")
                Para(
                    "Calls you place appear in your phone's call history.",
                    color = ConsoleMuted,
                )
            }

            OnboardingPage.NEARBY -> SetupPage(
                step, total,
                title = "Nearby devices & location",
                primary = "Continue", onPrimary = { groupLauncher.launch(planner.permissionsFor(page).toTypedArray()) },
                secondary = "Not now", onSecondary = { advance() },
                extra = { SystemSettingsLink(context) },
            ) {
                Para("RFWatch needs this to scan at all. After you tap Continue, Android will ask you to allow it.")
                Disclosure(
                    collects = "Bluetooth and Wi-Fi signals from devices near you (device addresses, names, " +
                        "manufacturer data, signal strength) together with this phone's precise location while you use the app.",
                    why = "To detect trackers that move with you, estimate how far away a device is, and show on a map " +
                        "where each device was seen. Precise location is also required by Android for Wi-Fi scan results.",
                    stays = "Stored only on this phone, encrypted. Never uploaded, sold or shared. You can delete it any time.",
                )
                Para(
                    "If you choose Not now, RFWatch opens in reduced mode: scanning, radar and alerts stay off " +
                        "until you allow this later.",
                    color = ConsoleMuted,
                )
            }

            OnboardingPage.NOTIFICATIONS -> SetupPage(
                step, total,
                title = "Alerts",
                primary = "Continue", onPrimary = { groupLauncher.launch(planner.permissionsFor(page).toTypedArray()) },
                secondary = "Not now", onSecondary = { advance() },
            ) {
                Para("Allow notifications so RFWatch can warn you when a tracker seems to be following you, and show that monitoring is running.")
                Disclosure(
                    collects = "Nothing new — notifications only display alerts RFWatch has already worked out on this phone.",
                    why = "Tracker and suspicious-device alerts, and the ongoing \"monitoring\" notice Android requires.",
                    stays = "Shown on this phone only. If others may see your lock screen, turn on neutral notification text in Discreet mode.",
                )
                Para("Without notifications you will only see alerts while RFWatch is open.", color = ConsoleMuted)
            }

            OnboardingPage.BACKGROUND_LOCATION -> {
                val viaSettings = planner.backgroundLocationViaSettings()
                SetupPage(
                    step, total,
                    title = "Monitoring when RFWatch is closed",
                    primary = if (viaSettings) "Open settings" else "Continue",
                    onPrimary = { backgroundLauncher.launch(OnboardingPerms.BACKGROUND_LOCATION) },
                    secondary = "Not now",
                    onSecondary = {
                        OnboardingPrefs.setBackgroundDeclined(context, true)
                        advance()
                    },
                    extra = { if (backgroundAsked) SystemSettingsLink(context, label = "Open RFWatch app settings") },
                ) {
                    Text("Optional", style = MaterialTheme.typography.labelSmall, color = WarnAmber)
                    Disclosure(
                        collects = "RFWatch collects location data to enable tracker-following alerts, follower " +
                            "detection and the sighting map even when the app is closed or not in use.",
                        why = "So background monitoring (started from the app, Quick Settings tile or widget) can " +
                            "tell whether a device is moving with you between places.",
                        stays = "Stored only on this phone, encrypted. Never uploaded, sold or shared. You can turn this off any time in Android settings.",
                    )
                    if (viaSettings) {
                        Para(
                            "Android will open RFWatch's location settings. Choose \"Allow all the time\", then " +
                                "come back with the Back button.",
                        )
                    }
                    if (backgroundAsked) {
                        Para(
                            "Background location isn't on. If Android didn't open the settings page, use the link " +
                                "below: Permissions → Location → Allow all the time.",
                            color = WarnAmber,
                        )
                    }
                    Para(
                        "If you choose Not now, RFWatch still scans whenever it's open or showing its monitoring notification.",
                        color = ConsoleMuted,
                    )
                }
            }

            OnboardingPage.PHONE_STATE -> SetupPage(
                step, total,
                title = "Cell tower checks",
                primary = "Continue", onPrimary = { groupLauncher.launch(planner.permissionsFor(page).toTypedArray()) },
                secondary = "Skip", onSecondary = { advance() },
            ) {
                Text("Optional", style = MaterialTheme.typography.labelSmall, color = WarnAmber)
                Para("Android calls this \"make and manage phone calls\". RFWatch does not make, read or manage calls.")
                Disclosure(
                    collects = "Mobile-network information: the cell towers your phone sees (cell IDs, area codes, " +
                        "network type, signal strength). Not your phone number, calls, contacts, messages or IMEI.",
                    why = "To flag signs of a fake base station (\"IMSI catcher\"), such as sudden downgrades or unknown towers.",
                    stays = "Stored only on this phone, encrypted. Never uploaded, sold or shared.",
                )
                Para("If you skip this, only the cell tower check is unavailable.", color = ConsoleMuted)
            }

            OnboardingPage.STALKERWARE -> SetupPage(
                step, total,
                title = "Stalkerware check",
                primary = "Continue", onPrimary = { advance() },
                secondary = if (stalkerConsent) null else "Not now",
                onSecondary = { advance() },
            ) {
                Text("Optional", style = MaterialTheme.typography.labelSmall, color = WarnAmber)
                Disclosure(
                    collects = "The list of apps installed on this phone, with each app's permissions, signing " +
                        "certificate, installer and whether it is an accessibility service, device admin or notification listener.",
                    why = "Only for the stalkerware check: to compare your apps against known stalkerware and spot " +
                        "apps with surveillance-style access. It runs only when you start a check.",
                    stays = "Analysed on this phone. Results are saved in your encrypted event log and are never uploaded, sold or shared.",
                )
                StalkerwareConsentSwitch(stalkerConsent) {
                    stalkerConsent = it
                    StalkerwareConsent.set(context, it)
                }
                Para("You can change this later. Without it, the stalkerware check stays off.", color = ConsoleMuted)
            }

            OnboardingPage.DONE -> SetupPage(
                step, total,
                title = "You're set",
                primary = "Start RFWatch",
                onPrimary = {
                    OnboardingPrefs.markDone(context)
                    onFinished()
                },
            ) {
                StatusRow("Nearby scanning", planner.canMonitor(granted))
                if (planner.isApplicable(OnboardingPage.NOTIFICATIONS)) {
                    StatusRow("Alerts", planner.isSatisfied(OnboardingPage.NOTIFICATIONS, granted))
                }
                if (planner.isApplicable(OnboardingPage.BACKGROUND_LOCATION)) {
                    StatusRow("Monitoring when closed", planner.isSatisfied(OnboardingPage.BACKGROUND_LOCATION, granted))
                }
                StatusRow("Cell tower checks", planner.isSatisfied(OnboardingPage.PHONE_STATE, granted))
                StatusRow("Stalkerware check", stalkerConsent)
                Spacer(Modifier.height(6.dp))
                if (!planner.canMonitor(granted)) {
                    Para(
                        "RFWatch will open in reduced mode. You can still read the guides and use the checks that " +
                            "don't need these permissions.",
                        color = WarnAmber,
                    )
                }
                Para("You can review these choices any time in Settings → Permissions & privacy setup.", color = ConsoleMuted)
            }
        }
    }
}

/**
 * Inline consent for screens that need the installed-apps list (e.g. StalkerwareScreen) when the
 * user skipped it during onboarding. Shows the same disclosure and persists the toggle.
 */
@Composable
fun StalkerwareConsentCard(onChanged: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var consent by remember { mutableStateOf(StalkerwareConsent.isGranted(context)) }
    Surface(
        modifier.fillMaxWidth(),
        color = ConsolePanel,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Installed apps access", style = MaterialTheme.typography.titleMedium, color = ConsoleText)
            Para(
                "To run this check RFWatch reads the list of apps installed on this phone and their permissions, " +
                    "signing certificates and special access. This is used only for the stalkerware check, analysed " +
                    "on this phone, and never uploaded, sold or shared.",
            )
            StalkerwareConsentSwitch(consent) {
                consent = it
                StalkerwareConsent.set(context, it)
                onChanged(it)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Building blocks

@Composable
private fun SetupPage(
    step: Int,
    total: Int,
    title: String,
    primary: String,
    onPrimary: () -> Unit,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    extra: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("RF//WATCH · SETUP", style = MaterialTheme.typography.labelSmall, color = OkGreen)
                Text("$step / $total", style = MaterialTheme.typography.labelSmall, color = ConsoleMuted)
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (total > 0) step.toFloat() / total else 0f },
                modifier = Modifier.fillMaxWidth(),
                color = OkGreen,
                trackColor = ConsoleOutline,
            )
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = ConsoleText)
            content()
            extra()
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onPrimary,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = OkGreen, contentColor = ConsoleBackground),
            ) { Text(primary, fontWeight = FontWeight.SemiBold) }
            if (secondary != null) {
                OutlinedButton(
                    onClick = onSecondary,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, ConsoleOutline),
                ) { Text(secondary, color = ConsoleText) }
            }
        }
    }
}

/** The prominent-disclosure block: what data, why, and where it goes. */
@Composable
private fun Disclosure(collects: String, why: String, stays: String) {
    Surface(
        Modifier.fillMaxWidth(),
        color = ConsolePanel,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DisclosureItem("WHAT IS COLLECTED", collects)
            DisclosureItem("WHY", why)
            DisclosureItem("WHERE IT GOES", stays)
        }
    }
}

@Composable
private fun DisclosureItem(label: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = OkGreen)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ConsoleText)
    }
}

@Composable
private fun Para(text: String, color: Color = ConsoleText) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
}

@Composable
private fun Bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", style = MaterialTheme.typography.bodyMedium, color = OkGreen)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ConsoleText)
    }
}

@Composable
private fun StalkerwareConsentSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "I agree to RFWatch reading the list of installed apps on this phone for the stalkerware check.",
            style = MaterialTheme.typography.bodyMedium,
            color = ConsoleText,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = ConsoleBackground, checkedTrackColor = OkGreen),
        )
    }
}

@Composable
private fun StatusRow(label: String, on: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = ConsoleText)
        Text(
            if (on) "ON" else "OFF",
            style = MaterialTheme.typography.labelSmall,
            color = if (on) OkGreen else ConsoleMuted,
        )
    }
}

@Composable
private fun HelpLine(context: Context, label: String, number: String, danger: Boolean = false) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = ConsoleText)
            Text(number, style = MaterialTheme.typography.titleMedium, color = if (danger) DangerRed else OkGreen)
        }
        TextButton(onClick = { dial(context, number) }) { Text("Call", color = if (danger) DangerRed else OkGreen) }
    }
}

@Composable
private fun SystemSettingsLink(context: Context, label: String = "Manage in Android settings") {
    TextButton(onClick = { openAppSettings(context) }) { Text(label, color = OkGreen) }
}

private fun dial(context: Context, number: String) {
    val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + number.filter { it.isDigit() }))
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        // No dialer (e.g. Wi-Fi-only tablet): the number is shown on screen.
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/** The mapsOnline flavor fetches map tiles; say so instead of claiming "no internet". */
private fun flavorNetworkNote(): String =
    if (com.rfwatch.app.BuildConfig.FLAVOR == "mapsOnline") {
        " This edition downloads map tiles from OpenStreetMap when you view the map; the tile server sees " +
            "which map area is requested, but no scan data is sent."
    } else {
        " This edition has no internet access at all."
    }
