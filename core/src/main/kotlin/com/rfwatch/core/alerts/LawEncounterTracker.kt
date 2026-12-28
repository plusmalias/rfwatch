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
    /** False while only weak matches that alerted recently were heard: listed and logged, without a notification. */
    val alerted: Boolean = true,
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
    /** A new encounter started, but its weak match alerted recently: list and log it without alerting. */
    STARTED_QUIETLY,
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
 *  - A weak match (below PRIORITY: routers, radios, laptops that others use too) alerts at most once per device in
 *    30 min, however often its encounter ends and starts again → [LawAction.STARTED_QUIETLY]. In such a quiet
 *    encounter a PRIORITY match, or a weak one from another device, alerts at once.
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
    private var alerted = false
    /** When each weak (below PRIORITY) match last alerted, oldest first. Kept from one encounter to the next. */
    private val weakAlertMs = LinkedHashMap<String, Long>()

    private fun weakAlertDue(deviceId: String, nowMs: Long): Boolean {
        val last = weakAlertMs[deviceId] ?: return true
        return nowMs - last !in WEAK_ALERT_HELD
    }

    private fun rememberWeakAlert(deviceId: String, nowMs: Long) {
        weakAlertMs.values.removeAll { nowMs - it !in WEAK_ALERT_HELD }
        weakAlertMs.remove(deviceId)
        weakAlertMs[deviceId] = nowMs
        if (weakAlertMs.size > MAX_WEAK_REMEMBERED) weakAlertMs.remove(weakAlertMs.keys.first())
    }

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
            alerted = false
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
        // An encounter that has not alerted yet does so for any strong match, or any weak one not alerted on recently.
        val strong = threat == Threat.PRIORITY
        return when {
            !alerted && (strong || weakAlertDue(deviceId, nowMs)) -> {
                if (strong) priorityAlerted = true else rememberWeakAlert(deviceId, nowMs)
                alerted = true; lastAlertMs = nowMs; lastUpdateMs = nowMs; LawAction.ALERT
            }
            isNewEncounter -> { lastUpdateMs = nowMs; LawAction.STARTED_QUIETLY }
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
        LawEncounter(startedMs, lastHitMs, signatures.values.sortedByDescending { it.lastRssi }, active, alerted)

    internal val rememberedWeakAlerts: Int get() = weakAlertMs.size

    @Synchronized
    fun reset() {
        signatures.clear(); startedMs = 0L; lastHitMs = 0L; lastAlertMs = 0L; lastUpdateMs = 0L; active = false; hasEncounter = false
        priorityAlerted = false; alerted = false; weakAlertMs.clear()
    }

    private companion object {
        /** Room for a periodic [tick] to end (and log) a quiet encounter before a hit replaces it. */
        const val TICK_GRACE_MS = 15_000L
        /** A signature last heard longer ago than this is not worth a late alert. */
        const val RECENT_MS = 30_000L
        const val CLOCK_TOLERANCE_MS = 5_000L
        /**
         * A weak match does not alert again for its device while this long has passed since its last alert: under 30 min,
         * and not so far back that the clock must have been changed (Wi-Fi results can be up to 120 s old).
         */
        val WEAK_ALERT_HELD = -150_000L until 30 * 60_000L
        const val MAX_WEAK_REMEMBERED = 500
    }
}
