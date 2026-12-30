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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.data.AlertEntity
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.repo.HomeSeen
import com.rfwatch.app.repo.HomeStatus
import com.rfwatch.app.ui.agoText
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.alerts.AlertType
import com.rfwatch.core.cs.Baseline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Home watch on its own page. */
@Composable
fun HomeWatchScreen(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HomeWatchCard()
        HomeSeenCards()
    }
}

/** What Home watch heard and what it reported, so the person can check what is being treated as normal. */
@Composable
private fun HomeSeenCards() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { (context.applicationContext as RfWatchApp).container.repository }
    val home by repo.homeStatus.collectAsState()
    var seen by remember { mutableStateOf<List<HomeSeen>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var forgotten by remember { mutableStateOf<String?>(null) }
    var alerts by remember { mutableStateOf<List<AlertEntity>>(emptyList()) }
    LaunchedEffect(home.isSet, home.visitsLearned, reload) {
        while (true) {
            val read = com.rfwatch.app.ui.historyOrNull { repo.homeSeen() }
            failed = read == null
            if (read != null) seen = read
            delay(30_000)
        }
    }
    LaunchedEffect(Unit) {
        com.rfwatch.app.ui.historyOrNull { repo.alertFlow.collect { all -> alerts = all.filter { it.type == AlertType.NEW_AT_HOME.name }.take(10) } }
    }
    val now = rememberTickingNow(60_000L)
    val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    if (home.isSet) {
        SettingsCard("Heard at your home") {
            Text(
                "Trackers, GPS units, cameras and hotspots heard here that aren't marked as yours. Anything here while Home watch was learning " +
                    "counts as normal and gives no alert, even if someone hid it before you set Home. Check that you know each one.",
                fontSize = 12.sp, color = ConsoleMuted,
            )
            val groups = seen?.let { homeGroups(it, home.visitsLearned) }
            when {
                failed -> Text("The list couldn't be read. Nothing here has been checked.", fontSize = 13.sp, color = WarnAmber)
                groups == null -> Text("Reading…", fontSize = 13.sp, color = ConsoleMuted)
                groups.isEmpty() -> Text("None heard so far. That doesn't mean none are here: the phone can't hear every kind.", fontSize = 13.sp)
                else -> groups.take(MAX_HOME_GROUPS).forEach { g ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(g.title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            (if (g.isTag) "${g.ids.size} address${if (g.ids.size == 1) "" else "es"} heard. One tag uses many, so this isn't a count of tags."
                            else if (g.visitsHeard == 0) "Heard on this visit."
                            else "Heard on ${g.visitsHeard} of ${home.visitsLearned} home visits.") +
                                " First heard ${fmt.format(Date(g.firstMs))}, last ${agoText(now, g.lastMs)}.",
                            fontSize = 12.sp, color = ConsoleMuted,
                        )
                        if (g.maybeLater) Text("It missed ${home.visitsLearned - g.visitsHeard} of ${home.visitsLearned} visits, so it may have come later.", fontSize = 12.sp, color = WarnAmber)
                        if (home.ready(now) && g.visitsHeard > 0) {
                            TextButton(onClick = {
                                scope.launch {
                                    forgotten = if (com.rfwatch.app.ui.historyOrNull { repo.forgetAtHome(g.ids) } == true) {
                                        "${g.title}: no longer treated as normal. You get an alert, at most about once a day, when one of these addresses is heard clearly at home for 10 minutes, until you mark it as Mine or trusted in Devices."
                                    } else {
                                        "That couldn't be saved. Check that the phone has free storage."
                                    }
                                    reload++
                                }
                            }) { Text("I don't know this one") }
                        }
                    }
                }
            }
            if ((groups?.size ?: 0) > MAX_HOME_GROUPS) Text("And ${groups!!.size - MAX_HOME_GROUPS} more. See Devices for all.", fontSize = 12.sp, color = ConsoleMuted)
            forgotten?.let { Text(it, fontSize = 12.sp, color = WarnAmber) }
            Text("To find one, open it in Devices and use Hunt. Marking it as Mine there stops alerts about it.", fontSize = 12.sp, color = ConsoleMuted)
        }
    }
    if (alerts.isNotEmpty()) {
        SettingsCard("Recent home alerts") {
            alerts.forEach { a ->
                Column {
                    Text(fmt.format(Date(a.timestampMs)), fontSize = 12.sp, color = ConsoleMuted)
                    Text(a.message, fontSize = 13.sp)
                }
            }
        }
    }
    SettingsCard("What Home watch can't do") {
        listOf(
            "It can't hear wired cameras, recorders with no radio, or trackers that use only the mobile network.",
            "Tags change address about once a day when their owner is away. One that was always here can look new, and a new one can't be told from an old one of the same make.",
            "A neighbour's new camera or Wi-Fi can set it off. An alert means \"new here\", not \"hidden here\".",
            "It needs scanning on and a location. While RF Watch thinks you're home, its other tracker alerts stay quiet, so without a location that can go on after you leave.",
        ).forEach { Text("• $it", fontSize = 12.sp, color = ConsoleMuted) }
    }
}

private const val MAX_HOME_GROUPS = 20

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

    val monitoring by MonitorService.running.collectAsState()
    val now = rememberTickingNow(30_000L)
    LaunchedEffect(Unit) { com.rfwatch.app.ui.historyOrNull { repo.ensureHomeLoaded() } }

    SettingsCard("Home watch") {
        if (home.isSet) homeHub(home, monitoring, now).let { Text(it.text, fontSize = 14.sp, color = it.tone.color()) }
        Text(
            homeCardText(home, now),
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
        homeMessage?.let { Text(it, fontSize = 12.sp, color = if (it.startsWith("Home set") || it.startsWith("Home cleared")) OkGreen else WarnAmber) }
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

internal fun homeCardText(home: HomeStatus, nowMs: Long): String = when {
    !home.loaded && !home.isSet -> "Reading your saved Home…"
    !home.isSet -> "Set Home while you're there. RF Watch learns the devices normally around it, then alerts when a new tracker, GPS tracker, camera, " +
        "drone, police device or Wi-Fi network keeps showing up at home. Anything already there counts as normal, so check the list under \"Heard at your home\" on the Home watch page."
    !home.mature -> "Learning: ${home.visitsLearned} of ${Baseline.MIN_SESSIONS} home visits recorded. A visit is 20 minutes or more; a long stay counts again every 6 hours. Alerts start after that, and at least a day after you set Home."
    !home.ready(nowMs) -> "${home.visitsLearned} home visits learned. Alerts start once a full day has passed since you set Home."
    else -> "${home.visitsLearned} home visits learned. It alerts when a new tracker, GPS unit, camera, drone, police device or hotspot is heard clearly for 10 minutes, or a new Wi-Fi network on a second visit. Other new devices give no alert."
}

private const val CLEAR_HOME_FAILED = "Clearing Home did not finish. Your home location and the devices learned there may still be saved on this phone."
