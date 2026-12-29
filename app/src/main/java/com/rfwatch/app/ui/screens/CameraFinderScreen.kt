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
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.WarnAmber

/** A small saturated bright spot in the frame, in display-normalised coordinates (0..1). */
private data class Spot(
    val x: Float,
    val y: Float,
    val sizePx: Int,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val contrast: Int = 0,
) {
    val elapsedMs: Long get() = (lastSeenMs - firstSeenMs).coerceAtLeast(0L)
}

private const val STEADY_MS = 700L
private const val MIN_SPOT_CELLS = 2

private enum class FinderMode(val label: String) { IR("IR finder (front camera)"), LENS("Lens finder (back camera + torch)") }

/**
 * Hidden-camera finder for cameras that don't transmit (SD-card recorders):
 *  - IR: many front cameras lack an IR-cut filter, so a night-vision camera's IR LEDs show as
 *    bright purple/white points in a dark room.
 *  - Lens: with the torch on, a lens reflects light straight back as a sharp glint.
 * Frames are analysed on-device for small saturated spots that persist across frames; nothing is
 * recorded or saved.
 */
@Composable
fun CameraFinderScreen(vm: com.rfwatch.app.ui.RfWatchViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var refused by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; refused = !it }
    var camera by remember { mutableStateOf(CameraState.STARTING) }
    var attempt by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) {
                granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    var mode by remember { mutableStateOf(FinderMode.IR) }
    var spots by remember { mutableStateOf<List<Spot>>(emptyList()) }
    var brightness by remember { mutableStateOf(0) }
    var busyScene by remember { mutableStateOf(false) }
    var blank by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("CAMERA FINDER", fontSize = 10.sp, color = DangerRed, letterSpacing = 1.2.sp)
        Text("Find cameras that don't transmit", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Text(
            when (mode) {
                FinderMode.IR -> "Turn the room lights OFF. Point the screen side of the phone around the room slowly — smoke alarms, " +
                    "clocks, chargers, vents, toys, picture frames. Night-vision cameras' infrared LEDs appear as steady bright purple/white " +
                    "dots (circled). TV remotes flash IR too — press one at the phone to confirm the front camera sees IR."
                FinderMode.LENS -> "Dim the room. The torch is on: sweep slowly from 1–3 m away and watch for a tiny sharp glint that stays " +
                    "put as you move — a lens reflecting light straight back (circled). Check anything with a small hole: clocks, " +
                    "chargers, USB bricks, smoke alarms, screws, plush toys, shower heads."
            },
            fontSize = 12.sp, color = ConsoleMuted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FinderMode.entries.forEach { m -> FilterChip(selected = mode == m, onClick = { mode = m; spots = emptyList(); busyScene = false }, label = { Text(m.label, fontSize = 12.sp) }) }
        }
        if (!granted) {
            Text("Camera access is needed for this tool only. Frames are analysed live and never saved.", fontSize = 12.sp)
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            // After two refusals Android stops asking and the button above does nothing.
            if (refused) {
                Text("Camera access was refused. If Android doesn't ask again, turn it on in this app's settings, under Permissions.", fontSize = 12.sp, color = WarnAmber)
                Button(onClick = { com.rfwatch.app.ui.openAppSettings(context) }) { Text("Open settings") }
            }
        } else {
            Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f)) {
                key(attempt) {
                    CameraPreview(
                        mode,
                        onState = { camera = it; if (it != CameraState.RUNNING) { spots = emptyList(); busyScene = false } },
                    ) { a ->
                        spots = a.spots
                        brightness = a.meanBrightness
                        busyScene = a.busy
                        blank = a.blank
                    }
                }
                Canvas(Modifier.fillMaxSize()) {
                    spots.forEach { s ->
                        val c = if (s.elapsedMs >= STEADY_MS && !busyScene) DangerRed else WarnAmber
                        drawCircle(c, radius = 28f + s.sizePx, center = Offset(s.x * size.width, s.y * size.height), style = Stroke(4f))
                    }
                }
            }
            val steady = spots.count { it.elapsedMs >= STEADY_MS }
            Text(
                when {
                    camera == CameraState.FAILED -> "The camera isn't running, so nothing is being checked. Another app may be using it, or camera access is turned off."
                    camera == CameraState.STARTING -> "Starting the camera…"
                    blank -> "The picture is completely black. If it stays black with a light on, camera access is turned off in Android's quick settings and nothing is being checked."
                    mode == FinderMode.IR && brightness > 90 -> "Room is too bright (${brightness}/255) — turn the lights off for the IR finder."
                    busyScene -> "Busy scene — multiple bright points detected (screens or lights). Findings downgraded to info; dim them and sweep again."
                    steady > 0 -> "$steady steady bright spot(s) (≥700 ms) circled red — look closely at what's there. Amber = brief / flickering."
                    spots.isNotEmpty() -> "${spots.size} brief bright spot(s) — hold steady to see if they persist for 700 ms."
                    else -> "No candidate spots right now. Sweep slowly."
                },
                fontSize = 13.sp,
                color = when {
                    camera == CameraState.FAILED || (blank && camera == CameraState.RUNNING) || busyScene -> WarnAmber
                    steady > 0 -> DangerRed
                    else -> ConsoleMuted
                },
            )
            if (camera == CameraState.FAILED) Button(onClick = { attempt++ }) { Text("Try again") }
            Text("False alarms: power LEDs, reflections off glass/metal, street lights. A real camera lens glint stays a pin-point as you move; IR LEDs often show as a small cluster.", fontSize = 11.sp, color = ConsoleMuted)
        }
    }
}

