package com.rfwatch.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.GnssAssessment
import com.rfwatch.core.cs.GnssLevel
import com.rfwatch.core.cs.RfEnvSnapshot
import com.rfwatch.core.cs.RfEnvState
import com.rfwatch.core.cs.WifiPostureSummary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Passive radio environment, Wi-Fi security posture, and GNSS integrity dashboard.
 * Reads exclusively from scans already running in the repository (zero extra polling).
 */
@Composable
fun RfEnvScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    val rfEnv by vm.rfEnv.collectAsState()
    val wifiPosture by vm.wifiPosture.collectAsState()
    val gnss by vm.gnssIntegrity.collectAsState()
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val monitoring by MonitorService.running.collectAsState()
    val nowMs = rememberTickingNow()

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ConsoleBackground),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                "PASSIVE ENVIRONMENT",
                fontSize = 10.sp,
                color = RadarCyan,
                letterSpacing = 1.3.sp,
            )
            Text(
                "Radio environment & GPS",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = ConsoleText,
            )
            Text(
                "Summarises existing BLE, Wi-Fi, cell, and satellite readings on-device. No extra radio polling or uploads.",
                fontSize = 11.5.sp,
                color = ConsoleMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        item { RfEnvCard(rfEnv, rfEnv?.let { readingIsLive(it.updatedAtMs, nowMs, monitoring) } == true, timeFmt) }
        item { WifiPostureCard(wifiPosture, timeFmt) }
        item { GnssIntegrityCard(gnss, gnss?.let { readingIsLive(it.updatedAtMs, nowMs, monitoring) } == true, timeFmt) }
    }
}

@Composable
private fun RfEnvCard(env: RfEnvSnapshot?, live: Boolean, timeFmt: SimpleDateFormat) {
    val (label, color) = when (env?.state) {
        null -> "WAITING" to ConsoleMuted
        RfEnvState.LEARNING -> "LEARNING" to RadarCyan
        RfEnvState.QUIET -> "QUIET" to SignalBlue
        RfEnvState.NORMAL -> if (live) "NORMAL" to OkGreen else "NOT LIVE" to ConsoleMuted
        RfEnvState.BUSY -> "BUSY" to WarnAmber
        RfEnvState.CROWDED -> "CROWDED" to WarnAmber
        RfEnvState.SUDDEN_DROP -> "SUDDEN DROP" to DangerRed
    }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(
            1.dp,
            if (env?.state == RfEnvState.SUDDEN_DROP) DangerRed.copy(alpha = 0.6f) else ConsoleOutline,
        ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("RADIO ENVIRONMENT", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                StatusPill(label, color)
            }

            if (env == null) {
                Text(
                    "Waiting for initial BLE, Wi-Fi, and cell readings…",
                    fontSize = 12.5.sp,
                    color = ConsoleMuted,
                )
            } else {
                Text(env.summary, fontSize = 13.sp, color = ConsoleText)

                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(ConsoleBackground.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EnvMetric(
                        title = "BLE",
                        value = "${env.bleCount}",
                        sub = env.bleBaseline?.let { "base %.0f".format(it) } ?: "learning",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "WI-FI",
                        value = "${env.wifiCount}",
                        sub = env.wifiBaseline?.let { "base %.0f".format(it) } ?: "learning",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "CELL",
                        value = env.cellSignalDbm?.let { "$it" } ?: "—",
                        sub = if (env.cellSignalDbm != null) "dBm" else "no signal",
                        modifier = Modifier.weight(1f),
                    )
                }

                env.dropRatio?.let { ratio ->
                    val ratioPct = (ratio * 100.0).roundToInt()
                    Text(
                        "Combined signal density: $ratioPct% of rolling baseline",
                        fontSize = 11.sp,
                        fontFamily = HuntMono,
                        color = if (env.state == RfEnvState.SUDDEN_DROP) DangerRed else ConsoleMuted,
                    )
                }

                Text(
                    "${if (live) "Updated" else "Not updating — last reading"} ${timeFmt.format(Date(env.updatedAtMs))} · ${env.sampleCount} samples",
                    fontSize = 11.sp,
                    color = ConsoleMuted,
                )
            }
        }
    }
}

