package com.rfwatch.app.widget

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.rfwatch.app.MainActivity
import com.rfwatch.app.R
import com.rfwatch.app.discreet.Discreet
import com.rfwatch.app.monitor.MonitorService

/**
 * Quick-settings tile: shows whether monitoring is running plus a one-line status
 * ("Police nearby", "2 travelling with you"). Tap stops monitoring, or opens the app to start
 * it — Android 14+ doesn't allow a `location` foreground service to start from a tile tap
 * (no visible activity, and RFWatch holds no background location), so the tile never calls
 * MonitorService.start() itself. On Android 14+ startActivityAndCollapse(Intent) throws
 * UnsupportedOperationException, so the PendingIntent overload is used there.
 */
class ScanTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        // From the lock screen, require the device to be unlocked first: otherwise anyone holding
        // the locked phone could silently stop monitoring, or open the app's UI.
        if (isLocked) unlockAndRun { handleClick() } else handleClick()
    }

    private fun handleClick() {
        if (MonitorService.running.value) {
            MonitorService.stop(this)
            refresh()
        } else {
            val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 2, intent, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(intent)
            }
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val running = MonitorService.running.value
        val discreet = Discreet.neutralNotifications(this)
        val summary = StatusWidget.current()
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(if (discreet) R.string.disguise_label else R.string.tile_label)
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                discreet -> null
                !running -> "Off"
                summary != null -> summary.headline
                else -> "Monitoring"
            }
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_radar)
        tile.updateTile()
    }
}
