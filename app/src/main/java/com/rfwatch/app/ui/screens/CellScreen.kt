package com.rfwatch.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.cell.CellBand
import com.rfwatch.core.cs.cell.CellHandover
import com.rfwatch.core.cs.cell.CellHistoryEntry
import com.rfwatch.core.cs.cell.CellThreatLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Cell / IMSI-catcher ("stingray") monitor. Shows the serving cell, neighbours, live scan
 * progress, current heuristic threat level, and explicit honesty note on non-rooted limits.
 */
@Composable
fun CellScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    val assessment by vm.cell.collectAsState()
    val history by vm.cellHistory.collectAsState()
    val handovers by vm.cellHandovers.collectAsState()
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val monitoring by MonitorService.running.collectAsState()
    val nowMs = rememberTickingNow()

    LazyColumn(
        modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text("CELLULAR SECURITY", fontSize = 10.sp, color = OkGreen, letterSpacing = 1.3.sp)
            Text("Serving cell monitor", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Heuristic only (non-rooted phones cannot read baseband signalling). Roaming, " +
                    "new towers, or real 2G fallbacks can trigger checks — treat HIGH as worth verifying, not proof.",
                fontSize = 11.sp, color = ConsoleMuted, modifier = Modifier.padding(top = 4.dp),
            )
        }

        val a = assessment
        if (a == null) {
            item {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                    border = androidx.compose.foundation.BorderStroke(1.dp, ConsoleOutline),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Waiting for cell data…", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Needs Phone + Location permission and an active SIM signal. Polling every 6 s.", fontSize = 12.sp, color = ConsoleMuted)
                    }
                }
            }
            return@LazyColumn
        }

        val live = readingIsLive(a.updatedAtMs, nowMs, monitoring)
        val (label, color) = when (a.level) {
            CellThreatLevel.HIGH -> "HIGH" to DangerRed
            CellThreatLevel.MEDIUM -> "MEDIUM" to WarnAmber
            CellThreatLevel.LOW -> "LOW" to WarnAmber
            CellThreatLevel.NONE -> if (!live) "NOT LIVE" to ConsoleMuted else if (a.serving == null) "NO SERVICE" to ConsoleMuted else if (a.learning) "LEARNING ${a.scanCount.coerceAtMost(a.learningScans)}/${a.learningScans}" to RadarCyan else "CLEAR" to OkGreen
        }
        item {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                border = androidx.compose.foundation.BorderStroke(1.dp, ConsoleOutline),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.weight(1f))
                        if (a.updatedAtMs > 0L) {
                            Text("Updated ${timeFmt.format(Date(a.updatedAtMs))}", fontSize = 11.sp, color = ConsoleMuted)
                        }
                    }
                    Text(a.servingSummary, fontSize = 12.sp, color = Color(0xFFD1D5DB))
                    if (!live) {
                        Text("Not updating — this is the last reading. Start monitoring and check Phone + Location permission.", fontSize = 11.sp, color = WarnAmber)
                    } else if (a.learning && a.learningScans > 0) {
                        LinearProgressIndicator(
                            progress = { (a.scanCount.toFloat() / a.learningScans.toFloat()).coerceIn(0f, 1f) },
                            color = RadarCyan,
                            trackColor = ConsoleOutline,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("Learning normal cells in this area (scan #${a.scanCount}, every 6 s).", fontSize = 11.sp, color = ConsoleMuted)
                    } else {
                        Text("Live monitoring active (scan #${a.scanCount}, every 6 s).", fontSize = 11.sp, color = ConsoleMuted)
                    }
                }
            }
        }

        a.serving?.let { s ->
            item {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                    border = androidx.compose.foundation.BorderStroke(1.dp, ConsoleOutline),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("SERVING CELL", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                        Text(
                            "${s.radio.name} · PLMN ${s.mcc ?: "?"}-${s.mnc?.toString()?.padStart(2, '0') ?: "?"} · ${if (s.hasValidSignal()) "${s.signalDbm} dBm" else "signal unknown"}",
                            fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        )
                        CellBand.describe(s.radio, s.channel)?.let { band ->
                            Text(
                                "Band: $band",
                                fontSize = 11.5.sp,
                                fontFamily = HuntMono,
                                color = OkGreen,
                            )
                        }
                        Text(
                            "Cell ID: ${s.cellId ?: "—"} · Area: ${s.areaCode ?: "—"} · PCI: ${s.pci ?: "—"} · Ch: ${s.channel ?: "—"}",
                            fontSize = 11.5.sp, color = ConsoleMuted,
                        )
                    }
                }
            }
        }

        item { CellSignalSparklineCard(history) }

        item { CellHandoversCard(handovers, timeFmt) }

        if (a.findings.isNotEmpty()) {
            item { Text("Reasons", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
            items(a.findings) { f ->
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                    border = androidx.compose.foundation.BorderStroke(1.dp, ConsoleOutline),
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text(f.type.name.replace('_', ' '), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(f.detail, fontSize = 11.sp, color = ConsoleMuted)
                    }
                }
            }
        }

        item { Text("Neighbours (${a.neighbors.size})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
        if (a.neighbors.isEmpty()) {
            item {
                Text(
                    "Modem reported 0 neighbour cells in this scan (normal indoors or on some carriers).",
                    fontSize = 11.5.sp, color = ConsoleMuted,
                )
            }
        } else {
            items(a.neighbors) { n ->
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                    border = androidx.compose.foundation.BorderStroke(1.dp, ConsoleOutline),
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text("${n.radio.name} · PCI ${n.pci ?: "—"} · Ch ${n.channel ?: "—"} · ${if (n.hasValidSignal()) "${n.signalDbm} dBm" else "?"}", fontSize = 12.sp)
                        Text("Cell ID: ${n.cellId ?: "—"} · Area: ${n.areaCode ?: "—"}", fontSize = 11.sp, color = ConsoleMuted)
                    }
                }
            }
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
                    "Collecting readings for sparkline (${samples.size}/2 minimum)…",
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
                Text("RECENT TOWER HANDOVERS", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                Text("${handovers.size}", fontSize = 10.5.sp, fontFamily = HuntMono, color = ConsoleMuted)
            }
            if (handovers.isEmpty()) {
                Text(
                    "No serving cell handovers observed yet in this session.",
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
