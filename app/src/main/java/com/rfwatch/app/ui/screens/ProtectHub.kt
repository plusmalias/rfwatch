package com.rfwatch.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.discreet.Discreet
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.repo.CheckKinds
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.screens.spyware.HowThisWorks
import com.rfwatch.app.ui.screens.spyware.KeepFromOtherApps
import com.rfwatch.app.ui.screens.spyware.Lines
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.RadarCyan

/** Destinations the hub can open (routed to tabs by MainActivity). */
enum class HubDest { STALKERWARE, CAMERA_FINDER, ROOM, SKIMMER, CAR, CELL, LOG, SETTINGS, ULTRASONIC, MAG_SWEEP, RF_ENV, HOME, DISCREET }

private data class HubTool(val dest: HubDest, val title: String, val icon: ImageVector, val line: CardLine)

/** The checks the summary may send someone to, most useful first. The skimmer check is left out: it is only for a card terminal. */
private val SUMMARY_ORDER = listOf(
    HubDest.STALKERWARE, HubDest.CAR, HubDest.CAMERA_FINDER, HubDest.ROOM, HubDest.HOME, HubDest.CELL, HubDest.RF_ENV, HubDest.ULTRASONIC, HubDest.MAG_SWEEP,
)

/**
 * "Protect" hub (More tab): what to do first, then every protective tool grouped by what you're checking, each with a
 * one-line status drawn from the event log and current state: what was checked, when, and with what result.
 */
