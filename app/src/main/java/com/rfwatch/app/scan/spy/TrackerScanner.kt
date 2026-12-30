package com.rfwatch.app.scan.spy

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import com.rfwatch.core.cs.spy.AppCopy
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.LeftBehind
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.TrackerCache
import com.rfwatch.core.cs.spy.TrackerDb
import com.rfwatch.core.cs.spy.TrackerFiles
import com.rfwatch.core.cs.spy.TrackerHit
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The names an app's manifest gives away. Useful when its code is packed, because these have to stay readable. */
internal class ManifestNames(val components: List<String>, val metaData: List<String>, val hasCode: Boolean)

/**
 * Finds advertising, analytics and location-selling code inside installed apps by the names in their files. Reads only: nothing is
 * unpacked to storage or run, and nothing leaves the phone. A separate finding that never changes the spyware result.
 *
 * Keep one of these for the whole app, so that [wipe] also stops a scan in progress from saving what it found.
 */
class TrackerScanner internal constructor(
    cacheFile: File,
    private val manifest: (String) -> ManifestNames?,
    private val isInstalled: (String) -> Boolean,
    private val lists: () -> TrackerDb,
) {
    constructor(context: Context) : this(
        // Not in backups or device transfers: it lists the apps on this phone.
        File(context.applicationContext.noBackupFilesDir, "spy_trackers.tsv"),
        ManifestReader(context.applicationContext.packageManager)::names,
        ManifestReader(context.applicationContext.packageManager)::isInstalled,
        { TrackerDb.bundled },
    )

    private val cache = TrackerCache(cacheFile, lists)
    private val pruned = AtomicBoolean()

    /** Two at once: more would mostly add memory use, since each unpacks a whole app. */
    private val workers = Semaphore(2)

    /** What one dex may hold in memory, by how much this phone gives each app. */
    private val memoryBytes = (Runtime.getRuntime().maxMemory() / 8).coerceIn(16L shl 20, 48L shl 20).toInt()

    /** One app, saved for next time. For a whole phone use [scanAll], which is quicker. */
    suspend fun scan(app: AppProfile): Reading<List<TrackerHit>> = withContext(Dispatchers.IO) {
        val ticket = cache.ticket
        workers.withPermit { scanOne(app, ticket) }.also { cache.save() }
    }

    /**
     * Every app, two at a time, by package name in the order given. [onProgress] gets done and total, from a background thread.
     * Results are saved only when the scan finishes, so stopping it saves nothing.
     */
    suspend fun scanAll(apps: List<AppProfile>, onProgress: (Int, Int) -> Unit = { _, _ -> }): Map<String, Reading<List<TrackerHit>>> =
        withContext(Dispatchers.IO) {
            val ticket = cache.ticket
            val done = AtomicInteger()
            val results = coroutineScope {
                apps.map { app ->
                    async { app.packageName to workers.withPermit { scanOne(app, ticket) }.also { onProgress(done.incrementAndGet(), apps.size) } }
                }.awaitAll()
            }
            cache.save()
            results.toMap()
        }

    /** Forgets every saved result. */
    fun wipe() = cache.wipe()

    private suspend fun scanOne(app: AppProfile, ticket: Int): Reading<List<TrackerHit>> {
        val context = currentCoroutineContext()
        context.ensureActive()
        return try {
            if (pruned.compareAndSet(false, true)) cache.keepOnly(isInstalled)
            val files = app.apkPaths.map(::File)
            // Without an update time there is no telling one copy of the app from the next.
            val copy = if (app.install.lastUpdateMs > 0) AppCopy(app.packageName, app.versionCode, app.install.lastUpdateMs, files.sumOf { it.length() }) else null
            copy?.let(cache::get)?.let { return Reading.Read(it) }
            if (app.leftBehind == LeftBehind.REMOVED) return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "This app was removed, so it has no file any more.")
            if (files.isEmpty()) return Reading.NotRead(WhyNot.FAILED, "Android didn't say where the app's file is.")
            if (files.any { it.exists() && !it.canRead() }) return Reading.NotRead(WhyNot.ANDROID_HIDES_IT, "Android doesn't let other apps read this app's file.")

            val matcher = lists().matcher(app.packageName)
            val names = manifest(app.packageName)
            names?.components?.forEach(matcher::component)
            names?.metaData?.forEach(matcher::metaData)
            val read = TrackerFiles.read(files, matcher, memoryBytes) { context.ensureActive() }
            val hits = matcher.hits()
            // Without the manifest some trackers can't be seen, so finding none would prove nothing.
            if (names == null && hits.isEmpty() && read.problem == null) return Reading.NotRead(WhyNot.FAILED, "Android didn't give this app's details.")
            TrackerFiles.answer(hits, read, hasCode = names?.hasCode ?: true, codeIsElsewhere = matcher.codeIsElsewhere).also {
                // An app read only in part is tried again next time.
                if (it is Reading.Read && read.problem == null && names != null && copy != null) cache.put(copy, hits, ticket)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            Reading.NotRead(WhyNot.FAILED, "The app is too big to read on this phone.")
        } catch (_: Throwable) {
            // Errors too: older Androids answer a damaged zip with one, and no app may end the check for the rest.
            Reading.NotRead(WhyNot.FAILED, "Something went wrong while reading this app.")
        }
    }
}

/** Asks Android for one app's manifest at a time, so that a huge app can only fail for itself. */
private class ManifestReader(private val pm: PackageManager) {

    fun isInstalled(packageName: String): Boolean = try {
        pm.getPackageInfo(packageName, 0) != null
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun names(packageName: String): ManifestNames? = try {
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS or
            // Finds hidden apps too.
            PackageManager.MATCH_UNINSTALLED_PACKAGES
        val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(packageName, flags)
        val app = info.applicationInfo
        val components = listOfNotNull(info.activities, info.services, info.receivers, info.providers).flatMap { it.asList() }
        fun Bundle?.keys(): Set<String> = this?.keySet().orEmpty()
        // The entries under this provider are class names, one for each library that starts with the app.
        val startup = components.firstOrNull { it.name == "androidx.startup.InitializationProvider" }?.metaData.keys()
        ManifestNames(
            // A second icon's name is made up; the class it opens is the real one.
            components = components.mapNotNull { (it as? ActivityInfo)?.targetActivity ?: it.name } + startup,
            metaData = app?.metaData.keys().toList() + components.flatMap { it.metaData.keys() },
            hasCode = app == null || app.flags and ApplicationInfo.FLAG_HAS_CODE != 0,
        )
    } catch (_: Exception) {
        // The app's own files still tell most of the story.
        null
    }
}
