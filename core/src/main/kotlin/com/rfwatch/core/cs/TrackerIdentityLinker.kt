package com.rfwatch.core.cs

import com.rfwatch.core.math.TimeEwma
import kotlin.math.abs

/** One timestamped sighting of a tracker advertisement (its MAC may rotate between these). */
data class TrackerObservation(
    val address: String,
    val rssi: Int,
    val timestampMs: Long,
    val match: TrackerMatch,
)

/** A tracker followed across address rotations into a single virtual identity. */
data class LinkedIdentity(
    val id: Int,
    val type: TrackerType,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val addresses: Set<String>,
    val observations: Int,
    val lastRssi: Int,
)

/**
 * Links tracker sightings across MAC-address rotations into virtual identities, since the
 * tracker families rotate their addresses to defeat MAC correlation and a fresh MAC would
 * otherwise read as a brand-new device every few minutes.
 *
 * Heuristic: an address always stays with the identity it first joined. A new address joins an
 * existing identity of the **same [TrackerType]** when it appears within [maxGapMs] of that
 * identity's last sighting, its RSSI is within [maxRssiJumpDb] of the identity's smoothed RSSI,
 * and every older address of that identity fell silent before it appeared and has now been silent
 * for [minSilenceMs]. A tracker uses one address at a time, so an address still being heard next
 * to the new one belongs to another tracker (e.g. your own tag beside a planted one).
 *
 * Limits — this is a correlation heuristic, not proof of identity:
 *  - It can **over-merge**: one tracker leaving just before another of the same brand appears
 *    at similar signal strength looks like a rotation.
 *  - It can **under-merge / split**: a rotation counts as two identities for the first
 *    [minSilenceMs], and stays split when the tracker drops out of range for longer than
 *    [maxGapMs] or its RSSI jumps while it rotates.
 *  - Encrypted payloads mean we cannot confirm two MACs are the same unit; follower
 *    scoring therefore treats identities as weak evidence, corroborated by spatial/temporal
 *    co-movement rather than relied on alone.
 */
class TrackerIdentityLinker(
    private val maxGapMs: Long = 5 * 60_000L,
    private val maxRssiJumpDb: Int = 18,
    private val minSilenceMs: Long = 90_000L,
) {

    private class Track(
        val id: Int,
        val type: TrackerType,
        var firstMs: Long,
        var lastMs: Long,
        val addresses: MutableSet<String>,
        var count: Int,
        val ewma: TimeEwma,
        var lastRssi: Int,
        /** When any of its addresses is heard for the last time in the whole window. */
        var silentFromMs: Long,
    )

    fun link(observations: List<TrackerObservation>): List<LinkedIdentity> {
        val sorted = observations.sortedBy { it.timestampMs }
        val tracks = ArrayList<Track>()
        var nextId = 0
        val newestMs = sorted.lastOrNull()?.timestampMs ?: return emptyList()
        val lastHeard = HashMap<Pair<TrackerType, String>, Long>()
        for (o in sorted) lastHeard[o.match.type to o.address] = o.timestampMs
        val trackByAddress = HashMap<Pair<TrackerType, String>, Track>()
        for (o in sorted) {
            val key = o.match.type to o.address
            val candidate = trackByAddress[key] ?: closest(tracks, o, newestMs)
            if (candidate != null) {
                candidate.lastMs = o.timestampMs
                candidate.addresses.add(o.address)
                candidate.count++
                candidate.ewma.update(o.rssi.toDouble(), o.timestampMs)
                candidate.lastRssi = o.rssi
                candidate.silentFromMs = maxOf(candidate.silentFromMs, lastHeard.getValue(key))
                trackByAddress[key] = candidate
            } else {
                val t = Track(
                    id = nextId++, type = o.match.type,
                    firstMs = o.timestampMs, lastMs = o.timestampMs,
                    addresses = mutableSetOf(o.address), count = 1,
                    ewma = TimeEwma(30_000.0).also { it.update(o.rssi.toDouble(), o.timestampMs) },
                    lastRssi = o.rssi,
                    silentFromMs = lastHeard.getValue(key),
                )
                tracks.add(t)
                trackByAddress[key] = t
            }
        }
        return tracks.map {
            LinkedIdentity(it.id, it.type, it.firstMs, it.lastMs, it.addresses, it.count, it.lastRssi)
        }
    }

    /** The track [o]'s new address may continue. A plain loop: a sender using a new address each time makes this quadratic. */
    private fun closest(tracks: List<Track>, o: TrackerObservation, newestMs: Long): Track? {
        var best: Track? = null
        var bestDb = maxRssiJumpDb.toDouble()
        for (i in tracks.indices) {
            val t = tracks[i]
            if (t.silentFromMs >= o.timestampMs || newestMs - t.silentFromMs < minSilenceMs) continue
            if (t.type != o.match.type || o.timestampMs - t.lastMs > maxGapMs) continue
            val db = abs(t.ewma.current - o.rssi)
            if (db < bestDb || (best == null && db <= bestDb)) { best = t; bestDb = db }
        }
        return best
    }
}
