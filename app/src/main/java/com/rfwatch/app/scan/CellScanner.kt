package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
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

/**
 * Reads the serving and neighbouring cells from [TelephonyManager] and maps them to the
 * Android-free [CellObservation] that the unit-tested [com.rfwatch.core.cs.cell.StingrayDetector]
 * consumes. Requires READ_PHONE_STATE and ACCESS_FINE_LOCATION (cell identity fields are
 * location-gated on Android 10+). Non-rooted: this is all a normal app can see.
 */
class CellScanner(context: Context) {

    private val tm = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager

    @Volatile private var lastPreferredKey: String? = null

    @SuppressLint("MissingPermission") // caller gates on READ_PHONE_STATE + ACCESS_FINE_LOCATION
    suspend fun scanFresh(nowMs: Long = System.currentTimeMillis()): List<CellObservation> {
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
        return parseInfos(infos, nowMs)
    }

    @SuppressLint("MissingPermission") // caller gates on READ_PHONE_STATE + ACCESS_FINE_LOCATION
    fun scanOnce(nowMs: Long = System.currentTimeMillis()): List<CellObservation> {
        val infos = runCatching { tm.allCellInfo }.getOrNull() ?: return emptyList()
        return parseInfos(infos, nowMs)
    }

    private fun parseInfos(infos: List<CellInfo>, nowMs: Long): List<CellObservation> {
        val parsed = infos.mapNotNull { it.toObservation(nowMs) }
        if (parsed.isEmpty()) return emptyList()
        val registered = parsed.withIndex().filter { it.value.isRegistered }
        if (registered.isEmpty()) return parsed
        val bestRank = registered.maxOf { radioRank(it.value.radio) }
        val topTier = registered.filter { radioRank(it.value.radio) == bestRank }
        val withId = topTier.filter { it.value.cellId != null }.ifEmpty { topTier }
        val chosen = withId.firstOrNull { lastPreferredKey != null && it.value.key() == lastPreferredKey }
            ?: withId.minBy { it.index }
        lastPreferredKey = chosen.value.key()
        return parsed.mapIndexed { idx, obs -> obs.copy(isServing = idx == chosen.index) }
    }

    private fun CellInfo.toObservation(nowMs: Long): CellObservation? {
        return when (this) {
        is CellInfoLte -> {
            val id = cellIdentity
            val ss = cellSignalStrength
            val dbm = ss.rsrp.validDbm() ?: ss.dbm.validDbm() ?: return null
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
            val dbm = cellSignalStrength.dbm.validDbm() ?: return null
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
            val dbm = cellSignalStrength.dbm.validDbm() ?: return null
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
                val dbm = ss?.ssRsrp?.validDbm() ?: ss?.csiRsrp?.validDbm() ?: (ss?.dbm ?: cellSignalStrength.dbm).validDbm() ?: return null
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

    private fun radioRank(radio: RadioType): Int = when (radio) {
        RadioType.NR, RadioType.LTE -> 3
        RadioType.WCDMA -> 2
        RadioType.GSM, RadioType.CDMA -> 1
        RadioType.UNKNOWN -> 0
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
