package com.rfwatch.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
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
    val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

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

        val (label, color) = when (a.level) {
            CellThreatLevel.HIGH -> "HIGH" to DangerRed
            CellThreatLevel.MEDIUM -> "MEDIUM" to WarnAmber
            CellThreatLevel.LOW -> "LOW" to WarnAmber
            CellThreatLevel.NONE -> if (a.learning) "LEARNING ${a.scanCount.coerceAtMost(a.learningScans)}/${a.learningScans}" to RadarCyan else "CLEAR" to OkGreen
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
                    if (a.learning && a.learningScans > 0) {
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
                        Text(
                            "Cell ID: ${s.cellId ?: "—"} · Area: ${s.areaCode ?: "—"} · PCI: ${s.pci ?: "—"} · Ch: ${s.channel ?: "—"}",
                            fontSize = 11.5.sp, color = ConsoleMuted,
                        )
                    }
                }
            }
        }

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