@Composable
private fun WifiPostureCard(p: WifiPostureSummary?, timeFmt: SimpleDateFormat) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, ConsoleOutline),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("WI-FI SECURITY POSTURE", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                StatusPill(
                    text = if (p != null) "${p.totalAps} APs" else "WAITING",
                    color = if (p != null) RadarCyan else ConsoleMuted,
                )
            }

            if (p == null) {
                Text(
                    "Waiting for the next Wi-Fi scan result…",
                    fontSize = 12.5.sp,
                    color = ConsoleMuted,
                )
            } else {
                // 2x2 posture pills (avoids experimental FlowRow)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PosturePill(
                            label = "Open",
                            count = p.openCount,
                            color = if (p.openCount > 0) WarnAmber else OkGreen,
                            modifier = Modifier.weight(1f),
                        )
                        PosturePill(
                            label = "WEP/WPA1",
                            count = p.legacyWepWpa1Count,
                            color = if (p.legacyWepWpa1Count > 0) DangerRed else OkGreen,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PosturePill(
                            label = "Hidden",
                            count = p.hiddenCount,
                            color = if (p.hiddenCount > 0) RadarCyan else ConsoleMuted,
                            modifier = Modifier.weight(1f),
                        )
                        PosturePill(
                            label = "Hotspot clusters",
                            count = p.hotspotClusterCount,
                            color = if (p.hotspotClusterCount > 0) WarnAmber else ConsoleMuted,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // 2.4 / 5 / 6 GHz band distribution bar
                val bandTotal = (p.band24Count + p.band5Count + p.band6Count).coerceAtLeast(0)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("BAND SPLIT", fontSize = 9.5.sp, color = ConsoleMuted, letterSpacing = 1.sp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(ConsoleOutline.copy(alpha = 0.6f)),
                    ) {
                        if (bandTotal > 0) {
                            if (p.band24Count > 0) {
                                Box(
                                    Modifier
                                        .weight(p.band24Count.toFloat())
                                        .fillMaxHeight()
                                        .background(WarnAmber),
                                )
                            }
                            if (p.band5Count > 0) {
                                Box(
                                    Modifier
                                        .weight(p.band5Count.toFloat())
                                        .fillMaxHeight()
                                        .background(RadarCyan),
                                )
                            }
                            if (p.band6Count > 0) {
                                Box(
                                    Modifier
                                        .weight(p.band6Count.toFloat())
                                        .fillMaxHeight()
                                        .background(SignalBlue),
                                )
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        BandLegendDot("2.4 GHz: ${p.band24Count}", WarnAmber)
                        BandLegendDot("5 GHz: ${p.band5Count}", RadarCyan)
                        BandLegendDot("6 GHz: ${p.band6Count}", SignalBlue)
                    }
                }

                p.congestedChannel?.let { ch ->
                    Text(
                        "Most congested: Ch $ch (${p.congestedChannelCount} APs)",
                        fontSize = 11.5.sp,
                        fontFamily = HuntMono,
                        color = ConsoleText,
                    )
                }

                if (p.notes.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        p.notes.forEach { note ->
                            Text("• $note", fontSize = 11.5.sp, color = ConsoleMuted)
                        }
                    }
                }

                Text(
                    "Updated ${timeFmt.format(Date(p.updatedAtMs))}",
                    fontSize = 11.sp,
                    color = ConsoleMuted,
                )
            }
        }
    }
}

