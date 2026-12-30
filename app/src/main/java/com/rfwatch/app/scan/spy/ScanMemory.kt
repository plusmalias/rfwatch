package com.rfwatch.app.scan.spy

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import com.rfwatch.app.BuildConfig
import com.rfwatch.core.cs.spy.AppChange
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.ChangeReport
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanDiff
import com.rfwatch.core.cs.spy.ScanFile
import com.rfwatch.core.cs.spy.ScanSnapshot
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Whether the owner lets scans be remembered. Kept apart from what is remembered, so that can be deleted outright. */
internal interface RememberSwitch { var on: Boolean }

/**
 * What the spyware check remembers between scans, so that it can say what changed: the last scan, the changes found
 * lately and the apps the owner marked as theirs. One encrypted file, on this phone only, never in a backup.
 *
 * Make one and share it. Everything here may touch the disk and the Keystore, so call it off the main thread.
 */
class ScanMemory internal constructor(
    private val file: SealedFile,
    private val switch: RememberSwitch,
    private val unlocked: () -> Boolean,
    private val installed: (String) -> Boolean,
    private val scanner: Int,
    private val system: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this(
        file = SealedFile({ File(context.noBackupFilesDir, "spyware_memory") }, KeystoreSeal("rfwatch_spyware_memory")),
        switch = PrefsSwitch(context.applicationContext),
        unlocked = { context.getSystemService(UserManager::class.java)?.isUserUnlocked != false },
        installed = { isInstalled(context.packageManager, it) },
        scanner = BuildConfig.VERSION_CODE,
        system = Build.FINGERPRINT.orEmpty(),
    )

    private val lock = Any()
    private var known: ScanFile? = null

    /**
     * What changed since the last scan; this scan then becomes the one to compare with. A cancelled scan saves nothing.
     *
     * If the last record can't be read, the answer is [WhyNot.FORMAT_NOT_RECOGNISED], its detail says that this scan is
     * the new starting point, and it is. With [remember] off it is [WhyNot.NEEDS_PERMISSION]. If the phone's storage only
     * fails for now, nothing is overwritten, so the next scan can still compare.
     *
     * [gaps]: what the reader of [apps] couldn't read, so that it isn't taken for a change.
     */
    suspend fun compareAndSave(apps: List<AppProfile>, health: List<HealthCheck>, atMs: Long, gaps: List<Gap> = emptyList()): Reading<ChangeReport> = withContext(io) {
        synchronized(lock) { compare(apps, health, atMs, gaps) { ensureActive() } }
    }

    private inline fun compare(apps: List<AppProfile>, health: List<HealthCheck>, atMs: Long, gaps: List<Gap>, stillWanted: () -> Unit): Reading<ChangeReport> {
        if (unlocked() && !switch.on) return Reading.NotRead(WhyNot.NEEDS_PERMISSION, SWITCHED_OFF)
        // No phone has no apps. Saving this would make every app look new next time.
        if (apps.isEmpty()) return Reading.NotRead(WhyNot.FAILED, NO_APPS)
        val loaded = load()
        if (loaded is Reading.NotRead && loaded.why != WhyNot.FORMAT_NOT_RECOGNISED) return loaded

        val before = loaded.valueOrNull() ?: ScanFile()
        val scan = ScanSnapshot.of(apps, health, atMs, scanner, system, gaps)
        val now = before.last?.let { scan.fillGapsFrom(it, installed) } ?: scan
        val report = ScanDiff.diff(before.last, now)
        stillWanted()
        val saved = save(before.afterScan(now, report))
        return when {
            loaded is Reading.NotRead -> loaded.copy(detail = "${loaded.detail} ${if (saved) NEW_START else NOT_SAVED}")
            before.last == null && !saved -> Reading.NotRead(WhyNot.FAILED, NOT_SAVED)
            // Not saved: the next scan compares with the older one and shows these again.
            else -> Reading.Read(report)
        }
    }

    /**
     * What changed since the last scan, which stays the one to compare with: nothing is saved. Changes to the phone itself
     * aren't looked at. Without a saved scan it is [WhyNot.FIRST_SCAN].
     */
    suspend fun compareOnly(apps: List<AppProfile>, atMs: Long, gaps: List<Gap> = emptyList()): Reading<ChangeReport> = withContext(io) {
        synchronized(lock) {
            nothingToCompare()?.let { return@withContext it }
            if (apps.isEmpty()) return@withContext Reading.NotRead(WhyNot.FAILED, NO_APPS)
            val last = load().valueOrNull()?.last ?: return@withContext Reading.NotRead(WhyNot.FAILED, NOT_ANSWERING)
            Reading.Read(ScanDiff.diff(last, ScanSnapshot.of(apps, emptyList(), atMs, scanner, system, gaps).fillGapsFrom(last, installed)))
        }
    }

    /** Why [compareOnly] can't answer now, or null when it can. Cheap, so ask before reading all the apps. */
    fun nothingToCompare(): Reading.NotRead? = synchronized(lock) {
        if (unlocked() && !switch.on) return Reading.NotRead(WhyNot.NEEDS_PERMISSION, SWITCHED_OFF)
        when (val r = load()) {
            is Reading.NotRead -> r
            is Reading.Read -> if (r.value.last == null) Reading.NotRead(WhyNot.FIRST_SCAN, NO_SCAN) else null
        }
    }

    /** Null: never scanned, not remembered, or not readable now. In the future if the clock has been set back since. */
    fun lastScanMs(): Long? = synchronized(lock) { load().valueOrNull()?.last?.atMs }

    /**
     * Changes from this and earlier scans, newest first, for up to 90 days. Without them a second scan straight after the
     * first would show nothing changed. They name apps, removed ones too.
     */
    fun recentChanges(): Reading<List<AppChange>> = synchronized(lock) {
        when (val r = load()) {
            is Reading.Read -> Reading.Read(r.value.changes.map { it.toChange() })
            is Reading.NotRead -> r
        }
    }

    /** Off deletes everything remembered, marks included, and nothing is kept until it is on again. */
    var remember: Boolean
        get() = synchronized(lock) { unlocked() && switch.on }
        set(value) = synchronized(lock) {
            switch.on = value
            if (!value) wipe()
        }

    /** Packages marked as the owner's, as of the last scan. To decide what to show, use the version that takes the apps. */
    fun trusted(): Set<String> = synchronized(lock) { load().valueOrNull()?.mine.orEmpty().mapTo(HashSet()) { it.packageName } }

    /**
     * The apps in this scan that may go under "Marked as mine". Never known spyware, and never an app whose certificate
     * couldn't be read or isn't the one that was marked.
     */
    fun trusted(apps: List<AppReport>): Set<String> = synchronized(lock) {
        val marks = load().valueOrNull()?.mine.orEmpty().associateBy { it.packageName }
        apps.filter { marks[it.app.packageName]?.quiets(it) == true }.mapTo(HashSet()) { it.app.packageName }
    }

    /**
     * [certSha256]: the app's current certificate, first in [AppProfile.certSha256]. False if it wasn't saved, which is
     * always so without a certificate to tie it to, or with [remember] off.
     */
    fun setTrusted(pkg: String, certSha256: String, on: Boolean): Boolean = synchronized(lock) {
        if (on && certSha256.isBlank() || !unlocked() || !switch.on) return false
        val now = load().valueOrNull() ?: return false
        save(now.marking(pkg, certSha256, on))
    }

    /** Deletes the file and destroys its key. [remember] stays as the owner set it. False if something is left. */
    fun wipe(): Boolean = synchronized(lock) {
        known = null
        file.delete()
    }

    private fun load(): Reading<ScanFile> {
        if (!unlocked()) return Reading.NotRead(WhyNot.PHONE_LOCKED, LOCKED)
        if (!switch.on) return Reading.Read(ScanFile())
        known?.let { return Reading.Read(it) }
        return when (val o = file.read()) {
            is SealedFile.Opened.Nothing -> Reading.Read(ScanFile())
            is SealedFile.Opened.Text -> ScanFile.decode(o.text)
            is SealedFile.Opened.Lost -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, ScanFile.DAMAGED)
            is SealedFile.Opened.Unavailable -> Reading.NotRead(WhyNot.FAILED, NOT_ANSWERING)
        }.also { known = it.valueOrNull() }
    }

    private fun save(new: ScanFile): Boolean = try {
        file.write(new.encode())
        known = new
        true
    } catch (_: Exception) {
        false
    }

    internal companion object {
        const val LOCKED = "Unlock the phone once after a restart, then scan again."
        const val SWITCHED_OFF = "Remembering scans is switched off, so there is nothing to compare with."
        const val NO_APPS = "Android gave no app list, so there was nothing to compare."
        const val NO_SCAN = "There is no saved scan to compare with yet."
        const val NOT_ANSWERING = "The record of your last scan couldn't be opened this time. If this keeps happening, turn remembering scans off and on again."
        const val NEW_START = "This scan is the new starting point. Apps you marked as yours need marking again."
        const val NOT_SAVED = "This scan couldn't be saved, so the next one may have nothing to compare with."

        /** Only a plain "no such app" counts as removed. */
        private fun isInstalled(pm: PackageManager, pkg: String): Boolean = try {
            pm.getPackageInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            true
        }
    }
}

/** Says nothing about the phone or its apps, so it needs no encryption. */
private class PrefsSwitch(private val context: Context) : RememberSwitch {
    private val prefs by lazy { context.getSharedPreferences("spyware_memory", Context.MODE_PRIVATE) }
    override var on: Boolean
        get() = prefs.getBoolean("remember", true)
        @SuppressLint("ApplySharedPref") // must hold even if the app is closed straight away
        set(value) { prefs.edit().putBoolean("remember", value).commit() }
}
