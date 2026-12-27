package com.rfwatch.app.ui.screens

import androidx.compose.ui.graphics.Color
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.RadarPink
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.app.ui.theme.WarnAmber
import kotlin.math.roundToInt

/** Shared calm palette constants so [deviceCategoryColor] and [categoryColor] always agree. */
internal object CatColors {
    val Tracker = RadarPink
    val AlertRed = DangerRed
    val DroneCoral = Color(0xFFFF7A59)
    val HackingCyan = Color(0xFF22D3EE)
    val CheckAmber = WarnAmber
    val CalmSlate = Color(0xFF7B93A4)
    val CameraSlate = Color(0xFF7E9BB0)
    val AmbulanceBlue = Color(0xFF5FA8D3)
    val FireSlate = Color(0xFF7C9CB0)
    val EmergencyBlue = SignalBlue
    val MilitaryOlive = Color(0xFF8FB36B)
    val SurveillanceViolet = Color(0xFFB79CFF)
    val FleetIndigo = Color(0xFF8C9EFF)
    val WifiSky = Color(0xFF59B7FF)
    val HiddenNetBlue = Color(0xFF4F9AD6)
    val PhoneBlue = SignalBlue
    val ComputerIndigo = Color(0xFF7E8CE0)
    val AudioSlate = Color(0xFF9FB4C7)
    val WearableTeal = Color(0xFF6EB5C0)
    val MedicalSlate = Color(0xFF7FA6C9)
    val TvViolet = Color(0xFFA78BFA)
    val SmartHomeCyan = RadarCyan
    val LockViolet = Color(0xFF9D8CE0)
    val MarineBlue = Color(0xFF56B4D3)
    val AgricultureSage = Color(0xFF8BBF88)
    val EnvironmentTeal = Color(0xFF5BB2B8)
    val InfraSlate = Color(0xFF9AA7B2)
    val EnergyGreen = OkGreen
    val ToolSand = Color(0xFFD4A76A)
    val RetailTeal = Color(0xFF5DB2A4)
    val InputSlate = Color(0xFF9DA7BE)
    val NamedSilver = Color(0xFFB8C7D1)
    val RadioSlate = Color(0xFF78A1BB)
    val TowerSlate = Color(0xFF7A8F9E)
}

/** Shared category palette for radar contacts, inventory rows, and map markers. */
internal fun deviceCategoryColor(category: String?, classification: String = "UNKNOWN"): Color {
    val label = category.orEmpty().lowercase()
    return when {
        "drone" in label -> CatColors.DroneCoral
        "tracker" in label || "follower" in label -> CatColors.Tracker
        "axon" in label || "law-enforcement" in label || "police" in label -> CatColors.AlertRed
        "military" in label -> CatColors.MilitaryOlive
        "surveillance hub" in label -> CatColors.SurveillanceViolet
        "hacking tool" in label || "skimmer" in label -> CatColors.HackingCyan
        "licence-plate" in label || "alpr" in label || "camera glasses" in label -> CatColors.CheckAmber
        "fire & rescue" in label || "fire" in label -> CatColors.FireSlate
        com.rfwatch.app.ui.isAmbulanceText(label) -> CatColors.AmbulanceBlue
        "emergency services" in label -> CatColors.EmergencyBlue
        "camera" in label || "iot" in label -> if (classification == "NOTABLE") CatColors.CheckAmber else CatColors.CameraSlate
        "fleet" in label || "vehicle" in label -> CatColors.FleetIndigo
        "wi-fi" in label || "wifi" in label || "router" in label || "hotspot" in label -> CatColors.WifiSky
        "bluetooth" in label || "ble" in label -> CatColors.CalmSlate
        classification == "PRIORITY" -> CatColors.AlertRed
        classification == "NOTABLE" -> CatColors.CheckAmber
        else -> CatColors.CalmSlate
    }
}

/** Uncalibrated path-loss proxy for relative proximity only; never a measured range. */
internal fun rssiDistanceEstimateMeters(rssi: Int): Double =
    Math.pow(10.0, (-59.0 - rssi.coerceIn(-110, -20)) / (10.0 * 2.4)).coerceIn(0.5, 100.0)

internal fun formatRssiDistance(meters: Double): String =
    if (meters < 10.0) String.format(java.util.Locale.US, "%.1f", meters)
    else "${(meters / 5.0).roundToInt() * 5}"
