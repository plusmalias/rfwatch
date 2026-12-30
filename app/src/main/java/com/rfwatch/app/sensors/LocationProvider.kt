package com.rfwatch.app.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.rfwatch.app.scan.LocationFixHolder
import com.rfwatch.core.cs.GnssConstellationSnapshot
import com.rfwatch.core.cs.GnssFixSample
import com.rfwatch.core.map.LocationFilter
import com.rfwatch.core.model.GpsFix
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * GPS fixes via the platform [LocationManager] — zero Google Play Services so the offline build
 * stays strictly offline. Enhanced with Hunt's indoor-drift protection:
 *  - API 31+ prefers `LocationManager.FUSED_PROVIDER` (Wi-Fi/cell/GNSS fusion) alongside GPS/Network;
 *  - registers `GnssStatus.Callback` for live used-satellite count and mean C/N0 (dB-Hz) multipath gating;
 *  - monitors accelerometer zero-velocity (ZUPT) and feeds all fixes through [LocationFilter] so sitting
 *    indoors never draws fake bushland/neighbourhood walk teleports.
 */
class LocationProvider(private val context: Context) {

    internal val appContext: Context get() = context.applicationContext

    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    @Volatile private var lastWifiBssids: Map<String, Int> = emptyMap()
    @Volatile private var lastWifiBssidsMs: Long = 0L

    /** Called by the repository on each Wi-Fi scan so [LocationFilter] can anchor stationary indoor fixes. */
    fun updateWifiAnchor(bssids: Map<String, Int>, @Suppress("UNUSED_PARAMETER") nowMs: Long) {
        if (bssids.isNotEmpty()) {
            lastWifiBssids = bssids
            lastWifiBssidsMs = SystemClock.elapsedRealtime()
        }
    }

