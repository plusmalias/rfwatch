package com.rfwatch.core.cs.spy

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

/** What Android says about how an app arrived. Names are null when Android gave none or the installer is gone. */
data class InstallFacts(
    val isSystem: Boolean,
    /** The app that started the install. Android records it, so the installer can't choose it. Android 11 and later. */
    val initiating: String? = null,
    /** The app Android lists as the installer. A computer can set this to anything. */
    val installing: String? = null,
    /** PackageInstaller.PACKAGE_SOURCE_*, Android 13 and later; 0 when not given. */
    val packageSource: Int = 0,
)

/** One launcher icon an app declares. [shown]: a home screen would list it now. [switchedOff]: turned off after install. */
data class IconPart(val shown: Boolean, val switchedOff: Boolean)

/** An app Android names only when asked for removed and hidden ones as well. */
data class UnlistedApp(
    val packageName: String,
    val isSystem: Boolean,
    /** ApplicationInfo.FLAG_INSTALLED: it is still installed for this user. */
    val installed: Boolean,
    /** Android 15 put it away to save space, and shows its icon as usual. */
    val archived: Boolean,
    /** Its app file is still on the phone. */
    val hasFile: Boolean,
)

/** Turns raw package manager answers into the shared types. No Android here, so the awkward cases can be tested. */
object AppRules {

    /**
     * [isRealStore] guards against an app that merely uses a store's package name.
     * The app that started the install decides, because `adb install -i com.android.vending` fakes the other name.
     */
    fun installSource(f: InstallFacts, isRealStore: (String) -> Boolean = { true }): InstallSource {
        if (f.isSystem) return InstallSource.BUILT_IN
        val by = f.initiating?.takeIf { it.isNotBlank() } ?: f.installing?.takeIf { it.isNotBlank() }
        val fromFile = f.packageSource == SOURCE_LOCAL_FILE || f.packageSource == SOURCE_DOWNLOADED_FILE
        return when {
            by == null -> if (fromFile) InstallSource.FILE else InstallSource.UNKNOWN
            by in COMPUTER -> InstallSource.COMPUTER
            by in PLAY -> if (isRealStore(by)) InstallSource.PLAY else InstallSource.FILE
            by in STORES -> if (isRealStore(by)) InstallSource.OTHER_STORE else InstallSource.FILE
            // Copied from an old phone: whatever was on that phone came along, so this says nothing about the origin.
            by in PHONE_COPIERS -> InstallSource.UNKNOWN
            else -> InstallSource.FILE
        }
    }

    /** Who put the app there: like [installSource], this goes by the app that started the install when Android names it. */
    fun installer(f: InstallFacts): String? = f.initiating?.takeIf { it.isNotBlank() } ?: f.installing?.takeIf { it.isNotBlank() }

    /**
     * What an app is allowed to do. Before Android 10 there was no separate question for the location in the background,
     * so an app that asks for that and may see the location at all already has it.
     */
    fun granted(requested: Collection<String>, held: Set<String>, sdk: Int): Set<String> =
        if (sdk < 29 && FOLLOW in requested && SEE_PLACE.any { it in held }) held + FOLLOW else held

    /**
     * The app's maker chose this text, so it can't be allowed to fill the screen, turn the words around it backwards or show
     * as nothing at all. Other hidden characters stay, because they give a copycat away.
     */
    fun name(raw: String?, pkg: String): String {
        val out = StringBuilder()
        var gap = false
        var seen = false
        var i = 0
        val s = raw.orEmpty()
        while (i < s.length && i < MAX_RAW_NAME) {
            val c = s.codePointAt(i)
            i += Character.charCount(c)
            val type = Character.getType(c)
            when {
                Character.isWhitespace(c) || Character.isSpaceChar(c) -> { gap = out.isNotEmpty(); continue }
                type == Character.CONTROL.toInt() || type == Character.SURROGATE.toInt() || c in TURNS_TEXT -> continue
            }
            if (out.length + (if (gap) 1 else 0) + Character.charCount(c) > MAX_NAME) break
            if (gap) out.append(' ')
            gap = false
            out.appendCodePoint(c)
            seen = seen || type != Character.FORMAT.toInt() && type != Character.UNASSIGNED.toInt() && c !in DRAWN_AS_NOTHING
        }
        return if (seen) out.toString() else pkg
    }

    /**
     * An app can carry icons it never showed, so only one that was turned off after install counts as switched off.
     * An app the owner disabled still has its icon: the app is off, not hiding.
     */
    fun icon(parts: List<IconPart>, appEnabled: Boolean): IconState = when {
        parts.any { it.shown } -> IconState.VISIBLE
        parts.any { it.switchedOff } -> IconState.SWITCHED_OFF
        parts.isNotEmpty() && !appEnabled -> IconState.VISIBLE
        else -> IconState.NONE
    }

    /** Current signer first, then earlier ones, newest first. [history] is oldest first, as Android gives it. */
    fun <T> signers(current: List<T>, history: List<T>): List<T> = (current + history.reversed()).distinct()

    /** Manifest words for the bits in ServiceInfo.foregroundServiceType. Unknown bits are left out. */
    fun serviceTypes(bits: Int): Set<String> = SERVICE_TYPES.filterKeys { bits and it != 0 }.values.toSet()

