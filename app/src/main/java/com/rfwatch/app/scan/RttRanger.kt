package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A Wi-Fi RTT range to one AP: distance and its standard deviation, both in metres. */
data class RttRange(val bssid: String, val distanceM: Double, val stdDevM: Double, val timestampMs: Long)

/**
 * Wraps [WifiRttManager] (step 4). Ranges 802.11mc-responder APs so their distances can be
 * fed as hard constraints into the drive-by localiser. Entirely optional: gated behind
 * [isAvailable], which checks API 28+, [PackageManager.FEATURE_WIFI_RTT] and the live
 * `WifiRttManager.isAvailable()` (false while Wi-Fi or location is off). On devices without it
 * (most budget phones) the feature is simply absent and the rest of the app is unaffected.
 *
 * Every call re-checks permissions (fine location, + NEARBY_WIFI_DEVICES on 33+), catches the
 * SecurityException / IllegalStateException `startRanging()` can throw, and gives up after
 * [RANGING_TIMEOUT_MS] if the callback never fires.
 */
class RttRanger(
    private val context: Context,
    private val env: ScanEnvironment = ScanEnvironment(context),
) {

    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    /** Hardware + API level support, independent of the current Wi-Fi/location state. */
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && env.hasFeature(PackageManager.FEATURE_WIFI_RTT)

    val isAvailable: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && env.hasFeature(PackageManager.FEATURE_WIFI_RTT) &&
            runCatching { rttManager()?.isAvailable == true }.getOrDefault(false)

    @RequiresApi(Build.VERSION_CODES.P)
    private fun rttManager(): WifiRttManager? =
        context.getSystemService(Context.WIFI_RTT_RANGING_SERVICE) as? WifiRttManager

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission") // WIFI_RTT / WIFI_SCAN permissions verified via env.missing() first
    suspend fun rangeResponders(): List<RttRange> {
        if (!isAvailable) return emptyList()
        if (!env.canRun(ScanPermissions.Operation.WIFI_RTT) || !env.canRun(ScanPermissions.Operation.WIFI_SCAN)) return emptyList()
        val mgr = rttManager() ?: return emptyList()
        val w = wifi ?: return emptyList()
        val responders: List<ScanResult> = try {
            w.scanResults.orEmpty()
        } catch (e: SecurityException) {
            emptyList()
        }.filter { it.is80211mcResponder }
            .sortedByDescending { it.level }
            .take(RangingRequest.getMaxPeers())
        if (responders.isEmpty()) return emptyList()

        val request = runCatching { RangingRequest.Builder().addAccessPoints(responders).build() }.getOrNull()
            ?: return emptyList()
        return withTimeoutOrNull(RANGING_TIMEOUT_MS) {
            suspendCancellableCoroutine<List<RttRange>> { cont ->
                val callback = object : RangingResultCallback() {
                    override fun onRangingFailure(code: Int) { if (cont.isActive) cont.resume(emptyList()) }
                    override fun onRangingResults(results: MutableList<RangingResult>) {
                        val now = System.currentTimeMillis()
                        val ranges = results
                            .filter { it.status == RangingResult.STATUS_SUCCESS }
                            .mapNotNull { r ->
                                runCatching {
                                    RttRange(
                                        bssid = r.macAddress?.toString() ?: return@runCatching null,
                                        distanceM = r.distanceMm / 1000.0,
                                        stdDevM = r.distanceStdDevMm / 1000.0,
                                        timestampMs = now,
                                    )
                                }.getOrNull()
                            }
                        if (cont.isActive) cont.resume(ranges)
                    }
                }
                try {
                    mgr.startRanging(request, context.mainExecutor, callback)
                } catch (e: SecurityException) {
                    if (cont.isActive) cont.resume(emptyList())
                } catch (e: IllegalStateException) {
                    if (cont.isActive) cont.resume(emptyList()) // RTT became unavailable
                }
            }
        } ?: emptyList()
    }

    private companion object {
        const val RANGING_TIMEOUT_MS = 5_000L
    }
}
