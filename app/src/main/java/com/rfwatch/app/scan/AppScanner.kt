package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Looper
import android.provider.Settings
import com.rfwatch.core.cs.AppFacts
import java.security.MessageDigest

/**
 * Gathers [AppFacts] for every installed app (needs QUERY_ALL_PACKAGES) for the stalkerware check.
 *
 * - Lists packages with flags = 0 and then fetches each package's permissions + signers with an
 *   individual `getPackageInfo()`, so one huge binder reply (hundreds of packages × permission arrays
 *   × certificates) cannot throw TransactionTooLargeException / DeadObjectException.
 * - Signers: GET_SIGNING_CERTIFICATES + `signingInfo` on API 28+, GET_SIGNATURES + `signatures` on 26–27
 *   (`signingInfo` does not exist there — touching it would be a NoSuchFieldError).
 * - `PackageInfoFlags` overloads on API 33+.
 * - APKs are hashed by the streaming, size-capped, cached [ApkHasher].
 * Blocking: call from a background dispatcher (StalkerwareScreen uses Dispatchers.IO).
 */
class AppScanner(private val context: Context, private val hasher: ApkHasher = ApkHasher()) {

    @SuppressLint("QueryPermissionsNeeded")
    fun scan(): List<AppFacts> {
        // Backstop for the UI gate: never enumerate installed apps without the user's consent.
        if (!com.rfwatch.app.ui.onboarding.StalkerwareConsent.isGranted(context)) return emptyList()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            android.util.Log.w("RFWatchApps", "AppScanner.scan() called on the main thread; this hashes APKs and will jank/ANR")
        }
        val pm = context.packageManager
        val names: List<String> = runCatching {
            val list: List<PackageInfo> = if (Build.VERSION.SDK_INT >= 33)
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            else @Suppress("DEPRECATION") pm.getInstalledPackages(0)
            list.map { it.packageName }
        }.getOrDefault(emptyList())

        val detailFlags: Long = PackageManager.GET_PERMISSIONS.toLong() or
            (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES.toLong()
            else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES.toLong())

        val launchable = runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val res = if (Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            else @Suppress("DEPRECATION") pm.queryIntentActivities(intent, 0)
            res.mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet())
        val accessibility = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        val listeners = runCatching {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        }.getOrNull().orEmpty()
        val admins = runCatching {
            (context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager)?.activeAdmins.orEmpty()
                .map { it.packageName }.toSet()
        }.getOrDefault(emptySet())

        return names.filter { it != context.packageName }.mapNotNull { name ->
            val p = packageInfo(pm, name, detailFlags) ?: return@mapNotNull null
            val app: ApplicationInfo? = p.applicationInfo
            val isSystem = app != null && (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val granted = p.requestedPermissions.orEmpty().filterIndexed { i, _ ->
                (p.requestedPermissionsFlags?.getOrNull(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            }.toSet()
            val installer = runCatching {
                if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(p.packageName).installingPackageName
                else @Suppress("DEPRECATION") pm.getInstallerPackageName(p.packageName)
            }.getOrNull()
            AppFacts(
                packageName = p.packageName,
                label = runCatching { app?.loadLabel(pm)?.toString() }.getOrNull() ?: p.packageName,
                certSha1 = signerSha1(p),
                apkSha256 = if (app != null && !isSystem) hasher.sha256(app.sourceDir) else null,
                isSystem = isSystem,
                installer = installer,
                hasLauncherIcon = p.packageName in launchable,
                accessibilityEnabled = accessibility.contains("${p.packageName}/"),
                deviceAdminActive = p.packageName in admins,
                notificationListenerEnabled = listeners.contains("${p.packageName}/"),
                grantedPermissions = granted,
                firstInstallMs = p.firstInstallTime,
                lastUpdateMs = p.lastUpdateTime,
            )
        }
    }

    private fun packageInfo(pm: PackageManager, name: String, flags: Long): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(name, PackageManager.PackageInfoFlags.of(flags))
        else @Suppress("DEPRECATION") pm.getPackageInfo(name, flags.toInt())
    } catch (e: PackageManager.NameNotFoundException) {
        null // uninstalled between listing and lookup
    } catch (e: RuntimeException) {
        null // binder failure for one package must not abort the whole scan
    }

    private fun signerSha1(p: PackageInfo): List<String> = runCatching {
        val signers: List<Signature> = if (Build.VERSION.SDK_INT >= 28) {
            p.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
                ?.filterNotNull().orEmpty()
        } else {
            @Suppress("DEPRECATION") p.signatures?.filterNotNull().orEmpty()
        }
        signers.map { sig -> ApkHasher.toHex(MessageDigest.getInstance("SHA-1").digest(sig.toByteArray()), upper = true) }
    }.getOrDefault(emptyList())
}