    /** Whether the phone's Location switch is on. Off, Android withholds BLE, Wi-Fi and cell results. */
    fun isLocationOn(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled
    else @Suppress("DEPRECATION") (Settings.Secure.getInt(
        context.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_OFF,
    ) != Settings.Secure.LOCATION_MODE_OFF)

    @SuppressLint("MissingPermission") // caller gates on ACCESS_FINE_LOCATION
    fun fixes(
        minIntervalMs: Long = 1000L,
        minDistanceM: Float = 0f,
        onGnssStatus: ((GnssConstellationSnapshot) -> Unit)? = null,
        onRawFix: ((GnssFixSample) -> Unit)? = null,
    ): Flow<GpsFix> = callbackFlow {
        val locFilter = LocationFilter()
        // Ages and gaps below use the monotonic clock; a corrected wall clock must not freeze or replay them.
        var accelGravity = 0.0
        var accelStartMs = 0L
        var lastMotionMs = 0L
        var gnssUsedSats = 0
        var gnssMeanCn0DbHz = 0.0
        var lastGnssStatusMs = 0L
        var lastStationaryEmitMs = Long.MIN_VALUE / 2
        var lastFix: GpsFix? = null
        var lastFixSentMs = 0L

        fun isDeviceStill(nowMs: Long): Boolean {
            if (accelStartMs == 0L || nowMs - accelStartMs < 3_000L) return false
            return nowMs - lastMotionMs >= 4_000L
        }

        val accelListener = object : SensorEventListener {
            override fun onSensorChanged(ev: SensorEvent) {
                if (ev.sensor.type != Sensor.TYPE_ACCELEROMETER) return
                val mag = sqrt((ev.values[0] * ev.values[0] + ev.values[1] * ev.values[1] + ev.values[2] * ev.values[2]).toDouble())
                val now = SystemClock.elapsedRealtime()
                if (accelStartMs == 0L) { accelStartMs = now; accelGravity = mag }
                else accelGravity = 0.90 * accelGravity + 0.10 * mag
                if (abs(mag - accelGravity) > 0.65) lastMotionMs = now
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        val gnssCb = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                val total = status.satelliteCount
                var used = 0
                var cn0Sum = 0.0
                val usedCn0 = if (onGnssStatus != null) ArrayList<Double>(total) else null
                val constellations = if (onGnssStatus != null) HashSet<String>() else null
                for (i in 0 until total) {
                    if (constellations != null) {
                        constellationName(status.getConstellationType(i))?.let { constellations += it }
                    }
                    if (status.usedInFix(i)) {
                        val cn0 = status.getCn0DbHz(i).toDouble()
                        used++
                        cn0Sum += cn0
                        usedCn0?.add(cn0)
                    }
                }
                val meanCn0 = if (used > 0) cn0Sum / used else 0.0
                val nowMs = System.currentTimeMillis()
                gnssUsedSats = used
                gnssMeanCn0DbHz = meanCn0
                lastGnssStatusMs = SystemClock.elapsedRealtime()
                if (onGnssStatus != null && usedCn0 != null && constellations != null) {
                    val variance = if (usedCn0.isNotEmpty()) {
                        usedCn0.sumOf { (it - meanCn0) * (it - meanCn0) } / usedCn0.size
                    } else 0.0
                    val sortedNames = constellations.sorted()
                    onGnssStatus(
                        GnssConstellationSnapshot(
                            totalSats = total,
                            usedSats = used,
                            constellationCount = sortedNames.size,
                            constellationNames = sortedNames,
                            meanCn0DbHz = meanCn0,
                            cn0StdDevDb = sqrt(variance),
                            timestampMs = nowMs,
                        ),
                    )
                }
            }
        }

        fun onLocation(loc: Location) {
            val nowMs = SystemClock.elapsedRealtime()
            // GPS fixes carry satellite time and network fixes phone time. Date both from the phone's clock, or a
            // slightly slow phone sees GPS fixes "from the future" and drops them, and jump speeds come out wrong.
            val fixWallMs = System.currentTimeMillis() - (nowMs - loc.elapsedRealtimeNanos / 1_000_000L)
            if (onRawFix != null) {
                val isMock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) loc.isMock
                else @Suppress("DEPRECATION") loc.isFromMockProvider
                onRawFix(
                    GnssFixSample(
                        lat = loc.latitude,
                        lon = loc.longitude,
                        altitudeM = if (loc.hasAltitude()) loc.altitude else null,
                        speedMps = if (loc.hasSpeed()) loc.speed else null,
                        accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
                        isMock = isMock,
                        timestampMs = fixWallMs,
                        provider = loc.provider,
                    ),
                )
            }
            val isFused = Build.VERSION.SDK_INT >= 31 && loc.provider == LocationManager.FUSED_PROVIDER
            val isGps = loc.provider == LocationManager.GPS_PROVIDER
            val isHighAcc = isFused || isGps
            val accM = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 50.0
            val gnssFresh = nowMs - lastGnssStatusMs <= 15_000L
            val out = locFilter.accept(
                tS = loc.elapsedRealtimeNanos / 1e9,
                lat = loc.latitude,
                lon = loc.longitude,
                accM = accM,
                highAccuracy = isHighAcc,
                speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else null,
                deviceStill = isDeviceStill(nowMs),
                wifiBssids = if (nowMs - lastWifiBssidsMs <= 25_000L) lastWifiBssids else emptyMap(),
                gnssUsedSats = if (gnssFresh) gnssUsedSats else null,
                gnssMeanCn0DbHz = if (gnssFresh) gnssMeanCn0DbHz else null,
            )
            if (out == null) {
                // Sitting still indoors, only rough fixes arrive and the filter rejects them. While they agree with
                // the last place, repeat it unchanged (old timestamp too), so it does not expire as "no location".
                val held = lastFix ?: return
                if (nowMs - lastFixSentMs >= 8_000L && LocationFixHolder.confirms(held, loc.latitude, loc.longitude, accM)) {
                    lastFixSentMs = nowMs
                    trySend(held)
                }
                return
            }

            if (out.stationaryHeld) {
                if (nowMs - lastStationaryEmitMs < 8_000L) return
                lastStationaryEmitMs = nowMs
            } else {
                lastStationaryEmitMs = nowMs
            }
            val fix = GpsFix(
                lat = out.loc.lat,
                lon = out.loc.lon,
                accuracyM = out.loc.accM,
                timestampMs = fixWallMs,
                bearingDeg = if (!out.stationaryHeld && loc.hasBearing()) loc.bearing.toDouble() else null,
                speedMps = if (out.stationaryHeld) 0.0 else if (loc.hasSpeed()) loc.speed.toDouble() else null,
                provider = loc.provider,
            )
            lastFix = fix
            lastFixSentMs = nowMs
            trySend(fix)
        }

        // Not a lambda: before API 30 the framework calls these, and a lambda has no body for them
        // (AbstractMethodError when Location is switched off or a provider changes state).
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = onLocation(location)
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            @Deprecated("Called by the framework before API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }

        val mainLooper = Looper.getMainLooper()
        if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in lm.allProviders) {
            runCatching {
                val req = LocationRequest.Builder(minIntervalMs.coerceAtLeast(1000L))
                    .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateDistanceMeters(minDistanceM)
                    .build()
                lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, req, context.mainExecutor, listener)
            }
        }
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { p ->
            runCatching { lm.requestLocationUpdates(p, minIntervalMs, minDistanceM, listener, mainLooper) }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) lm.registerGnssStatusCallback(context.mainExecutor, gnssCb)
            else @Suppress("DEPRECATION") lm.registerGnssStatusCallback(gnssCb, Handler(mainLooper))
        }
        sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(accelListener, it, SensorManager.SENSOR_DELAY_NORMAL)
        }

        awaitClose {
            runCatching { lm.removeUpdates(listener) }
            runCatching { lm.unregisterGnssStatusCallback(gnssCb) }
            runCatching { sm?.unregisterListener(accelListener) }
        }
    }

    private fun constellationName(type: Int): String? = when (type) {
        GnssStatus.CONSTELLATION_GPS -> "GPS"
        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
        GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
        GnssStatus.CONSTELLATION_QZSS -> "QZSS"
        GnssStatus.CONSTELLATION_SBAS -> "SBAS"
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && type == GnssStatus.CONSTELLATION_IRNSS) "NavIC" else null
    }
}
