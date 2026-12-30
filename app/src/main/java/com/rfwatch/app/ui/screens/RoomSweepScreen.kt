package com.rfwatch.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.repo.CheckKinds
import com.rfwatch.app.repo.RoomSave
import com.rfwatch.app.repo.RoomSweepState
import com.rfwatch.app.repo.screenIsOn
import com.rfwatch.app.ui.DeviceDest
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.screens.spyware.KeepFromOtherApps
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.RoomGrade
import com.rfwatch.core.cs.RoomSignal
import com.rfwatch.core.cs.RoomSweepRecorder
import com.rfwatch.core.model.Band
import java.text.DateFormat
import java.util.Date

/**
 * Guided 2-minute sweep of one room for camera-like Bluetooth and Wi-Fi signals. Only signals heard between start and end
 * count. Radio signals can't confirm a camera, and a silent one can't be heard, so the result is never an all-clear.
 */
@Composable
fun RoomSweepScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    KeepFromOtherApps()
    val context = LocalContext.current
    val session = remember { (context.applicationContext as RfWatchApp).container.repository.roomSweep }
    val state by session.state.collectAsState()
    val earlier by vm.room.collectAsState()
    val devices by vm.devices.collectAsState()
    val checks by vm.latestChecks.collectAsState()
    val running = state as? RoomSweepState.Running
    val done = state as? RoomSweepState.Done
    KeepScreenOn(running != null)
    val mine = remember(devices) { devices.filter { it.isOwnDevice || it.isAllowlisted }.mapTo(HashSet()) { it.id } }
    val (own, shown) = remember(done, mine) { done?.result?.signals.orEmpty().partition { it.id in mine } }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "top") {
            Text("CHECK A PLACE", fontSize = 10.sp, color = WarnAmber, letterSpacing = 1.3.sp)
            Text("Room sweep", Modifier.semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Walk round the room for 2 minutes while the phone listens for Bluetooth and Wi-Fi signals that look like a camera's. " +
                    "Monitoring must be on, and keep the screen on. Switch off any camera you brought yourself, or mark it as yours afterwards.",
                fontSize = 12.sp, color = ConsoleMuted,
            )
        }
        item(key = "run") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (running == null) {
                    Button(onClick = { session.start(screenIsOn(context)) }) { Text(if (done == null) "Start 2-minute sweep" else "Sweep again") }
                } else {
                    val left = ((RoomSweepRecorder.PLANNED_MS - running.elapsedMs).coerceAtLeast(0) + 999) / 1000
                    LinearProgressIndicator(progress = { (running.elapsedMs.toFloat() / RoomSweepRecorder.PLANNED_MS).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text(roomStep(running.elapsedMs), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 15.sp)
                    Text("$left s left · ${running.heard} signals heard · ${running.wifiScans} Wi-Fi list${if (running.wifiScans == 1) "" else "s"}", fontSize = 12.sp, color = ConsoleMuted)
                    running.problem?.let { Text("$it.", fontSize = 13.sp, color = WarnAmber) }
                    OutlinedButton(onClick = session::stopEarly) { Text("Stop now") }
                }
            }
        }
        if (done != null) {
            val r = done.result
            val verdict = roomVerdict(r, shown, own.size)
            item(key = "result") {
                PlacePanel("Result, ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.finishedAtMs))}", verdict.tone.color().copy(alpha = 0.6f)) {
                    Text(verdict.text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 15.sp, color = verdict.tone.color())
                    Text("Bluetooth: ${if (r.bleChecked) "checked" else "not fully checked"}, ${r.bleHeard} heard", fontSize = 12.sp, color = if (r.bleChecked) ConsoleText else WarnAmber)
                    Text("Wi-Fi: ${if (r.wifiChecked) "checked" else "not fully checked"}, ${r.wifiHeard} networks in ${r.wifiScans} list${if (r.wifiScans == 1) "" else "s"}", fontSize = 12.sp, color = if (r.wifiChecked) ConsoleText else WarnAmber)
                    Text(
                        when (done.save) {
                            RoomSave.SAVED -> "Saved to the event log."
                            RoomSave.FAILED -> "Not saved: check that the phone has free storage. Take a screenshot if you need this result."
                            RoomSave.NONE -> if (r.complete || shown.any { it.grade != RoomGrade.LOW }) "Saving…" else "Not saved, because the sweep wasn't finished."
                        },
                        fontSize = 12.sp, color = if (done.save == RoomSave.FAILED) WarnAmber else ConsoleMuted,
                    )
                }
            }
            section("Looks like a camera", shown.filter { it.grade == RoomGrade.CAMERA }, vm)
            section("Worth checking", shown.filter { it.grade == RoomGrade.CHECK }, vm)
            section("Probably something else", shown.filter { it.grade == RoomGrade.LOW }, vm)
            section("Marked as yours or trusted, not counted", own, vm, mine = true)
            if (shown.any { it.grade != RoomGrade.LOW }) item(key = "advice") { FoundCameraAdvice() }
        } else if (running == null) {
            checks[CheckKinds.ROOM]?.let { e ->
                item(key = "last") {
                    PlacePanel("Last saved sweep, ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(e.timestampMs))}") {
                        Text(e.detail, fontSize = 12.sp, color = ConsoleMuted)
                    }
                }
            }
            if (earlier.isNotEmpty()) item(key = "earlier") {
                val names = earlier.distinctBy { it.key }
                PlacePanel("Heard by monitoring in the last 2 minutes") {
                    Text("These may be from before you came in. Start a sweep to check this room.", fontSize = 12.sp, color = WarnAmber)
                    names.take(8).forEach { f -> Text("• ${f.detail} · ${f.rssi} dBm", fontSize = 12.sp, color = ConsoleMuted) }
                    if (names.size > 8) Text("and ${names.size - 8} more", fontSize = 12.sp, color = ConsoleMuted)
                }
            }
        }
        item(key = "limits") {
            PlacePanel("What this can't find") {
                listOf(
                    "A camera already connected to the place's Wi-Fi. Android only shows apps the networks around you, not what is connected to them.",
                    "A camera that records to a memory card, uses a cable or a SIM card, or is switched off.",
                    "Which room a signal is in. Walls let signals through, so a neighbour's doorbell camera can show up.",
                ).forEach { Text("• $it", fontSize = 12.sp, color = ConsoleMuted) }
                Text("So also look with your own eyes and use the hidden camera finder.", fontSize = 12.sp)
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(title: String, signals: List<RoomSignal>, vm: RfWatchViewModel, mine: Boolean = false) {
    if (signals.isEmpty()) return
    item(key = "h-$title") { Text("$title (${signals.size})", Modifier.padding(top = 6.dp).semantics { heading() }, fontSize = 13.sp, color = ConsoleMuted) }
    items(signals, key = { it.id }) { SignalCard(it, vm, mine) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignalCard(s: RoomSignal, vm: RfWatchViewModel, mine: Boolean) {
    val color = when {
        s.grade == RoomGrade.CAMERA && s.close -> DangerRed
        s.grade == RoomGrade.LOW -> ConsoleOutline
        else -> WarnAmber
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = ConsolePanel), border = BorderStroke(1.dp, color.copy(alpha = 0.6f))) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(s.name ?: "No name", fontSize = 15.sp)
            Text(s.why, fontSize = 12.sp, color = ConsoleMuted)
            Text(if (s.close) "Strong enough to be in this room" else "Faint: maybe another room or next door", fontSize = 12.sp, color = if (s.close) WarnAmber else ConsoleMuted)
            Text("${if (s.band == Band.WIFI) "Wi-Fi" else "Bluetooth"} · ${s.id} · strongest ${s.peakRssi} dBm${s.match?.let { " · $it" }.orEmpty()}", fontSize = 11.sp, color = ConsoleMuted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Hotter / colder is what works inside one room; a position on the map needs 100 m or more of walking.
                Button(onClick = { vm.openDevice(s.id, DeviceDest.HUNT) }) { Text("Hunt") }
                if (mine) OutlinedButton(onClick = { vm.setDeviceFlags(s.id, own = false, trusted = false) }) { Text("Not mine") }
                else OutlinedButton(onClick = { vm.setDeviceFlags(s.id, own = true) }) { Text("It's mine") }
            }
        }
    }
}
