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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.rfwatch.app.repo.CheckKinds
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.screens.spyware.HowThisWorks
import com.rfwatch.app.ui.screens.spyware.Lines
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.MagFieldAnalyzer
import com.rfwatch.core.cs.MagLevel
import com.rfwatch.core.cs.MagReading
import com.rfwatch.core.cs.MagSweep
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val GAUGE_MAX_UT = 60.0
private const val GAUGE_START_DEG = 160f
private const val GAUGE_SWEEP_DEG = 220f
/** Learning the starting reading normally takes about 2 s; after this long something is in the way. */
private const val SLOW_START_MS = 6_000L

/**
 * Passive magnetometer sweep: start, hold still while the starting field is learned, pass the phone over
 * things, finish. The sensor runs only during a sweep. A finished sweep is saved; one that is left early is
 * saved only if it came across something, and says it was cut short.
 */
@Composable
fun MagSweepScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    val reading by vm.magReading.collectAsState()
    val hasSensor = vm.hasMagnetometer
    var sweeping by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<MagReading?>(null) }
    var verdict by remember { mutableStateOf<Verdict?>(null) }
    KeepScreenOn(sweeping)

    fun end(finished: Boolean) {
        if (!sweeping) return
        sweeping = false
        vm.stopMagSweep()
        val r = vm.magReading.value
        result = r
        val foundSome = r != null && r.strongSpots + r.raisedSpots > 0
        verdict = magVerdict(r, finished)
        if (r != null && (foundSome || finished && MagSweep.problem(r) == null)) vm.logCheck(CheckKinds.MAGNETIC, MagSweep.line(r, finished))
    }

    // Android stops the sensor when the app isn't on screen, so a sweep can't go on unseen.
    LifecycleStartEffect(vm) { onStopOrDispose { end(finished = false) } }

    LazyColumn(
        modifier = modifier.fillMaxSize().background(ConsoleBackground),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("MAGNETIC CHECK", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.3.sp)
            Text("Magnetic field sweep", Modifier.semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = ConsoleText)
            Text(
                "It is not a way to find hidden cameras: tests of phone apps that tried this found it didn't work.",
                fontSize = 12.sp, color = ConsoleMuted, modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (!hasSensor) {
            item {
                StepCard("This phone has no compass sensor", listOf("Without one, the phone can't feel magnets, so this check can't run here."))
            }
            return@LazyColumn
        }

        if (!sweeping) {
            if (verdict == null) item { Text("No sweep yet.", Modifier.semantics { heading() }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = ConsoleText) }
            verdict?.let { v ->
                item {
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                        border = BorderStroke(1.dp, v.tone.color().copy(alpha = 0.55f)),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(v.text, Modifier.semantics { heading() }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (v.tone == VerdictTone.UNKNOWN) ConsoleText else v.tone.color())
                            if (result?.sensorReliable == false) Text(SENSOR_HINT, fontSize = 12.sp, color = WarnAmber)
                        }
                    }
                }
                if (result?.let { it.strongSpots + it.raisedSpots > 0 } == true) item {
                    StepCard(
                        "What to do now",
                        listOf(
                            "Go back to the spot without your case or keys. If the reading rises in the same place again, it is real.",
                            "Look and feel for something that doesn't belong: a box, a loose panel, a lump under fabric or tape.",
                            "If you think someone put a device there, take photos before you touch it. Moving it can warn them and damage evidence.",
                        ),
                    )
                }
            }
            item {
                Button(onClick = { result = null; verdict = null; vm.startMagSweep(); sweeping = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (verdict == null) "Start sweep" else "Sweep again")
                }
            }
            // The steps belong to the button above until the first sweep is done. After that they wait in the fold.
            if (verdict == null) item { StepCard("How to sweep", HOW_TO_SWEEP) }
        } else {
            val r = reading
            val level = r?.level ?: MagLevel.CALIBRATING
            item { LiveCard(r, level) }
            item {
                Button(onClick = { end(finished = true) }, modifier = Modifier.fillMaxWidth()) { Text("Finish") }
                OutlinedButton(
                    onClick = { vm.resetMagBaseline() },
                    enabled = level != MagLevel.CALIBRATING,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, RadarCyan.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RadarCyan),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Set a new starting point", fontWeight = FontWeight.Medium)
                }
                Text(
                    "Use this in a new room, held away from metal. What you already found is kept.",
                    fontSize = 11.sp, color = ConsoleMuted, modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (r != null) item {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = ConsolePanel), border = BorderStroke(1.dp, ConsoleOutline)) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        MagMetricCell("STRONG", "${r.strongSpots}", "found", if (r.strongSpots > 0) WarnAmber else ConsoleText, Modifier.weight(1f))
                    }
                }
            }
        }

        item {
            HowThisWorks {
                Lines(listOf("Uses the phone's compass sensor to find magnets, speakers and steel hidden behind things. It only works very close up."))
                if (!sweeping) result?.let { Lines(listOf("Swept for ${it.sweptMs / 1000} s · largest change ${it.peakDeltaUt.roundToInt()} µT")) }
                if (sweeping) reading?.let { r ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        MagMetricCell("START", "${r.baselineUt.roundToInt()}", "µT", ConsoleText, Modifier.weight(1f))
                        MagMetricCell("NOW", "${r.magnitudeUt.roundToInt()}", "µT", RadarCyan, Modifier.weight(1f))
                    }
                }
                if (sweeping || verdict != null) StepCard("How to sweep", HOW_TO_SWEEP)
                StepCard("Good to know", listOf(
                    "Speakers, laptops, fridges, zips, screws, taps and steel furniture all raise the reading. A strong spot is a place to look, not proof of a device.",
                    "On a car this hardly helps: the steel body sets it off everywhere. Check wheel arches and under the bumpers by eye and hand.",
                    "A device with no magnet or steel, or one that isn't very close to the phone, won't show. A calm sweep never means a place is clear.",
                ))
            }
        }
    }
}

