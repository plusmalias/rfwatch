package com.rfwatch.core.detect

import kotlin.math.round

enum class Tier { LOUD, NOTIFY, QUIET }

fun threatLevelFromScore(score: Int): String = when {
    score >= 80 -> "CRITICAL"
    score >= 60 -> "HIGH"
    score >= 35 -> "MEDIUM"
    else -> "LOW"
}

data class Assessment(
    val mostLikely: String,
    val likelihood: String,
    val alsoPossible: List<String>,
    val evidenceFor: List<String>,
    val evidenceAgainst: List<String>,
    val howToConfirm: List<String>,
    val threatScore: Int,
)

/**
 * Unified detection finding shared by Hunt-ported analyzers ([BleCadenceAnalyzer],
 * [SurveillanceKitCorrelator]) without pulling in HackRF sweep dependencies.
 */
class Finding(
    val key: String,
    val kind: String,
    var title: String,
    var detail: String,
    var tier: Tier,
    var confidence: Double,
    val freqMHz: Double,
    val strengthDb: Double,
    val t: Double,
    var lat: Double? = null,
    var lon: Double? = null,
    val fingerprintId: String = "",
    var protocol: String = "",
    val manufacturer: String = "",
    val deviceId: String = "",
    var threatScore: Int = 0,
    var threatLevel: String = "",
    val threatFactors: MutableList<String> = mutableListOf(),
    var assessment: Assessment? = null,
) {
    init {
        if (threatScore == 0 && confidence > 0) threatScore = round(confidence * 100).toInt().coerceIn(0, 100)
        if (threatLevel.isEmpty()) threatLevel = threatLevelFromScore(threatScore)
    }
}
