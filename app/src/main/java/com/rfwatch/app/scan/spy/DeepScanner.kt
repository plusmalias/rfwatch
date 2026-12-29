package com.rfwatch.app.scan.spy

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.rfwatch.app.BuildConfig
import com.rfwatch.core.cs.spy.DeepAccess
import com.rfwatch.core.cs.spy.DeepRead
import com.rfwatch.core.cs.spy.DeepReport
import com.rfwatch.core.cs.spy.DeepScanGuide
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot

/**
 * The optional deep scan. Once the owner has run two commands from a computer, this app may read Android's own
 * records of who used the mic, camera, location and clipboard, what is running and what wakes itself.
 */
class DeepScanner(context: Context) {
    private val app = context.applicationContext

    /** The phone's user or profile this copy of the app runs in. `pm grant` assumes 0. */
    val user: Int = Process.myUid() / PER_USER

    /** Android wants both permissions, and usage access not refused in Settings (DumpUtils.checkUsageStatsPermission). */
    fun access(): DeepAccess = DeepAccess(
        dump = holds(Manifest.permission.DUMP),
        usage = holds(Manifest.permission.PACKAGE_USAGE_STATS),
        usageSwitchedOff = usageRefused(),
        offered = !BuildConfig.IS_PLAY_BUILD,
    )

    /** What to run on the computer, once. Empty in the Play edition. */
    fun commands(): List<String> = if (BuildConfig.IS_PLAY_BUILD) emptyList() else DeepScanGuide.grantCommands(app.packageName, user)

    /** What to run to take it back. */
    fun undoCommands(): List<String> = if (BuildConfig.IS_PLAY_BUILD) emptyList() else DeepScanGuide.revokeCommands(app.packageName, user)

    /** Takes a few seconds; stops at once when cancelled. Parts that fail say so inside the report. */
    suspend fun read(nowMs: Long): Reading<DeepReport> {
        val access = access()
        if (!access.ready) return Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN, if (access.usageSwitchedOff) DeepScanGuide.USAGE_SWITCHED_OFF else null)
        val started = SystemClock.elapsedRealtime()
        return Reading.Read(DeepRead(DumpRunner(), Build.VERSION.SDK_INT) { nowMs + SystemClock.elapsedRealtime() - started }.read())
    }

    private fun holds(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun usageRefused(): Boolean = try {
        val ops = app.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName)
        mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED
    } catch (_: Exception) { false } // If so, the dump itself will say it was refused.

    private companion object { const val PER_USER = 100_000 }
}
