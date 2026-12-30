package com.rfwatch.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rfwatch.app.repo.CheckKinds
import com.rfwatch.app.ui.screens.spyware.Fold
import com.rfwatch.app.ui.screens.spyware.HowThisWorks
import com.rfwatch.app.ui.screens.spyware.KeepFromOtherApps
import com.rfwatch.app.ui.screens.spyware.RowCard
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.CameraCheck
import com.rfwatch.core.cs.CameraCheckLog
import com.rfwatch.core.cs.CameraFind
import com.rfwatch.core.cs.InfraredTest
import com.rfwatch.core.cs.SpotBlob
import com.rfwatch.core.cs.SpotFinder
import com.rfwatch.core.cs.SpotFrame
import com.rfwatch.core.cs.SpotState
import com.rfwatch.core.cs.SpotTracker
import com.rfwatch.core.cs.TorchTestResult
import com.rfwatch.core.cs.TrackedSpot
import com.rfwatch.core.cs.torchTest
import java.text.DateFormat
import java.util.Date

/**
 * Guided look for hidden cameras that needs no radio signal, so it also covers ones that only record to a card:
 *  - Infrared: some phone cameras show the infrared LEDs of a night-vision camera as small lights in a dark room.
 *  - Lens: with the torch on, a lens sends the light straight back as a sharp glint.
 * Pictures are looked at on the phone and never kept. What was found is the person's own answer, saved with how long
 * each view could really show something.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CameraFinderScreen(vm: com.rfwatch.app.ui.RfWatchViewModel, modifier: Modifier = Modifier) {
    KeepFromOtherApps()
    val context = LocalContext.current
    val view = LocalView.current
    fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var refused by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; refused = !it }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_START) granted = allowed() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    var mode by rememberSaveable { mutableStateOf(FinderMode.IR) }
    var irFront by rememberSaveable { mutableStateOf(true) }
    var frontTest by rememberSaveable { mutableStateOf(InfraredTest.NOT_TRIED) }
    var backTest by rememberSaveable { mutableStateOf(InfraredTest.NOT_TRIED) }
    var frontMs by rememberSaveable { mutableLongStateOf(0L) }
    var backMs by rememberSaveable { mutableLongStateOf(0L) }
    var lensMs by rememberSaveable { mutableLongStateOf(0L) }
    var looked by rememberSaveable { mutableStateOf(intArrayOf()) }
    var note by rememberSaveable { mutableStateOf("") }
    var saved by rememberSaveable { mutableStateOf<CameraFind?>(null) }
    var savedAtMs by rememberSaveable { mutableLongStateOf(0L) }
    val infrared = if (irFront) frontTest else backTest

    var camera by remember { mutableStateOf(CameraState.STARTING) }
    var attempt by remember { mutableIntStateOf(0) }
    var hasTorch by remember { mutableStateOf(true) }
    var picture by remember { mutableStateOf<Picture?>(null) }
    var lastPictureMs by remember { mutableLongStateOf(0L) }
    var torchResult by remember { mutableStateOf<String?>(null) }
    var torchTesting by remember { mutableStateOf(false) }
    val control = remember { FinderControl() }
    fun restart() { picture = null; camera = CameraState.STARTING; torchResult = null; torchTesting = false; lastPictureMs = 0L }

    KeepScreenOn(granted && saved == null)

    val status = finderStatus(camera, picture?.blank == true, mode, picture?.frame, picture?.spots.orEmpty(), infrared)
    // In the infrared view the screen faces away from the person, so a new steady light is also felt.
    val steadyId = picture?.takeIf { it.frame?.busy == false }?.spots?.filter { it.state == SpotState.STEADY && it.stillMs < STILL_ON_SCREEN_MS }?.maxOfOrNull { it.id }
    var feltId by remember(mode, irFront, attempt) { mutableIntStateOf(0) }
    LaunchedEffect(steadyId) {
        if (steadyId != null && steadyId > feltId) { feltId = steadyId; view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("CHECK A PLACE", fontSize = 10.sp, color = WarnAmber, letterSpacing = 1.2.sp)
        Text("Hidden camera finder", Modifier.semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

        saved?.let { found ->
            SavedCheck(found, savedAtMs, vm) {
                saved = null; looked = intArrayOf(); note = ""; frontMs = 0; backMs = 0; lensMs = 0; restart()
            }
            return@Column
        }
        // The Protect line for these says to tap for what to do.
        val last = vm.latestChecks.collectAsState().value[CheckKinds.CAMERA]
        val lastFind = last?.let { CameraCheckLog.read(it.detail)?.found }
        if (last != null && (lastFind == CameraFind.CAMERA || lastFind == CameraFind.UNSURE)) {
            PlacePanel("Last check, ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last.timestampMs))}", WarnAmber.copy(alpha = 0.6f)) {
                Text(if (lastFind == CameraFind.CAMERA) "You found a camera." else "You saw something you weren't sure about.", fontSize = 14.sp, color = if (lastFind == CameraFind.CAMERA) DangerRed else WarnAmber)
                Text(last.detail, fontSize = 12.sp, color = ConsoleMuted)
            }
            FoundCameraAdvice()
        } else if (last == null) Text("No check saved yet.", Modifier.semantics { heading() }, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        else Text("Last check, ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last.timestampMs))}: ${last.detail} A camera can still be missed.", Modifier.semantics { heading() }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

        Text(
            when (mode) {
                FinderMode.IR -> "Next: turn the lights off. Point this camera slowly at each place below, from 1 to 2 metres."
                FinderMode.LENS -> "Next: dim the room. Hold the phone at eye level and point it slowly at each place below, from 1 to 3 metres."
            },
            fontSize = 13.sp,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FinderMode.entries.forEach { m -> FilterChip(selected = mode == m, onClick = { if (mode != m) { mode = m; restart() } }, label = { Text(m.label, fontSize = 12.sp) }) }
        }
        if (mode == FinderMode.IR) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(true to "Front camera", false to "Back camera").forEach { (front, label) ->
                FilterChip(selected = irFront == front, onClick = { if (irFront != front) { irFront = front; restart() } }, label = { Text(label, fontSize = 12.sp) })
            }
        }

        if (!granted) {
            Text("Camera access is needed for this tool only. Pictures are looked at on this phone and never kept.", fontSize = 13.sp)
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            // After two refusals Android stops asking and the button above does nothing.
            if (refused) {
                Text("Camera access was refused. If Android doesn't ask again, turn it on in this app's settings, under Permissions.", fontSize = 13.sp, color = WarnAmber)
                Button(onClick = { com.rfwatch.app.ui.openAppSettings(context) }) { Text("Open settings") }
            }
        } else {
            Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).semantics(mergeDescendants = true) { contentDescription = "Live camera picture. ${status.text}" }) {
                key(attempt) {
                    CameraPreview(
                        mode, front = mode == FinderMode.IR && irFront, control,
                        onState = { camera = it; if (it != CameraState.RUNNING) { picture = null; lastPictureMs = 0L; torchTesting = false } },
                        onTorch = { hasTorch = it },
                    ) { p ->
                        val now = SystemClock.elapsedRealtime()
                        // Only time in which this view could have shown something counts as looking.
                        if (lastPictureMs > 0 && p.frame != null && pictureUsable(CameraState.RUNNING, p.blank, mode, p.frame.mean, p.frame.busy, hasTorch)) {
                            val step = (now - lastPictureMs).coerceIn(0, 300)
                            when { mode == FinderMode.LENS -> lensMs += step; irFront -> frontMs += step; else -> backMs += step }
                        }
                        lastPictureMs = now
                        if (p.frame != null) picture = p
                    }
                }
                Canvas(Modifier.fillMaxSize()) {
                    val busy = picture?.frame?.busy == true
                    picture?.spots?.forEach { s ->
                        val steady = s.state == SpotState.STEADY && !busy && s.stillMs < STILL_ON_SCREEN_MS
                        drawCircle(
                            if (steady) DangerRed else WarnAmber,
                            radius = 28f + s.blob.sizePx * size.width / 480f / 2, center = Offset(s.blob.x * size.width, s.blob.y * size.height),
                            style = Stroke(if (steady) 6f else 3f),
                        )
                    }
                }
            }
            Text(status.text, fontSize = 14.sp, color = status.tone.color())
            if (camera == CameraState.FAILED) Button(onClick = { restart(); attempt++ }) { Text("Try again") }
            if (mode == FinderMode.LENS && camera == CameraState.RUNNING && !hasTorch) {
                Text("This phone has no torch next to its camera. Hold another torch right beside it, or this view can't find a lens.", fontSize = 13.sp, color = WarnAmber)
            }

            if (mode == FinderMode.IR) {
                PlacePanel("Can this camera see infrared?", if (infrared == InfraredTest.SEEN) OkGreen.copy(alpha = 0.5f) else WarnAmber.copy(alpha = 0.6f)) {
                    Text(
                        when (infrared) {
                            InfraredTest.NOT_TRIED -> "Many phones block it, so test first. Point a TV remote at this camera and hold a button. Does a light flash on the screen?"
                            InfraredTest.SEEN -> "Yes, it showed the remote's infrared. A camera with weaker or different infrared can still be missed."
                            InfraredTest.NOT_SEEN -> "It didn't show the remote. Try the ${if (irFront) "back" else "front"} camera, or another remote: some use radio, not infrared. " +
                                "If nothing shows, this view can't be relied on. Use the torch view."
                        },
                        fontSize = 13.sp,
                    )
                    if (infrared == InfraredTest.NOT_TRIED && picture?.spots.orEmpty().any { it.state == SpotState.FLASHING }) Text("A flashing light is in view now.", fontSize = 13.sp, color = OkGreen)
                    fun answer(t: InfraredTest) { if (irFront) frontTest = t else backTest = t }
                    if (infrared == InfraredTest.NOT_TRIED) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { answer(InfraredTest.SEEN) }) { Text("Yes, it flashed") }
                        OutlinedButton(onClick = { answer(InfraredTest.NOT_SEEN) }) { Text("No, nothing") }
                    } else OutlinedButton(onClick = { answer(InfraredTest.NOT_TRIED) }) { Text("Test again") }
                }
            }

            RowCard(listOf({ Fold("Is that light a camera?") {
                if (mode == FinderMode.IR) {
                    Text("Look at the same spot with your own eyes.", fontSize = 13.sp)
                    Text("• You see the light too: it's an ordinary lamp or status light. Check what it belongs to.", fontSize = 12.sp, color = ConsoleMuted)
                    Text("• You see nothing there: it's probably infrared. Night-vision cameras use it, and so do alarm motion sensors, some TV boxes and laptops. Look for a lens.", fontSize = 12.sp, color = ConsoleMuted)
                } else {
                    Text("Move a little to each side. A lens keeps glinting from the same point. A shiny edge slides along or vanishes.", fontSize = 13.sp)
                    if (hasTorch) {
                        Text("Or keep the light in view, hold still and let the app switch the torch off for a second.", fontSize = 12.sp, color = ConsoleMuted)
                        OutlinedButton(
                            enabled = !torchTesting && camera == CameraState.RUNNING && picture?.spots?.isNotEmpty() == true,
                            onClick = {
                                torchResult = null
                                torchTesting = control.torchTest { torchTesting = false; torchResult = torchTestText(it) }
                            },
                        ) { Text(if (torchTesting) "Hold still…" else "Torch off for a second") }
                        torchResult?.let { Text(it, fontSize = 13.sp, color = WarnAmber) }
                    }
                }
            } }))
        }

        PlacePanel("Places to look (${looked.size} of ${CameraCheck.PLACES.size})") {
            Text("Look for a small hole, a glossy dot, or a thing that faces the bed or bathroom for no reason. Tick what you've looked at.", fontSize = 12.sp, color = ConsoleMuted)
            CameraCheck.PLACES.forEachIndexed { i, place ->
                Row(
                    Modifier.fillMaxWidth().toggleable(i in looked, role = Role.Checkbox) { on -> looked = if (on) looked + i else looked.filter { it != i }.toIntArray() },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = i in looked, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                    Text(place, fontSize = 13.sp)
                }
            }
        }

        PlacePanel("Finish and save") {
            val check = { found: CameraFind ->
                val (irSeconds, test) = infraredLook(frontMs, frontTest, backMs, backTest)
                CameraCheck(found, looked.toSet(), irSeconds, (lensMs / 1000).toInt(), test, note)
            }
            fun save(found: CameraFind) {
                savedAtMs = System.currentTimeMillis(); saved = found
                vm.logCheck(CheckKinds.CAMERA, CameraCheckLog.line(check(found)))
            }
            val c = check(CameraFind.NOTHING)
            Text("Looked for ${c.irSeconds} s in the dark and ${c.lensSeconds} s with the torch. Only time when the picture could show something counts.", fontSize = 12.sp, color = ConsoleMuted)
            OutlinedTextField(note, { note = it.take(300) }, Modifier.fillMaxWidth(), label = { Text("Which room, and what you saw (optional)") })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { save(CameraFind.NOTHING) }, enabled = c.canSave) { Text("I saw nothing") }
                OutlinedButton(onClick = { save(CameraFind.UNSURE) }) { Text("I'm not sure") }
                Button(onClick = { save(CameraFind.CAMERA) }) { Text("I found a camera") }
            }
            if (!c.canSave) Text("\u201cI saw nothing\u201d needs at least ${CameraCheck.MIN_SECONDS} seconds of looking and one place ticked.", fontSize = 12.sp, color = ConsoleMuted)
        }
        Text("If you still feel watched, trust that and cover or avoid the spot, or ask for a professional search.", fontSize = 13.sp)
        if (lastFind != CameraFind.CAMERA && lastFind != CameraFind.UNSURE) FoundCameraAdvice()
        HowThisWorks {
            Text(
                when (mode) {
                    FinderMode.IR -> "Night-vision cameras light the room with infrared, which can show here as small white or purple lights. The phone buzzes when it sees a steady one."
                    FinderMode.LENS -> "A lens sends the torch straight back as a tiny sharp glint. Go over each thing from more than one angle."
                },
                fontSize = 13.sp, color = ConsoleMuted,
            )
            Text("What this can't find", Modifier.semantics { heading() }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "A camera behind dark glass or a mirror, one with its lens turned away, or one with no infrared or infrared your phone blocks. " +
                    "Tests of apps like this one found that they miss cameras.",
                fontSize = 12.sp, color = ConsoleMuted,
            )
        }
    }
}

@Composable
private fun SavedCheck(found: CameraFind, savedAtMs: Long, vm: com.rfwatch.app.ui.RfWatchViewModel, onNew: () -> Unit) {
    val row = vm.latestChecks.collectAsState().value[CheckKinds.CAMERA]?.takeIf { it.timestampMs >= savedAtMs }
    val (text, tone) = when (found) {
        CameraFind.NOTHING -> "You saw nothing in the places you ticked. That doesn't prove there is no camera." to VerdictTone.UNKNOWN
        CameraFind.UNSURE -> "You saw something you're not sure about. Look again in better light, or ask someone to look with you." to VerdictTone.WARN
        CameraFind.CAMERA -> "You found a camera. Take the steps below." to VerdictTone.DANGER
    }
    PlacePanel("Result, ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(savedAtMs))}", tone.color().copy(alpha = 0.6f)) {
        Text(text, fontSize = 15.sp, color = tone.color())
        if (row != null) Text("Saved to the event log: ${row.detail}", fontSize = 12.sp, color = ConsoleMuted)
        else Text("Not in the event log yet. If this stays, take a screenshot.", fontSize = 12.sp, color = WarnAmber)
    }
    if (found != CameraFind.NOTHING) FoundCameraAdvice()
    else Text("Room sweep listens for cameras that send Wi-Fi or Bluetooth. Run it too: each finds cameras the other can't.", fontSize = 13.sp)
    Button(onClick = onNew) { Text("New check") }
}

/** One analysed picture. [frame] is null while the torch test has the torch off. */
private class Picture(val frame: SpotFrame?, val spots: List<TrackedSpot>, val blank: Boolean)

