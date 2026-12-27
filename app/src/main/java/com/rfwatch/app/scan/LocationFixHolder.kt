package com.rfwatch.app.scan

import com.rfwatch.core.geo.haversineM
import com.rfwatch.core.model.GpsFix

/**
 * Thread-safe holder for the most recent location fix, shared across scan collectors.
 *
 * GPS, high-accuracy fused (≤ [FUSED_HIGH_ACC_MAX_M] m), and Android's network location all feed it.
 * A rough fix (often ±100 m) arriving between high-accuracy fixes used to replace the good one, so
 * ~2 % of sightings were stamped with a rough position. Now a lower-accuracy fix is ignored while a
 * GPS or high-accuracy fused fix that arrived within [GPS_FRESH_MS] is at least as accurate. Freshness
 * uses arrival time (monotonic clock), not the fix's own timestamp. Without fresh high-accuracy fixes
 * (indoors, car parks) network fixes are used as before.
 */
class LocationFixHolder(private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    private data class Held(val fix: GpsFix, val arrivedAt: Long)
    @Volatile private var latest: Held? = null

    /** The held fix, or null once none has arrived for [EXPIRE_MS]: an old place must not be logged as this one. */
    val current: GpsFix? get() = latest?.takeIf { clock() - it.arrivedAt <= EXPIRE_MS }?.fix

    @Volatile private var gpsArrivedAt = Long.MIN_VALUE / 2

    @Synchronized
    fun update(fix: GpsFix) {
        val now = clock()
        // The provider repeats a fix that newer, rougher ones still agree with: keep it, but it is not a new GPS fix.
        if (latest?.fix == fix) {
            latest = Held(fix, now)
            return
        }
        if (fix.provider == GPS) {
            gpsArrivedAt = now
            latest = Held(fix, now)
            return
        }
        val held = current
        val highAccFresh = held != null && isHighAccuracy(held) && now - gpsArrivedAt <= GPS_FRESH_MS
        if (highAccFresh && held!!.accuracyM <= fix.accuracyM) return
        if (isHighAccuracy(fix)) gpsArrivedAt = now
        latest = Held(fix, now)
    }

    private fun isHighAccuracy(fix: GpsFix): Boolean =
        fix.provider == GPS || (fix.provider == FUSED && fix.accuracyM <= FUSED_HIGH_ACC_MAX_M)

    companion object {
        const val GPS = "gps"
        const val FUSED = "fused"
        const val FUSED_HIGH_ACC_MAX_M = 25.0
        /** At 100 km/h a 5 s old GPS fix is ~140 m behind; GPS normally updates every second. */
        const val GPS_FRESH_MS = 5_000L
        const val EXPIRE_MS = 120_000L
        /** A rougher fix than this agrees with almost any place, so it cannot confirm one. */
        private const val CONFIRM_MAX_ACC_M = 250.0

        /** Whether a fix the filter rejected still supports [held]: the two uncertainty circles meet. */
        fun confirms(held: GpsFix, lat: Double, lon: Double, accuracyM: Double): Boolean =
            accuracyM <= CONFIRM_MAX_ACC_M && haversineM(held.lat, held.lon, lat, lon) <= accuracyM + held.accuracyM
    }
}
