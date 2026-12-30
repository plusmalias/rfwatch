package com.rfwatch.app.alerts

import com.rfwatch.app.repo.cooledDown
import com.rfwatch.core.alerts.AlertType
import com.rfwatch.core.id.VendorDb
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
    if (rule != null || (databaseKind != "ambulance" && databaseKind != "fire_rescue")) return rule
    return RuleHit("fingerprints", RuleCategory.EMERGENCY_SERVICES, databaseKind, label, Threat.NOTABLE, "fingerprint database")
}

/** Phones and watches take a new address about every 15 min, so one heard for less says nothing about who it is. */
private const val ROTATING_ADDRESS_MIN_SPAN_MS = 20 * 60_000L

/**
 * Whether a device has been heard long enough to be reported as travelling with the user. Most phones on a train are
 * there for the whole of one address's life; what keeps an address longer, or is [known] as a tracker or police gear,
 * needs only the scorer's own minimum.
 */
internal fun followerHeardLongEnough(band: String, address: String, known: Boolean, spanMs: Long): Boolean {
    if (known || band != "BLE" || spanMs >= ROTATING_ADDRESS_MIN_SPAN_MS) return true
    // Random addresses starting with 11 are kept until a restart; a registered maker prefix means a real, fixed address.
    return (address.substringBefore(':').toIntOrNull(16) ?: 0) >= 0xC0 || VendorDb.ouiVendor(address) != null
}

/**
 * The part of the user's own track to read for a device heard from [firstMs] to [lastMs]: at most [maxMs] back,
 * counted from now when the last time lies ahead because the clock once ran fast.
 */
internal fun followerTrackSpan(firstMs: Long, lastMs: Long, nowMs: Long, maxMs: Long): LongRange =
    maxOf(firstMs, minOf(lastMs, nowMs) - maxMs)..lastMs

/** With police alerts off, a match that may be police gear is still a device travelling with the user. */
internal fun followerAlertType(law: Boolean, lawAlertsOn: Boolean): AlertType =
    if (law && lawAlertsOn) AlertType.LAW_VEHICLE_FOLLOWING else AlertType.POSSIBLE_FOLLOWER

/** How recently a follower must have been heard to be reported again. */
private const val FOLLOWER_STILL_HEARD_MS = 5 * 60_000L

/** A device travelling with the user is reported again only after the cooldown and only while it is still heard. */
internal fun followerAlertDue(nowMs: Long, lastAlertMs: Long?, lastHeardMs: Long, cooldownMs: Long): Boolean =
    cooledDown(nowMs, lastAlertMs, cooldownMs) && (lastAlertMs == null || nowMs - lastHeardMs <= FOLLOWER_STILL_HEARD_MS)

/**
 * Which alert, if any, one sighting of a device may raise.
 * [ownAlertPath]: police and attack-tool matches have their own alerts, cooldowns and switches; so do drones that
 * broadcast Remote ID. A drone known only by maker or name is just listed and logged (see onDrone), never alerted.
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

internal const val NEUTRAL_TITLE = "Reminder"
internal const val NEUTRAL_TEXT = "Open the app for details"

/**
 * Title and text of the notice that something changed on this phone. It names no app and doesn't say what kind of change
 * it is, because someone else may see the lock screen.
 */
internal fun phoneChangedWords(discreet: Boolean): Pair<String, String> =
    if (discreet) NEUTRAL_TITLE to NEUTRAL_TEXT else "Something changed on this phone" to "Open the app to see what changed"
