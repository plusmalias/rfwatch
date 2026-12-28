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
import com.rfwatch.app.scan.ScanEnvironment
import com.rfwatch.app.scan.ScanHealth
import com.rfwatch.app.scan.ScanPermissions
import com.rfwatch.app.scan.ScanStatus
import com.rfwatch.core.map.LocationFilter
import com.rfwatch.core.model.GpsFix
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
class LocationProvider(
    private val context: Context,
    private val env: ScanEnvironment = ScanEnvironment(context),
) {

    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    @Volatile private var lastWifiBssids: Map<String, Int> = emptyMap()
    @Volatile private var lastWifiBssidsMs: Long = 0L

    /** Called by the repository on each Wi-Fi scan so [LocationFilter] can anchor stationary indoor fixes. */
    fun updateWifiAnchor(bssids: Map<String, Int>, nowMs: Long) {
        if (bssids.isNotEmpty()) {
            lastWifiBssids = bssids
            lastWifiBssidsMs = nowMs
        }
    }

    private val _health = MutableStateFlow(ScanHealth())
    /** PERMISSION_MISSING / LOCATION_OFF / OK, for the UI ("No GPS" can then say why). */
    val health: StateFlow<ScanHealth> = _health.asStateFlow()

    private fun refreshHealth() {
        _health.value = when {
            !env.canRun(ScanPermissions.Operation.LOCATION) ->
                ScanHealth(ScanStatus.PERMISSION_MISSING, "Location permission needed", env.missing(ScanPermissions.Operation.LOCATION))
            !env.isLocationEnabled() -> ScanHealth(ScanStatus.LOCATION_OFF, "Location services are off")
            !env.canRun(ScanPermissions.Operation.GNSS_STATUS) -> ScanHealth(ScanStatus.OK, "Approximate location only (no GPS)")
            else -> ScanHealth(ScanStatus.OK)
        }
    }

    fun fixes(minIntervalMs: Long = 1000L, minDistanceM: Float = 0f): Flow<GpsFix> = callbackFlow {
        val locFilter = LocationFilter()
        var accelGravity = 0.0
        var accelStartMs = 0L
        var lastMotionMs = 0L
        var gnssUsedSats = 0
        var gnssMeanCn0DbHz = 0.0
        var lastGnssStatusMs = 0L
        var lastStationaryEmitMs = 0L

        fun isDeviceStill(nowMs: Long): Boolean {
            if (accelStartMs == 0L || nowMs - accelStartMs < 3_000L) return false
            return nowMs - lastMotionMs >= 4_000L
        }

        val accelListener = object : SensorEventListener {
            override fun onSensorChanged(ev: SensorEvent) {
                if (ev.sensor.type != Sensor.TYPE_ACCELEROMETER) return
                val mag = sqrt((ev.values[0] * ev.values[0] + ev.values[1] * ev.values[1] + ev.values[2] * ev.values[2]).toDouble())
                val now = System.currentTimeMillis()
                if (accelStartMs == 0L) { accelStartMs = now; accelGravity = mag }
                else accelGravity = 0.90 * accelGravity + 0.10 * mag
                if (abs(mag - accelGravity) > 0.65) lastMotionMs = now
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        val gnssCb = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                var used = 0
                var cn0Sum = 0.0
                for (i in 0 until status.satelliteCount) {
                    if (status.usedInFix(i)) {
                        used++
                        cn0Sum += status.getCn0DbHz(i).toDouble()
                    }
                }
                gnssUsedSats = used
                gnssMeanCn0DbHz = if (used > 0) cn0Sum / used else 0.0
                lastGnssStatusMs = System.currentTimeMillis()
            }
        }

        fun onFix(loc: Location) {
            val nowMs = System.currentTimeMillis()
            val isFused = Build.VERSION.SDK_INT >= 31 && loc.provider == LocationManager.FUSED_PROVIDER
            val isGps = loc.provider == LocationManager.GPS_PROVIDER
            val isHighAcc = isFused || isGps
            val accM = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 50.0
            val gnssFresh = nowMs - lastGnssStatusMs <= 15_000L
            val out = locFilter.accept(
                tS = loc.time / 1000.0,
                lat = loc.latitude,
                lon = loc.longitude,
                accM = accM,
                highAccuracy = isHighAcc,
                speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else null,
                deviceStill = isDeviceStill(nowMs),
                wifiBssids = if (nowMs - lastWifiBssidsMs <= 25_000L) lastWifiBssids else emptyMap(),
                gnssUsedSats = if (gnssFresh) gnssUsedSats else null,
                gnssMeanCn0DbHz = if (gnssFresh) gnssMeanCn0DbHz else null,
            ) ?: return

            if (out.stationaryHeld) {
                if (nowMs - lastStationaryEmitMs < 8_000L) return
                lastStationaryEmitMs = nowMs
            } else {
                lastStationaryEmitMs = nowMs
            }
            trySend(
                GpsFix(
                    lat = out.loc.lat,
                    lon = out.loc.lon,
                    accuracyM = out.loc.accM,
                    timestampMs = loc.time,
                    bearingDeg = if (!out.stationaryHeld && loc.hasBearing()) loc.bearing.toDouble() else null,
                    speedMps = if (out.stationaryHeld) 0.0 else if (loc.hasSpeed()) loc.speed.toDouble() else null,
                    provider = loc.provider,
                )
            )
        }

        // A full object (not a SAM lambda): on API 26–29 onStatusChanged/onProviderEnabled/
        // onProviderDisabled are abstract in the framework, and a lambda listener crashes with
        // AbstractMethodError the first time a provider is toggled.
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = onFix(location)
            override fun onProviderEnabled(provider: String) { refreshHealth() }
            override fun onProviderDisabled(provider: String) { refreshHealth() }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }

        val mainLooper = Looper.getMainLooper()
        var registered = false

        @SuppressLint("MissingPermission") // LOCATION / GNSS_STATUS permissions checked via env just above each call
        fun register() {
            val fine = env.canRun(ScanPermissions.Operation.GNSS_STATUS)
            val providers = runCatching { lm.allProviders }.getOrDefault(emptyList())
            if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in providers) {
                runCatching {
                    val req = LocationRequest.Builder(minIntervalMs.coerceAtLeast(1000L))
                        .setQuality(if (fine) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
                        .setMinUpdateDistanceMeters(minDistanceM)
                        .build()
                    lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, req, context.mainExecutor, listener)
                }
            }
            // GPS needs FINE; NETWORK works with COARSE. Only ask for providers that exist (no GPS on some tablets / emulators).
            val wanted = buildList {
                if (fine) add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
            }.filter { it in providers }
            wanted.forEach { p ->
                runCatching { lm.requestLocationUpdates(p, minIntervalMs, minDistanceM, listener, mainLooper) }
            }
            if (fine) runCatching {
                if (Build.VERSION.SDK_INT >= 30) lm.registerGnssStatusCallback(context.mainExecutor, gnssCb)
                else @Suppress("DEPRECATION") lm.registerGnssStatusCallback(gnssCb, Handler(mainLooper))
            }
            sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                runCatching { sm.registerListener(accelListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            }
            registered = true
            refreshHealth()
        }

        // Wait for a location grant instead of silently never delivering fixes (the flow is
        // collected once at start-up, possibly before the user has answered the permission dialog).
        val registrar = launch {
            while (isActive && !env.canRun(ScanPermissions.Operation.LOCATION)) {
                _health.value = ScanHealth(ScanStatus.PERMISSION_MISSING, "Location permission needed",
                    env.missing(ScanPermissions.Operation.LOCATION))
                delay(ScanEnvironment.PERMISSION_POLL_MS)
            }
            if (isActive) register()
        }

        awaitClose {
            registrar.cancel()
            if (registered) {
                runCatching { lm.removeUpdates(listener) }
                runCatching { lm.unregisterGnssStatusCallback(gnssCb) }
                runCatching { sm?.unregisterListener(accelListener) }
            }
            _health.value = _health.value.copy(status = ScanStatus.STOPPED)
        }
    }
}
