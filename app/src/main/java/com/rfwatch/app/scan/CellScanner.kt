package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellIdentityNr
import android.telephony.CellSignalStrengthNr
import android.telephony.TelephonyManager
import com.rfwatch.core.cs.cell.CellObservation
import com.rfwatch.core.cs.cell.RadioType
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** GSM / WCDMA / LTE cell IDs are Ints, so "unknown" is Int.MAX_VALUE: check it before widening. */
internal fun cellIdOrNull(id: Int): Long? = if (id == Int.MAX_VALUE) null else id.toLong()

/** A reading older than this comes from the phone's cache and says nothing about now. */
internal const val CELL_INFO_MAX_AGE_MS = 60_000L

/**
 * When a cell was measured, on the wall clock, or null when that is too long ago. Android hands out remembered cell
 * info when it can't refresh. [infoNs] and [elapsedNs] count from boot; a phone that gives no usable time gets [nowMs].
 */
internal fun cellMeasuredAt(nowMs: Long, elapsedNs: Long, infoNs: Long): Long? {
    if (infoNs <= 0L || infoNs > elapsedNs) return nowMs
    val ageMs = (elapsedNs - infoNs) / 1_000_000L
    return if (ageMs > CELL_INFO_MAX_AGE_MS) null else nowMs - ageMs
}

/** A tower in use counts even when the phone gives no signal value for it; one merely heard doesn't. Null: leave it out. */
internal fun signalToKeep(dbm: Int?, registered: Boolean): Int? = dbm ?: Int.MAX_VALUE.takeIf { registered }

/**
 * Which registered cell to watch: the newest radio type, then the one watched before, then the same operator (so a
 * phone with two SIMs is not read as jumping between towers), then the first listed. Null when none is registered.
 * One without a signal value is chosen only when no registered cell has one.
 */
internal fun chooseServing(cells: List<CellObservation>, last: CellObservation?): Int? {
    fun rank(radio: RadioType): Int = when (radio) {
        RadioType.NR, RadioType.LTE -> 3
        RadioType.WCDMA -> 2
        RadioType.GSM, RadioType.CDMA -> 1
        RadioType.UNKNOWN -> 0
    }
    val registered = cells.indices.filter { cells[it].isRegistered }.let { all -> all.filter { cells[it].hasValidSignal() }.ifEmpty { all } }
    val best = registered.maxOfOrNull { rank(cells[it].radio) } ?: return null
    val top = registered.filter { rank(cells[it].radio) == best }
    val withId = top.filter { cells[it].cellId != null }.ifEmpty { top }
    if (last == null) return withId.first()
    return withId.firstOrNull { cells[it].key() == last.key() }
        ?: withId.firstOrNull { cells[it].mcc == last.mcc && cells[it].mnc == last.mnc }
        ?: withId.first()
}

/**
 * Reads the serving and neighbouring cells from [TelephonyManager] and maps them to the
 * Android-free [CellObservation] that the unit-tested [com.rfwatch.core.cs.cell.StingrayDetector]
 * consumes. Requires READ_PHONE_STATE and ACCESS_FINE_LOCATION (cell identity fields are
 * location-gated on Android 10+). Non-rooted: this is all a normal app can see.
 */
class CellScanner(context: Context) {

    private val tm = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager

    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile private var lastServing: CellObservation? = null

    /** Whether a phone call is going on: some networks carry calls on 2G. The audio mode needs no permission. */
    fun inCall(): Boolean = runCatching { audio?.mode == AudioManager.MODE_IN_CALL }.getOrDefault(false)

