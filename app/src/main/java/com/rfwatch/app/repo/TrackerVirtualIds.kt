package com.rfwatch.app.repo

import com.rfwatch.core.cs.TrackerIdentityLinker
import com.rfwatch.core.cs.TrackerMatch
import com.rfwatch.core.cs.TrackerObservation

/**
 * Gives a tracker one id across address rotations, for alert timing only (sightings are always
 * stored under the real address). Follows [TrackerIdentityLinker] in both directions: when it
 * separates two addresses they stop sharing an id, so the user's own tag cannot hide another one.
 * Not thread-safe: ingest thread only.
 */
internal class TrackerVirtualIds(private val linker: TrackerIdentityLinker = TrackerIdentityLinker()) {
    /** Recent samples per address, longest silent first. */
    private val window = LinkedHashMap<String, ArrayList<TrackerObservation>>()
    /** Number each address got when first heard; it falls back to this when split from a group. */
    private val ownNumber = HashMap<String, Long>()
    private val assigned = HashMap<String, Long>()
    private var next = 1L
    /** Linking reads every sample, so in a crowd it runs once per [SAMPLE_MS], not once per address. */
    private var lastLinkMs: Long? = null

    fun resolve(address: String, rssi: Int, ts: Long, match: TrackerMatch): String {
        val known = assigned[address]
        val own = window[address]
        if (known == null || own == null || cooledDown(ts, own.last().timestampMs, SAMPLE_MS)) {
            val samples = window.remove(address) ?: ArrayList()
            samples += TrackerObservation(address, rssi, ts, match)
            thin(samples, ts)
            window[address] = samples
            window.values.removeAll { cooledDown(ts, it.last().timestampMs, WINDOW_MS) }
            while (window.size > MAX_ADDRESSES) window.remove(window.keys.first())
            ownNumber.keys.retainAll(window.keys)
            assigned.keys.retainAll(window.keys)
            if (cooledDown(ts, lastLinkMs, SAMPLE_MS)) {
                lastLinkMs = ts
                assign(linker.link(samples()).sortedBy { it.lastSeenMs }.map { it.addresses })
            } else if (address !in assigned) {
                assigned[address] = ownNumber.getOrPut(address) { next++ }
            }
        }
        return key(assigned.getValue(address))
    }

    /**
     * Limits one address to about 30 samples: all of the last minute and one a minute before that.
     * The limit is per address because a crowd must not push out a silent one: the linker needs to
     * still see it when its successor has been heard for a while.
     */
    private fun thin(samples: ArrayList<TrackerObservation>, ts: Long) {
        samples.removeAll { cooledDown(ts, it.timestampMs, WINDOW_MS) }
        var keptMinute: Long? = null
        samples.removeAll {
            val minute = it.timestampMs / 60_000L
            val drop = ts - it.timestampMs > 60_000L && minute == keptMinute
            keptMinute = minute
            drop
        }
    }

    internal fun samples(): List<TrackerObservation> = window.values.flatten()

    /** Applies the linker's current [groups], oldest to most recently heard. */
    internal fun assign(groups: List<Set<String>>) {
        // An address listed twice belongs to the group heard last.
        val groupOf = LinkedHashMap<String, Int>()
        groups.forEachIndexed { i, g -> g.forEach { groupOf[it] = i } }
        groupOf.keys.forEach { a -> ownNumber.getOrPut(a) { next++ } }
        val claimed = HashSet<Long>()
        groupOf.keys.groupBy { groupOf.getValue(it) }.values
            .sortedBy { members -> members.minOf { ownNumber.getValue(it) } }
            .forEach { members ->
                val id = members.mapNotNull { assigned[it] }.filter { it !in claimed }.minOrNull()
                    ?: members.map { ownNumber.getValue(it) }.filter { it !in claimed }.minOrNull()
                    ?: next++
                claimed += id
                members.forEach { assigned[it] = id }
            }
    }

    internal fun numberOf(address: String): Long? = assigned[address]
    fun idFor(address: String): String? = assigned[address]?.let(::key)
    private fun key(number: Long) = "tracker:$number"

    fun clear() { window.clear(); ownNumber.clear(); assigned.clear(); next = 1L; lastLinkMs = null }

    private companion object {
        const val WINDOW_MS = 15 * 60_000L
        const val SAMPLE_MS = 5_000L
        const val MAX_ADDRESSES = 600
    }
}
