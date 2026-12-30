package com.rfwatch.app.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.data.AlertEntity
import com.rfwatch.app.data.EventEntity
import com.rfwatch.app.data.LOG_ALERTS
import com.rfwatch.app.data.LOG_EVENTS
import com.rfwatch.app.ui.HistoryProblem
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.screens.spyware.KeepFromOtherApps
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.RadarPink
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.app.ui.theme.WarnAmber
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class LogFilter(val label: String) {
    ALL("All"),
    ALERTS("Alerts"),
    CHECKS("Checks"),
    SCANS("Scans"),
}

private data class TimelineEntry(
    val key: String,
    val timestampMs: Long,
    val filter: LogFilter,
    val title: String,
    val detail: String,
    val accent: Color,
    val badge: String,
)

private fun humanizeCode(raw: String): String =
    raw.lowercase(Locale.ROOT).replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }

internal fun alertTitle(type: String): String = when (type) {
    "AXON_SIGNATURE" -> "Axon body-camera / equipment signature"
    "LAW_ENFORCEMENT_SIGNATURE" -> "Law-enforcement radio signature"
    "PRIORITY_NEARBY" -> "Priority device nearby"
    "PRIORITY_APPROACHING" -> "Priority device approaching"
    "LAW_VEHICLE_FOLLOWING" -> "Law-enforcement vehicle travelling with you"
    "POSSIBLE_FOLLOWER" -> "Device travelling with you"
    "TRACKER_FOLLOWING" -> "Tracker signal travelling with you"
    "DRONE_NEARBY" -> "Drone detected nearby"
    "IMSI_CATCHER" -> "Unusual phone tower"
    "CAMERA_IOT_SIGNATURE" -> "Camera / IoT signature"
    "NEW_AT_HOME" -> "Unknown device at home"
    "EMERGENCY_VEHICLE" -> "Ambulance / fire equipment nearby"
    "ATTACK_TOOL" -> "Hacking tool signature"
    "BLE_SPAM" -> "Bluetooth spam burst"
    "EVIL_TWIN" -> "Possible fake Wi-Fi network"
    "SKIMMER_SUSPECTED" -> "Possible card skimmer"
    "STALKERWARE" -> "Possible spyware found"
    "SWEEP_HIT" -> "Room sweep hit"
    else -> humanizeCode(type)
}

private fun alertCategory(type: String): Pair<LogFilter, Color> = when (type) {
    "AXON_SIGNATURE", "LAW_ENFORCEMENT_SIGNATURE", "PRIORITY_NEARBY", "PRIORITY_APPROACHING",
    "LAW_VEHICLE_FOLLOWING", "DRONE_NEARBY", "ATTACK_TOOL", "BLE_SPAM",
    "EVIL_TWIN", "SKIMMER_SUSPECTED", "STALKERWARE", "SWEEP_HIT" -> LogFilter.ALERTS to DangerRed
    "IMSI_CATCHER" -> LogFilter.ALERTS to WarnAmber
    "TRACKER_FOLLOWING", "POSSIBLE_FOLLOWER" -> LogFilter.ALERTS to RadarPink
    "CAMERA_IOT_SIGNATURE", "NEW_AT_HOME" -> LogFilter.CHECKS to WarnAmber
    "EMERGENCY_VEHICLE" -> LogFilter.CHECKS to SignalBlue
    else -> LogFilter.CHECKS to ConsoleMuted
}

internal fun eventTitle(kind: String): String = when (kind) {
    "STALKERWARE_SCAN" -> "Spyware check"
    "SKIMMER_CHECK" -> "Card skimmer check"
    "ULTRASONIC_CHECK" -> "Ultrasonic beacon check"
    "CAR_SWEEP" -> "Car check"
    "CAMERA_CHECK" -> "Hidden camera check"
    "ROOM_SWEEP" -> "Room sweep"
    "MAG_SWEEP" -> "Magnetic field sweep"
    "SESSION_SAVED" -> "Scan session saved"
    "RETENTION_PURGE" -> "Old records cleaned up"
    "NEW_AT_HOME" -> "Unknown device at home"
    "FOLLOWER" -> "Co-movement pattern"
    "DRONE" -> "Drone sighting"
    "IMSI_CATCHER" -> "Unusual phone tower"
    "BLE_SPAM" -> "Bluetooth spam burst"
    "SURVEILLANCE_KIT" -> "Surveillance kit signature"
    "EVIL_TWIN" -> "Possible fake Wi-Fi network"
    "ATTACK_TOOL" -> "Hacking tool signature"
    "EMERGENCY" -> "Emergency services equipment"
    "LAW_ENCOUNTER" -> "Law-enforcement radio encounter"
    "LOCATE" -> "Position estimate updated"
    "HISTORY_LOCKED" -> "Saved history couldn't be opened — nothing is being saved"
    "HISTORY_SET_ASIDE" -> "Earlier history couldn't be opened — new history started"
    else -> humanizeCode(kind)
}