    @SuppressLint("MissingPermission") // caller gates on READ_PHONE_STATE + ACCESS_FINE_LOCATION
    suspend fun scanFresh(): List<CellObservation> {
        val fresh = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            withTimeoutOrNull(3_000L) {
                suspendCancellableCoroutine<List<CellInfo>?> { cont ->
                    runCatching {
                        tm.requestCellInfoUpdate(
                            { it.run() },
                            object : TelephonyManager.CellInfoCallback() {
                                override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                                    if (cont.isActive) cont.resume(cellInfo)
                                }

                                override fun onError(errorCode: Int, detail: Throwable?) {
                                    if (cont.isActive) cont.resume(null)
                                }
                            },
                        )
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
        } else null
        val infos = fresh?.takeIf { it.isNotEmpty() } ?: runCatching { tm.allCellInfo }.getOrNull() ?: return emptyList()
        return parseInfos(infos)
    }

    private fun parseInfos(infos: List<CellInfo>): List<CellObservation> {
        // Both clocks together: read apart, the wait for the modem would make one old reading look like several.
        val nowMs = System.currentTimeMillis()
        val elapsedNs = SystemClock.elapsedRealtimeNanos()
        val parsed = infos.mapNotNull { info ->
            @Suppress("DEPRECATION") // its replacement needs Android 11
            cellMeasuredAt(nowMs, elapsedNs, info.timeStamp)?.let { info.toObservation(it) }
        }
        val chosen = chooseServing(parsed, lastServing) ?: return parsed
        lastServing = parsed[chosen]
        return parsed.mapIndexed { idx, obs -> obs.copy(isServing = idx == chosen) }
    }

    private fun CellInfo.toObservation(nowMs: Long): CellObservation? {
        return when (this) {
        is CellInfoLte -> {
            val id = cellIdentity
            val ss = cellSignalStrength
            val dbm = signalToKeep(ss.rsrp.validDbm() ?: ss.dbm.validDbm(), isRegistered) ?: return null
            CellObservation(
                radio = RadioType.LTE,
                mcc = mccOf(@Suppress("DEPRECATION") id.mcc) { id.mccString },
                mnc = mncOf(@Suppress("DEPRECATION") id.mnc) { id.mncString },
                areaCode = id.tac.nullIfUnavailable(),
                cellId = cellIdOrNull(id.ci),
                pci = id.pci.nullIfUnavailable(),
                channel = id.earfcn.nullIfUnavailable(),
                signalDbm = dbm,
                isServing = false,
                isRegistered = isRegistered,
                timestampMs = nowMs,
            )
        }
        is CellInfoGsm -> {
            val id = cellIdentity
            val dbm = signalToKeep(cellSignalStrength.dbm.validDbm(), isRegistered) ?: return null
            CellObservation(
                radio = RadioType.GSM,
                mcc = mccOf(@Suppress("DEPRECATION") id.mcc) { id.mccString },
                mnc = mncOf(@Suppress("DEPRECATION") id.mnc) { id.mncString },
                areaCode = id.lac.nullIfUnavailable(),
                cellId = cellIdOrNull(id.cid),
                pci = null,
                channel = id.arfcn.nullIfUnavailable(),
                signalDbm = dbm,
                isServing = false,
                isRegistered = isRegistered,
                timestampMs = nowMs,
            )
        }
        is CellInfoWcdma -> {
            val id = cellIdentity
            val dbm = signalToKeep(cellSignalStrength.dbm.validDbm(), isRegistered) ?: return null
            CellObservation(
                radio = RadioType.WCDMA,
                mcc = mccOf(@Suppress("DEPRECATION") id.mcc) { id.mccString },
                mnc = mncOf(@Suppress("DEPRECATION") id.mnc) { id.mncString },
                areaCode = id.lac.nullIfUnavailable(),
                cellId = cellIdOrNull(id.cid),
                pci = id.psc.nullIfUnavailable(),
                channel = id.uarfcn.nullIfUnavailable(),
                signalDbm = dbm,
                isServing = false,
                isRegistered = isRegistered,
                timestampMs = nowMs,
            )
        }
        else -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this is CellInfoNr) {
                val id = cellIdentity as? CellIdentityNr ?: return null
                val ss = cellSignalStrength as? CellSignalStrengthNr
                val dbm = ss?.ssRsrp?.validDbm() ?: ss?.csiRsrp?.validDbm() ?: (ss?.dbm ?: cellSignalStrength.dbm).validDbm()
                    ?: signalToKeep(null, isRegistered) ?: return null
                CellObservation(
                    radio = RadioType.NR,
                    mcc = id.mccString?.toIntOrNull(),
                    mnc = id.mncString?.toIntOrNull(),
                    areaCode = id.tac.nullIfUnavailable(),
                    cellId = id.nci.nullIfUnavailable(),
                    pci = id.pci.nullIfUnavailable(),
                    channel = id.nrarfcn.nullIfUnavailable(),
                    signalDbm = dbm,
                    isServing = false,
                    isRegistered = isRegistered,
                    timestampMs = nowMs,
                )
            } else null
        }
        }
    }

    // Drop out-of-range readings (e.g. Int.MAX_VALUE / CellInfo.UNAVAILABLE) before StingrayDetector.
    private fun Int.validDbm(): Int? = if (this in -140..-25) this else null

    private inline fun mccOf(legacy: Int, modern: () -> String?): Int? {
        val value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) modern()?.toIntOrNull() else null
        return value ?: legacy.nullIfUnavailable()
    }

    private inline fun mncOf(legacy: Int, modern: () -> String?): Int? {
        val value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) modern()?.toIntOrNull() else null
        return value ?: legacy.nullIfUnavailable()
    }

    // CellInfo reports Integer.MAX_VALUE / Long.MAX_VALUE for unknown fields.
    private fun Int.nullIfUnavailable(): Int? = if (this == Int.MAX_VALUE) null else this
    private fun Long.nullIfUnavailable(): Long? = if (this == Long.MAX_VALUE) null else this
}
