package com.rfwatch.app.scan.spy

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.rfwatch.core.cs.spy.AddressMatch
import com.rfwatch.core.cs.spy.AppAddresses
import com.rfwatch.core.cs.spy.AppCopy
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.DomainMatch
import com.rfwatch.core.cs.spy.IndicatorDb
import com.rfwatch.core.cs.spy.LeftBehind
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.TrackerFiles
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** The list the addresses are looked up in. */
internal class AddressList(val builtOn: String, val counts: String, val lookUp: (String) -> DomainMatch?) {
    companion object {
        fun bundled() = IndicatorDb.info().let { AddressList(it.builtOn, "${it.total}+${IndicatorDb.domainCount()}+${it.families}", IndicatorDb::domainMatch) }
    }
}

/**
 * Finds internet addresses from the known list in the code of installed apps. Reads only: nothing is unpacked to storage or run, and
 * nothing leaves the phone. See [AppAddresses] for what it can't see.
 *
 * Keep one of these for the whole app, so that [wipe] also stops a scan in progress from saving what it found.
 */
class AddressScanner internal constructor(
    file: SealedFile,
    remember: () -> Boolean,
    /** Whether an app says it has code. Null: Android didn't answer. */
    private val hasCode: (String) -> Boolean?,
    private val list: () -> AddressList,
    private val nanoTime: () -> Long = System::nanoTime,
    private val limitMs: Long = LIMIT_MS,
) {
    /** [remember]: whether the owner lets scans be remembered. While it is false nothing is saved. */
    constructor(context: Context, remember: () -> Boolean) : this(
        // Not in backups or device transfers, and sealed: it says which apps are on this phone and what was found in them.
        SealedFile({ File(context.applicationContext.noBackupFilesDir, "spyware_addresses") }, KeystoreSeal("rfwatch_spyware_addresses")),
        remember,
        { pkg -> hasCode(context.applicationContext.packageManager, pkg) },
        AddressList::bundled,
    )

    private val cache = AddressCache(file, remember)

    /** What one dex may hold in memory, by how much this phone gives each app. */
    private val memoryBytes = (Runtime.getRuntime().maxMemory() / 8).coerceIn(16L shl 20, 48L shl 20).toInt()

    private class TimeUp : RuntimeException(null, null, false, false)

    /**
     * By package name. Apps the owner added come first, then updated ones, so a run that is stopped or out of time has done the ones
     * that matter; those it didn't get to are [WhyNot.TIMED_OUT]. Removed apps have no file and are left out. What was read is saved
     * even when the run is stopped. [onProgress] gets done and total, from a background thread.
     */
    suspend fun scanAll(apps: List<AppProfile>, onProgress: (Int, Int) -> Unit = { _, _ -> }): Map<String, Reading<List<AddressMatch>>> = withContext(Dispatchers.IO) {
        val list = list()
        val ticket = cache.ticket
        cache.open("$VERSION ${list.builtOn} ${list.counts}")
        val end = nanoTime() + limitMs * 1_000_000
        val order = apps.filter { it.leftBehind != LeftBehind.REMOVED }.sortedBy { if (!it.isSystem) 0 else if (it.isUpdatedSystem) 1 else 2 }
        val done = AtomicInteger()
        // Two at once: more would mostly add memory use, since each unpacks a whole app.
        val workers = Semaphore(2)
        try {
            coroutineScope {
                order.map { app ->
                    // Waited for here and not in the job, or jobs started together could overtake each other and leave the owner's apps for last.
                    workers.acquire()
                    async {
                        val read = try { scanOne(app, list, end, ticket) } finally { workers.release() }
                        onProgress(done.incrementAndGet(), order.size)
                        app.packageName to read
                    }
                }.awaitAll()
            }.toMap()
        } finally {
            withContext(NonCancellable) { cache.save(ticket, apps.mapTo(HashSet()) { it.packageName }) }
        }
    }

    /** Forgets every saved result. Whatever is being read now isn't saved either. */
    fun wipe() = cache.wipe()

    private suspend fun scanOne(app: AppProfile, list: AddressList, end: Long, ticket: Int): Reading<List<AddressMatch>> {
        val context = currentCoroutineContext()
        fun goOn() { context.ensureActive(); if (nanoTime() - end >= 0) throw TimeUp() }
        context.ensureActive()
        return try {
            val files = app.apkPaths.map(::File)
            // Without an update time there is no telling one copy of the app from the next.
            val copy = if (app.install.lastUpdateMs > 0) AppCopy(app.packageName, app.versionCode, app.install.lastUpdateMs, files.sumOf { it.length() }) else null
            // Looked up again, so that what is said comes from the list and never from the saved file.
            copy?.let(cache::get)?.let { AppAddresses.matches(it, list.builtOn, list.lookUp) }?.let { return Reading.Read(it) }
            goOn()
            if (files.isEmpty()) return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "This app has no file of its own")
            if (files.any { it.exists() && !it.canRead() }) return Reading.NotRead(WhyNot.ANDROID_HIDES_IT, "Android doesn't let other apps read this app's file.")

            val found = AppAddresses(list.lookUp)
            val read = TrackerFiles.readText(files, found, memoryBytes) { goOn() }
            val matches = AppAddresses.matches(found.hosts, list.builtOn, list.lookUp).orEmpty()
            val missing = TrackerFiles.notRead(read, hasCode(app.packageName) ?: true)
            when {
                missing == null -> { copy?.let { cache.put(it, found.hosts, ticket) }; Reading.Read(matches) }
                // Found in the part that could be read, and that is worth saying. Anything less would hide that the rest wasn't read.
                matches.any { it.strength == MatchStrength.STRONG && !it.veryOld } -> Reading.Read(matches)
                else -> missing
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: TimeUp) {
            Reading.NotRead(WhyNot.TIMED_OUT, "There was no time left to look in this app.")
        } catch (_: OutOfMemoryError) {
            Reading.NotRead(WhyNot.FAILED, "The app is too big to read on this phone.")
        } catch (_: Throwable) {
            // Errors too: older Androids answer a damaged zip with one, and no app may end the check for the rest.
            Reading.NotRead(WhyNot.FAILED, "Something went wrong while reading this app.")
        }
    }

    private companion object {
        const val VERSION = "rfwatch-addresses-1"
        const val LIMIT_MS = 10 * 60_000L

        fun hasCode(pm: PackageManager, pkg: String): Boolean? = try {
            pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES).flags and ApplicationInfo.FLAG_HAS_CODE != 0
        } catch (_: Exception) { null }
    }
}