/** Lets the screen ask the running camera for a torch test. */
private class FinderControl {
    @Volatile var start: (((TorchTestResult?) -> Unit) -> Boolean)? = null
    fun torchTest(done: (TorchTestResult?) -> Unit): Boolean = start?.invoke(done) ?: false
}

/**
 * True when every sampled pixel is practically the same black. That is what Android sends while camera access is
 * turned off in quick settings (Android 12+); it reports no error. A working sensor in a dark room usually shows more noise.
 */
internal fun frameIsBlank(lum: IntArray): Boolean {
    if (lum.isEmpty()) return false
    val darkest = lum.min()
    return darkest <= VIDEO_BLACK && lum.max() - darkest <= BLANK_SPREAD
}

/** Reports a black picture only once it has lasted: a camera's first frames, or a hand over it, can be black too. */
internal class BlankWatch(private val holdMs: Long = 1_000L) {
    private var sinceMs: Long? = null

    fun update(blank: Boolean, nowMs: Long): Boolean {
        if (!blank) { sinceMs = null; return false }
        val since = sinceMs ?: nowMs.also { sinceMs = it }
        return nowMs - since >= holdMs
    }
}

private const val VIDEO_BLACK = 16
private const val BLANK_SPREAD = 2

private const val TORCH_SETTLE_MS = 400L
private const val TORCH_OFF_MS = 1_100L