@Composable
fun ProtectHub(vm: RfWatchViewModel, modifier: Modifier = Modifier, open: (HubDest) -> Unit) {
    KeepFromOtherApps() // it says how many known spyware apps the last check found
    val context = LocalContext.current
    val checks by vm.latestChecksOrNull.collectAsState()
    val home by vm.homeStatus.collectAsState()
    LaunchedEffect(Unit) { com.rfwatch.app.ui.historyOrNull { vm.ensureHomeLoaded() } } // monitoring may not have read it yet
    val cell by vm.cell.collectAsState()
    val rfEnv by vm.rfEnv.collectAsState()
    val gnss by vm.gnssIntegrity.collectAsState()
    val fakeWifi by vm.latestFakeWifiOrNull.collectAsState()
    val monitoring by MonitorService.running.collectAsState()
    val nowMs = rememberTickingNow()

    /** The saved result of [kind], read back by [hub]. */
    fun saved(kind: String, ifNone: String, hub: (String?, String) -> Verdict?): CardLine {
        val event = (checks ?: return READING_CHECKS)[kind]
        return savedCheckLine(hub(event?.detail, event?.let { checkWhen(it.timestampMs, nowMs) }.orEmpty()), ifNone, event?.timestampMs, nowMs)
    }
    val spyware = checks.let { all ->
        if (all == null) READING_CHECKS else {
            val event = all[CheckKinds.SPYWARE]
            spywareLine(stalkerwareHub(event?.detail, event?.let { checkWhen(it.timestampMs, nowMs) }.orEmpty(), event?.timestampMs, nowMs), event?.timestampMs, nowMs)
        }
    }
    val cellLive = cell?.let { readingIsLive(it.updatedAtMs, nowMs, monitoring) } == true
    val rfLive = rfEnv?.takeIf { readingIsLive(it.updatedAtMs, nowMs, monitoring) }
    val gnssLive = gnss?.takeIf { readingIsLive(it.updatedAtMs, nowMs, monitoring) }
    val disguised = Discreet.isDisguised(context)
    val locked = Discreet.lockEnabled(context)
    fun plain(text: String, tone: VerdictTone = VerdictTone.UNKNOWN) = CardLine(text, tone, CardState.NONE)

    val groups = listOf(
        "Check my phone" to buildList {
            if (com.rfwatch.app.BuildConfig.ALLOW_STALKERWARE_SCAN) {
                add(HubTool(HubDest.STALKERWARE, "Stalkerware & spyware check", Icons.Filled.PhoneAndroid, spyware))
            }
            add(
                HubTool(
                    HubDest.DISCREET, "Discreet mode", Icons.Filled.VisibilityOff,
                    when {
                        disguised -> plain("On: the app list shows Calculator", VerdictTone.GOOD)
                        locked -> plain("App lock is on", VerdictTone.GOOD)
                        com.rfwatch.app.BuildConfig.ALLOW_DISGUISED_ICON -> plain("Off. Set a PIN and disguise the app")
                        else -> plain("Off. Set a PIN or screen lock")
                    },
                ),
            )
        },
        "Check a place" to listOf(
            HubTool(HubDest.CAMERA_FINDER, "Hidden camera finder", Icons.Filled.Videocam, saved(CheckKinds.CAMERA, "Uses this phone's camera to look for small lights and lens glints", ::cameraHub)),
            HubTool(HubDest.ROOM, "Room sweep", Icons.Filled.Wifi, saved(CheckKinds.ROOM, "Looks for Wi-Fi and Bluetooth cameras and smart devices nearby", ::roomHub)),
            HubTool(HubDest.SKIMMER, "Skimmer check", Icons.Filled.CreditCard, saved(CheckKinds.SKIMMER, "Run it at a fuel pump or cash machine", ::skimmerHub)),
            HubTool(HubDest.ULTRASONIC, "Ultrasonic beacon check", Icons.Filled.GraphicEq, saved(CheckKinds.ULTRASONIC, "Listens for 20 seconds for hidden high-pitched tracking tones") { detail, at -> ultrasonicHub(detail, at, checks?.get(CheckKinds.ULTRASONIC)?.timestampMs, nowMs) }),
            HubTool(
                HubDest.MAG_SWEEP, "Magnetic field sweep", Icons.Filled.Explore,
                if (!vm.hasMagnetometer) plain("Can't run: this phone has no magnetic sensor")
                else saved(CheckKinds.MAGNETIC, "Looks for magnets and steel very close to the phone", ::magHub),
            ),
            HubTool(HubDest.HOME, "Home watch", Icons.Filled.Home, homeLine(homeHub(home, monitoring, nowMs), home.isSet, monitoring)),
        ),
        "Check my car" to listOf(
            HubTool(HubDest.CAR, "Car tracker sweep", Icons.Filled.DirectionsCar, saved(CheckKinds.CAR, "Guided walk around the car, place by place", ::carHub)),
        ),
        "Out & about" to listOf(
            HubTool(
                HubDest.CELL, "Cellular / fake tower checks", Icons.Filled.CellTower,
                liveLine(cellHub(cell, cellLive), current = cellLive && cell?.serving != null),
            ),
            HubTool(
                HubDest.RF_ENV, "Radio environment & GPS", Icons.Filled.NetworkCheck,
                rfEnvHub(rfLive, gnssLive, fakeWifi, nowMs)?.let { liveLine(it, current = true) } ?: if (fakeWifi == null) READING_CHECKS else CardLine("Not being checked now. Needs monitoring: Start on Radar", VerdictTone.UNKNOWN, CardState.NOT_CHECKED),
            ),
            HubTool(HubDest.LOG, "Event log & evidence report", Icons.Filled.History, plain("What was saved, and a report for police or a support service")),
        ),
        "App" to listOf(
            HubTool(HubDest.SETTINGS, "Settings", Icons.Filled.Settings, plain("Alerts, app lock, home, how long records are kept, wipe")),
        ),
    )
    val tools = groups.flatMap { it.second }.associateBy { it.dest }
    val summary = if (checks == null || fakeWifi == null) null else hubSummary(SUMMARY_ORDER.mapNotNull { tools[it] }.map { HubItem(it.dest, it.title, it.line.state) } +
        // Not something to be sent to for no reason, but a finding there still counts.
        listOfNotNull(tools[HubDest.SKIMMER]).filter { it.line.state == CardState.FOUND || it.line.state == CardState.LOOK }.map { HubItem(it.dest, it.title, it.line.state) })

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("PROTECT", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.4.sp)
            Text("Checks & tools", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        }
        if (summary != null) item(key = "summary") { SummaryCard(summary, open) }
        groups.forEach { (title, list) ->
            item(key = "h-$title") {
                Text(title.uppercase(), fontSize = 11.sp, color = ConsoleMuted, letterSpacing = 1.2.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
            }
            list.forEach { t -> item(key = "t-$title-${t.title}") { HubCard(t) { open(t.dest) } } }
        }
        item(key = "how") { HowThisWorks { Lines(listOf("Each line shows the latest saved result. Saved results are deleted after the time set in Settings.")) } }
    }
}

@Composable
private fun SummaryCard(s: HubSummary, open: (HubDest) -> Unit) {
    val color = if (s.tone == VerdictTone.UNKNOWN) RadarCyan else s.tone.color()
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, color.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = color, modifier = Modifier.semantics { heading() })
            Text(s.text, fontSize = 13.sp)
            s.open?.let { item -> OutlinedButton(onClick = { open(item.dest) }) { Text("Open ${item.title}") } }
        }
    }
}

@Composable
private fun HubCard(t: HubTool, onClick: () -> Unit) {
    val color = t.line.tone.color()
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(40.dp).background(color.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(t.icon, contentDescription = null, tint = color) }
            Column(Modifier.weight(1f)) {
                Text(t.title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                // In words too: colour alone says nothing to someone who can't see it.
                t.line.state.label?.let { Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color) }
                Text(t.line.text, fontSize = 12.sp, color = color)
            }
        }
    }
}
