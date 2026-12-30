package com.rfwatch.app.ui.screens

import android.content.pm.ActivityInfo
import android.location.LocationManager
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.repo.CheckKinds
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.CarConcern
import com.rfwatch.core.cs.CarStop
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** A tag away from its owner sends about every 2 s, so this gives a handful of readings at each place. */
private const val CAR_STOP_MS = 15_000L

private enum class CarPhase { IDLE, WALKING, LISTENING }

/**
 * Guided "check your car" sweep: the person stops at set places round and in the car while RFWatch records how
 * strong every device is at each. Item trackers, GPS units and strong unidentified signals that aren't marked as
 * theirs are listed with where they were strongest, the evidence and a Hunt shortcut.
 */
@Composable
fun CarSweepScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier, onHunt: (String) -> Unit) {
    val location = LocalContext.current.getSystemService(LocationManager::class.java)
    val appContext = LocalContext.current.applicationContext
    val restarts = remember { (appContext as RfWatchApp).container.bleScanner.stallRestarts }
    val haptics = LocalHapticFeedback.current
    val devices by vm.devices.collectAsState()
    val events by vm.events.collectAsState()
    val followers by vm.followers.collectAsState()
    val latestDevices by rememberUpdatedState(devices)
    val latestEvents by rememberUpdatedState(events)

    var phase by remember { mutableStateOf(CarPhase.IDLE) }
    var stop by remember { mutableStateOf(CarStop.AWAY) }
    var run by remember { mutableIntStateOf(0) }
    var progress by remember { mutableFloatStateOf(0f) }
    var finish by remember { mutableStateOf(false) }
    var leftDuringStop by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<CarSweepResult?>(null) }
    // Coming back from Hunt: only while its saved line is still there, so "Wipe all data" removes it here too.
    val kept = remember(events) { CarSweepKeeper.get(System.currentTimeMillis())?.takeIf { k -> events.any { it.detail == k.log } } }

    var problem by remember { mutableStateOf(false) }
    var quietHere by remember { mutableStateOf(false) }
    var unfinished by remember { mutableStateOf(false) }

    val activity = LocalContext.current.findActivity()
    DisposableEffect(phase != CarPhase.IDLE) {
        // Held low by a wheel the phone would turn its screen, and that starts the screen afresh and loses the sweep.
        val before = activity?.requestedOrientation
        if (phase != CarPhase.IDLE) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose { if (before != null) activity.requestedOrientation = before }
    }
    val view = LocalView.current
    DisposableEffect(phase != CarPhase.IDLE) {
        val before = view.keepScreenOn
        if (phase != CarPhase.IDLE) view.keepScreenOn = true
        onDispose { view.keepScreenOn = before }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && phase == CarPhase.LISTENING) leftDuringStop = true }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    fun next() {
        val following = CarStop.entries.getOrNull(stop.ordinal + 1)
        if (following == null) finish = true else { stop = following; phase = CarPhase.WALKING }
        progress = 0f; quietHere = false
    }

    LaunchedEffect(run) {
        if (run == 0) return@LaunchedEffect
        val start = System.currentTimeMillis()
        val startElapsed = SystemClock.elapsedRealtime() // changing the phone's clock must not stretch or cut a stop
        val recorder = CarSweepRecorder(start)
        var scanOk = true
        coroutineScope {
            val job = launch { vm.contacts.collect { recorder.add(it.values, stop.takeIf { phase == CarPhase.LISTENING }) } }
            var listeningSince: Long? = null
            var restartsBefore = 0
            while (!finish) {
                val now = SystemClock.elapsedRealtime()
                val hearing = carSweepHearing(vm.bleScanState.value, LocationManagerCompat.isLocationEnabled(location))
                problem = !hearing
                if (phase == CarPhase.LISTENING) {
                    // When a stalled scan had to be started again, the time before that wasn't listened to: begin this place again.
                    if (restarts.value != restartsBefore) listeningSince = null
                    val since = listeningSince ?: now.also {
                        listeningSince = it
                        restartsBefore = restarts.value
                        recorder.startStop(System.currentTimeMillis())
                    }
                    if (!hearing) scanOk = false
                    progress = ((now - since).toFloat() / CAR_STOP_MS).coerceAtMost(1f)
                    if (now - since >= CAR_STOP_MS) {
                        val heardAny = recorder.endStop(stop)
                        listeningSince = null
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        // The first place is only to compare with, and it is meant to be a quiet one.
                        if (heardAny || stop == CarStop.AWAY) next() else { quietHere = true; phase = CarPhase.WALKING; progress = 0f }
                    }
                } else {
                    listeningSince = null
                }
                // Signals are matched to the sweep by clock time, so after a change some no longer count.
                if (clockMoved(System.currentTimeMillis() - start, now - startElapsed)) scanOk = false
                delay(200)
            }
            job.cancel()
        }
        phase = CarPhase.IDLE
        val r = recorder.result(latestDevices.associateBy { it.id }, latestEvents, scanOk && !leftDuringStop, System.currentTimeMillis())
        // Ended before any place on the car was done: nothing was checked, but what was found still counts. Quiet places get their own words.
        unfinished = r.items.isEmpty() && (recorder.done + recorder.quiet).none { it != CarStop.AWAY }
        if (!unfinished) {
            result = r
            CarSweepKeeper.put(r)
            r.log?.let { vm.logCheck(CheckKinds.CAR, it) }
        }
    }

    // Pressing Back or opening Hunt mid-sweep ends it without a result, so nothing half-done is shown or saved.
    val shown = (result ?: kept)?.takeIf { phase == CarPhase.IDLE }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("VEHICLE CHECK", fontSize = 10.sp, color = WarnAmber, letterSpacing = 1.2.sp)
            Text("Check your car for trackers", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "RF Watch takes you to ${CarStop.entries.size} places on and around the car and listens for 15 seconds at each. " +
                    "Park away from other cars, homes and people if you can: their trackers and phones show up too. " +
                    "Mark your own things as Mine in Devices so they don't show here.",
                fontSize = 12.sp, color = ConsoleMuted,
            )
        }
        item {
            if (phase == CarPhase.IDLE) {
                Button(onClick = {
                    result = null; CarSweepKeeper.put(null)
                    finish = false; leftDuringStop = false; unfinished = false; problem = false; quietHere = false; progress = 0f; stop = CarStop.AWAY; phase = CarPhase.WALKING; run++
                }) { Text(if (shown == null) "Start car sweep · about 3 minutes" else "Sweep again") }
            } else {
                StopCard(
                    stop, phase, progress, problem, quietHere,
                    onHere = { quietHere = false; phase = CarPhase.LISTENING }, onSkip = { next() },
                    onStop = { finish = true },
                )
            }
        }
        if (unfinished && phase == CarPhase.IDLE) {
            item { Text("Sweep not finished: no place on the car was checked, so there is no result.", fontSize = 14.sp, color = WarnAmber) }
        }
        if (shown != null) {
            item {
                Text(
                    "Result · ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(shown.atMs))}",
                    fontSize = 12.sp, color = ConsoleMuted, modifier = Modifier.semantics { heading() },
                )
                Text(shown.verdict.text, fontSize = 14.sp, color = shown.verdict.tone.color(), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (shown.leftOut.isNotEmpty()) {
                    Text(
                        "Left out because they are marked as yours or trusted: ${shown.leftOut.joinToString()}. If you didn't mark one of these yourself, check it in Devices.",
                        fontSize = 12.sp, color = ConsoleMuted, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            if (shown.items.isNotEmpty()) item { FoundCard() }
            items(shown.items, key = { it.id }) { item ->
                val marked = devices.any { it.id == item.id && it.isOwnDevice }
                val f = followers[item.id]
                ItemCard(
                    item, marked,
                    travelling = f?.let { "Also flagged as travelling with you: ${it.distinctLocations} places, ${"%.1f".format(it.maxSeparationM / 1000)} km apart" },
                    onHunt = { onHunt(item.id) }, onMine = { vm.setDeviceFlags(item.id, own = true) },
                )
            }
        }
        item { LimitsCard() }
        item { PlacesCard() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StopCard(stop: CarStop, phase: CarPhase, progress: Float, problem: Boolean, quietHere: Boolean, onHere: () -> Unit, onSkip: () -> Unit, onStop: () -> Unit) {
    InfoCard {
        Text("Place ${stop.ordinal + 1} of ${CarStop.entries.size}", fontSize = 12.sp, color = ConsoleMuted)
        Text(stop.label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(stop.hint, fontSize = 13.sp)
        if (problem) {
            Text(
                "Not listening: Bluetooth, Location or monitoring is off. Turn it on, then finish and start again.",
                fontSize = 13.sp, color = WarnAmber, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        if (quietHere && !problem) {
            Text(
                "No Bluetooth at all was heard here, so this place doesn't count as checked yet. Check it again. If it stays quiet, skip it and go on.",
                fontSize = 13.sp, color = WarnAmber, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (phase == CarPhase.LISTENING) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            Text("Listening. Keep the phone here. It buzzes when this place is done.", fontSize = 12.sp, color = ConsoleMuted)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (phase == CarPhase.WALKING) Button(onClick = onHere) { Text(if (quietHere) "Check again" else "I'm there") }
            OutlinedButton(onClick = onSkip) { Text("Skip this place") }
            TextButton(onClick = onStop) { Text("Finish now") }
        }
    }
}

/** What to do with a find, before the person touches anything. */
@Composable
private fun FoundCard() {
    InfoCard(WarnAmber) {
        Text("Before you touch anything", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        listOf(
            "A signal here isn't proof that someone is tracking you. It can come from a nearby car, your own things or the car itself.",
            "Removing a tracker or taking out its battery can tell the person who put it there. If they could be dangerous, talk to a support service or the police first, from a phone they can't check.",
            "If it's safe, photograph it where it is and note the time and place before you move it.",
        ).forEach { Text("• $it", fontSize = 12.sp) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemCard(item: CarSweepItem, marked: Boolean, travelling: String?, onHunt: () -> Unit, onMine: () -> Unit) {
    val color = if (item.concern.red) DangerRed else WarnAmber
    val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    InfoCard(color) {
        Text(item.concern.label.uppercase(), color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(item.name, fontSize = 15.sp)
        if (item.about.isNotBlank()) Text(item.about, fontSize = 12.sp)
        Text(
            when (item.concern) {
                CarConcern.TRACKER -> "A tag like an AirTag, SmartTag or Tile. If it isn't yours or a passenger's, look for it."
                CarConcern.GPS -> "Looks like a vehicle GPS unit. An insurer, lender, dealer or employer may have fitted it. If you don't know about one, have it checked."
                CarConcern.TRACKER_OWNER_NEAR ->
                    "It says its owner's phone is close by. That is normal for your own or a passer-by's tag, phone or earphones. A tag hidden by someone " +
                        "who is close by now looks the same, so sweep again somewhere else, at least 30 minutes after leaving them."
                CarConcern.UNKNOWN_STRONG -> "RF Watch can't be sure what it is, and it was very close. Often a phone, a watch, a dashcam or part of the car."
            },
            fontSize = 12.sp,
        )
        item.shape?.let { Text(it.words(), fontSize = 13.sp, fontWeight = FontWeight.Medium) }
        item.earlierSweepMs?.let { Text("Also listed in your car sweep on ${fmt.format(Date(it))}.", fontSize = 12.sp, color = WarnAmber) }
        travelling?.let { Text(it, fontSize = 12.sp, color = DangerRed) }
        Text(
            "${if (item.band == com.rfwatch.core.model.Band.BLE) "Bluetooth" else "Wi-Fi"} · ${item.id} · strongest ${item.maxRssi} dBm · ${item.hits} readings",
            fontSize = 11.sp, color = ConsoleMuted,
        )
        item.firstSeenMs?.let { Text("First heard ${fmt.format(Date(it))} · heard ${item.timesHeard}× in total", fontSize = 11.sp, color = ConsoleMuted) }
        item.radioDetails?.let { Text(it, fontSize = 10.sp, color = ConsoleMuted, maxLines = 4) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            Button(onClick = onHunt) { Text("Hunt this one") }
            if (marked) Text("Marked as yours. Later sweeps leave it out.", fontSize = 12.sp, color = ConsoleMuted)
            else OutlinedButton(onClick = onMine) { Text("It's mine") }
        }
    }
}

@Composable
private fun LimitsCard() {
    InfoCard {
        Text("What this can't tell you", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        listOf(
            "Many GPS trackers use only the mobile network, or sleep until the car moves. This phone can't hear those. Look for them by hand, or ask a mechanic.",
            "Tags change their address: about every 15 minutes near their owner and about once a day away from them. So a tag from an earlier sweep can look new.",
            "It can't tell your car from one parked right beside it. If something is strong, move the car and sweep again.",
            "The car maker's own app can show where a connected car is. Check who has access to that account.",
        ).forEach { Text("• $it", fontSize = 12.sp, color = ConsoleMuted) }
    }
}

@Composable
private fun PlacesCard() {
    InfoCard {
        Text("Where trackers are usually hidden", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        listOf(
            "OBD-II port under the dash (plug-in GPS trackers)",
            "Inside bumpers and behind number plates; wheel arches and behind mud flaps",
            "Magnetic boxes on the chassis rails, tow bar or behind the fuel tank",
            "Under seats, seat pockets, glovebox, centre console, sun visors",
            "Boot: spare-wheel well, side panels, under the boot liner",
            "Item trackers (AirTag etc.) sewn into or taped under seat fabric or inside bags/coats",
        ).forEach { Text("• $it", fontSize = 12.sp, color = ConsoleMuted) }
    }
}

@Composable
private fun InfoCard(accent: Color = ConsoleOutline, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = ConsolePanel), border = BorderStroke(1.dp, if (accent == ConsoleOutline) accent else accent.copy(alpha = 0.6f))) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}
