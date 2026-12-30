package com.rfwatch.app.ui.screens

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.scan.ClassicScanEnd
import com.rfwatch.app.scan.ClassicFound
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.SkimmerAssessment
import com.rfwatch.core.cs.SkimmerLevel
import com.rfwatch.core.cs.SkimmerScorer
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Bluetana study found half its skimmers in 3 s and 80 % within a minute. */
private const val CHECK_MS = 60_000L

/**
 * On-demand card-skimmer check for fuel pumps, ATMs and EFTPOS terminals: runs Classic Bluetooth
 * discovery (which the always-on BLE scan can't see), scores every device with [SkimmerScorer]
 * and shows the full point-by-point evidence. A match shows at once and is saved even if the check is
 * cut short; HIGH results raise a red flashing alert.
 */
@Composable
fun SkimmerScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val container = remember { (context.applicationContext as RfWatchApp).container }
    val scope = rememberCoroutineScope()
    val found = remember { mutableStateMapOf<String, ClassicFound>() }
    val rssiHistory = remember { mutableStateMapOf<String, MutableList<Int>>() }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var completed by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    KeepScreenOn(running)

    val assessed = found.values.map { it to assess(it) }.sortedByDescending { it.second.score }

    // Android can withhold devices from an app in the background, so end the check instead of carrying on deaf.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && running) { stopped = true; job?.cancel() } }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    fun start() {
        found.clear(); rssiHistory.clear(); progress = 0f; finished = false; completed = false; stopped = false; running = true
        job = scope.launch {
            val started = SystemClock.elapsedRealtime()
            var discoveryRan = false
            var locationStayedOn = true
            var end: ClassicScanEnd? = null
            try {
                coroutineScope {
                    val ticker = launch {
                        while (true) {
                            if (discovering(context)) discoveryRan = true
                            if (!locationOn(context)) locationStayedOn = false
                            progress = ((SystemClock.elapsedRealtime() - started).toFloat() / CHECK_MS).coerceAtMost(1f)
                            delay(250)
                        }
                    }
                    container.classicScanner.discover(CHECK_MS) { end = it }.collect { f ->
                        val samples = rssiHistory.getOrPut(f.address) { ArrayList() }
                        samples.add(f.rssi)
                        val prev = found[f.address]
                        found[f.address] = f.copy(rssi = medianRssi(samples), name = f.name ?: prev?.name, deviceClass = f.deviceClass ?: prev?.deviceClass)
                    }
                    ticker.cancel()
                }
                completed = end == ClassicScanEnd.COMPLETED && discoveryRan && bluetoothOn(context) && locationStayedOn
            } finally {
                // Also when stopped or left early: a match must not be lost. Without one, a cut-short check says nothing.
                progress = 1f; finished = true
                val results = found.values.map(::assess)
                if (completed || results.any { it.level != SkimmerLevel.LOW }) withContext(NonCancellable) {
                    val saved = com.rfwatch.app.ui.historyOrNull { container.repository.logSkimmerCheck(results, found.size) }
                    if (saved == null) android.widget.Toast.makeText(context, "Result not saved to the event log. Check that the phone has free storage.", android.widget.Toast.LENGTH_LONG).show()
                }
                running = false
            }
        }
    }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("SKIMMER CHECK", fontSize = 10.sp, color = DangerRed, letterSpacing = 1.2.sp)
            Text("Fuel pump · ATM · EFTPOS", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "A skimmer is a hidden reader that copies your card. Some send the copies out over Bluetooth, and this looks for the " +
                    "Bluetooth parts they are known to use. It can't find a skimmer that has no Bluetooth or is switched off, so do the checks by hand too.",
                fontSize = 12.sp, color = ConsoleMuted,
            )
        }
        item {
            if (running) OutlinedButton(onClick = { stopped = true; job?.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Stop") }
            else Button(onClick = ::start, modifier = Modifier.fillMaxWidth()) { Text(if (finished) "Check again (1 minute)" else "Start check (1 minute)") }
            if (running) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Text("Listening… stay right next to the terminal and keep this screen open. ${found.size} device${if (found.size == 1) "" else "s"} heard so far.", fontSize = 12.sp, color = ConsoleMuted)
            }
        }
        val high = assessed.count { it.second.level == SkimmerLevel.HIGH }
        val medium = assessed.count { it.second.level == SkimmerLevel.MEDIUM }
        if (finished || high + medium > 0) {
            item {
                val verdict = skimmerVerdict(found.size, high, medium, completed, stopped)
                Text(verdict.text, fontSize = 14.sp, color = verdict.tone.color())
            }
        }
        if (high + medium > 0) item {
            StepCard(
                "Is it in this terminal?",
                listOf(
                    "Walk 20 or 30 steps away and check again. If it's still there and just as strong, it is probably in your car, your bag or moving with you.",
                    "Check at the next pump or machine. A device inside this one should be strongest right here.",
                    "Don't open or take apart anything. Show staff this screen. The result is saved in the event log.",
                ),
            )
        }
        items(assessed, key = { it.first.address }) { (f, a) -> SkimmerRow(f, a, rssiHistory[f.address]?.size ?: 1) }
        item {
            StepCard(
                "Check by hand (finds skimmers with no Bluetooth too)",
                listOf(
                    "Pull and wiggle the card slot and keypad. Don't use it if anything is loose, crooked, scratched or sticky.",
                    "Compare it with the pump or machine next to it. Both should look the same.",
                    "On a fuel pump, the panel should be shut and any security seal unbroken. A seal that says VOID has been opened.",
                    "Tap your card or phone if you can. Fewer skimmers can copy a tap or a chip than a swipe.",
                    "Cover the keypad with your hand when you type your PIN.",
                    "Used a terminal that worries you? Call your bank now, then tell the police.",
                ),
            )
        }
    }
}

