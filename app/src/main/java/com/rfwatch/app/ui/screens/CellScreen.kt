package com.rfwatch.app.ui.screens

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.screens.spyware.FoldBar
import com.rfwatch.app.ui.screens.spyware.RowCard
import com.rfwatch.app.ui.screens.spyware.SpywareWords
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.core.cs.cell.CellBand
import com.rfwatch.core.cs.cell.CellHandover
import com.rfwatch.core.cs.cell.CellHistoryEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Fake tower check: the result in plain words, what to do, the reasons, and what an ordinary app can't see.
 * Tower numbers and signal history are folded away below.
 */
@Composable
fun CellScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    val assessment by vm.cell.collectAsState()
    val history by vm.cellHistory.collectAsState()
    val handovers by vm.cellHandovers.collectAsState()
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val monitoring by MonitorService.running.collectAsState()
    val nowMs = rememberTickingNow()
    var how by rememberSaveable { mutableStateOf(false) }
    val a = assessment
    val live = a != null && readingIsLive(a.updatedAtMs, nowMs, monitoring)
    val result = cellResult(a, live)

    LazyColumn(
        modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text("OUT & ABOUT", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.3.sp)
            Text("Fake phone tower check", Modifier.semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }

        item {
            OutsideCard {
                Text(result.title, Modifier.semantics { heading() }, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = result.tone.color())
                Text(result.meaning, fontSize = 13.sp, color = ConsoleText)
                if (live && a != null && a.learning) {
                    LinearProgressIndicator(
                        progress = { (a.scanCount.toFloat() / a.learningScans.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        color = RadarCyan, trackColor = ConsoleOutline, modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (a != null && a.updatedAtMs > 0L) {
                    Text("${if (live) "Checked" else "Last checked"} ${timeFmt.format(Date(a.updatedAtMs))}", fontSize = 11.5.sp, color = ConsoleMuted)
                }
            }
        }

        if (a != null && a.findings.isNotEmpty()) {
            item {
                OutsideCard {
                    Text(if (live) "What was seen" else "What was seen in the last reading", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    a.findings.forEach { f ->
                        Text(cellFindingTitle(f.type), fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
                        Text(f.detail, fontSize = 12.sp, color = ConsoleMuted)
                    }
                }
            }
        }

        if (result.tone == VerdictTone.WARN) {
            item {
                OutsideCard {
                    Text("What to do", Modifier.semantics { heading() }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Bullet("Turn off 2G (see below). That stops the kind of fake tower this check looks for.")
                    Bullet("Until this clears, don't use normal calls or texts for anything private. Use an app with end-to-end encryption, such as Signal.")
                    Bullet("Move a few streets away. If the phone goes back to 4G or 5G, the cause is something local.")
                    Bullet("If it keeps happening in one place, ask your phone company about faults there.")
                    a?.let { cellSavedNote(it, live) }?.let { Bullet(it) }
                }
            }
        }

        item { TwoGCard() }

        item {
            RowCard(listOf({ FoldBar(SpywareWords.HOW, how, "What this can't check, and the tower readings.") { how = !how } }))
        }
        if (!how) return@LazyColumn

        item {
            Text(
                "Watches which phone towers your phone uses and points out changes that don't fit. It can't confirm a fake tower.",
                fontSize = 12.sp, color = ConsoleMuted, modifier = Modifier.padding(top = 4.dp),
            )
        }

        item {
            OutsideCard {
                Text("What this can't check", Modifier.semantics { heading() }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Bullet("Fake towers on 4G or 5G. To an app they look like real ones.")
                Bullet("Whether calls and texts are encrypted, hidden texts, or anyone asking for your SIM's identity. Android doesn't show apps that.")
                Bullet("Fake towers that hold your phone for less than about 3 minutes, or only while you are on a call or travelling.")
                Bullet("Your second SIM. With two SIMs, only one of them is fully checked.")
                Bullet("Tracking by your phone company, or an app on this phone. For that, use the spyware check.")
                if (Build.VERSION.SDK_INT >= 36) Text(
                    "Android 16 can warn about some of this itself on phones with a new enough modem. In Settings, search for “Mobile network security” " +
                        "and turn on its notifications: they start switched off. If nothing comes up, this phone doesn't have it.",
                    fontSize = 12.5.sp, color = ConsoleText, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        if (a == null) return@LazyColumn
        item { Text("Tower details", Modifier.padding(top = 4.dp).semantics { heading() }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }

        a.serving?.let { s ->
            item {
                OutsideCard {
                    Text("TOWER IN USE", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                    Text(
                        "${s.radio.name} · network ${s.mcc ?: "?"}-${s.mnc?.toString()?.padStart(2, '0') ?: "?"} · ${if (s.hasValidSignal()) "${s.signalDbm} dBm" else "signal unknown"}",
                        fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    )
                    CellBand.describe(s.radio, s.channel)?.let { Text("Band: $it", fontSize = 11.5.sp, fontFamily = HuntMono, color = ConsoleText) }
                    Text(
                        "Cell ID: ${s.cellId ?: "—"} · Area: ${s.areaCode ?: "—"} · PCI: ${s.pci ?: "—"} · Ch: ${s.channel ?: "—"}",
                        fontSize = 11.5.sp, color = ConsoleMuted,
                    )
                    Text("With two SIMs, this follows one of them.", fontSize = 11.5.sp, color = ConsoleMuted)
                }
            }
        }

        item { CellSignalSparklineCard(history) }

        item { CellHandoversCard(handovers, timeFmt) }

        item { Text("Other towers heard (${a.neighbors.size})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
        if (a.neighbors.isEmpty()) {
            item { Text("The phone listed no other towers this time. Common indoors and on some networks.", fontSize = 11.5.sp, color = ConsoleMuted) }
        } else {
            items(a.neighbors) { n ->
                OutsideCard {
                    Text("${n.radio.name} · PCI ${n.pci ?: "—"} · Ch ${n.channel ?: "—"} · ${if (n.hasValidSignal()) "${n.signalDbm} dBm" else "?"}", fontSize = 12.sp)
                    Text("Cell ID: ${n.cellId ?: "—"} · Area: ${n.areaCode ?: "—"}", fontSize = 11.sp, color = ConsoleMuted)
                }
            }
        }
    }
}

@Composable
internal fun OutsideCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content) }
}

@Composable
internal fun Bullet(text: String) = Text("• $text", fontSize = 12.5.sp, color = ConsoleText)

@Composable
private fun TwoGCard() {
    val context = LocalContext.current
    OutsideCard {
        Text("Turn off 2G", Modifier.semantics { heading() }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "2G is old and weakly protected, and many fake towers push phones onto it. Without 2G you may lose signal where nothing newer " +
                "exists, some of it abroad. Android can still use 2G for emergency calls.",
            fontSize = 12.5.sp, color = ConsoleText,
        )
        Text(turnOff2gSteps(Build.VERSION.SDK_INT), fontSize = 12.5.sp, color = ConsoleText)
        if (Build.VERSION.SDK_INT >= 31) {
            OutlinedButton(onClick = {
                for (action in listOf(Settings.ACTION_NETWORK_OPERATOR_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS)) {
                    if (runCatching { context.startActivity(Intent(action)) }.isSuccess) break
                }
            }) { Text("Open mobile network settings") }
        }
    }
}

@Composable
private fun CellSignalSparklineCard(history: List<CellHistoryEntry>) {
    val samples = history.filter { it.signalDbm in -140..-25 }.takeLast(60)
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("SIGNAL HISTORY", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                Text(
                    "${samples.size}/60 readings",
                    fontSize = 10.5.sp,
                    fontFamily = HuntMono,
                    color = ConsoleMuted,
                )
            }

            if (samples.size < 2) {
                Text(
                    "Not enough readings yet.",
                    fontSize = 11.5.sp,
                    color = ConsoleMuted,
                )
            } else {
                val minDbm = samples.minOf { it.signalDbm }
                val maxDbm = samples.maxOf { it.signalDbm }
                val latestDbm = samples.last().signalDbm
                val pad = if (maxDbm == minDbm) 3 else 2
                val yMin = (minDbm - pad).toFloat()
                val yMax = (maxDbm + pad).toFloat()

                Canvas(
                    Modifier
                        .semantics { contentDescription = "Signal strength over the last ${samples.size} readings, from $minDbm to $maxDbm dBm, now $latestDbm" }
                        .fillMaxWidth()
                        .height(74.dp),
                ) {
                    val w = size.width
                    val h = size.height
                    val span = (yMax - yMin).coerceAtLeast(1f)
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)

                    // Top and bottom guide lines
                    drawLine(
                        color = ConsoleOutline.copy(alpha = 0.8f),
                        start = Offset(0f, 4.dp.toPx()),
                        end = Offset(w, 4.dp.toPx()),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dash,
                    )
                    drawLine(
                        color = ConsoleOutline.copy(alpha = 0.8f),
                        start = Offset(0f, h - 4.dp.toPx()),
                        end = Offset(w, h - 4.dp.toPx()),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dash,
                    )

                    val innerTop = 6.dp.toPx()
                    val innerH = (h - 12.dp.toPx()).coerceAtLeast(1f)
                    val stepX = w / (samples.size - 1).coerceAtLeast(1).toFloat()

                    val points = samples.mapIndexed { idx, entry ->
                        val norm = ((entry.signalDbm - yMin) / span).coerceIn(0f, 1f)
                        Offset(idx * stepX, innerTop + (1f - norm) * innerH)
                    }

                    val linePath = Path().apply {
                        points.forEachIndexed { idx, pt ->
                            if (idx == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y)
                        }
                    }
                    val fillPath = Path().apply {
                        addPath(linePath)
                        lineTo(points.last().x, h)
                        lineTo(points.first().x, h)
                        close()
                    }
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(RadarCyan.copy(alpha = 0.25f), Color.Transparent),
                        ),
                    )
                    drawPath(
                        path = linePath,
                        color = RadarCyan,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawCircle(
                        color = OkGreen,
                        radius = 3.5.dp.toPx(),
                        center = points.last(),
                    )
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Min $minDbm dBm", fontSize = 10.5.sp, fontFamily = HuntMono, color = ConsoleMuted)
                    Text("Now $latestDbm dBm", fontSize = 10.5.sp, fontFamily = HuntMono, color = OkGreen, fontWeight = FontWeight.Medium)
                    Text("Max $maxDbm dBm", fontSize = 10.5.sp, fontFamily = HuntMono, color = ConsoleMuted)
                }
            }
        }
    }
}

@Composable
private fun CellHandoversCard(handovers: List<CellHandover>, timeFmt: SimpleDateFormat) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("RECENT TOWER CHANGES", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                Text("${handovers.size}", fontSize = 10.5.sp, fontFamily = HuntMono, color = ConsoleMuted)
            }
            if (handovers.isEmpty()) {
                Text(
                    "No tower changes seen since monitoring started.",
                    fontSize = 11.5.sp,
                    color = ConsoleMuted,
                )
            } else {
                handovers.take(8).forEach { h ->
                    val oldId = h.from.cellId?.toString() ?: h.from.pci?.let { "PCI $it" } ?: "—"
                    val newId = h.to.cellId?.toString() ?: h.to.pci?.let { "PCI $it" } ?: "—"
                    val radioText = if (h.from.radio == h.to.radio) h.to.radio.name else "${h.from.radio.name}→${h.to.radio.name}"
                    val sigText = if (h.to.signalDbm in -140..-25) "${h.to.signalDbm} dBm" else "?"
                    Text(
                        "${timeFmt.format(Date(h.timestampMs))} · $oldId → $newId ($radioText, $sigText)",
                        fontSize = 11.sp,
                        fontFamily = HuntMono,
                        color = ConsoleText,
                    )
                }
            }
        }
    }
}
