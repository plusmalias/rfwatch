package com.rfwatch.core.cs

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class SpotShape {
    POINT,   // one tiny light: an LED or a lens glint
    CLUSTER, // several tiny lights close together, like the ring of infrared LEDs round a lens
    GLOW,    // a round light too big for a pin-point: infrared LEDs up close, or a small lamp
}

/** A small bright light in one frame. [x] and [y] run 0..1 across the sensor picture. */
data class SpotBlob(val x: Float, val y: Float, val sizePx: Int, val lights: Int, val contrast: Int, val shape: SpotShape)

/** [bigLights]: bright areas that are too large or too long to be judged (lamps, windows, screens, shiny edges). */
data class SpotFrame(val spots: List<SpotBlob>, val bigLights: Int, val mean: Int, val busy: Boolean)

/**
 * Finds small bright lights in a camera's brightness picture. Every pixel is looked at: a tiny LED covers only a few
 * pixels and is lost when the picture is thinned out first. Sizes are for a picture 640 pixels wide.
 * Tested on drawn pictures only, not measured on real cameras.
 */
object SpotFinder {
    private const val MIN_PIXELS = 3       // a single hot pixel is not a light
    private const val MAX_POINT_PX = 24
    private const val MAX_GLOW_PX = 110
    private const val MIN_CONTRAST = 90
    private const val CLUSTER_GAP_PX = 32f
    private const val MAX_CLUSTER_PX = 170f
    private const val MAX_SPOTS = 8
    private const val BUSY_SPOTS = 6

    private class Raw(val cx: Float, val cy: Float, val w: Int, val h: Int, val contrast: Int, val point: Boolean) {
        val size get() = max(w, h)
    }

    /** [faintToo]: in a dark room an infrared LED seen through a filter is dim but still stands out, so accept less light. */
    fun find(lum: ByteArray, width: Int, height: Int, rowStride: Int = width, faintToo: Boolean = false): SpotFrame {
        var sum = 0L
        for (y in 0 until height) { val row = y * rowStride; for (x in 0 until width) sum += lum[row + x].toInt() and 0xFF }
        val mean = (sum / (width * height)).toInt()
        val threshold = max(if (faintToo && mean < 40) 160 else 235, mean + MIN_CONTRAST)
        val seen = BooleanArray(width * height)
        var stack = IntArray(256)
        val raws = ArrayList<Raw>()
        var big = 0
        for (start in seen.indices) {
            if (seen[start] || at(lum, start % width, start / width, rowStride) < threshold) continue
            var top = 0
            stack[top++] = start; seen[start] = true
            var n = 0; var sx = 0L; var sy = 0L; var peak = 0
            var x0 = width; var x1 = 0; var y0 = height; var y1 = 0
            while (top > 0) {
                val p = stack[--top]
                val px = p % width; val py = p / width
                n++; sx += px; sy += py; peak = max(peak, at(lum, px, py, rowStride))
                x0 = min(x0, px); x1 = max(x1, px); y0 = min(y0, py); y1 = max(y1, py)
                for (ny in max(0, py - 1)..min(height - 1, py + 1)) for (nx in max(0, px - 1)..min(width - 1, px + 1)) {
                    val q = ny * width + nx
                    if (seen[q] || at(lum, nx, ny, rowStride) < threshold) continue
                    seen[q] = true
                    if (top == stack.size) stack = stack.copyOf(top * 2)
                    stack[top++] = q
                }
            }
            if (n < MIN_PIXELS) continue
            val w = x1 - x0 + 1; val h = y1 - y0 + 1; val size = max(w, h)
            // Long thin or ragged shapes are edges and stripes, not a lens or an LED.
            val compact = size <= 6 || (size <= 3 * min(w, h) && n * 100 >= w * h * 35)
            if (size > MAX_GLOW_PX || !compact) { big++; continue }
            val contrast = peak - around(lum, width, height, rowStride, x0, y0, x1, y1, max(6, size / 2))
            // Letters on a bright screen are bright too, but so is everything round them.
            if (contrast < MIN_CONTRAST) { big++; continue }
            raws += Raw(sx.toFloat() / n, sy.toFloat() / n, w, h, contrast, size <= MAX_POINT_PX)
        }
        val spots = (cluster(raws.filter { it.point }) + raws.filter { !it.point }.map { listOf(it) }).map { group ->
            val x = group.map { it.cx }.average().toFloat(); val y = group.map { it.cy }.average().toFloat()
            SpotBlob(
                (x + 0.5f) / width, (y + 0.5f) / height,
                if (group.size == 1) group[0].size else spread(group).toInt(), group.size, group.maxOf { it.contrast },
                when { !group[0].point -> SpotShape.GLOW; group.size >= 3 -> SpotShape.CLUSTER; else -> SpotShape.POINT },
            )
        }.sortedByDescending { it.contrast }
        return SpotFrame(spots.take(MAX_SPOTS), big, mean, busy = spots.size > BUSY_SPOTS)
    }

    private fun at(lum: ByteArray, x: Int, y: Int, stride: Int) = lum[y * stride + x].toInt() and 0xFF

    /** Average brightness on a frame drawn [gap] pixels outside the blob. */
    private fun around(lum: ByteArray, w: Int, h: Int, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int, gap: Int): Int {
        var sum = 0; var n = 0
        fun add(x: Int, y: Int) { if (x in 0 until w && y in 0 until h) { sum += at(lum, x, y, stride); n++ } }
        for (x in x0 - gap..x1 + gap) { add(x, y0 - gap); add(x, y1 + gap) }
        for (y in y0 - gap + 1 until y1 + gap) { add(x0 - gap, y); add(x1 + gap, y) }
        return if (n == 0) 0 else sum / n
    }