@SuppressLint("MissingPermission")
@Composable
private fun CameraPreview(
    mode: FinderMode, front: Boolean, control: FinderControl, onState: (CameraState) -> Unit, onTorch: (Boolean) -> Unit, onPicture: (Picture) -> Unit,
) {
    val context = LocalContext.current
    val textureView = remember { TextureView(context) }
    // Released in the lifecycle callback itself: recomposition is paused once the app is stopped, so it can't be left to that.
    LifecycleStartEffect(mode, front) {
        onState(CameraState.STARTING)
        val thread = HandlerThread("rfwatch-finder").apply { start() }
        val handler = Handler(thread.looper)
        val main = Handler(context.mainLooper)
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        // These throw when the camera service is unavailable or the camera is disabled by policy.
        val ids = runCatching { cm.cameraIdList.toList() }.getOrNull()
        fun <T> about(id: String, key: CameraCharacteristics.Key<T>): T? = runCatching { cm.getCameraCharacteristics(id).get(key) }.getOrNull()
        val cameraId = ids?.firstOrNull { about(it, CameraCharacteristics.LENS_FACING) == facing }
        val orientation = cameraId?.let { about(it, CameraCharacteristics.SENSOR_ORIENTATION) } ?: 90
        val torch = mode == FinderMode.LENS && cameraId != null && about(cameraId, CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        onTorch(torch)
        val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
        val reading = FrameReader(orientation, mirrored = front, faintToo = mode == FinderMode.IR)
        // Camera callbacks and dispose all run on the main thread, so a camera that opens after dispose is always closed.
        var disposed = false
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var request: CaptureRequest.Builder? = null
        fun fail(state: CameraState = CameraState.FAILED) { if (!disposed) onState(state) }

        // Torch test state; only touched on the analysis thread.
        var offSince = 0L
        var before: List<SpotBlob> = emptyList()
        val during = ArrayList<List<SpotBlob>>()
        var onDone: ((TorchTestResult?) -> Unit)? = null
        // Exposure is held, so a light doesn't seem to appear just because the picture got darker.
        fun setTorch(s: CameraCaptureSession, r: CaptureRequest.Builder, on: Boolean): Boolean = runCatching {
            r.set(CaptureRequest.FLASH_MODE, if (on) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            r.set(CaptureRequest.CONTROL_AE_LOCK, !on)
            s.setRepeatingRequest(r.build(), null, handler)
        }.isSuccess
        fun endTest(s: CameraCaptureSession, r: CaptureRequest.Builder, result: TorchTestResult?) {
            offSince = 0L
            setTorch(s, r, on = true)
            reading.reset()
            val done = onDone; onDone = null
            main.post { if (!disposed) done?.invoke(result) }
        }
        if (torch) control.start = start@{ done ->
            val s = session ?: return@start false
            val r = request ?: return@start false
            handler.post {
                if (onDone != null) return@post
                onDone = done; before = reading.lastSpots; during.clear(); offSince = SystemClock.elapsedRealtime()
                if (before.isEmpty() || !setTorch(s, r, on = false)) endTest(s, r, null)
            }
        }

        reader.setOnImageAvailableListener({ r ->
            // The reader can be closed, or the picture taken back, while the camera shuts down.
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            val now = SystemClock.elapsedRealtime()
            val picture = image.use {
                runCatching {
                    if (offSince == 0L) reading.read(it, now)
                    else {
                        if (now - offSince >= TORCH_SETTLE_MS) during += reading.spotsOnly(it)
                        Picture(null, emptyList(), blank = false)
                    }
                }.getOrNull()
            } ?: return@setOnImageAvailableListener
            if (offSince > 0L && now - offSince >= TORCH_OFF_MS) {
                val s = session; val q = request
                if (s != null && q != null) endTest(s, q, torchTest(before, during.toList()))
            }
            main.post {
                if (disposed) return@post // a late frame from the previous mode
                onState(CameraState.RUNNING)
                onPicture(picture)
            }
        }, handler)

        fun start(texture: SurfaceTexture) {
            val id = cameraId ?: return fail(if (ids == null) CameraState.FAILED else CameraState.NOT_ON_PHONE)
            runCatching { device?.close() } // the surface was replaced while this screen stayed open
            device = null
            texture.setDefaultBufferSize(640, 480)
            val preview = Surface(texture)
            runCatching {
                cm.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(d: CameraDevice) {
                        if (disposed) { d.close(); return }
                        device = d
                        runCatching {
                            @Suppress("DEPRECATION")
                            d.createCaptureSession(listOf(preview, reader.surface), object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    if (disposed) return
                                    runCatching {
                                        val req = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(preview); addTarget(reader.surface)
                                            if (torch) set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                                        }
                                        s.setRepeatingRequest(req.build(), null, handler)
                                        request = req; session = s
                                    }.onFailure { fail() }
                                }
                                override fun onConfigureFailed(s: CameraCaptureSession) = fail()
                            }, main)
                        }.onFailure { fail() }
                    }
                    override fun onDisconnected(d: CameraDevice) { d.close(); if (device == null || device === d) fail() }
                    override fun onError(d: CameraDevice, error: Int) { d.close(); fail() }
                }, main)
            }.onFailure { fail() }
        }

        if (textureView.isAvailable) textureView.surfaceTexture?.let(::start)
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = start(st)
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        onStopOrDispose {
            disposed = true
            control.start = null
            textureView.surfaceTextureListener = null
            runCatching { session?.close() }
            runCatching { device?.close() }
            // On its own thread, so it can't be closed under a frame that is still being analysed.
            handler.post { reader.close() }
            thread.quitSafely()
        }
    }
    AndroidView(factory = { textureView }, modifier = Modifier.fillMaxSize())
}

