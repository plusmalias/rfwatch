package com.rfwatch.core.cs

import com.rfwatch.core.math.median

enum class RfEnvState { LEARNING, QUIET, NORMAL, BUSY, CROWDED, SUDDEN_DROP, NOT_MEASURED }

data class RfEnvSnapshot(
    val state: RfEnvState,
    val bleCount: Int,
    val wifiCount: Int,
    val cellSignalDbm: Int?,
    val bleBaseline: Double?,
    val wifiBaseline: Double?,
    val dropRatio: Double?,
    val sampleCount: Int,
    val summary: String,
    val updatedAtMs: Long,
    val bleMeasured: Boolean = true,
    val wifiMeasured: Boolean = true,
    /** The drop has lasted [RfEnvironmentScorer.DROP_LASTING_MS] with the phone in one place all along. */
    val dropLasting: Boolean = false,
    /** False when there is no fresh tower reading. True with no [cellSignalDbm]: the phone reported no tower in use. */
    val cellMeasured: Boolean = cellSignalDbm != null,
)

/**
 * Tracks a rolling median baseline of nearby BLE and Wi-Fi counts to classify the current
 * RF environment and highlight sudden drops in ambient signal count without false alarms
 * from single outliers. A count of null means the scan didn't run or gave nothing usable: that is never read as
 * "zero devices", because a scan Android refused looks just like silence.
 */
class RfEnvironmentScorer(
    val learningSamples: Int = 6,
    val historySize: Int = 30,
) {
    private val maxHistory = historySize.coerceAtLeast(1)
    private val requiredLearning = learningSamples.coerceAtLeast(0)
    private val bleHistory = ArrayDeque<Double>(maxHistory)
    private val wifiHistory = ArrayDeque<Double>(maxHistory)
    private var sampleCount = 0

    private var dropSinceMs: Long? = null

    /** [still]: whether the phone has stayed in one place; false when moving or unknown. */
    fun update(
        bleCount: Int?, wifiCount: Int?, cellSignalDbm: Int?, nowMs: Long, still: Boolean = false, cellMeasured: Boolean = cellSignalDbm != null,
    ): RfEnvSnapshot {
        val ble = (bleCount ?: 0).coerceAtLeast(0)
        val wifi = (wifiCount ?: 0).coerceAtLeast(0)
        val validCellDbm = cellSignalDbm?.takeIf { it in -140..-25 }
        val combined = ble + wifi

        if (bleCount == null || wifiCount == null) {
            dropSinceMs = null
            return RfEnvSnapshot(
                state = RfEnvState.NOT_MEASURED, bleCount = ble, wifiCount = wifi, cellSignalDbm = validCellDbm,
                bleBaseline = null, wifiBaseline = null, dropRatio = null, sampleCount = sampleCount,
                summary = when {
                    bleCount != null -> "No fresh Wi-Fi scan"
                    wifiCount != null -> "Bluetooth isn't being scanned"
                    else -> "Bluetooth and Wi-Fi aren't being scanned"
                },
                updatedAtMs = nowMs, bleMeasured = bleCount != null, wifiMeasured = wifiCount != null, cellMeasured = cellMeasured,
            )
        }

        sampleCount++
        val learning = sampleCount <= requiredLearning

        if (learning) {
            appendSample(ble.toDouble(), wifi.toDouble())
            val bleBase = if (bleHistory.isNotEmpty()) median(bleHistory) else null
            val wifiBase = if (wifiHistory.isNotEmpty()) median(wifiHistory) else null
            return RfEnvSnapshot(
                state = RfEnvState.LEARNING,
                bleCount = ble,
                wifiCount = wifi,
                cellSignalDbm = validCellDbm,
                bleBaseline = bleBase,
                wifiBaseline = wifiBase,
                dropRatio = null,
                sampleCount = sampleCount,
                summary = "Learning normal RF baseline ($sampleCount/$requiredLearning samples)",
                updatedAtMs = nowMs,
                cellMeasured = cellMeasured,
            )
        }

        // Compute baseline from prior history before recording the current sample so a sudden
        // drop does not immediately pull down the reference median.
        val bleBase = if (bleHistory.isNotEmpty()) median(bleHistory) else null
        val wifiBase = if (wifiHistory.isNotEmpty()) median(wifiHistory) else null
        val combinedBase = if (bleBase != null && wifiBase != null) bleBase + wifiBase else null
        val dropRatio = if (combinedBase != null && combinedBase > 0.0) combined / combinedBase else null

        val suddenDrop = combinedBase != null &&
            combinedBase >= SUDDEN_DROP_MIN_BASELINE &&
            combined <= SUDDEN_DROP_RATIO_THRESHOLD * combinedBase &&
            // One crowd of Bluetooth gadgets leaving is not both kinds of signal going.
            ble <= BAND_DROP_RATIO * bleBase!! && wifi <= BAND_DROP_RATIO * wifiBase!!
        if (!suddenDrop || !still) dropSinceMs = null
        if (suddenDrop && still && dropSinceMs == null) dropSinceMs = nowMs

        val state = when {
            suddenDrop -> RfEnvState.SUDDEN_DROP
            combined <= QUIET_MAX -> RfEnvState.QUIET
            combined <= NORMAL_MAX -> RfEnvState.NORMAL
            combined <= BUSY_MAX -> RfEnvState.BUSY
            else -> RfEnvState.CROWDED
        }

        val summary = when (state) {
            RfEnvState.SUDDEN_DROP ->
                "Sharp drop in nearby signals — could be shielding, walking away, or interference"
            RfEnvState.QUIET ->
                "Quiet RF environment ($ble BLE, $wifi Wi-Fi)"
            RfEnvState.NORMAL ->
                "Normal RF activity ($ble BLE, $wifi Wi-Fi)"
            RfEnvState.BUSY ->
                "Busy RF environment ($ble BLE, $wifi Wi-Fi)"
            RfEnvState.CROWDED ->
                "Crowded RF environment ($ble BLE, $wifi Wi-Fi)"
            RfEnvState.LEARNING, RfEnvState.NOT_MEASURED ->
                "Learning normal RF baseline ($sampleCount/$requiredLearning samples)"
        }

        appendSample(ble.toDouble(), wifi.toDouble())

        return RfEnvSnapshot(
            state = state,
            bleCount = ble,
            wifiCount = wifi,
            cellSignalDbm = validCellDbm,
            bleBaseline = bleBase,
            wifiBaseline = wifiBase,
            dropRatio = dropRatio,
            sampleCount = sampleCount,
            summary = summary,
            updatedAtMs = nowMs,
            dropLasting = dropSinceMs?.let { nowMs - it >= DROP_LASTING_MS } == true,
            cellMeasured = cellMeasured,
        )
    }

    private fun appendSample(ble: Double, wifi: Double) {
        bleHistory.addLast(ble)
        wifiHistory.addLast(wifi)
        while (bleHistory.size > maxHistory) bleHistory.removeFirst()
        while (wifiHistory.size > maxHistory) wifiHistory.removeFirst()
    }

    companion object {
        const val DROP_LASTING_MS = 30_000L
        private const val BAND_DROP_RATIO = 0.5
        private const val SUDDEN_DROP_MIN_BASELINE = 5.0
        private const val SUDDEN_DROP_RATIO_THRESHOLD = 0.35
        private const val QUIET_MAX = 5
        private const val NORMAL_MAX = 19
        private const val BUSY_MAX = 44
    }
}
