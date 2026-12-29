package com.rfwatch.app.scan.spy

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.SettingsPage
import com.rfwatch.core.cs.spy.SettingsPages

/**
 * Opens Android's own pages for one app, so its owner can see and change what it may do. Nothing is changed from here,
 * and there is no shortcut to uninstalling: that sits on Android's app info page, one step after the safety card.
 */
class AppPages(private val context: Context) {

    /** The app's info page. False: this phone wouldn't open it. */
    fun openInfo(pkg: String): Boolean = open(SettingsPages.APP_INFO, pkg)

    /** The page where [power] is switched off, or the app's info page if this phone has no such page. */
    fun openPower(pkg: String, power: Power): Boolean = SettingsPages.forPower(power).any { open(it, pkg) }

    private fun open(page: SettingsPage, pkg: String): Boolean {
        val intent = Intent(page.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        page.component?.let { intent.component = ComponentName.unflattenFromString(it) }
        if (page.forApp) intent.data = Uri.fromParts("package", pkg, null)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) { // some phone makers keep a page to themselves
            false
        }
    }
}