internal fun eventCategory(kind: String): Pair<LogFilter, Color> = when (kind) {
    "FOLLOWER", "DRONE", "BLE_SPAM", "SURVEILLANCE_KIT", "EVIL_TWIN",
    "ATTACK_TOOL", "LAW_ENCOUNTER" -> LogFilter.ALERTS to DangerRed
    "IMSI_CATCHER" -> LogFilter.ALERTS to WarnAmber
    "NEW_AT_HOME", "EMERGENCY", "HISTORY_LOCKED", "HISTORY_SET_ASIDE" -> LogFilter.CHECKS to WarnAmber
    "STALKERWARE_SCAN", "SKIMMER_CHECK", "ULTRASONIC_CHECK", "CAR_SWEEP", "CAMERA_CHECK", "ROOM_SWEEP", "MAG_SWEEP",
    "SESSION_SAVED", "RETENTION_PURGE", "LOCATE" -> LogFilter.SCANS to RadarCyan
    else -> LogFilter.SCANS to ConsoleMuted
}

/** Unified chronological event log merging alerts and events with calm tier filtering. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EventLogScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    KeepFromOtherApps() // spyware checks in the log name the apps they found
    val savedEvents by vm.eventsOrNull.collectAsState()
    val savedAlerts by vm.alertsOrNull.collectAsState()
    val problems by vm.historyProblems.collectAsState()
    val events = savedEvents.orEmpty()
    val alerts = savedAlerts.orEmpty()
    val read = savedEvents != null && savedAlerts != null
    val context = LocalContext.current
    var activeFilter by remember { mutableStateOf(LogFilter.ALL) }

    val timeline = remember(alerts, events) {
        buildList(alerts.size + events.size) {
            for (a in alerts) {
                val (filter, color) = alertCategory(a.type)
                add(
                    TimelineEntry(
                        key = "a-${a.rowId}",
                        timestampMs = a.timestampMs,
                        filter = filter,
                        title = alertTitle(a.type),
                        detail = a.message,
                        accent = color,
                        badge = if (filter == LogFilter.ALERTS) "Alert" else "Check",
                    ),
                )
            }
            for (e in events) {
                val (filter, color) = eventCategory(e.kind)
                add(
                    TimelineEntry(
                        key = "e-${e.rowId}",
                        timestampMs = e.timestampMs,
                        filter = filter,
                        title = eventTitle(e.kind),
                        detail = e.detail,
                        accent = color,
                        badge = when (filter) {
                            LogFilter.ALERTS -> "Alert"
                            LogFilter.CHECKS -> "Check"
                            else -> "Scan"
                        },
                    ),
                )
            }
        }.sortedByDescending { it.timestampMs }
    }

    val counts = remember(timeline) {
        timeline.groupingBy { it.filter }.eachCount()
    }
    val visible = remember(timeline, activeFilter) {
        if (activeFilter == LogFilter.ALL) timeline else timeline.filter { it.filter == activeFilter }
    }

    Column(modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("ACTIVITY / TIMELINE", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.2.sp)
                Text("Event log", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { vm.requestReport(null) }) { Text("Make report") }
                OutlinedButton(onClick = { exportJson(context, events, alerts, problems) }, enabled = read) { Text("Copy JSON") }
            }
        }

        logLimitNote(alerts.size, events.size)?.let { Text(it, fontSize = 12.sp, color = ConsoleMuted) }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LogFilter.entries.forEach { f ->
                val count = if (f == LogFilter.ALL) timeline.size else counts[f] ?: 0
                FilterChip(
                    selected = activeFilter == f,
                    onClick = { activeFilter = f },
                    label = { Text("${f.label} ($count)", fontSize = 12.sp) },
                )
            }
        }

        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(visible, key = { it.key }) { item ->
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                    border = BorderStroke(1.dp, ConsoleOutline),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            Modifier.padding(top = 5.dp).size(8.dp).background(item.accent, CircleShape),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(item.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = item.accent, modifier = Modifier.weight(1f))
                                Text(item.badge.uppercase(), fontSize = 9.sp, color = ConsoleMuted, letterSpacing = 0.8.sp, modifier = Modifier.padding(start = 6.dp))
                            }
                            Text(item.detail, fontSize = 11.5.sp, color = Color(0xFFB7C6CD))
                            Text(logTime(item.timestampMs), fontSize = 10.sp, color = ConsoleMuted)
                        }
                    }
                }
            }
            if (visible.isEmpty()) {
                item(key = "empty") {
                    Text(
                        emptyLogText(read, problems) ?: if (timeline.isEmpty()) "No alerts or checks recorded yet." else "No ${activeFilter.label.lowercase()} in this list.",
                        fontSize = 12.5.sp,
                        color = ConsoleMuted,
                        modifier = Modifier.padding(top = 18.dp),
                    )
                }
            }
        }
    }
}

private fun exportJson(
    context: Context,
    events: List<EventEntity>,
    alerts: List<AlertEntity>,
    problems: List<HistoryProblem>,
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("Copied list", logJson(events, alerts, System.currentTimeMillis(), problems))
    // Keeps the text out of the system's clipboard preview; other apps' clipboard history may still hold it.
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    val copied = runCatching { cm.setPrimaryClip(clip) }.isSuccess // a very large log can exceed what the clipboard accepts
    Toast.makeText(
        context,
        if (copied) "Copied the newest ${alerts.size} alerts and ${events.size} events as plain text. “Wipe all data” doesn't clear the clipboard."
        else "Too much to copy. Use Make report instead.",
        Toast.LENGTH_LONG,
    ).show()
}

/** Says that the list is cut, so something missing here doesn't pass for never recorded. */
internal fun logLimitNote(alerts: Int, events: Int): String? =
    listOfNotNull("$LOG_ALERTS alerts".takeIf { alerts >= LOG_ALERTS }, "$LOG_EVENTS checks and events".takeIf { events >= LOG_EVENTS })
        .takeIf { it.isNotEmpty() }?.let { "Only the newest ${it.joinToString(" and ")} are listed. A report has everything that is still saved." }

