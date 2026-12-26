package com.rfwatch.core.alerts

/** Alert categories, each with its own notification channel, vibration and TTS phrase. */
enum class AlertType {
    PRIORITY_NEARBY,
    PRIORITY_APPROACHING,
    TRACKER_FOLLOWING,
    NEW_AT_HOME,
    SWEEP_HIT,
    IMSI_CATCHER,
    AXON_SIGNATURE,
    LAW_ENFORCEMENT_SIGNATURE,
    CAMERA_IOT_SIGNATURE,
    DRONE_NEARBY,
    POSSIBLE_FOLLOWER,
    LAW_VEHICLE_FOLLOWING,
    EMERGENCY_VEHICLE,
    ATTACK_TOOL,
    BLE_SPAM,
    EVIL_TWIN,
    SKIMMER_SUSPECTED,
    STALKERWARE,
}

/**
 * Builds the spoken phrase for an alert. A direction is only ever spoken when we are
 * reasonably sure of it ([MIN_SPOKEN_CONFIDENCE]) and a relative bearing is available —
 * announcing a confident-sounding "rear left" from a guess would be worse than silence.
 *
 * Relative bearing is degrees clockwise from the direction the user currently faces
 * (0 = dead ahead), i.e. `targetBearing − userHeading` normalised to 0..360.
 */
object AlertPhrasing {

    const val MIN_SPOKEN_CONFIDENCE = 0.6

    private val SECTORS = listOf(
        "ahead", "ahead right", "right", "rear right",
        "behind", "rear left", "left", "ahead left",
    )

    fun relativeSector(relativeBearingDeg: Double): String {
        val norm = ((relativeBearingDeg % 360.0) + 360.0) % 360.0
        val idx = (((norm + 22.5) / 45.0).toInt()) % 8
        return SECTORS[idx]
    }

    fun phrase(type: AlertType, relativeBearingDeg: Double?, confidence: Double): String {
        val base = when (type) {
            AlertType.PRIORITY_NEARBY -> "Priority device nearby"
            AlertType.PRIORITY_APPROACHING -> "Priority device approaching"
            AlertType.TRACKER_FOLLOWING -> "Persistent item-tracker-like signal detected; this does not show that it is following you"
            AlertType.NEW_AT_HOME -> "New device detected at home"
            AlertType.SWEEP_HIT -> "Unrecognized stationary radio signature during sweep"
            AlertType.IMSI_CATCHER -> "Unusual cellular network parameter change"
            AlertType.AXON_SIGNATURE -> "Possible public-safety device signature nearby"
            AlertType.LAW_ENFORCEMENT_SIGNATURE -> "Possible public-safety radio signature nearby"
            AlertType.CAMERA_IOT_SIGNATURE -> "Possible camera / IoT radio signature nearby"
            AlertType.DRONE_NEARBY -> "Possible drone signal nearby"
            AlertType.POSSIBLE_FOLLOWER -> "Persistent nearby signal seen across multiple locations"
            AlertType.LAW_VEHICLE_FOLLOWING -> "Possible emergency/fleet equipment seen across multiple locations"
            AlertType.EMERGENCY_VEHICLE -> "Possible ambulance or fire equipment nearby"
            AlertType.ATTACK_TOOL -> "Known RF/development tool signature nearby"
            AlertType.BLE_SPAM -> "Unusual burst of Bluetooth advertising packets"
            AlertType.EVIL_TWIN -> "Possible duplicate Wi-Fi network with changed parameters"
            AlertType.SKIMMER_SUSPECTED -> "Generic UART-style Bluetooth module signature nearby"
            AlertType.STALKERWARE -> "App with elevated background monitoring permissions found"
        }
        val speakDirection = relativeBearingDeg != null && confidence > MIN_SPOKEN_CONFIDENCE
        return if (speakDirection) "$base, ${relativeSector(relativeBearingDeg!!)}" else base
    }
}
