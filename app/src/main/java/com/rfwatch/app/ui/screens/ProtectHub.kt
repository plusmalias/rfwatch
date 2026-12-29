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
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.GraphicEq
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.data.EventEntity
import com.rfwatch.app.discreet.Discreet
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.screens.spyware.KeepFromOtherApps
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.GnssLevel
import com.rfwatch.core.cs.RfEnvState
import com.rfwatch.core.cs.cell.CellThreatLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Destinations the hub can open (routed to tabs by MainActivity). */
enum class HubDest { STALKERWARE, CAMERA_FINDER, ROOM, SKIMMER, CAR, CELL, LOG, SETTINGS, ULTRASONIC, MAG_SWEEP, RF_ENV }

private data class HubTool(val dest: HubDest, val title: String, val icon: ImageVector, val status: String, val tone: Color)

/**
 * "Protect" hub (More tab): every protective tool grouped by what you're checking, each with a
 * live one-line status drawn from the event log and current state, so you can see at a glance
 * what has been checked, when, and with what result.
 */
@Composable
fun ProtectHub(vm: RfWatchViewModel, modifier: Modifier = Modifier, open: (HubDest) -> Unit) {
    KeepFromOtherApps() // it says how many known spyware apps the last check found
    val context = LocalContext.current
    val events by vm.events.collectAsState()
    val home by vm.homeStatus.collectAsState()
    val cell by vm.cell.collectAsState()
    val mag by vm.magReading.collectAsState()
    val rfEnv by vm.rfEnv.collectAsState()
    val gnss by vm.gnssIntegrity.collectAsState()
    val fmt = SimpleDateFormat("EEE HH:mm", Locale.getDefault())
    fun last(kind: String): EventEntity? = events.filter { it.kind == kind }.maxByOrNull { it.timestampMs }
    fun ago(e: EventEntity) = fmt.format(Date(e.timestampMs))

    val stalker = last("STALKERWARE_SCAN")
    val stalkerStatus = stalkerwareHub(stalker?.detail, stalker?.let(::ago).orEmpty(), stalker?.timestampMs)
    val skimmer = last("SKIMMER_CHECK")
    val skimmerStatus = skimmerHub(skimmer?.detail, skimmer?.let(::ago).orEmpty())
    val ultra = last("ULTRASONIC_CHECK")
    val ultraStatus = ultrasonicHub(ultra?.detail, ultra?.let(::ago).orEmpty())
    val car = last("CAR_SWEEP")
    val carStatus = carHub(car?.detail, car?.let(::ago).orEmpty())
    val monitoring by MonitorService.running.collectAsState()
    val nowMs = rememberTickingNow()
    val cellLive = cell?.let { readingIsLive(it.updatedAtMs, nowMs, monitoring) } == true
    val rfLive = rfEnv?.takeIf { readingIsLive(it.updatedAtMs, nowMs, monitoring) }
    val gnssLive = gnss?.takeIf { readingIsLive(it.updatedAtMs, nowMs, monitoring) }
    val historyCount = events.count { it.isMappableHistory() }
    val disguised = Discreet.isDisguised(context)
    val locked = Discreet.lockEnabled(context)

    val groups = listOf(
        "Check my phone" to buildList {
            if (com.rfwatch.app.BuildConfig.ALLOW_STALKERWARE_SCAN) {
                add(
                    HubTool(
                        HubDest.STALKERWARE, "Stalkerware & spyware check", Icons.Filled.PhoneAndroid,
                        stalkerStatus.text, stalkerStatus.tone.color(),
                    ),
                )
            }
            add(
                HubTool(
                    HubDest.SETTINGS, "Discreet mode", Icons.Filled.VisibilityOff,
                    when {
                        disguised -> "On — disguised as Calculator"
                        locked -> "PIN / phone lock on"
                        com.rfwatch.app.BuildConfig.ALLOW_DISGUISED_ICON -> "Off — set a PIN and disguise in Settings"
                        else -> "Off — set a PIN or screen lock in Settings"
                    },
                    if (disguised || locked) OkGreen else ConsoleMuted,
                ),
            )
        },
        "Check a place" to listOf(
            HubTool(HubDest.CAMERA_FINDER, "Hidden camera finder", Icons.Filled.Videocam, "IR LEDs and lens glints with the phone camera", RadarCyan),
            HubTool(HubDest.ROOM, "Room sweep", Icons.Filled.Wifi, "Wi-Fi / Bluetooth camera and IoT signatures nearby", RadarCyan),
            HubTool(
                HubDest.SKIMMER, "Skimmer check", Icons.Filled.CreditCard,
                skimmerStatus?.text ?: "Run at a fuel pump or ATM", skimmerStatus?.tone?.color() ?: RadarCyan,
            ),
            HubTool(
                HubDest.ULTRASONIC, "Ultrasonic beacon check", Icons.Filled.GraphicEq,
                ultraStatus?.text ?: "Hidden high-pitched tracking tones · 20 s listen", ultraStatus?.tone?.color() ?: RadarCyan,
            ),
            HubTool(
                HubDest.MAG_SWEEP, "Magnetic field sweep", Icons.Filled.Explore,
                when {
                    !vm.hasMagnetometer -> "Unavailable — no magnetometer on this phone"
                    mag != null -> mag!!.let { "Last reading: ${it.level.name} · ${"%+.1f".format(it.deltaUt)} µT vs base" }
                    else -> "Tap to sweep for hidden magnets/coils"
                },
                when {
                    !vm.hasMagnetometer -> ConsoleMuted
                    mag == null -> RadarCyan
                    mag!!.level.name == "SPIKE" -> DangerRed
                    mag!!.level.name == "ELEVATED" -> WarnAmber
                    mag!!.level.name == "NORMAL" -> OkGreen
                    else -> RadarCyan
                },
            ),
            HubTool(
                HubDest.SETTINGS, "Home watch", Icons.Filled.Home,
                when { !home.isSet -> "Not set — Set Home in Settings"; !home.mature -> "Learning ${home.visitsLearned}/${com.rfwatch.core.cs.Baseline.MIN_SESSIONS} visits" + if (home.inside) " · you're home" else ""; else -> "Watching" + if (home.inside) " · you're home" else "" },
                when { !home.isSet -> WarnAmber; home.mature -> OkGreen; else -> RadarCyan },
            ),
        ),
        "Check my car" to listOf(
            HubTool(
                HubDest.CAR, "Car tracker sweep", Icons.Filled.DirectionsCar,
                carStatus.text, carStatus.tone.color(),
            ),
        ),
        "Out & about" to listOf(
            HubTool(
                HubDest.CELL, "Cellular / fake tower checks", Icons.Filled.CellTower,
                cell?.let {
                    val state = if (it.level == CellThreatLevel.NONE && it.serving == null) "not checked" else if (it.level == CellThreatLevel.NONE && it.learning) "learning" else it.level.name
                    if (cellLive) "Now: $state · ${it.servingSummary}" else "Not live — last reading: $state · ${it.servingSummary}"
                } ?: "Waiting for cell info",
                when (cell?.level) {
                    CellThreatLevel.HIGH -> DangerRed
                    CellThreatLevel.MEDIUM, CellThreatLevel.LOW -> WarnAmber
                    CellThreatLevel.NONE -> if (!cellLive || cell?.serving == null) ConsoleMuted else if (cell?.learning == true) RadarCyan else OkGreen
                    null -> ConsoleMuted
                },
            ),
            HubTool(
                HubDest.RF_ENV, "Radio environment & GPS", Icons.Filled.NetworkCheck,
                buildList {
                    rfLive?.let { add("RF: ${it.state.name.replace('_', ' ')}") }
                    gnssLive?.let { add("GPS: ${it.level.name.replace('_', ' ')}") }
                }.takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: "Passive signal drop-off, Wi-Fi posture & GNSS check",
                when {
                    rfLive?.state == RfEnvState.SUDDEN_DROP || gnssLive?.level == GnssLevel.ALERT -> DangerRed
                    gnssLive?.level == GnssLevel.CHECK || rfLive?.state == RfEnvState.CROWDED -> WarnAmber
                    gnssLive?.level == GnssLevel.CLEAR && rfLive?.state != RfEnvState.LEARNING -> OkGreen
                    else -> RadarCyan
                },
            ),
            HubTool(HubDest.LOG, "Event log & evidence report", Icons.Filled.History, "$historyCount mapped events · export a report for police / support services", RadarCyan),
        ),
        "App" to listOf(
            HubTool(HubDest.SETTINGS, "Settings", Icons.Filled.Settings, "Alerts, flash, police / ambulance toggles, home, discreet mode, data", ConsoleMuted),
        ),
    )

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("PROTECT", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.4.sp)
            Text("Checks & tools", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Text("Everything runs on this phone. Status lines show your latest result for each check.", fontSize = 12.sp, color = ConsoleMuted)
        }
        groups.forEach { (title, tools) ->
            item(key = "h-$title") { Text(title.uppercase(), fontSize = 11.sp, color = ConsoleMuted, letterSpacing = 1.2.sp, modifier = Modifier.padding(top = 8.dp)) }
            tools.forEach { t -> item(key = "t-$title-${t.title}") { HubCard(t) { open(t.dest) } } }
        }
    }
}

@Composable
private fun HubCard(t: HubTool, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(40.dp).background(t.tone.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(t.icon, contentDescription = null, tint = t.tone) }
            Column(Modifier.weight(1f)) {
                Text(t.title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(t.status, fontSize = 12.sp, color = if (t.tone == ConsoleMuted) ConsoleMuted else t.tone, maxLines = 2)
            }
        }
    }
}