/** Why the list is empty when that doesn't mean nothing was recorded. Null when it does. */
internal fun emptyLogText(read: Boolean, problems: List<HistoryProblem>): String? = when {
    HistoryProblem.UNREADABLE in problems || HistoryProblem.LOCKED in problems -> "Saved history couldn't be read, so entries may be missing here."
    !read -> "Reading the saved log…"
    else -> null
}

/** What the copied text covers, so a gap in it doesn't pass for nothing recorded. */
internal fun logCopyNote(alerts: Int, events: Int, problems: List<HistoryProblem>): String = listOfNotNull(
    if (problems.isEmpty()) null else "Entries may be missing here: ${problems.joinToString("; ") { it.title }}.",
    logLimitNote(alerts, events) ?: if (problems.isEmpty()) "All alerts and events in the log when this was copied." else null,
    "Devices and sightings are only in a report.",
).joinToString(" ")

internal fun logJson(events: List<EventEntity>, alerts: List<AlertEntity>, nowMs: Long, problems: List<HistoryProblem> = emptyList()): String {
    fun time(ms: Long) = jsonStr(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())))
    val sb = StringBuilder("{\n  \"copiedAt\": ${time(nowMs)},\n  \"note\": ${jsonStr(logCopyNote(alerts.size, events.size, problems))},\n  \"alerts\": [\n")
    alerts.forEachIndexed { i, a ->
        sb.append("    {\"type\":${jsonStr(a.type)},\"ts\":${a.timestampMs},\"time\":${time(a.timestampMs)},\"device\":${jsonStr(a.deviceId)},\"message\":${jsonStr(a.message)},\"bearing\":${a.bearingDeg},\"confidence\":${a.confidence}}")
        sb.append(if (i < alerts.size - 1) ",\n" else "\n")
    }
    sb.append("  ],\n  \"events\": [\n")
    events.forEachIndexed { i, e ->
        sb.append("    {\"kind\":${jsonStr(e.kind)},\"ts\":${e.timestampMs},\"time\":${time(e.timestampMs)},\"device\":${jsonStr(e.deviceId)},\"detail\":${jsonStr(e.detail)},\"lat\":${e.lat},\"lon\":${e.lon}}")
        sb.append(if (i < events.size - 1) ",\n" else "\n")
    }
    return sb.append("  ]\n}").toString()
}

internal fun jsonStr(s: String?): String = if (s == null) "null" else buildString(s.length + 2) {
    append('"')
    for (c in s) when {
        c == '"' || c == '\\' -> append('\\').append(c)
        c < ' ' -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
    append('"')
}
