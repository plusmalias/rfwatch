package com.rfwatch.app.scan.spy

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.rfwatch.app.scan.spy.read as attempt
import com.rfwatch.core.cs.spy.ApkFacts
import com.rfwatch.core.cs.spy.ApkFile
import com.rfwatch.core.cs.spy.ApkHasher
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppRules
import com.rfwatch.core.cs.spy.DeclaredService
import com.rfwatch.core.cs.spy.ManifestWalk
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

/**
 * Looks inside an app file the owner picked, before it is installed. The file is copied to this app's private cache,
 * read, and deleted again. It is never installed, run or loaded as code, and this needs no permission: picking the file
 * is what lets us read it.
 */
class FileCheck(context: Context) {
    private val context = context.applicationContext
    private val pm: PackageManager get() = context.packageManager
    private val folder get() = folder(context)

    /** For "delete everything": a copy left behind because Android stopped the app in the middle of a check. */
    fun wipe() { folder.deleteRecursively() }

    suspend fun check(uri: Uri): Reading<AppProfile> = withContext(Dispatchers.IO) {
        oneAtATime.withLock {
            folder.deleteRecursively()
            try {
                folder.mkdirs()
                val copy = File(folder, "picked.apk")
                fetch(uri, copy) ?: judge(copy)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                Reading.NotRead(WhyNot.NEEDS_PERMISSION, "Android wouldn't let us open this file. Try picking it again.")
            } catch (e: FileNotFoundException) {
                Reading.NotRead(WhyNot.FAILED, "This file couldn't be found. It may have been moved or deleted.")
            } catch (e: Exception) {
                COULD_NOT_READ
            } catch (e: VirtualMachineError) {
                // A file built to use up all the memory must not take the app down with it.
                COULD_NOT_READ
            } finally {
                folder.deleteRecursively()
            }
        }
    }

    // ---- The copy --------------------------------------------------------------------------------

    /** Null when the whole file was copied. */
    private suspend fun fetch(uri: Uri, copy: File): Reading.NotRead? {
        ApkFile.refuse(sizeOf(uri), folder.usableSpace)?.let { return it }
        val source = context.contentResolver.openInputStream(uri) ?: return COULD_NOT_READ
        val limit = ApkFile.limit(folder.usableSpace)
        val copied = source.use { from -> stoppable(from) { keepGoing -> copy.outputStream().use { ApkFile.copy(from, it, limit, keepGoing) } } }
        return if (copied == null) ApkFile.overLimit(limit) else if (copied == 0L) ApkFile.EMPTY else null
    }

    /** A file kept online can leave a read waiting for the network, so Cancel closes the file instead of waiting too. */
    private suspend fun <T> stoppable(from: InputStream, block: (keepGoing: () -> Unit) -> T): T = coroutineScope {
        val closer = launch { try { awaitCancellation() } finally { attempt { from.close() } } }
        try {
            block { ensureActive() }
        } catch (e: IOException) {
            ensureActive() // closed by Cancel, not broken
            throw e
        } finally {
            closer.cancelAndJoin()
        }
    }

    private fun sizeOf(uri: Uri): Long? = (attempt {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    } as? Reading.Read)?.value

    // ---- Reading it ------------------------------------------------------------------------------

    private suspend fun judge(copy: File): Reading<AppProfile> = coroutineScope {
        // Android rejects the whole file if its signature is bad. The rest is still worth reading without it.
        val p = archive(copy, DETAILS or SIGNERS) ?: archive(copy, DETAILS) ?: return@coroutineScope ApkFile.whyRefused(copy)
        ensureActive()
        val app = p.applicationInfo?.apply { sourceDir = copy.path; publicSourceDir = copy.path }
        val res = app?.let { (attempt { pm.getResourcesForApplication(it) } as? Reading.Read)?.value }
        val facts = ApkFacts(
            packageName = p.packageName,
            label = (attempt { label(app, res) } as? Reading.Read)?.value,
            versionName = p.versionName,
            versionCode = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong(),
            targetSdk = app?.targetSdkVersion ?: 0,
            requested = p.requestedPermissions.orEmpty().filterNotNull(),
            services = p.services.orEmpty().filterNotNull().map { DeclaredService(it.permission, if (Build.VERSION.SDK_INT >= 29) it.foregroundServiceType else 0) },
            receiverPermissions = p.receivers.orEmpty().mapNotNull { it?.permission }.toSet(),
            signers = signers(p),
            manifest = res?.let { r -> MANIFESTS.firstNotNullOfOrNull { (attempt { walk(r, it, p.packageName) { ensureActive() } } as? Reading.Read)?.value } },
        )
        ensureActive()
        Reading.Read(ApkFile.profile(facts, attempt { copy.inputStream().use { ApkHasher.hash(it) { ensureActive() } } }))
    }