    /**
     * Why a package list can't be the whole phone, or null when it looks complete. The smallest real phones and
     * emulators list 70 or more; when Android filters the list, a handful is left.
     */
    fun listProblem(packages: Collection<String>, systemCount: Int, own: String): String? = when {
        packages.isEmpty() -> "Android gave an empty app list"
        "android" !in packages || own !in packages -> "Android left out apps that must be there"
        systemCount == 0 -> "Android listed no built-in apps"
        packages.size < SMALLEST_LIST -> "Android listed only ${packages.size} apps"
        else -> null
    }

    /** This app isn't judged: it is signed with a debug key and holds what a spy app would. */
    fun <T> withoutOwn(apps: List<T>, own: String, name: (T) -> String): List<T> = apps.filter { name(it) != own }

    /**
     * What is odd about an app missing from the ordinary list, or null when nothing is. One that isn't installed here but still has
     * its file belongs to another user or a work profile on this phone.
     */
    fun leftBehind(app: UnlistedApp, listed: Set<String>, own: String): LeftBehind? = when {
        app.packageName in listed || app.packageName == own || app.isSystem || app.archived -> null
        // A hidden app keeps its file. Without one nothing can run, whatever Android says about it being installed.
        app.installed && app.hasFile -> LeftBehind.HIDDEN
        app.hasFile -> null
        else -> LeftBehind.REMOVED
    }

    /** Whether a certificate is the one developer tools make by themselves. Everyone's is called this, and each has its own key. */
    fun isDebugKey(certificate: ByteArray): Boolean = try {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream()) as X509Certificate
        cert.subjectX500Principal.getName(X500Principal.RFC2253).split(',').map { it.trim() }.containsAll(listOf("CN=Android Debug", "O=Android"))
    } catch (_: Exception) {
        false
    }

    /** From Android 13, an app from a file can't be given Accessibility until someone allows it on a page that is hard to find. */
    fun accessibilityUnblocked(sdk: Int, packageSource: Int, accessibilityOn: Boolean): Boolean =
        sdk >= 33 && accessibilityOn && (packageSource == SOURCE_LOCAL_FILE || packageSource == SOURCE_DOWNLOADED_FILE)

    /** What the reader calls the gap when Android wouldn't list icons. No packages: none could be read. */
    const val ICONS_GAP = "App icons"

    const val SMALLEST_LIST = 30
    private const val MAX_NAME = 80
    private const val MAX_RAW_NAME = 1000
    private const val FOLLOW = "android.permission.ACCESS_BACKGROUND_LOCATION"
    private val SEE_PLACE = listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")
    private val TURNS_TEXT = (0x202A..0x202E) + (0x2066..0x2069)

    /** Letters by Unicode's rules, but drawn as nothing. */
    internal val DRAWN_AS_NOTHING = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)
    private const val SOURCE_LOCAL_FILE = 3
    private const val SOURCE_DOWNLOADED_FILE = 4

    private val COMPUTER = setOf("com.android.shell")

    /** Play services installs a few Google parts itself; the feedback name is what Play used before 2012. */
    private val PLAY = setOf("com.android.vending", "com.google.android.gms", "com.google.android.feedback")

    /** App stores, and the built-in helpers that phone makers, networks and Facebook use to install their own apps. */
    val STORES: Set<String> = setOf(
        "com.sec.android.app.samsungapps", "com.amazon.venezia", "com.huawei.appmarket", "com.hihonor.appmarket", "com.xiaomi.market",
        "com.xiaomi.mipicks", "com.xiaomi.discover", "com.oppo.market", "com.heytap.market", "com.bbk.appstore", "com.vivo.appstore",
        "com.lenovo.leos.appstore", "com.lge.lgworld", "com.tencent.android.qqdownloader", "ru.vk.store", "com.epicgames.portal",
        "org.fdroid.fdroid", "org.fdroid.basic", "org.fdroid.fdroid.privileged", "com.aurora.store", "com.aurora.store.nightly", "com.aurora.adroid",
        "com.looker.droidify", "com.machiav3lli.fdroid", "app.accrescent.client", "app.grapheneos.apps",
        "dev.imranr.obtainium", "dev.imranr.obtainium.fdroid", "cm.aptoide.pt", "com.apkpure.aegon", "com.uptodown", "com.apkmirror.helper.prod",
        "com.taptap", "com.taptap.global",
        "com.facebook.system", "com.facebook.appmanager", "com.samsung.android.app.omcagent", "com.sec.android.preloadinstaller",
        "com.samsung.android.app.updatecenter", "com.samsung.android.app.watchmanager",
    )

    /** Every name that makes an app count as "from a store". */
    val INSTALLERS: Set<String> = PLAY + STORES

    /** Apps that move everything across from an old phone. What they install was usually on the old phone already. */
    internal val PHONE_COPIERS = setOf(
        "com.sec.android.easyMover", "com.sec.android.easyMover.Agent", "com.google.android.apps.restore", "com.google.android.apps.pixelmigrate",
        "com.oneplus.backuprestore", "com.coloros.backuprestore", "com.miui.huanji", "com.vivo.easyshare", "com.hicloud.android.clone",
        "com.motorola.migrate", "com.sonymobile.xperiatransfermobile", "com.lge.bnr", "com.hihonor.android.clone", "com.huawei.KoBackup",
    )

    private val SERVICE_TYPES = linkedMapOf(
        1 to "dataSync", 2 to "mediaPlayback", 4 to "phoneCall", 8 to "location", 16 to "connectedDevice", 32 to "mediaProjection",
        64 to "camera", 128 to "microphone", 256 to "health", 512 to "remoteMessaging", 1024 to "systemExempted", 2048 to "shortService",
        8192 to "mediaProcessing", (1 shl 30) to "specialUse",
    )
}
