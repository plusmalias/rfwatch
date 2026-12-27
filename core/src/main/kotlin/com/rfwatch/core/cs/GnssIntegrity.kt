package com.rfwatch.core.cs

import com.rfwatch.core.geo.haversineM

enum class GnssLevel { NO_FIX, CLEAR, CHECK, ALERT }

data class GnssFixSample(
    val lat: Double,
    val lon: Double,
    val altitudeM: Double?,
    val speedMps: Float?,
    val accuracyM: Float?,
    val isMock: Boolean,
    val timestampMs: Long,
)

data class GnssConstellationSnapshot(
    val totalSats: Int,
    val usedSats: Int,
    val constellationCount: Int,
    val constellationNames: List<String>,
    val meanCn0DbHz: Double,
    val cn0StdDevDb: Double,
    val timestampMs: Long,
)

data class GnssAssessment(
    val level: GnssLevel,
    val score: Double,
    val totalSats: Int,
    val usedSats: Int,
    val constellationCount: Int,
    val constellationNames: List<String>,
    val meanCn0DbHz: Double,
    val cn0StdDevDb: Double,
    val isMock: Boolean,
    val lastJumpSpeedMps: Double?,
    val reasons: List<String>,
    val updatedAtMs: Long,
)

/**
 * Passive GNSS integrity monitor checking mock-location flags, implausible jumps between
 * accurate fixes, and unusually uniform strong satellite C/N0 distributions.
 */
class GnssIntegrityMonitor {
    private var lastFix: GnssFixSample? = null
    /** Reference for the jump check. Coarse and sub-second fixes never replace it, or they would hide the jump. */
    private var lastAccurateFix: GnssFixSample? = null
    private var lastStatus: GnssConstellationSnapshot? = null
    private var lastJumpSpeedMps: Double? = null

    fun updateStatus(status: GnssConstellationSnapshot) {
        lastStatus = status
    }

    fun updateFix(fix: GnssFixSample): GnssAssessment {
        if (!isValidCoordinate(fix.lat, fix.lon)) {
            return snapshot(fix.timestampMs)
        }

        // Ignore coarse cell/network jumps and sub-second bursts.
        lastJumpSpeedMps = null
        if (isAccurateFix(fix)) {
            val prev = lastAccurateFix
            val dtSec = if (prev != null) (fix.timestampMs - prev.timestampMs) / 1000.0 else 0.0
            if (prev != null && dtSec >= MIN_JUMP_DT_SEC) {
                val distM = haversineM(prev.lat, prev.lon, fix.lat, fix.lon)
                lastJumpSpeedMps = if (distM.isFinite()) distM / dtSec else null
            }
            if (prev == null || dtSec >= MIN_JUMP_DT_SEC || dtSec < 0.0) lastAccurateFix = fix
        }

        lastFix = fix
        return snapshot(fix.timestampMs)
    }

    fun snapshot(nowMs: Long): GnssAssessment {
        val status = lastStatus
        val fix = lastFix

        val totalSats = status?.totalSats ?: 0
        val usedSats = status?.usedSats ?: 0
        val constellationCount = status?.constellationCount ?: 0
        val constellationNames = status?.constellationNames ?: emptyList()
        val meanCn0 = status?.meanCn0DbHz?.takeIf { it.isFinite() } ?: 0.0
        val stdCn0 = status?.cn0StdDevDb?.takeIf { it.isFinite() } ?: 0.0

        if (fix == null) {
            return GnssAssessment(
                level = GnssLevel.NO_FIX,
                score = 0.0,
                totalSats = totalSats,
                usedSats = usedSats,
                constellationCount = constellationCount,
                constellationNames = constellationNames,
                meanCn0DbHz = meanCn0,
                cn0StdDevDb = stdCn0,
                isMock = false,
                lastJumpSpeedMps = null,
                reasons = emptyList(),
                updatedAtMs = nowMs,
            )
        }

        val reasons = ArrayList<String>()
        var score = 0.0
        var level = GnssLevel.CLEAR

        if (fix.isMock) {
            reasons += "Location provider marks this fix as simulated (mock location)"
            score = maxOf(score, 1.0)
            level = GnssLevel.ALERT
        }

        val jumpSpeed = lastJumpSpeedMps
        if (jumpSpeed != null && jumpSpeed.isFinite() && jumpSpeed > JUMP_SPEED_CHECK_MPS) {
            val roundedSpeed = jumpSpeed.toInt()
            reasons += "Large position jump (${roundedSpeed} m/s) between accurate fixes — could be multipath, tunnel exit, or spoofing"
            if (jumpSpeed > JUMP_SPEED_ALERT_MPS) {
                score = maxOf(score, 0.85)
                level = maxLevel(level, GnssLevel.ALERT)
            } else {
                score = maxOf(score, 0.55)
                level = maxLevel(level, GnssLevel.CHECK)
            }
        }

        if (status != null &&
            status.usedSats >= UNIFORM_MIN_USED_SATS &&
            status.meanCn0DbHz.isFinite() &&
            status.meanCn0DbHz >= UNIFORM_MIN_MEAN_CN0 &&
            status.cn0StdDevDb.isFinite() &&
            status.cn0StdDevDb <= UNIFORM_MAX_STD_DEV_DB
        ) {
            reasons += "Unusually uniform strong satellite signals — can happen in open sky or with a simulator"
            score = maxOf(score, 0.45)
            level = maxLevel(level, GnssLevel.CHECK)
        }

        return GnssAssessment(
            level = level,
            score = score,
            totalSats = totalSats,
            usedSats = usedSats,
            constellationCount = constellationCount,
            constellationNames = constellationNames,
            meanCn0DbHz = meanCn0,
            cn0StdDevDb = stdCn0,
            isMock = fix.isMock,
            lastJumpSpeedMps = jumpSpeed,
            reasons = reasons,
            updatedAtMs = nowMs,
        )
    }

    private fun isValidCoordinate(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    private fun isAccurateFix(fix: GnssFixSample): Boolean {
        val acc = fix.accuracyM ?: return false
        return acc.isFinite() && acc >= 0f && acc <= MAX_JUMP_ACCURACY_M
    }

    private fun maxLevel(a: GnssLevel, b: GnssLevel): GnssLevel =
        if (b.ordinal > a.ordinal) b else a

    companion object {
        private const val MIN_JUMP_DT_SEC = 1.0
        private const val MAX_JUMP_ACCURACY_M = 50f
        private const val JUMP_SPEED_CHECK_MPS = 120.0
        private const val JUMP_SPEED_ALERT_MPS = 300.0
        private const val UNIFORM_MIN_USED_SATS = 6
        private const val UNIFORM_MIN_MEAN_CN0 = 38.0
        private const val UNIFORM_MAX_STD_DEV_DB = 1.2
    }
}