/** Turns camera pictures into followed lights, placed as they appear in the upright preview. Used on the analysis thread only. */
private class FrameReader(private val sensorOrientation: Int, private val mirrored: Boolean, private val faintToo: Boolean) {
    private val tracker = SpotTracker()
    private val blankWatch = BlankWatch()
    private var bytes = ByteArray(0)
    var lastSpots: List<SpotBlob> = emptyList()
        private set

    fun reset() { tracker.reset(); lastSpots = emptyList() }

    fun read(img: Image, nowMs: Long): Picture {
        val frame = find(img)
        lastSpots = frame.spots
        return Picture(frame, tracker.update(frame.spots, nowMs), blankWatch.update(frameIsBlank(sample(img)), nowMs))
    }

    fun spotsOnly(img: Image): List<SpotBlob> = find(img).spots

    private fun find(img: Image): SpotFrame {
        val plane = img.planes[0]
        val buf = plane.buffer
        val need = plane.rowStride * img.height
        if (bytes.size != need) bytes = ByteArray(need)
        buf.rewind(); buf.get(bytes, 0, minOf(need, buf.remaining())) // the last row can come without its padding
        val f = SpotFinder.find(bytes, img.width, img.height, plane.rowStride, faintToo)
        return f.copy(spots = f.spots.map { s -> val (x, y) = toDisplay(s.x, s.y); s.copy(x = x, y = y) })
    }

    /** Every 8th pixel: enough to tell a switched-off camera from a dark room. */
    private fun sample(img: Image): IntArray {
        val stride = img.planes[0].rowStride
        val w = img.width / 8; val h = img.height / 8
        return IntArray(w * h) { bytes[it / w * 8 * stride + it % w * 8].toInt() and 0xFF }
    }

    /** Rotate sensor-normalised coordinates into the portrait preview. */
    private fun toDisplay(u: Float, v: Float): Pair<Float, Float> {
        val (x, y) = when (sensorOrientation) {
            90 -> (1f - v) to u
            270 -> v to (1f - u)
            180 -> (1f - u) to (1f - v)
            else -> u to v
        }
        return (if (mirrored) 1f - x else x) to y
    }
}
