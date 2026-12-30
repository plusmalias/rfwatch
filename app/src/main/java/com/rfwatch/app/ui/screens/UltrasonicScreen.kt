package com.rfwatch.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.ToneKind
import com.rfwatch.core.cs.UltrasonicDetector
import com.rfwatch.core.cs.UltrasonicResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LISTEN_MS = 20_000L

/**
 * On-demand ultrasonic beacon check. Listens with the microphone for 20 s while this screen is
 * open (never in the background), analyses 17–22 kHz in memory with [UltrasonicDetector] and
 * throws the audio away — nothing is recorded to storage. Results go to the event log.
 */
@Composable
fun UltrasonicScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val supportsUnprocessed = remember(context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var result by remember { mutableStateOf<UltrasonicResult?>(null) }
    var usedVoiceFallback by remember { mutableStateOf(!supportsUnprocessed) }
    var message by remember { mutableStateOf<String?>(null) }
    val running = job?.isActive == true
    KeepScreenOn(running)

    fun start() {
        result = null; message = null; progress = 0f
        job = scope.launch {
            val self = coroutineContext[Job]
            val r = runCatching { listen(context) { progress = it } }
            if (job !== self) return@launch // stopped and started again: the new run owns the screen state
            r.onSuccess { outcome ->
                if (outcome == null) message = "Check interrupted — keep this screen open for the full 20 s."
                else {
                    result = outcome.result
                    usedVoiceFallback = outcome.voiceFallback
                    vm.logUltrasonicCheck(outcome.result)
                }
            }.onFailure {
                message = if (it is kotlinx.coroutines.CancellationException) "Check stopped — no result (keep this screen open for the full 20 s)."
                else "No result. ${it.message?.replaceFirstChar(Char::uppercase) ?: "The microphone couldn't be used"}. Close other apps that use the microphone and try again."
            }
            job = null
        }
    }

    var refused by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refused = !granted
        if (granted) start() else message = "Microphone permission is needed for this check (choose \"Only this time\"). If Android doesn't ask again, turn it on in this app's settings, under Permissions."
    }

    // Android silences the mic for apps in the background — stop rather than report a false all-clear.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) job?.cancel() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); job?.cancel() }
    }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("ULTRASONIC BEACON CHECK", fontSize = 10.sp, color = RadarCyan, letterSpacing = 1.2.sp)
            Text("Hidden 17–22 kHz tones", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Some ads, TV programmes and shops have played high tones most people can't hear, so that apps on nearby phones " +
                    "can tell what you watch or where you are. This listens for 20 s and looks for them. Audio is analysed in memory and thrown away; nothing is recorded.",
                fontSize = 12.sp, color = ConsoleMuted,
            )
        }
        item {
            if (running) {
                OutlinedButton(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Stop") }
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Text("Listening… ${((1 - progress) * LISTEN_MS / 1000).toInt()} s left — keep the phone still and this screen open.", fontSize = 12.sp, color = ConsoleMuted)
            } else {
                Button(onClick = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                }, modifier = Modifier.fillMaxWidth()) { Text(if (result == null) "Listen for 20 s" else "Listen again") }
                Text("Tip: when Android asks, choose \"Only this time\" — the app never needs the mic otherwise.", fontSize = 10.sp, color = ConsoleMuted)
            }
            message?.let { Text(it, fontSize = 12.sp, color = WarnAmber, modifier = Modifier.padding(top = 6.dp)) }
            if (refused && !running) OutlinedButton(onClick = { com.rfwatch.app.ui.openAppSettings(context) }) { Text("Open settings") }
        }
        if (usedVoiceFallback) {
            item {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ConsolePanel),
                    border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.55f)),
                ) {
                    Text(
                        "This phone doesn't offer apps raw microphone sound, so the check uses the next best kind. Faint tones may be missed.",
                        fontSize = 11.5.sp,
                        color = WarnAmber,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
        result?.let { r -> item { ResultCard(r) } }
        if (result?.beaconLike == true) item {
            StepCard(
                "What to do now",
                listOf(
                    "This doesn't prove you're being tracked. A tone only matters if an app on your phone is listening for it.",
                    "An app can only listen if it may use the microphone. In your phone's Settings, open the microphone permission list and turn it off for apps that don't need it.",
                    "To find where it comes from, turn off the TV, speakers and other devices one at a time and listen again.",
                ),
            )
        }
        item {
            StepCard(
                "Good to know",
                listOf(
                    "Beacon-like: different tones that follow each other or take turns, which is how data is sent.",
                    "Pulsing: one tone going on and off. Pest repellers and some sensors do this too.",
                    "Steady: one constant tone, usually a charger, LED light, TV or monitor.",
                    "A beacon that plays outside these 20 seconds is missed. So is any tone too high or too faint for the phone's mic.",
                    "This can't find hidden microphones or tell you whether someone is listening to you.",
                ),
            )
        }
    }
}

