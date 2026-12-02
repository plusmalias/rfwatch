package com.rfwatch.app.repo

import com.rfwatch.core.cs.TrackerMatch
import com.rfwatch.core.cs.TrackerType
import com.rfwatch.core.detect.FingerprintDb
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.id.Fingerprint
import com.rfwatch.core.id.Makers
import com.rfwatch.core.model.Band
import com.rfwatch.core.rules.DeviceFacts
import com.rfwatch.core.rules.RuleCategory
import com.rfwatch.core.rules.RuleHit

/** Conservative labels from identifiers visible in radio advertisements. */
internal data class DeviceIdentity(
    val brand: String?,
    val category: String,
    val kind: DeviceKind = DeviceKind.UNKNOWN,
    val model: String? = null,
)

internal object DeviceIdentityClassifier {
    /**
     * Rule hits + Hunt's 3,297-rule [FingerprintDb] ALERT hits take precedence; otherwise the
     * payload [fingerprint] from :core decides the kind. Brand prefers tracker/payload evidence
     * over the registered company / OUI.
     */
    fun classify(
        band: Band, facts: DeviceFacts, match: TrackerMatch?, hits: List<RuleHit>,
        fingerprint: Fingerprint? = null,
        huntBle: Makers.BleId? = null,
        huntWifi: Makers.WifiId? = null,
    ): DeviceIdentity {
        val taserHit = hits.any { it.ruleId == "taser" }
        val axonHit = taserHit || hits.any { it.ruleId == "axon" } ||
            (huntBle?.kind == "police" && huntBle.label.contains("axon", ignoreCase = true))
        val lawHit = hits.firstOrNull { it.category == RuleCategory.LAW_ENFORCEMENT }
        val emergencyHit = hits.firstOrNull { it.category == RuleCategory.EMERGENCY_SERVICES }
        val toolHit = hits.firstOrNull { it.category == RuleCategory.ATTACK_TOOLS }
        val droneHit = hits.firstOrNull { it.category == RuleCategory.DRONE }
        val huntKind = huntBle?.takeIf { it.grade == FingerprintDb.Grade.ALERT || it.kind == "tracker" }?.kind
            ?: huntWifi?.takeIf { it.grade == FingerprintDb.Grade.ALERT }?.kind
        val huntLabel = huntBle?.label ?: huntWifi?.label
        val brand = if (axonHit) "Axon" else match?.type?.brand() ?: fingerprint?.brand ?: serviceBrand(facts) ?: advertiserBrand(facts)
        val fpKind = fingerprint?.kind?.takeIf { it != DeviceKind.UNKNOWN }
        val kind = when {
            axonHit || lawHit != null || huntKind in setOf("police", "gunshot") -> DeviceKind.LAW_ENFORCEMENT
            huntKind == "military" -> DeviceKind.MILITARY
            huntKind == "surveillance_hub" -> DeviceKind.SURVEILLANCE_HUB
            huntKind in setOf("fire_rescue", "ambulance", "public_safety", "emergency_vehicle") -> DeviceKind.EMERGENCY
            toolHit != null -> DeviceKind.ATTACK_TOOL
            match != null || huntKind == "tracker" -> DeviceKind.TRACKER
            droneHit != null || huntKind in setOf("drone_ble", "drone_wifi") -> DeviceKind.DRONE
            hits.any { it.category == RuleCategory.CAMERA_IOT } || huntKind in setOf("camera", "camera_glasses", "alpr") -> DeviceKind.CAMERA_IOT
            hits.any { it.category == RuleCategory.FLEET } -> DeviceKind.FLEET
            emergencyHit != null -> DeviceKind.EMERGENCY
            fpKind != null -> fpKind
            band == Band.WIFI -> DeviceKind.NETWORK
            else -> DeviceKind.UNKNOWN
        }
        val category = when {
            taserHit -> "Possible TASER signature"
            axonHit -> "Possible Axon device signature"
            // Find My "owner nearby" (an AirPods case / iPhone travelling with its owner) is kept
            // distinguishable even when the payload names a model, so it is not a threat.
            match != null && match.state == com.rfwatch.core.cs.TrackerState.NEARBY -> "Bluetooth item tracker (owner nearby)"
            match != null -> "Bluetooth item tracker"
            huntKind == "tracker" -> "Bluetooth item tracker · ${huntLabel ?: "Separated"}"
            huntKind == "police" -> "Law-enforcement signature · ${huntLabel ?: "Police gear"}"
            huntKind == "gunshot" -> "Gunshot sensor · ${huntLabel ?: "Acoustic sensor"}"
            huntKind == "fire_rescue" -> "Fire & rescue · ${huntLabel ?: "Fire gear"}"
            huntKind == "ambulance" -> "Ambulance & EMS · ${huntLabel ?: "Medical gear"}"
            huntKind == "military" -> "Military & defence · ${huntLabel ?: "Defence gear"}"
            huntKind == "surveillance_hub" -> "Surveillance hub · ${huntLabel ?: "Station / hub"}"
            huntKind in setOf("public_safety", "emergency_vehicle") -> "Emergency services · ${huntLabel ?: "Public safety"}"
            huntKind == "alpr" -> "Licence-plate camera · ${huntLabel ?: "ALPR"}"
            huntKind == "camera_glasses" -> "Camera glasses · ${huntLabel ?: "Smart glasses"}"
            huntKind == "camera" -> "Camera / IoT candidate · ${huntLabel ?: "Camera"}"
            huntKind in setOf("drone_ble", "drone_wifi") -> "Drone signature · ${huntLabel ?: "Drone"}"
            droneHit != null -> "Drone signature · ${droneHit.label}"
            hits.any { it.category == RuleCategory.CAMERA_IOT } -> "Camera / IoT candidate"
            hits.any { it.category == RuleCategory.FLEET } -> "Fleet / vehicle signature"
            lawHit != null -> "Law-enforcement signature · ${lawHit.label}"
            toolHit != null -> "Hacking tool · ${toolHit.label}"
            emergencyHit != null -> "Emergency services · ${emergencyHit.label}"
            fpKind != null && fpKind != DeviceKind.NETWORK -> fpKind.label
            band == Band.WIFI -> "Wi-Fi access point / device"
            band == Band.BLE -> "Bluetooth device"
            else -> "Radio device"
        }
        val bestModel = fingerprint?.model ?: huntLabel?.takeIf { huntBle?.kind == "notice" || huntWifi?.kind == "notice" }
        return DeviceIdentity(brand, category, kind, bestModel)
    }

