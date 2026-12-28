package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellIdentityNr
import android.telephony.CellSignalStrengthNr
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import com.rfwatch.core.cs.cell.CellObservation
import com.rfwatch.core.cs.cell.RadioType

/**
 * Reads the serving and neighbouring cells from [TelephonyManager] and maps them to the
 * Android-free [CellObservation] that the unit-tested [com.rfwatch.core.cs.cell.StingrayDetector]
 * consumes. Requires ACCESS_FINE_LOCATION (cell identity is location-gated on Android 10+);
 * READ_PHONE_STATE is not needed by these calls. Non-rooted: this is all a normal app can see.
 *
 * On API 29+ a fresh modem snapshot is requested with `requestCellInfoUpdate()` (bounded by a
 * timeout); `getAllCellInfo()` alone returns a cache that can be minutes old. The scanner is
 * poll-based, so no PhoneStateListener / TelephonyCallback is registered and nothing can leak.
 */
class CellScanner(
    context: Context,
    private val env: ScanEnvironment = ScanEnvironment(context),
) {

    private val tm = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val hasTelephony: Boolean =
        env.hasFeature(PackageManager.FEATURE_TELEPHONY) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && env.hasFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS))

    private val _health = MutableStateFlow(ScanHealth())
    val health: StateFlow<ScanHealth> = _health.asStateFlow()

    /** False on Wi-Fi-only tablets / emulators without a modem. */
    val isSupported: Boolean get() = hasTelephony && tm != null

    @SuppressLint("MissingPermission") // CELL_INFO permissions verified via env.missing() first
    suspend fun scanOnce(nowMs: Long = System.currentTimeMillis()): List<CellObservation> {
        val t = tm
        if (!hasTelephony || t == null) {
            _health.value = ScanHealth(ScanStatus.UNSUPPORTED, "No cellular radio")
            return emptyList()
        }
        val missing = env.missing(ScanPermissions.Operation.CELL_INFO)
        if (missing.isNotEmpty()) {
            _health.value = ScanHealth(ScanStatus.PERMISSION_MISSING, "Precise location is required to read cell info", missing)
            return emptyList()
        }
        val locationOn = env.isLocationEnabled()
        val fresh = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && locationOn) requestFresh(t) else null
        val infos = fresh ?: try { t.allCellInfo } catch (e: SecurityException) { null } catch (e: Exception) { null }
        val out = infos.orEmpty().mapNotNull { runCatching { it.toObservation(nowMs) }.getOrNull() }
        _health.value = ScanHealth(
            status = when {
                !locationOn -> ScanStatus.LOCATION_OFF
                else -> ScanStatus.OK
            },
            detail = if (!locationOn) "Location services are off — Android withholds cell identities" else "${out.size} cells",
            lastStartMs = nowMs,
            lastResultMs = if (out.isNotEmpty()) nowMs else _health.value.lastResultMs,
        )
        return out
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    @SuppressLint("MissingPermission")
    private suspend fun requestFresh(t: TelephonyManager): List<CellInfo>? = withTimeoutOrNull(FRESH_TIMEOUT_MS) {
        suspendCancellableCoroutine<List<CellInfo>?> { cont ->
            try {
                t.requestCellInfoUpdate(Executor { it.run() }, object : TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                        if (cont.isActive) cont.resume(cellInfo)
                    }

                    override fun onError(errorCode: Int, detail: Throwable?) {
                        if (cont.isActive) cont.resume(null)
                    }
                })
            } catch (e: SecurityException) {
                if (cont.isActive) cont.resume(null)
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun CellInfo.toObservation(nowMs: Long): CellObservation? {
        return when (this) {
        is CellInfoLte -> {
            val id = cellIdentity
            val ss = cellSignalStrength
            CellObservation(
                radio = RadioType.LTE,
                mcc = mccOf(@Suppress("DEPRECATION") id.mcc) { id.mccString },
                mnc = mncOf(@Suppress("DEPRECATION") id.mnc) { id.mncString },
                areaCode = id.tac.nullIfUnavailable(),
                cellId = CellValues.intAsLong(id.ci),
                pci = id.pci.nullIfUnavailable(),
                channel = id.earfcn.nullIfUnavailable(),
                signalDbm = CellValues.dbm(ss.dbm),
                isServing = isRegistered,
                isRegistered = isRegistered,
                timestampMs = nowMs,
            )
        }
        is CellInfoGsm -> {
            val id = cellIdentity
            CellObservation(
                radio = RadioType.GSM,
                mcc = mccOf(@Suppress("DEPRECATION") id.mcc) { id.mccString },
                mnc = mncOf(@Suppress("DEPRECATION") id.mnc) { id.mncString },
                areaCode = id.lac.nullIfUnavailable(),
                cellId = CellValues.intAsLong(id.cid),
                pci = null,
                channel = id.arfcn.nullIfUnavailable(),
                signalDbm = CellValues.dbm(cellSignalStrength.dbm),
                isServing = isRegistered,
                isRegistered = isRegistered,
                timestampMs = nowMs,
            )
        }
        is CellInfoWcdma -> {
            val id = cellIdentity
            CellObservation(
                radio = RadioType.WCDMA,
                mcc = mccOf(@Suppress("DEPRECATION") id.mcc) { id.mccString },
                mnc = mncOf(@Suppress("DEPRECATION") id.mnc) { id.mncString },
                areaCode = id.lac.nullIfUnavailable(),
                cellId = CellValues.intAsLong(id.cid),
                pci = id.psc.nullIfUnavailable(),
                channel = id.uarfcn.nullIfUnavailable(),
                signalDbm = CellValues.dbm(cellSignalStrength.dbm),
                isServing = isRegistered,
                isRegistered = isRegistered,
                timestampMs = nowMs,
            )
        }
        else -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this is CellInfoNr) {
                val id = cellIdentity as? CellIdentityNr ?: return null
                val ss = cellSignalStrength as? CellSignalStrengthNr
                CellObservation(
                    radio = RadioType.NR,
                    mcc = id.mccString?.toIntOrNull(),
                    mnc = id.mncString?.toIntOrNull(),
                    areaCode = id.tac.nullIfUnavailable(),
                    cellId = id.nci.nullIfUnavailable(),
                    pci = id.pci.nullIfUnavailable(),
                    channel = id.nrarfcn.nullIfUnavailable(),
                    signalDbm = CellValues.dbm(ss?.dbm ?: cellSignalStrength.dbm),
                    isServing = isRegistered,
                    isRegistered = isRegistered,
                    timestampMs = nowMs,
                )
            } else null
        }
        }
    }

    private inline fun mccOf(legacy: Int, modern: () -> String?): Int? {
        val value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) modern()?.toIntOrNull() else null
        return value ?: legacy.nullIfUnavailable()
    }

    private inline fun mncOf(legacy: Int, modern: () -> String?): Int? {
        val value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) modern()?.toIntOrNull() else null
        return value ?: legacy.nullIfUnavailable()
    }

    // CellInfo reports Integer.MAX_VALUE / Long.MAX_VALUE for unknown fields.
    private fun Int.nullIfUnavailable(): Int? = CellValues.int(this)
    private fun Long.nullIfUnavailable(): Long? = CellValues.long(this)

    private companion object {
        const val FRESH_TIMEOUT_MS = 5_000L
    }
}
