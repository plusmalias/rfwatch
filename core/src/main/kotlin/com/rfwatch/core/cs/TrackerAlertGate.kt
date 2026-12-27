package com.rfwatch.core.cs

/** Dampens noisy BLE tracker candidates; a packet signature alone never proves following. */
class TrackerAlertGate(
    private val minSightings: Int = 5,
    private val minPersistenceMs: Long = 5 * 60_000L,
    private val globalCooldownMs: Long = 30 * 60_000L,
    private val perDeviceCooldownMs: Long = 6 * 60 * 60_000L,
) {
    private data class Candidate(var firstSeenMs: Long, var lastSeenMs: Long, var sightings: Int)

    private val candidates = HashMap<String, Candidate>()
    private val lastAlertByDevice = HashMap<String, Long>()
    private var lastGlobalAlertMs = 0L

    /** True only after repeated observations spanning the persistence window and cooldown checks pass. */
    @Synchronized
    fun shouldAlert(deviceId: String, nowMs: Long, confidence: Double): Boolean {
        candidates.entries.removeAll { !within(it.value.lastSeenMs, nowMs, CANDIDATE_TTL_MS + 1) }
        if (confidence < MIN_CONFIDENCE) return false

        val candidate = candidates[deviceId]
        val current = if (candidate == null) {
            Candidate(nowMs, nowMs, 1).also { candidates[deviceId] = it }
        } else {
            candidate.lastSeenMs = nowMs
            candidate.sightings++
            candidate
        }
        if (current.sightings < minSightings || nowMs - current.firstSeenMs < minPersistenceMs) return false
        if (lastGlobalAlertMs != 0L && within(lastGlobalAlertMs, nowMs, globalCooldownMs)) return false
        val previousDeviceAlert = lastAlertByDevice[deviceId]
        if (previousDeviceAlert != null && within(previousDeviceAlert, nowMs, perDeviceCooldownMs)) return false

        lastGlobalAlertMs = nowMs
        lastAlertByDevice[deviceId] = nowMs
        return true
    }

    /** A time well ahead of now means the clock was set back; it counts as expired, or it would hold until the clock caught up. */
    private fun within(sinceMs: Long, nowMs: Long, windowMs: Long): Boolean =
        nowMs - sinceMs in -CLOCK_TOLERANCE_MS until windowMs

    /** Drops in-progress evidence when the user marks a candidate as theirs or trusted. */
    @Synchronized
    fun suppress(deviceId: String) {
        candidates.remove(deviceId)
    }

    /** Forgets all candidates and cooldowns (used when the user wipes their data). */
    @Synchronized
    fun reset() {
        candidates.clear()
        lastAlertByDevice.clear()
        lastGlobalAlertMs = 0L
    }

    companion object {
        private const val MIN_CONFIDENCE = 0.8
        private const val CANDIDATE_TTL_MS = 10 * 60_000L
        private const val CLOCK_TOLERANCE_MS = 60_000L
    }
}
