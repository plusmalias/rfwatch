package com.rfwatch.app.scan.spy

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.os.Build
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.scan.spy.read as attempt
import com.rfwatch.core.cs.spy.ApkHashCache
import com.rfwatch.core.cs.spy.ApkHasher
import com.rfwatch.core.cs.spy.ApkHashes
import com.rfwatch.core.cs.spy.AppIdentityDb
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppRules
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.IconPart
import com.rfwatch.core.cs.spy.IconState
import com.rfwatch.core.cs.spy.InstallFacts
import com.rfwatch.core.cs.spy.InstallInfo
import com.rfwatch.core.cs.spy.LeftBehind
import com.rfwatch.core.cs.spy.NotChecked
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.PowerState
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.SelfStart
import com.rfwatch.core.cs.spy.UnlistedApp
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Reads every installed app into an [AppProfile]. One broken app never ends the scan: it stays in the list with
 * whatever could be read, and [gaps] names it. A list that is empty or far too short is a failure, not a quiet phone.
 *
 * This app is never in the list. It holds what a spy app would, and it is signed with a debug key.
 */
class AppReader(
    private val context: Context,
    private val powers: PowerReader,
    /** Lazy so that building this class on the main thread doesn't load the lists. */
    private val identity: Lazy<AppIdentityDb> = lazy { AppIdentityDb() },
) {

    private val pm: PackageManager get() = context.packageManager
    private val cache = ApkHashCache(File(context.applicationContext.noBackupFilesDir, "spy_apk_hashes.tsv"))

    /** What the last [read] could not find out, including the special powers Android wouldn't answer for. */
    @Volatile var gaps: List<Gap> = emptyList()
        private set

    /** Forgets the saved file fingerprints, for "delete everything". */
    fun wipe() = cache.wipe()

    /** [withFiles] false leaves out the app files' fingerprints, which take the most time. */
    suspend fun read(withFiles: Boolean = true, onProgress: (ScanStep, Int, Int) -> Unit = { _, _, _ -> }): Reading<List<AppProfile>> = withContext(Dispatchers.IO) {
        gaps = emptyList()
        if (!BuildConfig.ALLOW_STALKERWARE_SCAN) return@withContext Reading.NotRead(WhyNot.NEEDS_PERMISSION, "This edition can't list apps")
        val trouble = Trouble()

        onProgress(ScanStep.APP_LIST, 0, 0)
        val listed = when (val r = listApps(trouble)) {
            is Reading.Read -> r.value
            is Reading.NotRead -> return@withContext r
        }
        AppRules.listProblem(listed.map { it.packageName }, listed.count { it.isSystem() }, context.packageName)?.let {
            return@withContext Reading.NotRead(if (listMayBeFiltered()) WhyNot.NEEDS_PERMISSION else WhyNot.FAILED, it)
        }
        if (listMayBeFiltered()) trouble.appsMayBeMissing()

        val apps = AppRules.withoutOwn(listed, context.packageName) { it.packageName }
        val shared = shared(listed, trouble)
        /** PackageInstaller's word for where each app's file came from, for the rule about Accessibility below. */
        val sources = HashMap<String, Int>()
        val ordinary = apps.mapIndexed { i, p ->
            coroutineContext.ensureActive()
            onProgress(ScanStep.APP_LIST, i + 1, apps.size)
            describe(p, shared, trouble, sources)
        }
        // Much can't be read of an app Android leaves out, and that is expected, so it isn't reported as trouble.
        val quiet = Trouble()
        val found = ordinary + leftBehind(listed.mapTo(HashSet()) { it.packageName }, trouble).map { (p, kind) ->
            coroutineContext.ensureActive()
            describe(p, shared, quiet, sources, kind)
        }

        onProgress(ScanStep.SPECIAL_POWERS, 0, found.size)
        val snapshot = powers.snapshot()
        val powered = found.mapIndexed { i, a ->
            coroutineContext.ensureActive()
            onProgress(ScanStep.SPECIAL_POWERS, i + 1, found.size)
            // Nothing of it is left that could hold a power.
            if (a.leftBehind == LeftBehind.REMOVED) return@mapIndexed a.copy(powers = Power.entries.associateWith { PowerState.OFF })
            val on = attempt { snapshot.powersOf(a.packageName, a.uid, a.requested) }
            if (on is Reading.NotRead && a.leftBehind == null) trouble.add(POWERS, on.why, a.packageName)
            // Unread is not "off": an empty map would read as an app without any special power.
            val states = (on as? Reading.Read)?.value ?: Power.entries.associateWith { PowerState.UNKNOWN }
            a.copy(
                powers = states,
                accessibility = attempt { snapshot.accessibilityOf(a.packageName) }.let { (it as? Reading.Read)?.value.orEmpty() },
                accessibilityUnblocked = AppRules.accessibilityUnblocked(Build.VERSION.SDK_INT, sources[a.packageName] ?: 0, states[Power.ACCESSIBILITY] == PowerState.ON),
            )
        }

        val done = if (withFiles) hashAll(powered, trouble, onProgress) else powered
        gaps = trouble.gaps() + snapshot.gaps
        Reading.Read(done)
    }

    // ---- The list --------------------------------------------------------------------------------

    /** The full request can fail on phones where one app's record is damaged, so fall back to asking app by app. */
    private fun listApps(trouble: Trouble): Reading<List<PackageInfo>> = when (val all = attempt { installed(DETAILS) }) {
        is Reading.Read -> all
        is Reading.NotRead -> attempt { installed(0) }.map { plain -> plain.map { detailed(it, trouble) } }
    }

    /**
     * Apps the owner added that are missing from the ordinary list, [listed]: hidden with a command from a computer or by a device
     * owner, or removed with their data kept. Asked in a second list because the first one must stay what Android shows everyone.
     */
    private fun leftBehind(listed: Set<String>, trouble: Trouble): List<Pair<PackageInfo, LeftBehind>> {
        val full = attempt { installed(DETAILS or UNLISTED) }
        val all = if (full is Reading.Read) full else attempt { installed(UNLISTED) }
        if (all is Reading.NotRead) trouble.add(LEFT_BEHIND, all.why)
        return all.orEmptyList().mapNotNull { p ->
            val app = p.applicationInfo
            val file = app?.sourceDir?.let { path -> attempt { File(path).exists() } }
            val kind = AppRules.leftBehind(
                UnlistedApp(
                    p.packageName, isSystem = p.isSystem(), installed = app.has(ApplicationInfo.FLAG_INSTALLED), archived = isArchived(app),
                    // When Android doesn't answer, it isn't called removed.
                    hasFile = file != null && (file as? Reading.Read)?.value != false,
                ),
                listed, context.packageName,
            )
            // Android names it in the ordinary way after all: it was installed a moment ago, after the first list.
            if (kind == null || attempt { info(p.packageName, 0) } is Reading.Read) return@mapNotNull null
            // The short list has no certificates or permissions, so ask for those of this app.
            val details = if (full is Reading.Read) p else (attempt { info(p.packageName, DETAILS or UNLISTED) } as? Reading.Read)?.value
            if (details == null) trouble.add(LEFT_BEHIND, WhyNot.FAILED, p.packageName)
            (details ?: p) to kind
        }
    }

    /** Android 15 and later. A public field, but newer than the Android this app is built against. */
    private fun isArchived(app: ApplicationInfo?): Boolean =
        app != null && Build.VERSION.SDK_INT >= 35 && (attempt { ApplicationInfo::class.java.getField("isArchived").getBoolean(app) } as? Reading.Read)?.value == true

    /** The certificate and the permissions are asked for one at a time if they can't be had together, so that one bad half costs only itself. */
    private fun detailed(p: PackageInfo, trouble: Trouble): PackageInfo {
        val both = attempt { info(p.packageName, DETAILS) }
        if (both is Reading.Read) return both.value
        // An unread certificate shows itself later. Unread permissions would look like an app that asks for nothing.
        val asks = attempt { info(p.packageName, PackageManager.GET_PERMISSIONS) }
        val signed = (attempt { info(p.packageName, SIGNERS) } as? Reading.Read)?.value
        if (asks is Reading.NotRead) { trouble.add(ALLOWED, asks.why, p.packageName); return signed ?: p }
        return (asks as Reading.Read).value.also {
            if (Build.VERSION.SDK_INT >= 28) it.signingInfo = signed?.signingInfo else @Suppress("DEPRECATION") { it.signatures = signed?.signatures }
        }
    }

    @SuppressLint("QueryPermissionsNeeded")
    private fun installed(flags: Int): List<PackageInfo> =
        if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getInstalledPackages(flags)

    private fun info(pkg: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, flags)

    /** Android 11 hides apps without QUERY_ALL_PACKAGES. Some Chinese phone makers add a permission of their own on top. */
    private fun listMayBeFiltered(): Boolean {
        fun lacks(permission: String) = context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= 30 && lacks(Manifest.permission.QUERY_ALL_PACKAGES)) return true
        return attempt { pm.getPermissionInfo(MAKER_LIST_PERMISSION, 0) } is Reading.Read && lacks(MAKER_LIST_PERMISSION)
    }

    // ---- Answers that cover every app at once ----------------------------------------------------

    /** Null maps mean Android refused, which is not the same as "none". */
    private class Shared(
        val icons: Map<String, List<ResolveInfo>>?,
        val shownIcons: Set<ComponentName>,
        val bootApps: Set<String>?,
        val platform: Set<String>,
        /** Apps the owner added that use a store's package name without that store's certificate. */
        val fakeStores: Set<String>,
    )

    @SuppressLint("QueryPermissionsNeeded")
    private fun shared(listed: List<PackageInfo>, trouble: Trouble): Shared {
        // A TV's home screen lists only leanback icons. On a phone such an icon shows nowhere, which is a way to hide.
        val tv = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        val homes = listOf(Intent.CATEGORY_LAUNCHER) + if (tv) listOf(Intent.CATEGORY_LEANBACK_LAUNCHER) else emptyList()
        fun icons(flags: Int) = homes.flatMap { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), flags) }
            .filter { it.activityInfo != null }
        val shown = attempt { icons(0) }
        val declared = attempt { icons(PackageManager.MATCH_DISABLED_COMPONENTS) }
        (shown as? Reading.NotRead ?: declared as? Reading.NotRead)?.let { trouble.add(ICONS, it.why) }
        val boot = attempt {
            BOOT_ACTIONS.flatMap { pm.queryBroadcastReceivers(Intent(it), 0) }.mapNotNull { it.activityInfo?.packageName }.toSet()
        }
        if (boot is Reading.NotRead) trouble.add(STARTS, boot.why)
        val platform = attempt { signers(info("android", SIGNERS)).firstOrNull()?.let { hex("SHA-256", it) } }
        return Shared(
            icons = if (shown is Reading.Read) (shown.value + declared.orEmptyList()).distinctBy { it.component() }.groupBy { it.activityInfo.packageName } else null,
            shownIcons = shown.orEmptyList().map { it.component() }.toSet(),
            bootApps = (boot as? Reading.Read)?.value,
            platform = setOfNotNull((platform as? Reading.Read)?.value),
            fakeStores = listed.filter { !it.isSystem() && it.packageName in AppRules.INSTALLERS }.filterNot { p ->
                val certs = attempt { signers(p).flatMap { listOf(hex("SHA-256", it), hex("SHA-1", it)) } }.orEmptyList()
                certs.isEmpty() || identity.value.isRealStore(p.packageName, certs)
            }.map { it.packageName }.toSet(),
        )
    }

    private fun ResolveInfo.component() = ComponentName(activityInfo.packageName, activityInfo.name)

    // ---- One app ---------------------------------------------------------------------------------

    /** [sources]: gets PackageInstaller.PACKAGE_SOURCE_* for this app. [left]: null for an ordinary app. */
    private fun describe(p: PackageInfo, shared: Shared, trouble: Trouble, sources: MutableMap<String, Int>, left: LeftBehind? = null): AppProfile {
        val pkg = p.packageName
        val app: ApplicationInfo? = p.applicationInfo
        /** Keeps the rest of the app when one part of it can't be read. */
        fun <T> part(what: String, otherwise: T, block: () -> T): T = when (val r = attempt(block)) {
            is Reading.Read -> r.value
            is Reading.NotRead -> otherwise.also { trouble.add(what, r.why, pkg) }
        }
        val label = part(DETAILS_OF, pkg) { AppRules.name(app?.loadLabel(pm)?.toString(), pkg) }
        val certs = part(CERTS, emptyList()) { signers(p).also { check(it.isNotEmpty()) { "no signer" } } }
        val sha256 = certs.map { hex("SHA-256", it) }
        val icons = shared.icons?.get(pkg).orEmpty()
        // A removed app asks for nothing any more and has no file.
        val removed = left == LeftBehind.REMOVED
        val requested = p.requestedPermissions.orEmpty().filterNotNull().filter { !removed }
        val held = p.requestedPermissions.orEmpty().filterIndexed { i, _ ->
            !removed && (p.requestedPermissionsFlags?.getOrNull(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
        }.filterNotNull().toSet()
        val granted = AppRules.granted(requested, held, Build.VERSION.SDK_INT)
        val enabled = app?.enabled ?: true
        return AppProfile(
            packageName = pkg,
            label = label,
            uid = app?.uid ?: 0,
            versionName = p.versionName,
            versionCode = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong(),
            targetSdk = app?.targetSdkVersion ?: 0,
            isSystem = p.isSystem(),
            isUpdatedSystem = app.has(ApplicationInfo.FLAG_UPDATED_SYSTEM_APP),
            signedByPlatform = sha256.any { it in shared.platform },
            enabled = enabled,
            stopped = app.has(ApplicationInfo.FLAG_STOPPED),
            // Android wouldn't list the icons: say nothing rather than call every app hidden. [gaps] has it.
            // The same for an app Android left out: its icons weren't in that list, and that isn't the app's doing.
            icon = if (shared.icons == null || left != null) IconState.VISIBLE else part(ICONS, IconState.VISIBLE) {
                // One icon on show settles it, so don't ask about hundreds of spare ones.
                AppRules.icon(icons.firstOrNull { it.component() in shared.shownIcons }?.let { listOf(IconPart(true, false)) }
                    ?: icons.map { IconPart(false, switchedOff(it.component())) }, enabled)
            },
            install = install(p, shared.fakeStores, trouble, sources),
            certSha256 = sha256,
            certSha1 = certs.map { hex("SHA-1", it) },
            requested = requested.toSet(),
            granted = granted,
            selfStart = if (removed) SelfStart() else selfStart(pkg, if (left == null) 0 else UNLISTED, Manifest.permission.RECEIVE_BOOT_COMPLETED in granted && shared.bootApps?.contains(pkg) == true, trouble),
            apkPaths = if (removed) emptyList() else app?.let(::files).orEmpty(),
            iconLabels = icons.takeIf { !p.isSystem() }.orEmpty().asSequence().take(MAX_ICONS)
                .mapNotNull { i -> (attempt { AppRules.name(i.loadLabel(pm)?.toString(), pkg) } as? Reading.Read)?.value }
                .filter { it != label && it != pkg }.distinct().take(MAX_ICON_LABELS).toList(),
            debugSigned = certs.firstOrNull()?.let { AppRules.isDebugKey(it.toByteArray()) } == true,
            leftBehind = left,
            addresses = Reading.NotRead(if (removed) WhyNot.NOT_ON_THIS_PHONE else WhyNot.FAILED),
        )
    }

    private fun switchedOff(part: ComponentName): Boolean = when (pm.getComponentEnabledSetting(part)) {
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> true
        else -> false
    }

    private fun install(p: PackageInfo, fakeStores: Set<String>, trouble: Trouble, sources: MutableMap<String, Int>): InstallInfo {
        var facts = InstallFacts(isSystem = p.isSystem())
        val names = attempt {
            if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(p.packageName).let {
                facts.copy(
                    initiating = it.initiatingPackageName, installing = it.installingPackageName,
                    packageSource = if (Build.VERSION.SDK_INT >= 33) it.packageSource else 0,
                )
            } else @Suppress("DEPRECATION") facts.copy(installing = pm.getInstallerPackageName(p.packageName))
        }
        if (names is Reading.Read) facts = names.value else trouble.add(ORIGIN, (names as Reading.NotRead).why, p.packageName)
        sources[p.packageName] = facts.packageSource
        return InstallInfo(
            source = AppRules.installSource(facts) { it !in fakeStores },
            installer = AppRules.installer(facts),
            firstInstallMs = p.firstInstallTime.coerceAtLeast(0),
            lastUpdateMs = p.lastUpdateTime.coerceAtLeast(0),
        )
    }

    /** Asked app by app: an app with hundreds of services can be too big for Android to send, and that must cost only that app. */
    private fun selfStart(pkg: String, extra: Int, atBoot: Boolean, trouble: Trouble): SelfStart {
        val services = when (val r = attempt { info(pkg, PackageManager.GET_SERVICES or PackageManager.MATCH_DISABLED_COMPONENTS or extra).services.orEmpty() }) {
            is Reading.Read -> r.value
            is Reading.NotRead -> { trouble.add(STARTS, r.why, pkg); emptyArray() }
        }
        return SelfStart(
            atBoot = atBoot,
            serviceTypes = if (Build.VERSION.SDK_INT >= 29) AppRules.serviceTypes(services.fold(0) { bits, s -> bits or s.foregroundServiceType }) else emptySet(),
            declaresJobs = services.any { it.permission == "android.permission.BIND_JOB_SERVICE" },
        )
    }

    /** Current signer first. Android 8 knows only one flag for this and has no history. */
    private fun signers(p: PackageInfo): List<Signature> = if (Build.VERSION.SDK_INT >= 28) {
        p.signingInfo?.let { s ->
            AppRules.signers(s.apkContentsSigners.orEmpty().toList(), if (s.hasMultipleSigners()) emptyList() else s.signingCertificateHistory.orEmpty().toList())
        }.orEmpty()
    } else @Suppress("DEPRECATION") p.signatures.orEmpty().filterNotNull()

    private fun hex(algorithm: String, s: Signature) = ApkHasher.hex(MessageDigest.getInstance(algorithm).digest(s.toByteArray()))

    // ---- App files -------------------------------------------------------------------------------

    /** Apps the owner added come first, so a scan stopped early has done the ones that matter. */
    private suspend fun hashAll(apps: List<AppProfile>, trouble: Trouble, onProgress: (ScanStep, Int, Int) -> Unit): List<AppProfile> {
        val hashes = HashMap<String, FileHashes>()
        val ticket = cache.ticket
        val order = apps.sortedBy { if (!it.isSystem) 0 else if (it.isUpdatedSystem) 1 else 2 }
        val lane = Semaphore(Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PARALLEL))
        var complete = false
        onProgress(ScanStep.APP_FILES, 0, order.size)
        try {
            coroutineScope {
                order.map { a ->
                    async {
                        val h = lane.withPermit { hash(a, ticket) }
                        synchronized(hashes) {
                            hashes[a.packageName] = h
                            onProgress(ScanStep.APP_FILES, hashes.size, order.size)
                        }
                    }
                }.awaitAll()
            }
            complete = true
        } finally {
            withContext(NonCancellable) { cache.save(complete, ticket) }
        }
        return apps.mapNotNull { a ->
            val h = hashes[a.packageName] ?: Reading.NotRead(WhyNot.FAILED).let { FileHashes(a.apkPaths, it, listOf(it)) }
            val unread = (listOf(h.main) + h.addOns).filterIsInstance<Reading.NotRead>().map { it.why }.filter { it != WhyNot.NOT_ON_THIS_PHONE }.distinct()
            // Android calls every app it leaves out "gone", and an unread file of one isn't trouble with the scan.
            if (a.leftBehind == null) {
                if (WhyNot.FAILED in unread && isGone(a.packageName)) return@mapNotNull null
                unread.forEach { trouble.add(FILES, it, a.packageName) }
            }
            val read = h.addOns.filterIsInstance<Reading.Read<ApkHashes>>().map { it.value }
            // Some read and some not: those read are still compared, and the gap above tells of the rest.
            a.copy(apkPaths = h.paths, hashes = h.main, addOnHashes = h.addOns.firstOrNull { it is Reading.NotRead && read.isEmpty() } as? Reading.NotRead ?: Reading.Read(read))
        }
    }

    /** Removed while the scan ran, so there is nothing left to check. */
    private fun isGone(pkg: String): Boolean = try {
        info(pkg, 0); false
    } catch (e: PackageManager.NameNotFoundException) {
        true
    } catch (e: Exception) {
        false
    }

    /** The main file, and the add-on files (splits) beside it. [paths]: where they were when they were read. */
    private class FileHashes(val paths: List<String>, val main: Reading<ApkHashes>, val addOns: List<Reading<ApkHashes>>) {
        val failed get() = (addOns + main).any { it is Reading.NotRead && it.why == WhyNot.FAILED }
    }

    private suspend fun hash(app: AppProfile, ticket: Int): FileHashes {
        if (app.apkPaths.isEmpty()) return FileHashes(emptyList(), Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "This app has no file of its own"), emptyList())
        val first = hash(app.apkPaths, app, ticket)
        if (!first.failed) return first
        // Updated while we were reading: the files have moved, so ask once where they went.
        val moved = (attempt { info(app.packageName, 0).applicationInfo?.let(::files) } as? Reading.Read)?.value.orEmpty()
        return if (moved.isNotEmpty() && moved != app.apkPaths) hash(moved, app, ticket) else first
    }

    private suspend fun hash(paths: List<String>, app: AppProfile, ticket: Int) =
        FileHashes(paths, hash(paths.first(), app, ticket), paths.drop(1).map { hash(it, app, ticket) })

    /** The main file first. Without one there is nothing to call an add-on of. */
    private fun files(app: ApplicationInfo): List<String> =
        app.sourceDir?.let { listOf(it) + app.splitSourceDirs.orEmpty().filterNotNull() }.orEmpty()

    private suspend fun hash(path: String, app: AppProfile, ticket: Int): Reading<ApkHashes> {
        val job = coroutineContext
        job.ensureActive()
        return try {
            val file = File(path)
            val key = cache.key(path, file.length(), file.lastModified(), "${app.versionCode}|${if (app.isSystem) BUILD else ""}")
            Reading.Read(cache.get(key) ?: file.inputStream().use { ApkHasher.hash(it) { job.ensureActive() } }.also { cache.put(key, it, ticket) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: FileNotFoundException) {
            val hidden = attempt { File(path).let { it.exists() && !it.canRead() } }
            Reading.NotRead(if ((hidden as? Reading.Read)?.value == true) WhyNot.ANDROID_HIDES_IT else WhyNot.FAILED, "File not found")
        } catch (e: Exception) {
            Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
        }
    }

    // ---- What went wrong -------------------------------------------------------------------------

    private class Trouble {
        private val found = LinkedHashMap<Pair<String, WhyNot>, LinkedHashSet<String>>()
        fun add(what: String, why: WhyNot, pkg: String? = null) { found.getOrPut(what to why) { LinkedHashSet() }.let { if (pkg != null) it += pkg } }
        private var missing = false
        fun appsMayBeMissing() { missing = true }
        fun gaps() = listOf(Gap(HIDDEN, WhyNot.NEEDS_PERMISSION, hidesApps = true)).filter { missing } +
            found.map { (key, packages) -> Gap(key.first, key.second, packages.toList(), hidesApps = key.first == LEFT_BEHIND) }
    }

    private companion object {
        const val MAX_PARALLEL = 4

        /** The time as well, because LineageOS and the like keep the maker's fingerprint from one update to the next. */
        val BUILD = "${Build.FINGERPRINT}|${Build.TIME}"
        const val MAX_ICON_LABELS = 5
        const val MAX_ICONS = 50
        const val MAKER_LIST_PERMISSION = "com.android.permission.GET_INSTALLED_APPS"
        const val DETAILS_OF = "Some details of these apps"
        const val CERTS = "Who signed these apps"
        const val ALLOWED = "What these apps are allowed to do"
        const val ICONS = AppRules.ICONS_GAP
        const val ORIGIN = "Where these apps came from"
        const val STARTS = "What starts by itself"
        const val POWERS = "Special powers of these apps"
        const val FILES = NotChecked.APP_FILES
        const val LEFT_BEHIND = "Apps that were hidden, or removed with their data kept"
        const val HIDDEN = "Apps this phone may be keeping off the list"
        val BOOT_ACTIONS = listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED, "android.intent.action.QUICKBOOT_POWERON")
        val SIGNERS = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        const val UNLISTED = PackageManager.MATCH_UNINSTALLED_PACKAGES
        val DETAILS = PackageManager.GET_PERMISSIONS or SIGNERS

        fun ApplicationInfo?.has(flag: Int) = this != null && flags and flag != 0
        fun PackageInfo.isSystem() = applicationInfo.has(ApplicationInfo.FLAG_SYSTEM)
    }
}