    private fun TrackerType.brand(): String? = when (this) {
        TrackerType.APPLE_FIND_MY, TrackerType.APPLE_FIND_MY_ACCESSORY -> "Apple"
        TrackerType.SAMSUNG_SMARTTAG -> "Samsung"
        TrackerType.TILE -> "Tile"
        TrackerType.CHIPOLO -> "Chipolo"
        TrackerType.GOOGLE_FIND_MY -> "Google"
        TrackerType.DULT_GENERIC -> null
    }

    private fun serviceBrand(facts: DeviceFacts): String? = when {
        0xFD44 in facts.serviceUuids -> "Apple"
        0xFD59 in facts.serviceUuids || 0xFD5A in facts.serviceUuids -> "Samsung"
        setOf(0xFEED, 0xFEEC, 0xFD84).any { it in facts.serviceUuids } -> "Tile"
        setOf(0xFE33, 0xFE65).any { it in facts.serviceUuids } -> "Chipolo"
        0xFEAA in facts.serviceUuids -> "Google"
        else -> null
    }

    /** Manufacturer IDs follow Bluetooth SIG assigned numbers; names are advertiser-provided hints. */
    private fun advertiserBrand(facts: DeviceFacts): String? {
        val companyBrand = facts.companyIds.firstNotNullOfOrNull { COMPANY_BRANDS[it] }
        if (companyBrand != null) return companyBrand
        val label = facts.name ?: facts.ssid ?: return null
        return NAME_BRANDS.firstOrNull { (token, _) -> label.contains(token, ignoreCase = true) }?.second
    }

    private val COMPANY_BRANDS = mapOf(
        0x004C to "Apple",   // Apple Inc.
        0x0075 to "Samsung", // Samsung Electronics
        0x00E0 to "Google",   // Google LLC
    )

    // Name/SSID-based labels are intentionally broad: SSIDs and BLE names can be spoofed.
    private val NAME_BRANDS = listOf(
        "apple" to "Apple", "iphone" to "Apple", "airtag" to "Apple",
        "samsung" to "Samsung", "smarttag" to "Samsung",
        "google" to "Google", "pixel" to "Google", "nest" to "Google",
        "tile" to "Tile", "chipolo" to "Chipolo",
        "amazon" to "Amazon", "ring" to "Ring", "eufy" to "Eufy", "arlo" to "Arlo",
        "tp-link" to "TP-Link", "tplink" to "TP-Link", "xiaomi" to "Xiaomi",
        "huawei" to "Huawei", "ubiquiti" to "Ubiquiti", "unifi" to "Ubiquiti",
    )
}
