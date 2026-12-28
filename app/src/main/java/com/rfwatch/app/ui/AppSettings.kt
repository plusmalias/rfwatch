package com.rfwatch.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** This app's page in system settings: the only way back once Android has stopped showing a permission question. */
internal fun openAppSettings(context: Context) {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
}
