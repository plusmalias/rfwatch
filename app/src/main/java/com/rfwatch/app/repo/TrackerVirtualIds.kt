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
    private val window = ArrayList<TrackerObservation>()
    private val lastSampleMs = HashMap<String, Long>()
    /** Number each address got when first heard; it falls back to this when split from a group. */
    private val ownNumber = HashMap<String, Long>()
    private val assigned = HashMap<String, Long>()
    private var next = 1L

    fun resolve(address: String, rssi: Int, ts: Long, match: TrackerMatch): String {
        val known = assigned[address]
        if (known == null || cooledDown(ts, lastSampleMs[address], SAMPLE_MS)) {
            lastSampleMs[address] = ts
            window.add(TrackerObservation(address, rssi, ts, match))
            window.removeAll { cooledDown(ts, it.timestampMs, WINDOW_MS) }
            if (window.size > MAX_OBS) window.subList(0, window.size - MAX_OBS).clear()
            lastSampleMs.entries.removeAll { cooledDown(ts, it.value, WINDOW_MS) }
            ownNumber.keys.retainAll(lastSampleMs.keys)
            assigned.keys.retainAll(lastSampleMs.keys)
            assign(linker.link(window).sortedBy { it.lastSeenMs }.map { it.addresses })
        }
        return key(assigned.getValue(address))
    }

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

    fun clear() { window.clear(); lastSampleMs.clear(); ownNumber.clear(); assigned.clear(); next = 1L }

    private companion object {
        const val WINDOW_MS = 15 * 60_000L
        const val SAMPLE_MS = 5_000L
        const val MAX_OBS = 300
    }
}