    private fun archive(file: File, flags: Int): PackageInfo? = (attempt {
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageArchiveInfo(file.path, flags)
    } as? Reading.Read)?.value

    /** Not loadLabel: that remembers names by package, so it could answer with the name of an installed app. */
    private fun label(app: ApplicationInfo?, res: Resources?): String? =
        app?.nonLocalizedLabel?.toString() ?: app?.labelRes?.takeIf { it != 0 }?.let { res?.getString(it) }

    /** Current signer first. Falls back to the older field, which some versions fill in when they leave the newer one empty. */
    private fun signers(p: PackageInfo): List<ByteArray> {
        val newer = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.let { s ->
            AppRules.signers(s.apkContentsSigners.orEmpty().toList(), if (s.hasMultipleSigners()) emptyList() else s.signingCertificateHistory.orEmpty().toList())
        } else null
        return newer.orEmpty().ifEmpty { @Suppress("DEPRECATION") p.signatures.orEmpty().toList() }.filterNotNull().map { it.toByteArray() }
    }

    /**
     * Android gives no answer about icons for an app that isn't installed, so the manifest is read directly. Null unless
     * it is clearly this app's own manifest. Attributes are found by number, because some malware strips their names.
     */
    private fun walk(res: Resources, part: Int, pkg: String, keepGoing: () -> Unit): ManifestWalk? = res.assets.openXmlResourceParser(part, "AndroidManifest.xml").use { xml ->
        val walk = ManifestWalk()
        var ours = false
        while (true) {
            keepGoing() // a manifest can be made as long as its author likes
            when (xml.next()) {
                XmlPullParser.START_TAG -> {
                    var name: String? = null
                    var enabled = true
                    for (i in 0 until xml.attributeCount) when {
                        xml.getAttributeNameResource(i) == android.R.attr.name ->
                            name = xml.getAttributeResourceValue(i, 0).takeIf { it != 0 }?.let(res::getString) ?: xml.getAttributeValue(i)
                        xml.getAttributeNameResource(i) == android.R.attr.enabled ->
                            enabled = xml.getAttributeResourceValue(i, 0).takeIf { it != 0 }?.let(res::getBoolean) ?: xml.getAttributeBooleanValue(i, true)
                        xml.name == "manifest" && xml.getAttributeName(i) == "package" -> ours = xml.getAttributeValue(i) == pkg
                    }
                    walk.open(xml.name, name, enabled)
                }
                XmlPullParser.END_TAG -> walk.close(xml.name)
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        walk.takeIf { ours }
    }

    companion object {
        private fun folder(context: Context) = File(context.cacheDir, "spy_file_check")

        /** Deletes a copy left behind when Android stopped the app in the middle of a check. A check that is running deletes its own. */
        fun deleteLeftovers(context: Context) {
            if (oneAtATime.tryLock()) try { folder(context).deleteRecursively() } finally { oneAtATime.unlock() }
        }

        private val oneAtATime = Mutex()
        private val COULD_NOT_READ = Reading.NotRead(WhyNot.FAILED, "This file couldn't be read.")
        /** Android's own files are loaded beside the app's, each with a manifest, in an order that varies. 0 asks for the last. */
        private val MANIFESTS = 0..8
        private const val DETAILS = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS

        /** Both flags: Android 9 only looks at a file's signature when asked the old way, then answers in the new field. */
        @Suppress("DEPRECATION")
        private val SIGNERS = PackageManager.GET_SIGNATURES or if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
    }
}