private fun assess(f: ClassicFound): SkimmerAssessment = SkimmerScorer.score(
    f.address, f.name, f.deviceClass, f.rssi,
    classicOnly = f.type == BluetoothDevice.DEVICE_TYPE_CLASSIC, bleOnly = f.type == BluetoothDevice.DEVICE_TYPE_LE, paired = f.paired,
)

/** The screen timing out would end a check that is running. */
@Composable
internal fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
internal fun StepCard(title: String, steps: List<String>) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = ConsolePanel), border = BorderStroke(1.dp, ConsoleOutline)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            steps.forEach { Text("• $it", fontSize = 12.sp, color = ConsoleMuted) }
        }
    }
}

/** With Location off, Android can withhold the devices it discovers without giving an error. */
private fun locationOn(context: Context): Boolean =
    androidx.core.location.LocationManagerCompat.isLocationEnabled(context.getSystemService(android.location.LocationManager::class.java))

private fun bluetoothOn(context: Context): Boolean =
    runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)

@SuppressLint("MissingPermission") // without BLUETOOTH_SCAN this throws, which means discovery isn't running
private fun discovering(context: Context): Boolean =
    runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isDiscovering == true }.getOrDefault(false)

private fun medianRssi(samples: List<Int>): Int {
    val sorted = samples.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else Math.round((sorted[mid - 1] + sorted[mid]) / 2.0).toInt()
}

@Composable
private fun SkimmerRow(f: ClassicFound, a: SkimmerAssessment, sightingCount: Int) {
    val color = when (a.level) { SkimmerLevel.HIGH -> DangerRed; SkimmerLevel.MEDIUM -> WarnAmber; SkimmerLevel.LOW -> ConsoleMuted }
    var expanded by remember(f.address) { mutableStateOf(a.level == SkimmerLevel.HIGH) }
    Card(colors = CardDefaults.cardColors(containerColor = ConsolePanel), border = BorderStroke(1.dp, color.copy(alpha = 0.6f))) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (a.level) { SkimmerLevel.HIGH -> "Strong match"; SkimmerLevel.MEDIUM -> "Look closer"; SkimmerLevel.LOW -> "Not skimmer-like" } + " · ${a.score}/100", color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                )
                Text(if (sightingCount > 1) "${f.rssi} dBm (median of $sightingCount)" else "${f.rssi} dBm", fontSize = 12.sp, color = ConsoleMuted)
            }
            Text(f.name ?: "(no name)", fontSize = 14.sp)
            Text(
                "${f.address} · ${a.vendor ?: "address not in IEEE registry"} · " +
                    "class ${f.deviceClass?.let { "0x%06X".format(it) } ?: "unknown"} · " +
                    when (f.type) {
                        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "Classic"
                        BluetoothDevice.DEVICE_TYPE_DUAL -> "Dual-mode"
                        BluetoothDevice.DEVICE_TYPE_LE -> "BLE"
                        else -> "type unknown"
                    },
                fontSize = 11.sp, color = ConsoleMuted,
            )
            (if (expanded) a.reasons else a.reasons.take(2)).forEach { Text(it, fontSize = 11.sp, color = if (it.startsWith("-")) OkGreen else Color.Unspecified) }
            if (a.reasons.size > 2) androidx.compose.material3.TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Hide details" else "Show all ${a.reasons.size} reasons", fontSize = 12.sp)
            }
        }
    }
}
