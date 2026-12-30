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
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import com.rfwatch.app.scan.spy.watch.AndroidWatchPhone
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.DataBlock
import com.rfwatch.core.cs.spy.DataUse
import com.rfwatch.core.cs.spy.DataUseRules
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.PowerRules
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.RunningApps
import com.rfwatch.core.cs.spy.ScreenTimes
import com.rfwatch.core.cs.spy.ServiceDay
import com.rfwatch.core.cs.spy.ServiceTimeline
import com.rfwatch.core.cs.spy.ServiceTypes
import com.rfwatch.core.cs.spy.UsageEvent
import com.rfwatch.core.cs.spy.UsageKind
import com.rfwatch.core.cs.spy.WatchRules
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * What ran in the background, from Android's own usage records. Needs usage access, which only the owner can
 * turn on. Nothing here uses the internet: Android keeps the data totals itself. [log] keeps the daily amounts.
 */
class BackgroundReader(context: Context, private val log: DataUseLog? = null) {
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
            val ticket = log?.ticket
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
            val totals = dataByUid(ran.fromMs, nowMs, job)
            job.ensureActive()
            val gaps = gaps(daysRead = days != null, dataRead = totals != null)
            if (totals == null) return@withContext Reading.Read(ran.copy(gaps = gaps, removedApps = Reading.NotRead(NO_DATA)))

            // From midnight, so that the first day is a whole one.
            val zone = ZoneId.systemDefault()
            val midnight = Instant.ofEpochMilli(ran.fromMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            // Android gives only blocks that lie wholly in the time asked for, so ask for the one that is still going too.
            val blocks = dataBlocks(midnight, nowMs + 3 * 3600_000L, job)
            val screen = if (ran.clockChanged) null else ScreenTimes.of(records.kept, nowMs)
            val packages = packagesByUid()
            val inReport = blocks.orEmpty().filter { it.toMs > ran.fromMs }.groupBy { it.uid }
            val use = totals.mapValues { (uid, total) -> DataUseRules.split(total, inReport[uid].orEmpty(), screen.takeIf { blocks != null }) }
            job.ensureActive()
            if (log != null && ticket != null && blocks != null) read { log.add(ticket, DataUseRules.days(blocks, packages, screen, zone)) }
            Reading.Read(
                ServiceTimeline.withDataUse(ran, use, packages)
                    .copy(gaps = gaps, removedApps = Reading.Read(use[NetworkStats.Bucket.UID_REMOVED] ?: DataUse(0, 0, 0, 0))),
            )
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
     * Sent and received per user id, Wi-Fi plus mobile. Null unless both could be read, because half a total
     * would look like a small one. Android 8 won't give mobile data without the SIM's identity.
     */
    private fun dataByUid(from: Long, to: Long, job: CoroutineContext): Map<Int, DataUse>? {
        if (Build.VERSION.SDK_INT < 28) return null
        val stats = context.getSystemService(NetworkStatsManager::class.java) ?: return null
        val sum = HashMap<Int, DataUse>()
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
                        val before = sum[bucket.uid] ?: DataUse(0, 0)
                        sum[bucket.uid] = DataUse(before.sentBytes + bucket.txBytes, before.receivedBytes + bucket.rxBytes)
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

    /**
     * The same amounts in Android's own blocks of time. Android looks up every app on its own for this, so it can be slow:
     * null when it takes too long or fails, and then only the totals are known.
     */
    private fun dataBlocks(from: Long, to: Long, job: CoroutineContext): List<DataBlock>? {
        val stats = context.getSystemService(NetworkStatsManager::class.java) ?: return null
        val started = SystemClock.elapsedRealtime()
        val blocks = ArrayList<DataBlock>()
        return try {
            @Suppress("DEPRECATION")
            for (type in intArrayOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)) {
                val res = stats.queryDetails(type, null, from, to) ?: return null
                try {
                    val bucket = NetworkStats.Bucket()
                    while (res.hasNextBucket()) {
                        job.ensureActive()
                        if (SystemClock.elapsedRealtime() - started > BLOCKS_MS) return null
                        res.getNextBucket(bucket)
                        if (bucket.txBytes > 0 || bucket.rxBytes > 0) blocks += DataBlock(bucket.uid, bucket.startTimeStamp, bucket.endTimeStamp, bucket.txBytes, bucket.rxBytes)
                    }
                } finally {
                    res.close()
                }
            }
            blocks
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Apps that are on screen, have a service going, or are kept going by Android, for the "likely" app in the sensor diary.
     * Null when any part of that isn't known: then one app too few could be listed, and the wrong one blamed.
     */
    internal fun runningNow(nowMs: Long): RunningApps? {
        if (Build.VERSION.SDK_INT < 29 || !hasAccess()) return null
        val job = EmptyCoroutineContext
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val from = (nowMs - ASK_BACK_MS).coerceAtLeast(0)
        val records = events(usage, from, nowMs, job) ?: return null
        val days = serviceDays(usage, from, nowMs, job) ?: return null
        val ran = ServiceTimeline.build(records.kept, nowMs, records.oldestMs, days)
        if (ran.clockChanged) return null
        val phone = AndroidWatchPhone(context)
        val kept = listOf(phone.accessibility(), phone.notificationAccess()).flatMap { r -> r.valueOrNull() ?: return null }
        val apps = ServiceTimeline.inFront(records.kept) + ran.apps.filter { a -> a.runs.any { it.endMs == null } }.map { it.packageName } + kept.map { WatchRules.packageOf(it) }
        return RunningApps(apps, speech())
    }

    private fun speech(): Set<String>? {
        val keyboard = read { PowerRules.packageIn(Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty())!! }.valueOrNull() ?: return null
        // Empty: none chosen. Never written: not known.
        val assistant = read { Settings.Secure.getString(context.contentResolver, "assistant") ?: Settings.Secure.getString(context.contentResolver, "voice_interaction_service")!! }.valueOrNull() ?: return null
        val listeners = read { pm.queryIntentServices(Intent("android.speech.RecognitionService"), 0).mapNotNull { it.serviceInfo?.packageName } }.valueOrNull() ?: return null
        return (listeners + listOfNotNull(keyboard, PowerRules.packageIn(assistant))).toSet()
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
        if (!dataRead) add(Gap("Data used by each app", NO_DATA))
    }

    private companion object {
        /** More than Android keeps (about 10 days), so its oldest record is what decides. */
        const val ASK_BACK_MS = 60L * 24 * 60 * 60 * 1000
        /** The whole read has a minute. */
        const val BLOCKS_MS = 20_000L
        val NO_DATA = if (Build.VERSION.SDK_INT < 28) WhyNot.ANDROID_TOO_OLD else WhyNot.FAILED
    }
}
