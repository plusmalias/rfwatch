package com.rfwatch.core.cs.cell

/** Cellular radio access technology, ordered oldest→newest for downgrade detection. */
enum class RadioType(val generation: Int) {
    GSM(2), CDMA(2), WCDMA(3), LTE(4), NR(5), UNKNOWN(0)
}

/**
 * One observed cell (serving or neighbour) at a point in time. Fields mirror what Android's
 * `CellInfo`/`CellIdentity` exposes to a non-rooted app; any may be null when the modem
 * does not report it.
 *
 * @param areaCode LAC (GSM/WCDMA) or TAC (LTE/NR).
 * @param cellId CID / CI — the global cell identity.
 * @param pci physical cell id (LTE/NR only).
 * @param channel ARFCN / EARFCN / NR-ARFCN (the radio channel).
 */
data class CellObservation(
    val radio: RadioType,
    val mcc: Int?,
    val mnc: Int?,
    val areaCode: Int?,
    val cellId: Long?,
    val pci: Int?,
    val channel: Int?,
    val signalDbm: Int,
    val isServing: Boolean,
    val isRegistered: Boolean,
    val timestampMs: Long,
) {
    /** Identity used for "have I seen this cell before" comparisons. */
    fun key(): String = "${radio.name}:$mcc:$mnc:$areaCode:$cellId"

    /** True when [signalDbm] is a plausible cellular measurement (excludes Android UNAVAILABLE / Int.MAX_VALUE). */
    fun hasValidSignal(): Boolean = signalDbm in -140..-25

    /** True when both global cell ID and area code (LAC/TAC) were reported. */
    fun hasValidIdentity(): Boolean = cellId != null && areaCode != null
}

/** A single reason the current serving cell looks suspicious. */
enum class CellFindingType {
    NO_2G_NETWORK,       // on 2G where every 2G network has been switched off
    DOWNGRADE_2G,        // moved to 2G where 4G/5G was working, with no everyday reason found
    FALLBACK_2G,         // moved to 2G with an everyday reason (a call, weak 4G, travel, a 2G tower used before)
    LONE_CELL,           // serving cell with no neighbours where neighbours are normal
    UNKNOWN_CELL,        // serving cell never seen here before (after a learning period)
    AREA_INCONSISTENT,   // same cell id now advertises a different LAC/TAC
    RAPID_RESELECTION,   // serving cell changing far faster than movement explains
    SIGNAL_ANOMALY,      // implausibly strong signal (catcher is physically close)
}

data class CellFinding(val type: CellFindingType, val weight: Double, val detail: String)

enum class CellThreatLevel { NONE, LOW, MEDIUM, HIGH }

data class CellAssessment(
    val level: CellThreatLevel,
    val score: Double,
    val findings: List<CellFinding>,
    val servingSummary: String,
    val learning: Boolean,
    val scanCount: Int = 0,
    val learningScans: Int = 20,
    val serving: CellObservation? = null,
    val neighbors: List<CellObservation> = emptyList(),
    val updatedAtMs: Long = 0L,
    /** The tower a finding is about when that is not [serving], as with a second SIM. */
    val evidence: CellObservation? = null,
) {
    /** The tower to name in an alert. */
    val suspect: CellObservation? get() = evidence ?: serving

    /** [suspect] in words. */
    val suspectSummary: String get() = evidence?.let {
        "${it.radio.name} cell ${it.cellId} / area ${it.areaCode} @ ${if (it.hasValidSignal()) "${it.signalDbm} dBm" else "signal unknown"}"
    } ?: servingSummary
}
