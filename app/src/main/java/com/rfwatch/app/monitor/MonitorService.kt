package com.rfwatch.app.monitor

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.discreet.Discreet

/**
 * Foreground service that keeps BLE/Wi-Fi/location monitoring alive while the app is
 * backgrounded (so follower detection works on a long drive). It simply starts the
 * repository's collectors on its lifecycle scope.
 */
class MonitorService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (!startForegroundCompat()) {
            // Android 14 refuses a location-type foreground service started from the background
            // (e.g. a sticky restart) unless background location is granted. Stop instead of
            // crashing; the activity starts monitoring again when it is next opened.
            stopSelf()
            return START_NOT_STICKY
        }
        // onStartCommand runs again for every start request; the repository ignores repeats
        // while its collectors on this service's scope are still active.
        val repo = (application as RfWatchApp).container.repository
        running.value = true // first: the police notification is only posted while this is set
        repo.startMonitoring(lifecycleScope)
        repo.publishStatus()
        return START_STICKY
    }

    /** Returns false when the system does not allow this foreground start. */
    private fun startForegroundCompat(): Boolean {
        val n = notification(this)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, n)
            }
            true
        } catch (e: SecurityException) {
            false
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException (API 31+)
            false
        }
    }

    override fun onDestroy() {
        running.value = false
        super.onDestroy() // cancels the collectors
        val container = (application as RfWatchApp).container
        // Nothing updates the live police notification any more; don't leave it up as if it were current.
        container.repository.lawEncounter.value?.takeIf { it.active }?.let { container.alertManager.lawEncounterEnded(it) }
        container.repository.publishStatus()
    }

    companion object {
        /** Whether monitoring is running (read by the quick-settings tile and widget). */
        val running = kotlinx.coroutines.flow.MutableStateFlow(false)
        private const val NOTIF_ID = 42
        private val LOCATION_PERMISSIONS = listOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION,
        )

        private fun notification(context: Context): Notification {
            val discreet = Discreet.neutralNotifications(context)
            return NotificationCompat.Builder(context, AlertManager.MONITOR_CHANNEL)
                .setSmallIcon(if (discreet) android.R.drawable.ic_dialog_info else android.R.drawable.ic_menu_mylocation)
                .setContentTitle(if (discreet) "Reminders" else "RFWatch monitoring")
                .setContentText(if (discreet) "Running in the background" else "Scanning for trackers and priority devices")
                .setOngoing(true)
                .build()
        }

        /** Rewrites the running notification after a discreet setting changes. */
        fun refreshNotification(context: Context) {
            if (running.value) context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(context))
        }

        fun start(context: Context) {
            // Android 14 refuses a location service without location access, and the app is then killed
            // for not having gone to the foreground. Don't start one that cannot.
            if (Build.VERSION.SDK_INT >= 34 && LOCATION_PERMISSIONS.none {
                    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
                }
            ) return
            val i = Intent(context, MonitorService::class.java)
            try {
                context.startForegroundService(i)
            } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException: the app just left the screen
                android.util.Log.w("RFWatchMonitor", "monitoring start refused: ${e.message}")
            }
        }
        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