private data class Analysis(val spots: List<Spot>, val meanBrightness: Int, val busy: Boolean, val blank: Boolean)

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

private enum class CameraState { STARTING, RUNNING, FAILED }

@SuppressLint("MissingPermission")
@Composable
private fun CameraPreview(mode: FinderMode, onState: (CameraState) -> Unit, onAnalysis: (Analysis) -> Unit) {
    val context = LocalContext.current
    val textureView = remember { TextureView(context) }
    // Released in the lifecycle callback itself: recomposition is paused once the app is stopped, so it can't be left to that.
    LifecycleStartEffect(mode) {
        onState(CameraState.STARTING)
        val thread = HandlerThread("rfwatch-finder").apply { start() }
        val handler = Handler(thread.looper)
        val main = Handler(context.mainLooper)
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val facing = if (mode == FinderMode.IR) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        // These throw when the camera service is unavailable or the camera is disabled by policy.
        val cameraId = runCatching {
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing } ?: cm.cameraIdList.firstOrNull()
        }.getOrNull()
        val orientation = cameraId?.let { runCatching { cm.getCameraCharacteristics(it).get(CameraCharacteristics.SENSOR_ORIENTATION) }.getOrNull() } ?: 90
        val reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2)
        val tracker = SpotTracker(orientation, mirrored = facing == CameraCharacteristics.LENS_FACING_FRONT)
        // Camera callbacks and dispose all run on the main thread, so a camera that opens after dispose is always closed.
        var disposed = false
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        fun fail() { if (!disposed) onState(CameraState.FAILED) }
        reader.setOnImageAvailableListener({ r ->
            r.acquireLatestImage()?.use { img ->
                val plane = img.planes[0]
                val analysis = tracker.analyse(plane.buffer, img.width, img.height, plane.rowStride)
                main.post {
                    if (disposed) return@post // a late frame from the previous mode
                    onState(CameraState.RUNNING)
                    onAnalysis(analysis)
                }
            }
        }, handler)

        fun start(texture: SurfaceTexture) {
            val id = cameraId ?: return fail()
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
                                    session = s
                                    runCatching {
                                        val req = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(preview); addTarget(reader.surface)
                                            if (mode == FinderMode.LENS) set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                                        }
                                        s.setRepeatingRequest(req.build(), null, handler)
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

/**
 * Finds small saturated bright blobs in the luma plane (downsampled), and tracks how many
 * consecutive frames each persists — a steady pin-point is what an IR LED or lens glint looks like.
 */
private class SpotTracker(private val sensorOrientation: Int, private val mirrored: Boolean) {
    private var previous: List<Spot> = emptyList()
    private val blankWatch = BlankWatch()
    /** True when the frame has many bright pin-points (screens, fairy lights) — results are less reliable. */
    @Volatile var busy = false

    private companion object {
        const val MAX_SPOT_CELLS = 3
        const val RING = 4
        const val MIN_CONTRAST = 90
        const val BUSY_SCENE_SPOTS = 6
    }

    fun analyse(
        buf: java.nio.ByteBuffer,
        w: Int,
        h: Int,
        rowStride: Int,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ): Analysis {
        val step = 4
        val gw = w / step; val gh = h / step
        val lum = IntArray(gw * gh)
        var sum = 0L
        for (gy in 0 until gh) for (gx in 0 until gw) {
            val v = buf.get(gy * step * rowStride + gx * step).toInt() and 0xFF
            lum[gy * gw + gx] = v; sum += v
        }
        val mean = (sum / lum.size).toInt()
        val threshold = maxOf(235, mean + 90)
        val seen = BooleanArray(lum.size)
        val blobs = ArrayList<Spot>()
        for (i in lum.indices) {
            if (seen[i] || lum[i] < threshold) continue
            // Flood-fill the bright blob.
            val stack = ArrayDeque<Int>().apply { add(i) }
            var count = 0; var sx = 0; var sy = 0; var peak = 0
            seen[i] = true
            while (stack.isNotEmpty()) {
                val p = stack.removeLast()
                count++; sx += p % gw; sy += p / gw; peak = maxOf(peak, lum[p])
                val px = p % gw; val py = p / gw
                for ((dx, dy) in arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val nx = px + dx; val ny = py + dy
                    if (nx !in 0 until gw || ny !in 0 until gh) continue
                    val q = ny * gw + nx
                    if (!seen[q] && lum[q] >= threshold) { seen[q] = true; stack.add(q) }
                }
            }
            // Pin-points of 2–3 cells only: rejects single hot sensor pixels as well as screens/lamps.
            if (count < MIN_SPOT_CELLS || count > MAX_SPOT_CELLS) continue
            val cx = sx / count; val cy = sy / count
            // Local contrast: a lens glint / IR LED is far brighter than a ring around it; bright
            // text on a screen is not, because its surroundings are bright too.
            var ringSum = 0; var ringN = 0
            for (dy in -RING..RING) for (dx in -RING..RING) {
                if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != RING) continue
                val x = cx + dx; val y = cy + dy
                if (x !in 0 until gw || y !in 0 until gh) continue
                ringSum += lum[y * gw + x]; ringN++
            }
            val contrast = peak - (if (ringN > 0) ringSum / ringN else mean)
            if (contrast < MIN_CONTRAST) continue
            val (dx, dy) = toDisplay((cx + 0.5f) / gw, (cy + 0.5f) / gh)
            blobs += Spot(dx, dy, count, nowMs, nowMs, contrast)
        }
        busy = blobs.size > BUSY_SCENE_SPOTS
        blobs.sortByDescending { it.contrast }
        // Persistence by elapsed time: a blob near one from the previous frame keeps its firstSeenMs.
        val tracked = blobs.take(if (busy) 4 else 8).map { b ->
            val prev = previous.minByOrNull { (it.x - b.x) * (it.x - b.x) + (it.y - b.y) * (it.y - b.y) }
            if (prev != null && kotlin.math.hypot((prev.x - b.x).toDouble(), (prev.y - b.y).toDouble()) < 0.06) {
                b.copy(firstSeenMs = prev.firstSeenMs, lastSeenMs = nowMs)
            } else {
                b
            }
        }
        previous = tracked
        return Analysis(tracked, mean, busy, blank = blankWatch.update(frameIsBlank(lum), nowMs))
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