    /** Joins lights near each other. A string that runs on across the picture (fairy lights) is left as separate lights. */
    private fun cluster(points: List<Raw>): List<List<Raw>> {
        if (points.size > 200) return points.map { listOf(it) } // a screen or a sequinned curtain: busy either way
        val left = points.toMutableList()
        val groups = ArrayList<List<Raw>>()
        while (left.isNotEmpty()) {
            val group = arrayListOf(left.removeAt(left.lastIndex))
            var i = 0
            while (i < group.size) {
                val g = group[i++]
                val near = left.filter { hypot(it.cx - g.cx, it.cy - g.cy) <= CLUSTER_GAP_PX }
                left.removeAll(near); group += near
            }
            if (spread(group) <= MAX_CLUSTER_PX) groups += group else group.forEach { groups += listOf(it) }
        }
        return groups
    }

    private fun spread(g: List<Raw>): Float = max(g.maxOf { it.cx } - g.minOf { it.cx }, g.maxOf { it.cy } - g.minOf { it.cy })
}

enum class SpotState { NEW, STEADY, FLASHING }

/** A light followed over several frames. [stillMs]: how long it has stayed at the same place in the picture. */
data class TrackedSpot(val id: Int, val blob: SpotBlob, val state: SpotState, val stillMs: Long)

/**
 * Follows lights from frame to frame, so one missed frame doesn't start again from zero, and tells a steady light
 * from a flashing one such as a TV remote or a router lamp.
 */
class SpotTracker {
    private class Track(val id: Int, var blob: SpotBlob, val firstMs: Long) {
        var lastMs = firstMs
        var vx = 0f; var vy = 0f
        var anchorX = blob.x; var anchorY = blob.y; var anchorMs = firstMs
        val history = ArrayDeque<Pair<Long, Boolean>>()
    }

    private var tracks: List<Track> = emptyList()
    private var nextId = 1

    fun reset() { tracks = emptyList() }

    fun update(spots: List<SpotBlob>, nowMs: Long): List<TrackedSpot> {
        // Nearest pairs first; each light continues one track only.
        val pairs = ArrayList<Triple<Float, Track, SpotBlob>>()
        for (t in tracks) for (s in spots) {
            val dt = (nowMs - t.lastMs).toFloat()
            val d = hypot(t.blob.x + t.vx * dt - s.x, t.blob.y + t.vy * dt - s.y)
            if (d <= min(MAX_JUMP, BASE_JUMP + JUMP_PER_MS * dt)) pairs += Triple(d, t, s)
        }
        val usedTracks = HashSet<Track>()
        val usedSpots = java.util.IdentityHashMap<SpotBlob, Boolean>()
        for ((_, t, s) in pairs.sortedBy { it.first }) {
            if (t in usedTracks || usedSpots.containsKey(s)) continue
            usedTracks += t; usedSpots[s] = true
            val dt = max(1L, nowMs - t.lastMs).toFloat()
            t.vx = (t.vx + (s.x - t.blob.x) / dt) / 2; t.vy = (t.vy + (s.y - t.blob.y) / dt) / 2
            t.blob = s; t.lastMs = nowMs
            if (max(abs(s.x - t.anchorX), abs(s.y - t.anchorY)) > STILL_WITHIN) { t.anchorX = s.x; t.anchorY = s.y; t.anchorMs = nowMs }
        }
        val fresh = spots.filter { !usedSpots.containsKey(it) }.map { Track(nextId++, it, nowMs).also { t -> usedTracks += t } }
        tracks = (tracks + fresh).filter { nowMs - it.lastMs <= MAX_GAP_MS }
        for (t in tracks) {
            t.history += nowMs to (t in usedTracks)
            while (t.history.first().first < nowMs - WINDOW_MS) t.history.removeFirst()
        }
        return tracks.filter { nowMs - it.lastMs <= MAX_GAP_MS / 2 }.map { TrackedSpot(it.id, it.blob, state(it), nowMs - it.anchorMs) }
    }

    private fun state(t: Track): SpotState {
        val h = t.history
        val on = h.count { it.second }
        val wentOut = (1 until h.size).count { h[it - 1].second && !h[it].second }
        return when {
            wentOut >= 2 && on * 100 < h.size * 85 -> SpotState.FLASHING
            t.lastMs - t.firstMs < STEADY_MS -> SpotState.NEW
            on * 100 >= h.size * 80 -> SpotState.STEADY
            else -> SpotState.NEW
        }
    }

    private companion object {
        const val STEADY_MS = 700L
        const val MAX_GAP_MS = 700L
        const val WINDOW_MS = 2_000L
        const val BASE_JUMP = 0.06f
        const val JUMP_PER_MS = 0.0002f
        const val MAX_JUMP = 0.14f
        const val STILL_WITHIN = 0.01f
    }
}

/** What the lights did when the torch was switched off for a moment. */
data class TorchTestResult(val wentOut: Int, val stayedLit: Int)

/**
 * A lens glint is the torch's own light coming back, so it goes out with the torch; a lamp or LED stays lit. Glass and
 * metal go out too. Null when too few pictures came in to tell.
 */
fun torchTest(torchOn: List<SpotBlob>, torchOff: List<List<SpotBlob>>): TorchTestResult? {
    if (torchOn.isEmpty() || torchOff.size < 3) return null
    val stayed = torchOn.count { s -> torchOff.count { f -> f.any { hypot(it.x - s.x, it.y - s.y) <= 0.12f } } * 2 >= torchOff.size }
    return TorchTestResult(torchOn.size - stayed, stayed)
}
