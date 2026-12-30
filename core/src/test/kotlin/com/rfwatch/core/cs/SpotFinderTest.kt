package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotFinderTest {
    private val w = 640
    private val h = 480

    private fun picture(background: Int = 10, draw: ByteArray.() -> Unit = {}) = ByteArray(w * h) { background.toByte() }.apply(draw)
    private fun ByteArray.disc(cx: Int, cy: Int, r: Int, v: Int = 255) {
        for (y in cy - r..cy + r) for (x in cx - r..cx + r) {
            if (x in 0 until w && y in 0 until h && (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) this[y * w + x] = v.toByte()
        }
    }
    private fun ByteArray.box(x0: Int, y0: Int, x1: Int, y1: Int, v: Int = 255) { for (y in y0..y1) for (x in x0..x1) this[y * w + x] = v.toByte() }
    private fun find(p: ByteArray, faint: Boolean = false) = SpotFinder.find(p, w, h, faintToo = faint)

    @Test fun `a tiny light is found wherever it falls`() {
        for (dx in 0..8) {
            val f = find(picture { disc(300 + dx, 200 + dx, 1) })
            assertEquals("offset $dx", 1, f.spots.size)
            assertEquals(SpotShape.POINT, f.spots[0].shape)
            assertEquals((300 + dx + 0.5f) / w, f.spots[0].x, 0.002f)
        }
    }

    @Test fun `one hot pixel is not a light`() = assertTrue(find(picture { this[200 * w + 300] = -1 }).spots.isEmpty())

    @Test fun `a dim light only counts in the dark infrared view`() {
        val p = picture { disc(300, 200, 2, 180) }
        assertTrue(find(p).spots.isEmpty())
        assertEquals(1, find(p, faint = true).spots.size)
        assertTrue(find(picture(background = 70) { disc(300, 200, 2, 180) }, faint = true).spots.isEmpty())
    }

    @Test fun `infrared LEDs up close are shown, not dropped`() {
        val f = find(picture { disc(320, 240, 30) })
        assertEquals(SpotShape.GLOW, f.spots.single().shape)
    }

    @Test fun `a ring of LEDs is one finding, not a busy scene`() {
        val f = find(picture { for (i in 0 until 12) { val a = i * Math.PI / 6; disc((320 + 40 * Math.cos(a)).toInt(), (240 + 40 * Math.sin(a)).toInt(), 3) } })
        assertEquals(SpotShape.CLUSTER, f.spots.single().shape)
        assertEquals(12, f.spots.single().lights)
        assertFalse(f.busy)
    }

    @Test fun `lamps, windows and shiny edges are big lights`() {
        assertEquals(0 to 1, find(picture { disc(320, 240, 90) }).let { it.spots.size to it.bigLights })
        assertEquals(0 to 1, find(picture { box(100, 50, 300, 350) }).let { it.spots.size to it.bigLights })
        assertEquals(0 to 1, find(picture { box(100, 50, 180, 52) }).let { it.spots.size to it.bigLights })
    }

    @Test fun `bright spots on a bright background are not circled`() =
        assertTrue(find(picture(background = 20) { box(200, 100, 420, 300, 200); disc(300, 200, 3) }).spots.isEmpty())

    @Test fun `scattered lights make a busy scene`() {
        val f = find(picture { for (i in 0 until 9) disc(50 + i * 60, 100 + (i % 3) * 100, 2) })
        assertTrue(f.busy)
    }

    @Test fun `rows with padding are read correctly`() {
        val stride = 704
        val p = ByteArray(stride * h) { 10 }
        for (y in 0 until h) for (x in w until stride) p[y * stride + x] = -1 // padding is not picture
        for (y in 199..201) for (x in 299..301) p[y * stride + x] = -1
        val f = SpotFinder.find(p, w, h, stride)
        assertEquals(1, f.spots.size); assertEquals(0, f.bigLights)
    }

    private fun blob(x: Float, y: Float = 0.5f) = SpotBlob(x, y, 4, 1, 200, SpotShape.POINT)

    @Test fun `a light stays steady while the phone moves and a frame drops out`() {
        val t = SpotTracker()
        var last = emptyList<TrackedSpot>()
        for (i in 0..45) last = t.update(if (i == 20) emptyList() else listOf(blob(0.1f + i * 0.015f)), i * 33L)
        assertEquals(SpotState.STEADY, last.single().state)
        assertEquals(1, last.single().id)
        assertTrue(last.single().stillMs < 200)
    }

    @Test fun `a remote control is flashing, not steady`() {
        val t = SpotTracker()
        var last = emptyList<TrackedSpot>()
        for (i in 0..45) last = t.update(if (i % 3 == 0) listOf(blob(0.5f)) else emptyList(), i * 33L)
        assertEquals(SpotState.FLASHING, last.single().state)
    }

    @Test fun `a passing glint never becomes steady`() {
        val t = SpotTracker()
        for (i in 0..10) assertTrue(t.update(listOf(blob(0.5f)), i * 33L).none { it.state == SpotState.STEADY })
        assertTrue(t.update(emptyList(), 1_500L).isEmpty())
    }

    @Test fun `two lights never share one history`() {
        val t = SpotTracker()
        for (i in 0..30) t.update(listOf(blob(0.50f)), i * 33L)
        val both = t.update(listOf(blob(0.50f), blob(0.52f)), 31 * 33L)
        assertEquals(listOf(SpotState.STEADY, SpotState.NEW), both.sortedBy { it.id }.map { it.state })
    }

    @Test fun `a mark on the lens is noticed because it never moves`() {
        val t = SpotTracker()
        var last = emptyList<TrackedSpot>()
        for (i in 0..150) last = t.update(listOf(blob(0.5f)), i * 33L)
        assertTrue(last.single().stillMs > 4_000)
    }

    @Test fun `the torch test tells a light from a reflection`() {
        val on = listOf(blob(0.2f), blob(0.8f))
        assertEquals(TorchTestResult(wentOut = 1, stayedLit = 1), torchTest(on, List(5) { listOf(blob(0.82f)) }))
        assertNull(torchTest(on, List(2) { emptyList() })) // too few pictures
        assertNull(torchTest(emptyList(), List(5) { emptyList() }))
    }
}
