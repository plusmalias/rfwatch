package com.rfwatch.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.MagLevel
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private const val GAUGE_MAX_UT = 60.0
private const val ELEVATED_THRESHOLD_UT = 15.0
private const val SPIKE_THRESHOLD_UT = 35.0
private const val GAUGE_START_DEG = 160f
private const val GAUGE_SWEEP_DEG = 220f

/**
 * Passive magnetometer sweep tool. Starts the 3-axis magnetometer only while visible and stops
 * on dispose. Shows baseline-relative magnetic deviation with an honest false-positive caveat.
 */
@Composable
fun MagSweepScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    val reading by vm.magReading.collectAsState()
    val hasSensor = vm.hasMagnetometer

    // Only while visible. The learned baseline is kept, so coming back doesn't recalibrate next to a magnet.
    LifecycleStartEffect(vm) {
        if (hasSensor) vm.startMagSweep()
        onStopOrDispose { if (hasSensor) vm.stopMagSweep() }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ConsoleBackground),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                "MAGNETIC CHECK",
                fontSize = 10.sp,
                color = RadarCyan,
                letterSpacing = 1.3.sp,
            )
            Text(
                "Magnetic field sweep",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = ConsoleText,
            )
            Text(
                "Passive magnetometer check for hidden speaker/coil/ferrous spots. Latches, wiring, and phone cases also spike.",
                fontSize = 11.5.sp,
                color = ConsoleMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (!hasSensor) {
            item {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                    border = BorderStroke(1.dp, ConsoleOutline),
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Filled.Explore,
                            contentDescription = null,
                            tint = ConsoleMuted,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            "Magnetometer unavailable",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ConsoleText,
                        )
                        Text(
                            "This device does not expose a magnetic field sensor, so magnetic sweeps cannot run here.",
                            fontSize = 12.sp,
                            color = ConsoleMuted,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            return@LazyColumn
        }

        val r = reading
        val level = r?.level ?: MagLevel.CALIBRATING
        val (statusLabel, statusColor, guidance) = when (level) {
            MagLevel.CALIBRATING -> Triple(
                "CALIBRATING",
                RadarCyan,
                "Hold the phone still in open air to learn the local ambient baseline…",
            )
            MagLevel.NORMAL -> Triple(
                "NORMAL",
                OkGreen,
                "Close to baseline. Move slowly near vents, trim, outlets, or frames.",
            )
            MagLevel.ELEVATED -> Triple(
                "ELEVATED",
                WarnAmber,
                "Moderate deviation above baseline. Check slowly for wiring, latches, or speakers.",
            )
            MagLevel.SPIKE -> Triple(
                "SPIKE",
                DangerRed,
                "Strong magnetic anomaly. Inspect this exact spot visually before moving away.",
            )
        }

        item {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                border = BorderStroke(1.dp, if (level == MagLevel.NORMAL || level == MagLevel.CALIBRATING) ConsoleOutline else statusColor.copy(alpha = 0.55f)),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box(
                            Modifier
                                .background(statusColor.copy(alpha = 0.14f), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                statusLabel,
                                color = statusColor,
                                fontSize = 11.sp,
                                fontFamily = HuntMono,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp,
                            )
                        }
                        Text(
                            if (r != null) "${r.sampleCount} samples" else "Starting sensor…",
                            fontSize = 11.sp,
                            color = ConsoleMuted,
                            fontFamily = HuntMono,
                        )
                    }

                    val absDelta = if (r != null) abs(r.deltaUt) else 0.0
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(175.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        MagArcGauge(
                            absDeltaUt = absDelta,
                            accent = statusColor,
                            modifier = Modifier
                                .size(220.dp, 175.dp),
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(top = 14.dp),
                        ) {
                            Text(
                                if (r != null) "%.1f".format(absDelta) else "—",
                                fontSize = 36.sp,
                                fontFamily = HuntMono,
                                fontWeight = FontWeight.Bold,
                                color = if (r != null) statusColor else ConsoleMuted,
                            )
                            Text(
                                if (r != null) "%+.1f µT vs base".format(r.deltaUt) else "µT delta",
                                fontSize = 11.5.sp,
                                fontFamily = HuntMono,
                                color = ConsoleMuted,
                            )
                        }
                    }

                    Text(
                        guidance,
                        fontSize = 12.sp,
                        color = ConsoleMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
        }

        item {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                border = BorderStroke(1.dp, ConsoleOutline),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MagMetricCell(
                        label = "BASELINE",
                        value = if (r != null) "%.1f".format(r.baselineUt) else "—",
                        unit = "µT",
                        color = ConsoleText,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier
                            .width(1.dp)
                            .height(38.dp)
                            .background(ConsoleOutline),
                    )
                    MagMetricCell(
                        label = "LIVE",
                        value = if (r != null) "%.1f".format(r.magnitudeUt) else "—",
                        unit = "µT",
                        color = RadarCyan,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier
                            .width(1.dp)
                            .height(38.dp)
                            .background(ConsoleOutline),
                    )
                    val peakColor = when {
                        r == null -> ConsoleMuted
                        r.peakDeltaUt >= SPIKE_THRESHOLD_UT -> DangerRed
                        r.peakDeltaUt >= ELEVATED_THRESHOLD_UT -> WarnAmber
                        else -> OkGreen
                    }
                    MagMetricCell(
                        label = "PEAK Δ",
                        value = if (r != null) "%.1f".format(r.peakDeltaUt) else "—",
                        unit = "µT",
                        color = peakColor,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item {
            OutlinedButton(
                onClick = { vm.resetMagBaseline() },
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, RadarCyan.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = RadarCyan),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Re-zero here", fontWeight = FontWeight.Medium)
            }
            Text(
                "Re-zero when entering a new room or stepping away from metal. Earth's field is typically 25–65 µT.",
                fontSize = 11.sp,
                color = ConsoleMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        item {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                border = BorderStroke(1.dp, ConsoleOutline),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("THRESHOLDS", fontSize = 10.sp, color = ConsoleMuted, letterSpacing = 1.1.sp)
                    Text(
                        "NORMAL < 15 µT  ·  ELEVATED ≥ 15 µT  ·  SPIKE ≥ 35 µT",
                        fontSize = 11.sp,
                        fontFamily = HuntMono,
                        color = ConsoleText,
                    )
                    Text(
                        "Readings hold across 3 consecutive samples to filter brief jitters. " +
                            "Magnetic phone cases, mounts, and nearby electronics can raise readings significantly.",
                        fontSize = 11.sp,
                        color = ConsoleMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun MagMetricCell(
    label: String,
    value: String,
    unit: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 9.5.sp, color = ConsoleMuted, letterSpacing = 1.sp)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(value, fontSize = 18.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold, color = color)
            Text(unit, fontSize = 10.5.sp, fontFamily = HuntMono, color = ConsoleMuted, modifier = Modifier.padding(bottom = 2.dp))
        }
    }
}

@Composable
private fun MagArcGauge(absDeltaUt: Double, accent: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val strokePx = 14.dp.toPx()
        val diameter = minOf(size.width, size.height * 1.18f) - strokePx * 1.6f
        val topLeft = Offset(
            (size.width - diameter) / 2f,
            (size.height - diameter) / 2f + 12.dp.toPx(),
        )
        val arcSize = Size(diameter, diameter)
        val stroke = Stroke(width = strokePx, cap = StrokeCap.Round)

        // Base track
        drawArc(
            color = ConsoleOutline.copy(alpha = 0.8f),
            startAngle = GAUGE_START_DEG,
            sweepAngle = GAUGE_SWEEP_DEG,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )

        // Subtle threshold ticks at 15 uT and 35 uT
        val cx = topLeft.x + diameter / 2f
        val cy = topLeft.y + diameter / 2f
        val rInner = diameter / 2f - strokePx * 0.85f
        val rOuter = diameter / 2f + strokePx * 0.85f
        listOf(
            ELEVATED_THRESHOLD_UT to WarnAmber,
            SPIKE_THRESHOLD_UT to DangerRed,
        ).forEach { (ut, tickColor) ->
            val frac = (ut / GAUGE_MAX_UT).toFloat().coerceIn(0f, 1f)
            val rad = Math.toRadians((GAUGE_START_DEG + GAUGE_SWEEP_DEG * frac).toDouble())
            drawLine(
                color = tickColor.copy(alpha = 0.75f),
                start = Offset(cx + (rInner * cos(rad)).toFloat(), cy + (rInner * sin(rad)).toFloat()),
                end = Offset(cx + (rOuter * cos(rad)).toFloat(), cy + (rOuter * sin(rad)).toFloat()),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }

        // Active sweep arc
        val fraction = (absDeltaUt / GAUGE_MAX_UT).toFloat().coerceIn(0f, 1f)
        if (fraction > 0.005f) {
            drawArc(
                color = accent,
                startAngle = GAUGE_START_DEG,
                sweepAngle = GAUGE_SWEEP_DEG * fraction,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = stroke,
            )
        }
    }
}