private val HOW_TO_SWEEP = listOf(
    "Take off a magnetic case, ring or car mount, and unplug the charger.",
    "Hold the phone still, away from metal, until the starting reading is learned (about 2 seconds).",
    "Pass the phone slowly over bags, seats, furniture and soft things, almost touching them.",
    "Press Finish when you're done.",
)

private const val SENSOR_HINT = "The phone says its compass needs calibrating. Move the phone in a figure of eight a few times, then sweep again."

@Composable
private fun LiveCard(r: MagReading?, level: MagLevel) {
    val (label, color, guidance) = when (level) {
        MagLevel.CALIBRATING -> Triple(
            "LEARNING", RadarCyan,
            if ((r?.calibratingMs ?: 0) > SLOW_START_MS) "The reading keeps changing. Move away from metal, take off a magnetic case and hold the phone still."
            else "Hold the phone still, away from metal…",
        )
        MagLevel.NORMAL -> Triple("CALM", ConsoleText, "Pass the phone slowly over things, almost touching them.")
        MagLevel.ELEVATED -> Triple("RAISED", WarnAmber, "Something magnetic is near. Move closer and slower to find the spot.")
        MagLevel.SPIKE -> Triple("STRONG", DangerRed, "A magnet or steel is right here. Look closely at this spot.")
    }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, if (level == MagLevel.NORMAL || level == MagLevel.CALIBRATING) ConsoleOutline else color.copy(alpha = 0.55f)),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                Text(label, color = color, fontSize = 12.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
            }
            val change = if (r != null && level != MagLevel.CALIBRATING) abs(r.deltaUt) else 0.0
            Box(Modifier.fillMaxWidth().heightIn(min = 175.dp), contentAlignment = Alignment.Center) {
                MagArcGauge(absDeltaUt = change, accent = color, modifier = Modifier.size(220.dp, 175.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 14.dp)) {
                    Text(
                        if (level == MagLevel.CALIBRATING) "…" else "${change.roundToInt()}",
                        fontSize = 36.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold, color = color,
                    )
                    Text("µT change", fontSize = 12.sp, color = ConsoleMuted)
                }
            }
            Text(guidance, fontSize = 13.sp, color = ConsoleText, textAlign = TextAlign.Center)
            if (r != null && level != MagLevel.CALIBRATING && !MagSweep.plausibleField(r.baselineUt)) Text(
                "The starting reading isn't normal for open space. Take off a magnetic case or move away from metal, then set a new starting point.",
                fontSize = 12.sp, color = WarnAmber, textAlign = TextAlign.Center,
            )
            if (r != null && !r.sensorReliable) Text(SENSOR_HINT, fontSize = 12.sp, color = WarnAmber, textAlign = TextAlign.Center)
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
            MagFieldAnalyzer.ELEVATED_DELTA_UT to WarnAmber,
            MagFieldAnalyzer.SPIKE_DELTA_UT to DangerRed,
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
