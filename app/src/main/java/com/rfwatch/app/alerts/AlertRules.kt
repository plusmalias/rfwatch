package com.rfwatch.app.alerts

import com.rfwatch.app.repo.cooledDown
import com.rfwatch.core.alerts.AlertType
import com.rfwatch.core.rules.RuleCategory
import com.rfwatch.core.rules.RuleHit
import com.rfwatch.core.rules.Threat

/** Cameras weaker than this are most likely a neighbour's CCTV. */
private const val CAMERA_ALERT_MIN_RSSI = -75
/** Setup hotspots of cheap hidden cameras: worth an alert at any strength. */
private val SPY_CAM_RULES = setOf("spycam_ssid", "spycam_app_ssid")

/** Alerts about something that may be travelling with the user: no sound, vibration, flash or speech. */
internal fun isQuietAlert(type: AlertType): Boolean = type == AlertType.TRACKER_FOLLOWING || type == AlertType.POSSIBLE_FOLLOWER

/**
 * The ambulance or fire equipment match to alert on: the rule packs first, else an alert-grade match
 * only the fingerprint database knows, such as an "AMBULANCE-12" hotspot.
 */
internal fun emergencyHit(hits: List<RuleHit>, databaseKind: String?, label: String): RuleHit? {
    val rule = hits.filter { it.category == RuleCategory.EMERGENCY_SERVICES }.maxByOrNull { it.threat.ordinal }
    if (rule != null && rule.threat != Threat.INFO) return rule
    if (databaseKind != "ambulance" && databaseKind != "fire_rescue") return rule
    return RuleHit("fingerprints", RuleCategory.EMERGENCY_SERVICES, databaseKind, label, Threat.NOTABLE, "fingerprint database")
}

/** A device travelling with the user is reported again only after the cooldown and only if it was heard again since. */
internal fun followerAlertDue(nowMs: Long, lastAlertMs: Long?, lastHeardMs: Long, cooldownMs: Long): Boolean =
    cooledDown(nowMs, lastAlertMs, cooldownMs) && (lastAlertMs == null || lastHeardMs > lastAlertMs || nowMs < lastAlertMs)

/**
 * Which alert, if any, one sighting of a device may raise.
 * [ownAlertPath]: police, drone and attack-tool matches have their own alerts, cooldowns and switches.
 */
internal fun deviceAlertType(
    hits: List<RuleHit>,
    classification: String,
    rssi: Int,
    trackerAlertConfirmed: Boolean,
    ownAlertPath: Boolean,
): AlertType? {
    val cameras = hits.filter { it.category == RuleCategory.CAMERA_IOT }
    return when {
        cameras.any { it.ruleId in SPY_CAM_RULES || rssi >= CAMERA_ALERT_MIN_RSSI } -> AlertType.CAMERA_IOT_SIGNATURE
        trackerAlertConfirmed -> AlertType.TRACKER_FOLLOWING
        classification == "PRIORITY" && !ownAlertPath && cameras.isEmpty() -> AlertType.PRIORITY_NEARBY
        else -> null
    }
}
