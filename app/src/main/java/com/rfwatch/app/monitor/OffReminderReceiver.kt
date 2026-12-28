package com.rfwatch.app.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rfwatch.app.RfWatchApp

/**
 * Says so when a phone restart or an app update ended monitoring that the user wants on. It only reminds:
 * Android 14+ refuses a location service started from here, because the app is not on screen.
 */
class OffReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val wanted = (context.applicationContext as RfWatchApp).container.monitorChoice.wanted
        offReminder(intent.action, wanted, MonitorService.running.value, MonitorService.mayMonitor(context))
            ?.let { MonitorService.showOff(context, it) }
    }
}
