package com.rfwatch.app.scan

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/**
 * Android-side runtime checks shared by every scanner and sensor: permissions (via the pure
 * [ScanPermissions] table), location-services state, hardware features and process importance.
 */
class ScanEnvironment(context: Context) {
    private val app: Context = context.applicationContext ?: context
    private val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    /** Missing runtime permissions for [op] on this device's API level (empty = OK to call). */
    fun missing(op: ScanPermissions.Operation): List<String> =
        ScanPermissions.missing(op, Build.VERSION.SDK_INT, ::isGranted)

    fun canRun(op: ScanPermissions.Operation): Boolean = missing(op).isEmpty()

    /** Master location switch. Wi-Fi/BLE/cell results are empty or withheld while it is off. */
    fun isLocationEnabled(): Boolean =
        locationManager?.let { runCatching { LocationManagerCompat.isLocationEnabled(it) }.getOrDefault(false) } ?: false

    fun hasFeature(feature: String): Boolean = runCatching { app.packageManager.hasSystemFeature(feature) }.getOrDefault(false)

    /**
     * True when the OS treats us as a foreground app for scan throttling: a visible activity OR a
     * running foreground service (importance ≤ IMPORTANCE_FOREGROUND_SERVICE), matching the Wi-Fi
     * ScanRequestProxy's background check.
     */
    fun isAppForeground(): Boolean = runCatching {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
    }.getOrDefault(true)

    /**
     * Registers a receiver for *protected system* broadcasts (Bluetooth / Wi-Fi / screen state).
     * Android 14 (targetSdk 34+) requires an explicit export flag for context-registered receivers;
     * these broadcasts are sent by the Bluetooth/system processes and are protected (cannot be
     * spoofed by apps), so RECEIVER_EXPORTED is used to guarantee delivery from the Bluetooth
     * process uid. Returns false if registration failed.
     */
    fun registerSystemReceiver(receiver: BroadcastReceiver, filter: IntentFilter): Boolean = runCatching {
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }.isSuccess

    fun unregister(receiver: BroadcastReceiver) {
        runCatching { app.unregisterReceiver(receiver) }
    }

    companion object {
        const val PERMISSION_POLL_MS = 5_000L
    }
}
