package com.rfwatch.app.ui.screens

import com.rfwatch.core.cs.GnssAssessment
import com.rfwatch.core.cs.GnssLevel
import com.rfwatch.core.cs.RfEnvSnapshot
import com.rfwatch.core.cs.RfEnvState
import com.rfwatch.core.cs.cell.CellAssessment
import com.rfwatch.core.cs.cell.CellThreatLevel

/** Cellular line. [live] is false once the reading is old or monitoring has stopped. */
internal fun cellHub(cell: CellAssessment?, live: Boolean): Verdict {
    cell ?: return Verdict("Waiting for cell info", VerdictTone.UNKNOWN)
    val state = when {
        cell.level != CellThreatLevel.NONE -> cell.level.name
        cell.serving == null -> "not checked"
        cell.learning -> "learning"
        else -> cell.level.name
    }
    val tone = when (cell.level) {
        CellThreatLevel.HIGH -> VerdictTone.DANGER
        CellThreatLevel.MEDIUM, CellThreatLevel.LOW -> VerdictTone.WARN
        CellThreatLevel.NONE -> if (!live || cell.serving == null || cell.learning) VerdictTone.UNKNOWN else VerdictTone.GOOD
    }
    return Verdict(if (live) "Now: $state · ${cell.servingSummary}" else "Not live — last reading: $state · ${cell.servingSummary}", tone)
}

/** Radio environment and GPS line. Pass only live readings; null when there are none. */
internal fun rfEnvHub(rf: RfEnvSnapshot?, gnss: GnssAssessment?): Verdict? {
    val text = listOfNotNull(
        rf?.let { "RF: ${it.state.name.replace('_', ' ')}" },
        gnss?.let { "GPS: ${it.level.name.replace('_', ' ')}" },
    ).joinToString(" · ").ifEmpty { return null }
    val tone = when {
        rf?.state == RfEnvState.SUDDEN_DROP || gnss?.level == GnssLevel.ALERT -> VerdictTone.DANGER
        gnss?.level == GnssLevel.CHECK || rf?.state == RfEnvState.CROWDED -> VerdictTone.WARN
        gnss?.level == GnssLevel.CLEAR && rf?.state != RfEnvState.LEARNING -> VerdictTone.GOOD
        else -> VerdictTone.UNKNOWN
    }
    return Verdict(text, tone)
}
