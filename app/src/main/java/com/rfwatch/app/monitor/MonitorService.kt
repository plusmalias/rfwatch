package com.rfwatch.app.monitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.rfwatch.app.MainActivity
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.discreet.Discreet

/**
 * Foreground service (type `location`) that keeps BLE/Wi-Fi/location monitoring alive while the
 * app is backgrounded (so follower detection works on a long drive). It simply starts the
 * repository's collectors on its lifecycle scope.
 *
 * Platform rules this class is written against:
 * - Android 14+: a `location` FGS needs ACCESS_FINE/COARSE_LOCATION granted *before*
 *   startForeground(), and the app must be in a while-in-use state (visible activity) when it is
 *   started. RFWatch does not hold ACCESS_BACKGROUND_LOCATION, so the service is only ever started
 *   from the visible activity ([start]); location access then continues while it runs.
 * - Android 12+: startForegroundService() from the background throws
 *   ForegroundServiceStartNotAllowedException; [start] catches it instead of crashing.
 * - After startForegroundService() the service MUST call startForeground() — stopping without it
 *   crashes the app ("did not then call Service.startForeground()"). [start] therefore checks the
 *   location grant up front so the in-service failure path is only reached on a race.
 * - No BOOT_COMPLETED receiver: Android 15 restricts FGS launches from boot, and auto-start at
 *   boot would also need background location.
 */
class MonitorService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            // "Stop" from the ongoing notification. Not reached via startForegroundService(), so
            // stopping without startForeground() is allowed here.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startForegroundCompat()) {
            // Refused by the system: e.g. a sticky restart while the app is in the background
            // (Android 14 does not allow a location FGS to start then), or location was revoked.
            // Stop instead of crashing; the activity starts monitoring again when next opened.
            stopSelf()
            return START_NOT_STICKY
        }
        // onStartCommand runs again for every start request; the repository ignores repeats
        // while its collectors on this service's scope are still active.
        val repo = (application as RfWatchApp).container.repository
        repo.startMonitoring(lifecycleScope)
        running.value = true
        repo.publishStatus()
        return START_STICKY
    }

    /** Returns false when the system does not allow this foreground start. */
    private fun startForegroundCompat(): Boolean {
        ensureChannel(this)
        val discreet = Discreet.neutralNotifications(this)
        val open = PendingIntent.getActivity(
            this, 3,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n: Notification = NotificationCompat.Builder(this, AlertManager.MONITOR_CHANNEL)
            .setSmallIcon(if (discreet) android.R.drawable.ic_popup_reminder else android.R.drawable.ic_menu_mylocation)
            .setContentTitle(if (discreet) "Reminder" else "RFWatch monitoring")
            .setContentText(if (discreet) "Running" else "Scanning for trackers and priority devices")
            .setContentIntent(open)
            .addAction(
                0, "Stop",
                PendingIntent.getService(
                    this, 4, Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(if (discreet) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        if (!hasLocationPermission(this)) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, n)
            }
            true
        } catch (e: SecurityException) { // missing location grant / not while-in-use (API 34+)
            false
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException (API 31+)
            false
        }
    }

    override fun onDestroy() {
        running.value = false
        (application as RfWatchApp).container.repository.publishStatus()
        super.onDestroy()
    }

    companion object {
        /** Whether monitoring is running (read by the quick-settings tile and widget). */
        val running = kotlinx.coroutines.flow.MutableStateFlow(false)
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.rfwatch.app.monitor.STOP"

        /** A `location`-type FGS requires one of the location runtime permissions (Android 14+). */
        fun hasLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /**
         * Start monitoring. Call only from a visible activity (while-in-use). Returns false, without
         * starting anything, when location is not granted or the system refuses a foreground start
         * (app in background) — never throws.
         */
        fun start(context: Context): Boolean {
            if (!hasLocationPermission(context)) return false
            val i = Intent(context, MonitorService::class.java)
            return try {
                ContextCompat.startForegroundService(context, i)
                true
            } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException / background start
                false
            } catch (e: SecurityException) {
                false
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }

        /** The channel normally comes from AlertManager; create it here too so startForeground never sees a missing channel. */
        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(AlertManager.MONITOR_CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(AlertManager.MONITOR_CHANNEL, "Monitoring active", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }
}
