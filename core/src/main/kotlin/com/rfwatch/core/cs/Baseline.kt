package com.rfwatch.core.cs

/**
 * The learned set of devices normally present at one geofence (Home, Work), with how many
 * of the [sessions] observed sessions each device appeared in. Persisted by the :app layer.
 */
data class GeofenceBaseline(
    val geofenceId: String,
    val sessions: Int,
    val deviceSessionCounts: Map<String, Int>,
) {
    /** Fraction of sessions a device has been present for. */
    fun presence(deviceId: String): Double =
        if (sessions == 0) 0.0 else (deviceSessionCounts[deviceId] ?: 0).toDouble() / sessions
}

enum class AnomalyKind { NEW_DEVICE, PRIORITY_NEW_DEVICE, DISAPPEARED_REGULAR }

data class Anomaly(
    val geofenceId: String,
    val deviceId: String,
    val kind: AnomalyKind,
    val detail: String,
)

/**
 * Learns per-geofence baselines over successive sessions and flags anomalies against them.
 *
 * A baseline matures after [MIN_SESSIONS] visits. Once mature:
 *  - a device never (or rarely) seen before that is now classified PRIORITY or is a tracker
 *    raises [AnomalyKind.PRIORITY_NEW_DEVICE]; any other unseen device raises
 *    [AnomalyKind.NEW_DEVICE];
 *  - a device that was a regular ([REGULAR_PRESENCE] of sessions or more) but is absent this
 *    visit raises [AnomalyKind.DISAPPEARED_REGULAR] — a bug-sweep signal (a camera removed)
 *    as much as a convenience one.
 */
object Baseline {

    const val MIN_SESSIONS = 3
    const val REGULAR_PRESENCE = 0.6
    private const val KNOWN_PRESENCE = 0.2

    fun update(prev: GeofenceBaseline?, geofenceId: String, sessionDevices: Set<String>): GeofenceBaseline {
        val counts = HashMap(prev?.deviceSessionCounts ?: emptyMap())
        for (d in sessionDevices) counts[d] = (counts[d] ?: 0) + 1
        return GeofenceBaseline(geofenceId, (prev?.sessions ?: 0) + 1, counts)
    }

    fun anomalies(
        baseline: GeofenceBaseline,
        currentDevices: Set<String>,
        priorityDevices: Set<String>,
        trackerDevices: Set<String>,
    ): List<Anomaly> {
        if (baseline.sessions < MIN_SESSIONS) return emptyList()
        val out = ArrayList<Anomaly>()

        for (d in currentDevices) {
            val known = baseline.presence(d) >= KNOWN_PRESENCE
            if (!known) {
                if (d in priorityDevices || d in trackerDevices) {
                    out.add(Anomaly(baseline.geofenceId, d, AnomalyKind.PRIORITY_NEW_DEVICE,
                        if (d in trackerDevices) "new tracker at ${baseline.geofenceId}"
                        else "new priority device at ${baseline.geofenceId}"))
                } else {
                    out.add(Anomaly(baseline.geofenceId, d, AnomalyKind.NEW_DEVICE,
                        "new device at ${baseline.geofenceId}"))
                }
            }
        }

        for ((d, _) in baseline.deviceSessionCounts) {
            if (baseline.presence(d) >= REGULAR_PRESENCE && d !in currentDevices) {
                out.add(Anomaly(baseline.geofenceId, d, AnomalyKind.DISAPPEARED_REGULAR,
                    "regular device missing from ${baseline.geofenceId}"))
            }
        }
        return out
    }
}

/** What is known about one device heard at home, when deciding whether to say it is new there. */
data class HomeHearing(
    /** Tracker, GPS unit, camera, drone, police device or hotspot. */
    val concerning: Boolean,
    /** A Wi-Fi network with a fixed address. */
    val stableWifi: Boolean,
    val mineOrTrusted: Boolean,
    val hitsThisVisit: Int,
    val spanThisVisitMs: Long,
    val rssi: Int,
    /** Earlier visits it was heard on, of [visits]. */
    val visitsHeard: Int,
    val visits: Int,
    /** Time since Home was first heard. */
    val learningMs: Long,
)

/** When Home watch speaks up. Devices heard while learning are taken as normal, whoever put them there. */
object HomeRule {
    const val MIN_LEARNING_MS = 24 * 60 * 60_000L
    const val MIN_HITS = 6
    const val MIN_SPAN_MS = 10 * 60_000L
    const val MIN_RSSI = -72
    private const val KNOWN_PRESENCE = 0.2

    enum class Decision { QUIET, ALERT, /** Alert only once it has been here on a second visit. */ ALERT_IF_SEEN_BEFORE }

    /** Whether alerts can come yet: enough visits, and spread over at least a day. */
    fun learned(visits: Int, learningMs: Long): Boolean = visits >= Baseline.MIN_SESSIONS && learningMs >= MIN_LEARNING_MS

    fun decide(h: HomeHearing): Decision = when {
        !learned(h.visits, h.learningMs) || h.mineOrTrusted -> Decision.QUIET
        h.hitsThisVisit < MIN_HITS || h.spanThisVisitMs < MIN_SPAN_MS || h.rssi < MIN_RSSI -> Decision.QUIET
        h.visitsHeard.toDouble() / h.visits >= KNOWN_PRESENCE -> Decision.QUIET
        h.concerning -> Decision.ALERT
        h.stableWifi -> Decision.ALERT_IF_SEEN_BEFORE
        else -> Decision.QUIET
    }

    /**
     * New visit counts after a visit that heard [heard]. A count of 0 means the person said they don't know that
     * device: it is never learned again, so it can keep alerting until they mark it as theirs or trusted.
     */
    fun learn(heard: Set<String>, counts: Map<String, Int>): Map<String, Int> =
        heard.filter { counts[it] != 0 }.associateWith { (counts[it] ?: 0) + 1 }

    /** The counts to save when the person says they don't know [ids]. Also for one heard only on this visit, or it would be learned when the visit ends. */
    fun dontKnow(ids: Collection<String>, counts: Map<String, Int>): Map<String, Int> =
        ids.filter { counts[it] != 0 }.associateWith { 0 }

    /** True when a device missed as many visits as learning takes, so it may have come later. It proves nothing. */
    fun mayHaveComeLater(visitsHeard: Int, visits: Int): Boolean = visits > Baseline.MIN_SESSIONS && visitsHeard <= visits - Baseline.MIN_SESSIONS
}
