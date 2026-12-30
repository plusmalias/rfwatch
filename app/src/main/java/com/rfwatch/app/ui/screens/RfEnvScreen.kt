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
import com.rfwatch.app.data.EventEntity
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.GnssAssessment
import com.rfwatch.core.cs.RfEnvSnapshot
import com.rfwatch.core.cs.WifiPostureSummary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    val events by vm.events.collectAsState()
    val twins = remember(events, nowMs) { events.filter { it.kind == "EVIL_TWIN" && nowMs - it.timestampMs <= 7 * 24 * 60 * 60_000L } }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ConsoleBackground),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                "OUT & ABOUT",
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
                "Looks for fake Wi-Fi networks, sudden loss of signals and a GPS position that makes no sense. All worked out on this phone.",
                fontSize = 11.5.sp,
                color = ConsoleMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        item { RfEnvCard(rfEnv, rfEnv?.let { readingIsLive(it.updatedAtMs, nowMs, monitoring) } == true, timeFmt) }
        item { FakeWifiCard(twins, wifiPosture?.takeIf { readingIsLive(it.updatedAtMs, nowMs, monitoring) }) }
        item { WifiPostureCard(wifiPosture, wifiPosture?.let { readingIsLive(it.updatedAtMs, nowMs, monitoring) } == true, timeFmt) }
        item { GnssIntegrityCard(gnss, gnss?.let { readingIsLive(it.updatedAtMs, nowMs, monitoring) } == true, timeFmt) }
    }
}

@Composable
private fun RfEnvCard(env: RfEnvSnapshot?, live: Boolean, timeFmt: SimpleDateFormat) {
    val result = rfEnvResult(env, live)
    OutsideCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CardHead("SIGNALS AROUND YOU", result)
            if (env != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(ConsoleBackground.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EnvMetric(
                        title = "BLUETOOTH",
                        value = if (env.bleMeasured) "${env.bleCount}" else "—",
                        sub = env.bleBaseline?.let { "usual %.0f".format(it) } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "WI-FI",
                        value = if (env.wifiMeasured) "${env.wifiCount}" else "—",
                        sub = env.wifiBaseline?.let { "usual %.0f".format(it) } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "MOBILE",
                        value = env.cellSignalDbm?.let { "$it" } ?: "—",
                        sub = if (env.cellSignalDbm != null) "dBm" else "no signal",
                        modifier = Modifier.weight(1f),
                    )
                }

                Text(
                    "${if (live) "Updated" else "Not updating — last reading"} ${timeFmt.format(Date(env.updatedAtMs))}",
                    fontSize = 11.sp,
                    color = ConsoleMuted,
                )
            }
        }
    }
}

@Composable
private fun WifiPostureCard(p: WifiPostureSummary?, live: Boolean, timeFmt: SimpleDateFormat) {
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
                Text("WI-FI NETWORKS NEARBY", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
                StatusPill(
                    text = if (p != null) "${p.totalAps} heard" else "NOT CHECKED",
                    color = if (p != null) RadarCyan else ConsoleMuted,
                )
            }

            if (p == null) {
                Text(
                    "No Wi-Fi scan yet. Needs monitoring, Wi-Fi and Location on.",
                    fontSize = 12.5.sp,
                    color = ConsoleMuted,
                )
            } else {
                // 2x2 posture pills (avoids experimental FlowRow)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PosturePill(
                            label = "No password",
                            count = p.openCount,
                            color = if (p.openCount > 0) WarnAmber else ConsoleMuted,
                            modifier = Modifier.weight(1f),
                        )
                        PosturePill(
                            label = "Old security",
                            count = p.legacyWepWpa1Count,
                            color = if (p.legacyWepWpa1Count > 0) WarnAmber else ConsoleMuted,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PosturePill(
                            label = "Hidden name",
                            count = p.hiddenCount,
                            color = ConsoleMuted,
                            modifier = Modifier.weight(1f),
                        )
                        PosturePill(
                            label = "Hotspots",
                            count = p.hotspotClusterCount,
                            color = ConsoleMuted,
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
                        "Busiest channel: $ch (${p.congestedChannelCount} networks)",
                        fontSize = 11.5.sp,
                        fontFamily = HuntMono,
                        color = ConsoleText,
                    )
                }

                Text(
                    "These are counts, not warnings. On a network with no password or old security, others nearby may be able to see what you " +
                        "send. Avoid joining those, or use mobile data for anything private.",
                    fontSize = 12.sp, color = ConsoleText,
                )

                Text(
                    "${if (live) "Updated" else "Not updating — last reading"} ${timeFmt.format(Date(p.updatedAtMs))}",
                    fontSize = 11.sp,
                    color = ConsoleMuted,
                )
            }
        }
    }
}

