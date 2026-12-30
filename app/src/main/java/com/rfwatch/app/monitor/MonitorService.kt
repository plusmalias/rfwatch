package com.rfwatch.app.monitor

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.rfwatch.app.MainActivity
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.canMonitor
import com.rfwatch.app.discreet.Discreet
import com.rfwatch.app.scan.spy.SensorDiaryKeeper
import com.rfwatch.app.scan.spy.watch.SpyWatch
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps BLE/Wi-Fi/location monitoring alive while the app is
 * backgrounded (so follower detection works on a long drive). It simply starts the
 * repository's collectors on its lifecycle scope.
 */
class MonitorService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Foreground first: Android kills an app that asked for a foreground service and never shows it.
        if (!startForegroundCompat() || !mayMonitor(this)) {
            // Android 14 refuses a location-type foreground service started from the background
            // (e.g. a sticky restart) unless background location is granted, and without precise
            // location nothing would be heard. Stop instead of crashing, and say so: otherwise the
            // running notification just disappears. The activity starts monitoring again when opened.
            showOff(this, OffReason.REFUSED)
            stopSelf()
            return START_NOT_STICKY
        }
        // onStartCommand runs again for every start request; the repository ignores repeats
        // while its collectors on this service's scope are still active.
        hideOff(this)
        val container = (application as RfWatchApp).container
        container.monitorChoice.ran()
        val repo = container.repository
        val firstStart = !running.value
        running.value = true // first: the police notification is only posted while this is set
        repo.startMonitoring(lifecycleScope)
        if (firstStart) lifecycleScope.launch { repo.scanProblem.collect { refreshNotification(this@MonitorService) } }
        SpyWatch.of(this)?.start()
        SensorDiaryKeeper.of(this)?.start()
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
        SpyWatch.of(this)?.stop()
        SensorDiaryKeeper.of(this)?.stop()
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
        private const val STOPPED_NOTIF_ID = 43
        private const val EXTRA_OFF_REASON = "off_reason"

        internal fun mayMonitor(context: Context) =
            canMonitor { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

        private fun notification(context: Context): Notification {
            val discreet = Discreet.neutralNotifications(context)
            // Not before monitoring runs: building the repository would hold up going to the foreground.
            val problem = if (running.value) (context.applicationContext as RfWatchApp).container.repository.scanProblem.value else null
            return builder(context, runningNote(discreet, problem), discreet).setOngoing(true).build()
        }

        /**
         * Says that monitoring is off although the user wants it on. Tapping it opens the app, which starts it.
         * Removed as soon as monitoring runs.
         */
        internal fun showOff(context: Context, reason: OffReason) =
            context.getSystemService(NotificationManager::class.java).notify(STOPPED_NOTIF_ID, stoppedNotification(context, reason))

        internal fun hideOff(context: Context) =
            context.getSystemService(NotificationManager::class.java).cancel(STOPPED_NOTIF_ID)

        private fun stoppedNotification(context: Context, reason: OffReason): Notification {
            val discreet = Discreet.neutralNotifications(context)
            val open = MainActivity.startMonitoringIntent(context)
            return builder(context, stoppedNote(discreet, reason), discreet).setAutoCancel(true)
                .addExtras(Bundle().apply { putString(EXTRA_OFF_REASON, reason.name) }) // to reword it later
                .setContentIntent(PendingIntent.getActivity(context, 3, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build()
        }

        private fun builder(context: Context, note: MonitorNote, discreet: Boolean) =
            NotificationCompat.Builder(context, AlertManager.MONITOR_CHANNEL)
                .setSmallIcon(if (discreet) android.R.drawable.ic_dialog_info else android.R.drawable.ic_menu_mylocation)
                .setContentTitle(note.title)
                .setContentText(note.text)
                .setOnlyAlertOnce(true)

        /** Rewrites the running (or stopped) notification after a discreet setting or the scan state changes. */
        fun refreshNotification(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (running.value) nm.notify(NOTIF_ID, notification(context))
            else nm.activeNotifications.firstOrNull { it.id == STOPPED_NOTIF_ID }?.let { shown ->
                val reason = shown.notification.extras.getString(EXTRA_OFF_REASON)
                showOff(context, OffReason.entries.firstOrNull { it.name == reason } ?: OffReason.REFUSED)
            }
        }

        fun start(context: Context) {
            // Without precise location Android gives no scan results, and Android 14 refuses the service
            // and kills the app for not having gone to the foreground. Don't start one that cannot work.
            if (!mayMonitor(context)) return
            val i = Intent(context, MonitorService::class.java)
            try {
                context.startForegroundService(i)
            } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException: the app just left the screen
                android.util.Log.w("RFWatchMonitor", "monitoring start refused: ${e.message}")
                if (!running.value) showOff(context, OffReason.REFUSED)
            }
        }
        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