@Composable
private fun GnssIntegrityCard(g: GnssAssessment?, live: Boolean, timeFmt: SimpleDateFormat) {
    val (label, color) = when (g?.level) {
        null -> "WAITING" to ConsoleMuted
        GnssLevel.NO_FIX -> "NO FIX" to ConsoleMuted
        GnssLevel.CLEAR -> if (live) "CLEAR" to OkGreen else "NOT LIVE" to ConsoleMuted
        GnssLevel.CHECK -> "CHECK" to WarnAmber
        GnssLevel.ALERT -> "ALERT" to DangerRed
    }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(
            1.dp,
            when (g?.level) {
                GnssLevel.ALERT -> DangerRed.copy(alpha = 0.6f)
                GnssLevel.CHECK -> WarnAmber.copy(alpha = 0.55f)
                else -> ConsoleOutline
            },
        ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("GPS / GNSS INTEGRITY", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                StatusPill(label, color)
            }

            if (g == null) {
                Text(
                    "Waiting for satellite status and location fixes…",
                    fontSize = 12.5.sp,
                    color = ConsoleMuted,
                )
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(ConsoleBackground.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EnvMetric(
                        title = "SATS USED",
                        value = "${g.usedSats}/${g.totalSats}",
                        sub = "${g.constellationCount} systems",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "MEAN C/N0",
                        value = if (g.totalSats > 0) "%.1f".format(g.meanCn0DbHz) else "—",
                        sub = if (g.totalSats > 0) "± %.1f dB-Hz".format(g.cn0StdDevDb) else "no signal",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "MOCK LOC",
                        value = if (g.isMock) "FLAG" else "NO",
                        sub = if (g.isMock) "provider mock" else "clean",
                        valueColor = if (g.isMock) DangerRed else OkGreen,
                        modifier = Modifier.weight(1f),
                    )
                }

                val constellations = if (g.constellationNames.isNotEmpty()) {
                    g.constellationNames.joinToString(", ")
                } else {
                    "None reported yet"
                }
                Text(
                    "Constellations: $constellations",
                    fontSize = 12.sp,
                    color = ConsoleText,
                )

                g.lastJumpSpeedMps?.let { spd ->
                    val suspicious = spd > 120.0
                    Text(
                        "Last fix jump speed: %.1f m/s (%.0f km/h)".format(spd, spd * 3.6),
                        fontSize = 11.5.sp,
                        fontFamily = HuntMono,
                        color = if (suspicious) WarnAmber else ConsoleMuted,
                    )
                }

                if (g.reasons.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        g.reasons.forEach { reason ->
                            Text("• $reason", fontSize = 11.5.sp, color = if (g.level == GnssLevel.CLEAR) ConsoleMuted else color)
                        }
                    }
                } else if (g.level == GnssLevel.CLEAR) {
                    Text(
                        "Satellite geometry and signal variation look consistent.",
                        fontSize = 11.5.sp,
                        color = ConsoleMuted,
                    )
                }

                if (g.updatedAtMs > 0L) {
                    Text(
                        "${if (live) "Updated" else "Not updating — last reading"} ${timeFmt.format(Date(g.updatedAtMs))}",
                        fontSize = 11.sp,
                        color = ConsoleMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Box(
        Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(
            text,
            fontSize = 10.sp,
            fontFamily = HuntMono,
            fontWeight = FontWeight.Bold,
            color = color,
            letterSpacing = 0.6.sp,
        )
    }
}

@Composable
private fun EnvMetric(
    title: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    valueColor: Color = ConsoleText,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 9.sp, color = ConsoleMuted, letterSpacing = 0.9.sp)
        Text(value, fontSize = 16.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold, color = valueColor)
        Text(sub, fontSize = 10.sp, fontFamily = HuntMono, color = ConsoleMuted)
    }
}

@Composable
private fun MetricDivider() {
    Box(
        Modifier
            .width(1.dp)
            .height(34.dp)
            .background(ConsoleOutline),
    )
}

@Composable
private fun PosturePill(label: String, count: Int, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(color.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 11.5.sp, color = ConsoleText, maxLines = 1)
        Text(
            "$count",
            fontSize = 13.sp,
            fontFamily = HuntMono,
            fontWeight = FontWeight.Bold,
            color = color,
        )
    }
}

@Composable
private fun BandLegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(
            Modifier
                .size(7.dp)
                .background(color, CircleShape),
        )
        Text(label, fontSize = 10.5.sp, fontFamily = HuntMono, color = ConsoleMuted)
    }
}
