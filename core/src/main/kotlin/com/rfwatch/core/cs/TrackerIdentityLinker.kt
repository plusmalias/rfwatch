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
 * Heuristic: a sighting joins an existing identity of the **same [TrackerType]** when it
 * arrives within [maxGapMs] of that identity's last sighting and its RSSI is within
 * [maxRssiJumpDb] of the identity's smoothed RSSI. Otherwise it starts a new identity. Two guards keep the heuristic honest:
 * a sighting from an address already in an identity stays with it, and a *new* address cannot join an
 * identity whose current address is still being heard later on (one device has one address at a time,
 * so two concurrently live addresses are two devices).
 *
 * Limits — this is a correlation heuristic, not proof of identity:
 *  - It can **over-merge**: two different trackers of the same brand that are both near
 *    you at similar signal strength may collapse into one identity.
 *  - It can **under-merge / split**: a tracker that drops out of range for longer than
 *    [maxGapMs], or whose RSSI jumps (you pocket the phone, a wall intervenes), starts a
 *    fresh identity, overcounting trackers.
 *  - Encrypted payloads mean we cannot confirm two MACs are the same unit; follower
 *    scoring therefore treats identities as weak evidence, corroborated by spatial/temporal
 *    co-movement rather than relied on alone.
 */
class TrackerIdentityLinker(
    private val maxGapMs: Long = 5 * 60_000L,
    private val maxRssiJumpDb: Int = 18,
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
        var currentAddress: String,
    )

    private companion object {
        /** Scan batching can deliver the old and new address a few seconds out of order. */
        const val ROTATION_OVERLAP_MS = 10_000L
    }

    fun link(observations: List<TrackerObservation>): List<LinkedIdentity> {
        val sorted = observations.sortedBy { it.timestampMs }
        // When each address was last heard: a device has one address at a time, so a new address that
        // appears while a track's current address is still being heard is a *different* device.
        val addrLastMs = HashMap<String, Long>()
        for (o in sorted) addrLastMs[o.address] = o.timestampMs
        val tracks = ArrayList<Track>()
        val trackByAddress = HashMap<String, Track>()
        var nextId = 0
        for (o in sorted) {
            // The same address within the gap is the same unit, whatever the RSSI did (pocketed phone,
            // a wall): never split one address across identities.
            val own = trackByAddress[o.address]
                ?.takeIf { it.type == o.match.type && o.timestampMs - it.lastMs <= maxGapMs }
            val candidate = own ?: tracks
                .filter {
                    it.type == o.match.type && (o.timestampMs - it.lastMs) <= maxGapMs &&
                        (addrLastMs[it.currentAddress] ?: Long.MIN_VALUE) <= o.timestampMs + ROTATION_OVERLAP_MS
                }
                .minByOrNull { abs(it.ewma.current - o.rssi) }
                ?.takeIf { abs(it.ewma.current - o.rssi) <= maxRssiJumpDb }
            if (candidate != null) {
                candidate.lastMs = o.timestampMs
                candidate.addresses.add(o.address)
                candidate.currentAddress = o.address
                candidate.count++
                candidate.ewma.update(o.rssi.toDouble(), o.timestampMs)
                candidate.lastRssi = o.rssi
                trackByAddress[o.address] = candidate
            } else {
                val t = Track(
                    id = nextId++, type = o.match.type,
                    firstMs = o.timestampMs, lastMs = o.timestampMs,
                    addresses = mutableSetOf(o.address), count = 1,
                    ewma = TimeEwma(30_000.0).also { it.update(o.rssi.toDouble(), o.timestampMs) },
                    lastRssi = o.rssi,
                    currentAddress = o.address,
                )
                tracks.add(t)
                trackByAddress[o.address] = t
            }
        }
        return tracks.map {
            LinkedIdentity(it.id, it.type, it.firstMs, it.lastMs, it.addresses, it.count, it.lastRssi)
        }
    }
}
