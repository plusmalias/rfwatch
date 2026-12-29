package com.rfwatch.app.scan.spy

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ServiceDay
import com.rfwatch.core.cs.spy.ServiceTimeline
import com.rfwatch.core.cs.spy.ServiceTypes
import com.rfwatch.core.cs.spy.UsageEvent
import com.rfwatch.core.cs.spy.UsageKind
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * What ran in the background, from Android's own usage records. Needs usage access, which only the owner can
 * turn on. Nothing here uses the internet: Android keeps the data totals itself.
 */
class BackgroundReader(context: Context) {
    private val context = context.applicationContext
    private val pm = this.context.packageManager

    fun hasAccess(): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        // "Default" means the switch was never touched; then a grant from a computer decides.
        if (mode == AppOpsManager.MODE_DEFAULT)
            context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        else mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** RF Watch's own usage access page where this Android has one, otherwise the list of all apps. */
    fun accessIntent(): Intent {
        val own = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        return if (own.resolveActivity(pm) != null) own else Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    }

    suspend fun read(nowMs: Long): Reading<BackgroundReport> = withContext(Dispatchers.IO) {
        if (!hasAccess()) return@withContext Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS)
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return@withContext Reading.NotRead(WhyNot.PHONE_LOCKED)
        try {
            val job = currentCoroutineContext()
            val usage = context.getSystemService(UsageStatsManager::class.java)
            val from = (nowMs - ASK_BACK_MS).coerceAtLeast(0)
            val records = events(usage, from, nowMs, job)
                ?: return@withContext Reading.NotRead(WhyNot.FAILED, "Android returned no records")
            val days = if (Build.VERSION.SDK_INT >= 29) serviceDays(usage, from, nowMs, job) else emptyList()
            val types = HashMap<String, Map<String, Set<String>>>()
            val ran = ServiceTimeline.build(records.kept, nowMs, records.oldestMs, days.orEmpty()) { pkg, service ->
                job.ensureActive()
                types.getOrPut(pkg) { serviceTypes(pkg) }[service].orEmpty()
            }
            val bytes = dataByUid(ran.fromMs, nowMs, job)
            job.ensureActive()
            val report = if (bytes == null) ran else ServiceTimeline.withData(ran, bytes, packagesByUid())
            Reading.Read(report.copy(gaps = gaps(daysRead = days != null, dataRead = bytes != null)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS) // switched off while we were reading
        } catch (e: Exception) {
            Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
        }
    }

    private class Records(val kept: List<UsageEvent>, val oldestMs: Long)

    /** Null when Android gives nothing at all: with access there is always at least RF Watch being opened. */
    private fun events(usage: UsageStatsManager, from: Long, to: Long, job: CoroutineContext): Records? {
        val res: UsageEvents = usage.queryEvents(from, to) ?: return null
        val event = UsageEvents.Event()
        val kept = ArrayList<UsageEvent>()
        var oldest = Long.MAX_VALUE
        var n = 0
        while (res.getNextEvent(event)) {
            if (n++ % 512 == 0) job.ensureActive()
            oldest = minOf(oldest, event.timeStamp)
            val kind = UsageKind.of(event.eventType) ?: continue
            kept += UsageEvent(event.timeStamp, kind, event.packageName.orEmpty(), event.className)
        }
        return if (n == 0) null else Records(kept, oldest)
    }

    /** Android's daily totals, one row per app and day. Null: not read. */
    private fun serviceDays(usage: UsageStatsManager, from: Long, to: Long, job: CoroutineContext): List<ServiceDay>? = try {
        job.ensureActive()
        usage.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, from, to).orEmpty().map {
            ServiceDay(it.packageName, it.firstTimeStamp, it.lastTimeStamp, if (Build.VERSION.SDK_INT >= 29) it.totalTimeForegroundServiceUsed else 0)
        }.ifEmpty { null }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Declared types of each service. An app that is gone or won't answer gives none, and then no claim is made. */
    private fun serviceTypes(pkg: String): Map<String, Set<String>> {
        if (Build.VERSION.SDK_INT < 29) return emptyMap()
        val flags = PackageManager.GET_SERVICES or PackageManager.MATCH_DISABLED_COMPONENTS or
            PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
            else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, flags)
            info.services.orEmpty().associate { it.name to ServiceTypes.names(it.foregroundServiceType) }
        }.getOrDefault(emptyMap())
    }

    /**
     * Bytes in and out per user id, Wi-Fi plus mobile. Null unless both could be read, because half a total
     * would look like a small one. Android 8 won't give mobile data without the SIM's identity.
     */
    private fun dataByUid(from: Long, to: Long, job: CoroutineContext): Map<Int, Long>? {
        if (Build.VERSION.SDK_INT < 28) return null
        val stats = context.getSystemService(NetworkStatsManager::class.java) ?: return null
        val sum = HashMap<Int, Long>()
        return try {
            @Suppress("DEPRECATION")
            for (type in intArrayOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)) {
                job.ensureActive()
                val res = stats.querySummary(type, null, from, to) ?: return null
                try {
                    val bucket = NetworkStats.Bucket()
                    while (res.hasNextBucket()) {
                        job.ensureActive()
                        res.getNextBucket(bucket)
                        sum[bucket.uid] = (sum[bucket.uid] ?: 0L) + bucket.rxBytes + bucket.txBytes
                    }
                } finally {
                    res.close()
                }
            }
            sum
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun packagesByUid(): Map<Int, List<String>> {
        val apps = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.getInstalledApplications(0)
        return apps.groupBy({ it.uid }, { it.packageName })
    }

    private fun gaps(daysRead: Boolean, dataRead: Boolean) = buildList {
        add(Gap("Short jobs, alarms and messages that wake an app for a moment", WhyNot.ANDROID_HIDES_IT))
        if (Build.VERSION.SDK_INT < 29) add(Gap("Which apps kept running with the screen off", WhyNot.ANDROID_TOO_OLD))
        else if (!daysRead) add(Gap("Apps already running before the records begin", WhyNot.FAILED))
        if (!dataRead) add(Gap("Data used by each app", if (Build.VERSION.SDK_INT < 28) WhyNot.ANDROID_TOO_OLD else WhyNot.FAILED))
    }

    private companion object {
        /** More than Android keeps (about 10 days), so its oldest record is what decides. */
        const val ASK_BACK_MS = 60L * 24 * 60 * 60 * 1000
    }
}
