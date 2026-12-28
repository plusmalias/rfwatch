package com.rfwatch.app.repo

import com.rfwatch.core.model.Band
import kotlin.system.measureNanoTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveCachesTest {

    private val hour = 60 * 60_000L

    @Test
    fun `old entries go, recent and kept ones stay`() {
        val now = 100 * hour
        val map = hashMapOf("old" to now - 3 * hour, "hunted" to now - 9 * hour, "recent" to now - 2 * hour, "now" to now)
        assertEquals(1, map.dropUnheard(now, 3 * hour, setOf("hunted")) { it })
        assertEquals(setOf("hunted", "recent", "now"), map.keys)
    }

    @Test
    fun `entries dated ahead of a clock that was set back do not stay for ever`() {
        val now = 100 * hour
        val map = hashMapOf("ahead" to now + 24 * hour, "slightly" to now + 60_000)
        map.dropUnheard(now, 3 * hour) { it }
        assertEquals(setOf("slightly"), map.keys)
    }

    /** 40 phones nearby changing address every 15 min, plus 200 passers-by an hour, for a week. */
    @Test
    fun `a week of rotating addresses stays bounded`() {
        fun run(prune: Boolean): Pair<Int, Double> {
            val live = HashMap<String, LiveContact>()
            var largest = 0
            for (minute in 0 until 7 * 24 * 60) {
                val now = minute * 60_000L
                val heard = (0 until 40).map { "n$it-${minute / 15}" } + (0 until 200 / 60 + 1).map { "p$minute-$it" }
                for (id in heard) live[id] = LiveContact(id, Band.BLE, id, "UNKNOWN", lastSeenMs = now)
                if (prune) live.dropUnheard(now, 3 * hour) { it.lastSeenMs }
                largest = maxOf(largest, live.size)
            }
            // The copy the repository makes every second while anything is heard.
            fun publish() = HashMap(live).mapValues { (_, c) -> c.copy(estimate = null) }.size
            repeat(20) { publish() }
            return largest to (0 until 20).minOf { measureNanoTime { publish() } } / 1e6
        }
        val (unbounded, slow) = run(prune = false)
        val (bounded, fast) = run(prune = true)
        println("LIVE_CACHE week: without pruning $unbounded contacts, %.2f ms per publish; with $bounded, %.2f ms".format(slow, fast))
        assertTrue(unbounded > 60_000, "$unbounded")
        assertTrue(bounded < 1_500, "$bounded")
    }
}
