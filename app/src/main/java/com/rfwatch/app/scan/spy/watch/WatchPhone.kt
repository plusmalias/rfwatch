package com.rfwatch.app.scan.spy.watch

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.rfwatch.app.scan.spy.map
import com.rfwatch.app.scan.spy.read
import com.rfwatch.core.cs.spy.ApkHasher
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppRules
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WatchRules
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File
import java.security.MessageDigest

/** [label] null: not asked for, because reading hundreds of names takes a while. */
internal class SignedApp(val certs: List<String>, val label: String?)

/** The few things monitoring asks this phone. Off the main thread. */
internal interface WatchPhone {
    fun signers(): Reading<Map<String, SignedApp>>
    /** Name, version and certificates only. */
    fun app(pkg: String): Reading<AppProfile>
    /** [app] with its file's fingerprints, when the file is small enough to read straight away. */
    fun withFile(app: AppProfile): AppProfile
    fun label(pkg: String): String?
    /** Services switched on, as full names. */
    fun accessibility(): Reading<Set<String>>
    fun notificationAccess(): Reading<Set<String>>
}

internal class AndroidWatchPhone(private val context: Context) : WatchPhone {
    private val pm get() = context.packageManager

    @SuppressLint("QueryPermissionsNeeded")
    override fun signers() = read {
        val all = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(SIGNERS.toLong()))
        else @Suppress("DEPRECATION") pm.getInstalledPackages(SIGNERS)
        all.associate { p ->
            val added = (p.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM == 0
            p.packageName to SignedApp(read { signers(p).map { hex("SHA-256", it) } }.orEmpty(), if (added) labelOf(p) else null)
        }
    }

    override fun app(pkg: String) = read {
        val p = info(pkg, SIGNERS)
        val certs = read { signers(p) }.orEmpty()
        AppProfile(
            packageName = pkg,
            label = labelOf(p) ?: pkg,
            isSystem = (p.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0,
            certSha256 = certs.map { hex("SHA-256", it) },
            certSha1 = certs.map { hex("SHA-1", it) },
            apkPaths = listOfNotNull(p.applicationInfo?.sourceDir),
        )
    }

    override fun withFile(app: AppProfile): AppProfile {
        val file = app.apkPaths.firstOrNull()?.let(::File) ?: return app
        return app.copy(hashes = read { check(file.length() in 1..QUICK_BYTES) { "too big" }; file.inputStream().use { ApkHasher.hash(it) } })
    }

    override fun label(pkg: String): String? = (read { labelOf(info(pkg, 0)) } as? Reading.Read)?.value

    override fun accessibility() = services(ACCESSIBILITY)
    override fun notificationAccess() = services(NOTIFICATION_ACCESS)

    private fun services(key: String) = read { Settings.Secure.getString(context.contentResolver, key) }.map { WatchRules.components(it) }

    private fun labelOf(p: PackageInfo): String? = (read { AppRules.name(p.applicationInfo?.loadLabel(pm)?.toString(), p.packageName) } as? Reading.Read)?.value

    private fun info(pkg: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, flags)

    /** Current signer first, the same way a scan reads them. */
    private fun signers(p: PackageInfo): List<Signature> = if (Build.VERSION.SDK_INT >= 28) {
        p.signingInfo?.let { s ->
            AppRules.signers(s.apkContentsSigners.orEmpty().toList(), if (s.hasMultipleSigners()) emptyList() else s.signingCertificateHistory.orEmpty().toList())
        }.orEmpty()
    } else @Suppress("DEPRECATION") p.signatures.orEmpty().filterNotNull()

    private fun hex(algorithm: String, s: Signature) = ApkHasher.hex(MessageDigest.getInstance(algorithm).digest(s.toByteArray()))

    private fun <T> Reading<List<T>>.orEmpty(): List<T> = (this as? Reading.Read)?.value.orEmpty()

    companion object {
        const val ACCESSIBILITY = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        const val NOTIFICATION_ACCESS = "enabled_notification_listeners"
        private const val QUICK_BYTES = 64L shl 20
        private val SIGNERS = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
    }
}

internal sealed interface WatchEvent {
    data class Added(val packageName: String) : WatchEvent
    data class Updated(val packageName: String) : WatchEvent
    data class Removed(val packageName: String) : WatchEvent
    object Accessibility : WatchEvent
    object NotificationAccess : WatchEvent

    companion object {
        /** An update sends "removed" and "added" too, both marked [replacing], and then "replaced", which is the one that counts. */
        fun of(action: String?, pkg: String?, replacing: Boolean, own: String): WatchEvent? = when {
            pkg.isNullOrEmpty() || pkg == own -> null
            action == Intent.ACTION_PACKAGE_REPLACED -> Updated(pkg)
            replacing -> null
            action == Intent.ACTION_PACKAGE_ADDED -> Added(pkg)
            action == Intent.ACTION_PACKAGE_REMOVED -> Removed(pkg)
            else -> null
        }
    }
}

/** [start]'s listener is called on the main thread, in the order things happened. */
internal interface WatchEvents {
    fun start(on: (WatchEvent) -> Unit)
    fun stop()
}

internal class AndroidWatchEvents(private val context: Context) : WatchEvents {
    private val undo = ArrayList<() -> Unit>()

    /** Each on its own: a phone that refuses one still gives the others. */
    override fun start(on: (WatchEvent) -> Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                WatchEvent.of(i.action, i.data?.schemeSpecificPart, i.getBooleanExtra(Intent.EXTRA_REPLACING, false), c.packageName)?.let(on)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        val watched = read { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        if (watched is Reading.Read) undo += { context.unregisterReceiver(receiver) }
        observe(AndroidWatchPhone.ACCESSIBILITY) { on(WatchEvent.Accessibility) }
        observe(AndroidWatchPhone.NOTIFICATION_ACCESS) { on(WatchEvent.NotificationAccess) }
    }

    private fun observe(key: String, changed: () -> Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = changed()
        }
        val watched = read { context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer) }
        if (watched is Reading.Read) undo += { context.contentResolver.unregisterContentObserver(observer) }
    }

    override fun stop() {
        undo.forEach { read { it() } }
        undo.clear()
    }
}

internal interface WatchSettings {
    var daily: Boolean
    /** Why the last daily comparison had no answer. */
    var problem: WhyNot?
}

/** Says nothing about the phone or its apps, so it needs no encryption. */
internal class PrefsWatchSettings(private val context: Context) : WatchSettings {
    private val prefs by lazy { context.getSharedPreferences("spyware_watch", Context.MODE_PRIVATE) }
    override var daily: Boolean
        get() = prefs.getBoolean("daily", true)
        set(value) { prefs.edit().putBoolean("daily", value).apply() }
    override var problem: WhyNot?
        get() = prefs.getString("problem", null)?.let { name -> WhyNot.entries.firstOrNull { it.name == name } }
        set(value) { prefs.edit().putString("problem", value?.name).apply() }
}