/** The addresses found in each app version. Only the addresses: what they mean is looked up again each time. */
private class AddressCache(private val file: SealedFile, private val remember: () -> Boolean) {
    private class Entry(val copy: AppCopy, val hosts: List<String>)

    private var header: String? = null
    private var entries = HashMap<String, Entry>()
    private var unsaved = false
    private var wipes = 0

    /** Take one before reading and hand it back to [put] and [save]: a scan still running during a wipe must not write its results back. */
    val ticket: Int @Synchronized get() = wipes

    /** [current] names the list. Results from another list are dropped, because new addresses may be on this one. */
    @Synchronized fun open(current: String) {
        if (header == current) return
        header = current
        entries = HashMap()
        unsaved = false
        if (!remember()) return
        val lines = (runCatching { file.read() }.getOrNull() as? SealedFile.Opened.Text)?.text?.split('\n') ?: return
        if (lines.first() == current) for (line in lines.drop(1)) {
            val c = line.split('\t')
            if (c.size != 5) continue
            val copy = AppCopy(c[0], c[1].toLongOrNull() ?: continue, c[2].toLongOrNull() ?: continue, c[3].toLongOrNull() ?: continue)
            entries[c[0]] = Entry(copy, c[4].split(',').filter { it.isNotEmpty() })
        }
    }

    @Synchronized fun get(copy: AppCopy): List<String>? = entries[copy.packageName]?.takeIf { it.copy == copy }?.hosts

    @Synchronized fun put(copy: AppCopy, hosts: List<String>, ticket: Int) {
        if (ticket != wipes) return
        entries[copy.packageName] = Entry(copy, hosts)
        unsaved = true
    }

    /** Forgets apps that aren't in [installed]. A full disk or a stuck Keystore only costs the next scan some time. */
    @Synchronized fun save(ticket: Int, installed: Set<String>) {
        if (ticket != wipes) return
        if (!remember()) { entries.clear(); header = null; unsaved = false; return }
        if (entries.keys.retainAll(installed)) unsaved = true
        if (!unsaved) return
        val text = buildString {
            append(header)
            for (e in entries.values) e.copy.run { append("\n$packageName\t$versionCode\t$updatedMs\t$bytes\t${e.hosts.joinToString(",")}") }
        }
        if (runCatching { file.write(text) }.isSuccess) unsaved = false
    }

    @Synchronized fun wipe() {
        wipes++
        entries = HashMap()
        header = null
        unsaved = false
        file.delete()
    }
}