@Composable
private fun GnssIntegrityCard(g: GnssAssessment?, live: Boolean, timeFmt: SimpleDateFormat) {
    val result = gnssResult(g, live)
    OutsideCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CardHead("GPS POSITION", result)
            if (g != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(ConsoleBackground.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EnvMetric(
                        title = "SATELLITES",
                        value = "${g.usedSats}/${g.totalSats}",
                        sub = "${g.constellationCount} systems",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "STRENGTH",
                        value = if (g.totalSats > 0) "%.1f".format(g.meanCn0DbHz) else "—",
                        sub = if (g.totalSats > 0) "± %.1f dB-Hz".format(g.cn0StdDevDb) else "no signal",
                        modifier = Modifier.weight(1f),
                    )
                    MetricDivider()
                    EnvMetric(
                        title = "SET BY APP",
                        value = if (g.isMock) "YES" else "NO",
                        sub = "made-up location",
                        valueColor = if (g.isMock) DangerRed else ConsoleText,
                        modifier = Modifier.weight(1f),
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

/** Section name, then the result in plain words. The words carry the meaning; the color only repeats it. */
@Composable
private fun CardHead(section: String, result: OutsideResult) {
    Text(section, fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.1.sp)
    Text(result.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = if (result.tone == VerdictTone.UNKNOWN) ConsoleText else result.tone.color())
    Text(result.meaning, fontSize = 12.5.sp, color = ConsoleText)
}

/** Fake Wi-Fi networks found while monitoring, from the event log. */
@Composable
private fun FakeWifiCard(found: List<EventEntity>, wifi: WifiPostureSummary?) {
    val last = found.firstOrNull()
    val fmt = remember { SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()) }
    val result = when {
        last != null -> OutsideResult("Possible fake Wi-Fi, ${fmt.format(Date(last.timestampMs))}", last.detail, VerdictTone.WARN)
        wifi == null -> OutsideResult("Not checking now", "Needs monitoring, Wi-Fi and Location on.", VerdictTone.UNKNOWN)
        else -> OutsideResult(
            "No odd copy seen", "None among the latest saved events. Networks this phone has heard for over 10 minutes are compared with new ones using the same name.", VerdictTone.UNKNOWN,
        )
    }
    OutsideCard {
        CardHead("FAKE WI-FI NETWORKS", result)
        if (last != null) {
            if (found.size > 1) Text("${found.size} in the last 7 days, among the latest saved events.", fontSize = 12.sp, color = ConsoleMuted)
            Text("What to do", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Bullet("If you just changed your router, its settings, or added a mesh unit or extender, this is probably that.")
            Bullet("Otherwise turn Wi-Fi off and use mobile data here. Don't type your Wi-Fi password into a web page that pops up.")
            Bullet("If it is your home network, check that the router still has a password, and change the password if you think someone else knows it.")
        }
        wifi?.grownNetworks?.takeIf { it.isNotEmpty() }?.let {
            Text("New access points on ${it.joinToString { n -> "“$n”" }}. They look like a mesh, an extender or a second radio, so there was no alert. If you didn't add any, look into it.", fontSize = 12.sp, color = ConsoleText)
        }
        Text(
            "It can't spot a copy that uses the same kind of address and password as the real one, a network this phone never heard before, or common public names such as “Free WiFi”.",
            fontSize = 12.sp, color = ConsoleMuted,
        )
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
        Text(label, fontSize = 11.5.sp, color = ConsoleText, modifier = Modifier.weight(1f))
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
