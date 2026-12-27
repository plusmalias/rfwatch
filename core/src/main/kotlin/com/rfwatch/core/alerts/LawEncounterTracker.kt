package com.rfwatch.core.alerts

import com.rfwatch.core.rules.Threat

/** One law-enforcement signature currently (or recently) heard during an encounter. */
data class LawSignature(
    val deviceId: String,
    val label: String,
    val threat: Threat,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val lastRssi: Int,
    val maxRssi: Int,
)

/** Snapshot of the current encounter for the live notification and UI. */
data class LawEncounter(
    val startedMs: Long,
    val lastSeenMs: Long,
    val signatures: List<LawSignature>,
    val active: Boolean,
) {
    /** Loudest signature still being heard; one that went quiet minutes ago is not "very close" any more. */
    val strongest: LawSignature? get() =
        signatures.filter { lastSeenMs - it.lastSeenMs <= STRONGEST_WINDOW_MS }.maxByOrNull { it.lastRssi }
            ?: signatures.maxByOrNull { it.lastRssi }
    val hasPriority: Boolean get() = signatures.any { it.threat == Threat.PRIORITY }

    private companion object { const val STRONGEST_WINDOW_MS = 120_000L }
}

/** What the app should do after a law-enforcement hit or a periodic tick. */
enum class LawAction {
    /** Nothing new: no notification change needed. */
    NONE,
    /** Update the live notification silently (count / strength / last-seen changed). */
    UPDATE,
    /** Alert loudly: a new encounter started, or a stronger class of signature appeared. */
    ALERT,
    /** The encounter has gone quiet: finalise the notification and log it. */
    ENDED,
}

/**
 * Groups law-enforcement signature hits into *encounters*, so that a single police vehicle
 * carrying several radios (body cameras, a holster sensor, a router, a handheld radio) produces
 * one loud alert and one live, updating notification instead of an alert per device.
 *
 * Policy:
 *  - The first hit with no active encounter starts one → [LawAction.ALERT].
 *  - Within an encounter, a newly heard PRIORITY-tier signature (e.g. an Axon camera after only a
 *    vehicle router) re-alerts once → [LawAction.ALERT]. If it is first heard within
 *    [realertCooldownMs] of the last alert, the re-alert waits until then: its next hit, or [tick] if it was heard in the last
 *    [RECENT_MS].
 *  - Other hits refresh the live notification at most every [updateIntervalMs] → [LawAction.UPDATE].
 *  - After [quietEndMs] with no hits, [tick] ends the encounter once → [LawAction.ENDED]. If ticks
 *    did not run (phone asleep, monitoring stopped), the next hit starts a new encounter instead.
 *
 * Signatures are heuristic (vendor identifiers); callers must word alerts as "possible".
 */
class LawEncounterTracker(
    private val quietEndMs: Long = 120_000L,
    private val realertCooldownMs: Long = 60_000L,
    private val updateIntervalMs: Long = 5_000L,
) {
    private val signatures = LinkedHashMap<String, LawSignature>()
    private var startedMs = 0L
    private var lastHitMs = 0L
    private var lastAlertMs = 0L
    private var lastUpdateMs = 0L
    private var active = false
    private var hasEncounter = false
    private var priorityAlerted = false

    @Synchronized
    fun onHit(deviceId: String, label: String, threat: Threat, rssi: Int, nowMs: Long): LawAction {
        val isNewEncounter = !active || nowMs - lastHitMs >= quietEndMs + TICK_GRACE_MS
        if (isNewEncounter) {
            signatures.clear()
            startedMs = nowMs
            lastHitMs = nowMs
            active = true
            hasEncounter = true
            priorityAlerted = threat == Threat.PRIORITY
        } else {
            lastHitMs = maxOf(lastHitMs, nowMs)
        }
        val previous = signatures[deviceId]
        val newlyHeard = previous == null
        val sigFirstSeen = if (previous == null) nowMs else minOf(previous.firstSeenMs, nowMs)
        val sigLastSeen = if (previous == null) nowMs else maxOf(previous.lastSeenMs, nowMs)
        val sigLastRssi = if (previous == null || nowMs >= previous.lastSeenMs) rssi else previous.lastRssi
        // A weaker rule matching the same device later must not hide the stronger match.
        val keepPrevious = previous != null && previous.threat > threat
        signatures[deviceId] = LawSignature(
            deviceId, if (keepPrevious) previous!!.label else label, if (keepPrevious) previous!!.threat else threat,
            firstSeenMs = sigFirstSeen,
            lastSeenMs = sigLastSeen,
            lastRssi = sigLastRssi,
            maxRssi = maxOf(previous?.maxRssi ?: rssi, rssi),
        )
        val escalation = threat == Threat.PRIORITY && !priorityAlerted
        return when {
            isNewEncounter -> { lastAlertMs = nowMs; lastUpdateMs = nowMs; LawAction.ALERT }
            escalation && nowMs - lastAlertMs >= realertCooldownMs -> { priorityAlerted = true; lastAlertMs = maxOf(lastAlertMs, nowMs); lastUpdateMs = maxOf(lastUpdateMs, nowMs); LawAction.ALERT }
            newlyHeard || nowMs - lastUpdateMs >= updateIntervalMs -> { lastUpdateMs = maxOf(lastUpdateMs, nowMs); LawAction.UPDATE }
            else -> LawAction.NONE
        }
    }

    /** Call periodically; ends the encounter after [quietEndMs] without hits. */
    @Synchronized
    fun tick(nowMs: Long): LawAction {
        if (!active) return LawAction.NONE
        if (lastHitMs > nowMs + CLOCK_TOLERANCE_MS) lastHitMs = nowMs // wall clock was set back
        lastAlertMs = minOf(lastAlertMs, nowMs)
        lastUpdateMs = minOf(lastUpdateMs, nowMs)
        if (nowMs - lastHitMs >= quietEndMs) {
            active = false
            return LawAction.ENDED
        }
        val unalertedPriority = !priorityAlerted &&
            signatures.values.any { it.threat == Threat.PRIORITY && nowMs - it.lastSeenMs <= RECENT_MS }
        if (unalertedPriority && nowMs - lastAlertMs >= realertCooldownMs) {
            priorityAlerted = true
            lastAlertMs = nowMs
            lastUpdateMs = nowMs
            return LawAction.ALERT
        }
        return if (nowMs - lastUpdateMs >= updateIntervalMs) { lastUpdateMs = nowMs; LawAction.UPDATE } else LawAction.NONE
    }

    @Synchronized
    fun snapshot(): LawEncounter? = if (!hasEncounter) null else
        LawEncounter(startedMs, lastHitMs, signatures.values.sortedByDescending { it.lastRssi }, active)

    @Synchronized
    fun reset() {
        signatures.clear(); startedMs = 0L; lastHitMs = 0L; lastAlertMs = 0L; lastUpdateMs = 0L; active = false; hasEncounter = false
        priorityAlerted = false
    }

    private companion object {
        /** Room for a periodic [tick] to end (and log) a quiet encounter before a hit replaces it. */
        const val TICK_GRACE_MS = 15_000L
        /** A signature last heard longer ago than this is not worth a late alert. */
        const val RECENT_MS = 30_000L
        const val CLOCK_TOLERANCE_MS = 5_000L
    }
}