@Composable
private fun ResultCard(r: UltrasonicResult) {
    val verdict = ultrasonicVerdict(r)
    val tone = verdict.tone.color()
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = ConsolePanel),
        border = BorderStroke(1.dp, tone.copy(alpha = 0.7f)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(verdict.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = tone)
            r.tones.forEach { t ->
                Text(
                    "${"%.2f".format(t.freqHz / 1000)} kHz · ${when (t.kind) { ToneKind.BEACON_LIKE -> "on and off"; ToneKind.STEADY -> "steady"; ToneKind.BRIEF -> "brief" }} · +${t.snrDb.toInt()} dB above noise · " +
                        "present ${(t.presence * 100).toInt()}% of the time · ${t.bursts} burst(s)",
                    fontSize = 12.sp,
                )
            }
            if (r.alternatingGroup) Text("Several tones take turns. That's how data is sent.", fontSize = 12.sp, color = DangerRed)
            if (r.sequencePitches > 0) Text("${r.sequencePitches} different tones came one after another. That's how data is sent.", fontSize = 12.sp, color = DangerRed)
            Text(
                "Band ${"%.1f".format(r.bandLowHz / 1000)}–${"%.1f".format(r.bandHighHz / 1000)} kHz · ${r.sampleRate} Hz · ${r.frames} frames · " +
                    "mic level in band ${(r.bandFloorDb - r.speechFloorDb).toInt()} dB vs speech band",
                fontSize = 10.sp, color = ConsoleMuted,
            )
            Text(
                if (r.micMayMiss) "This phone's mic isn't known to hear tones this high, so finding nothing here doesn't mean nothing is there."
                else "The phone's maker says its mic hears 18.5 to 20 kHz, where the known beacons play. Outside that it may hear less.",
                fontSize = 11.sp, color = if (r.micMayMiss) WarnAmber else ConsoleMuted,
            )
        }
    }
}

private data class ListenOutcome(val result: UltrasonicResult, val voiceFallback: Boolean)

/** Records [LISTEN_MS] of audio and analyses it; null when cancelled (e.g. app left the screen). */
@SuppressLint("MissingPermission") // caller checks RECORD_AUDIO
private suspend fun listen(context: Context, onProgress: (Float) -> Unit): ListenOutcome? = withContext(Dispatchers.Default) {
    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    val source = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    var rec: AudioRecord? = null
    var rate = 0
    for (r in intArrayOf(48_000, 44_100)) {
        val min = AudioRecord.getMinBufferSize(r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) continue
        val a = AudioRecord(source, r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, r * 2)) // 1 s, so a busy phone doesn't drop audio
        if (a.state == AudioRecord.STATE_INITIALIZED) { rec = a; rate = r; break } else a.release()
    }
    val recorder = rec ?: error("no supported sample rate")
    val detector = UltrasonicDetector(rate)
    val buf = ShortArray(4096)
    try {
        recorder.startRecording()
        val start = SystemClock.elapsedRealtime() // changing the phone's clock must not stretch or cut the check
        var samples = 0L
        var nonZero = 0L
        var silence = 0L
        var longestSilence = 0L
        while (isActive && SystemClock.elapsedRealtime() - start < LISTEN_MS) {
            val n = recorder.read(buf, 0, buf.size)
            if (n < 0) error("the microphone stopped (code $n)")
            samples += n
            for (i in 0 until n) {
                if (buf[i] != 0.toShort()) { nonZero++; silence = 0 } else if (++silence > longestSilence) longestSilence = silence
            }
            if (n > 0) detector.feedPcm16(buf, n)
            withContext(Dispatchers.Main) { onProgress(((SystemClock.elapsedRealtime() - start).toFloat() / LISTEN_MS).coerceAtMost(1f)) }
        }
        if (!isActive) return@withContext null
        val micRated = am.getProperty(AudioManager.PROPERTY_SUPPORT_MIC_NEAR_ULTRASOUND) == "true"
        val heard = detector.result().copy(micRated = micRated)
        // A beacon heard before the mic cut out was still heard; only "nothing found" needs the whole recording.
        if (!heard.beaconLike) recordingProblem(samples, nonZero, LISTEN_MS * rate / 1000, longestSilence)?.let { error(it) }
        val res = heard.also {
            android.util.Log.i("RFWatchUltra", "source=${if (unprocessed) "UNPROCESSED" else "VOICE_RECOGNITION"} " + it.summary() +
                " | floors band ${it.bandFloorDb.toInt()} dB speech ${it.speechFloorDb.toInt()} dB")
        }
        ListenOutcome(res, voiceFallback = !unprocessed)
    } finally {
        runCatching { recorder.stop() }
        recorder.release()
    }
}
