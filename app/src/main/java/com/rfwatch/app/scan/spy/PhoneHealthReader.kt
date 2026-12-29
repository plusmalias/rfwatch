package com.rfwatch.app.scan.spy

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.view.inputmethod.InputMethodManager
import androidx.biometric.BiometricManager
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.Attestation
import com.rfwatch.core.cs.spy.BootReport
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.HealthMemory
import com.rfwatch.core.cs.spy.Keyboards
import com.rfwatch.core.cs.spy.PhoneHealth
import com.rfwatch.core.cs.spy.PhoneReadings
import com.rfwatch.core.cs.spy.PowerRules
import com.rfwatch.core.cs.spy.PrivateDns
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.Sims
import com.rfwatch.core.cs.spy.Spaces
import com.rfwatch.core.cs.spy.WhyNot
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reads the phone's own settings for [PhoneHealth]. Asks for no permission; the phone permission is used if the user
 * has already given it. Nothing read here leaves the phone, and no phone, SIM or serial number is read at all.
 *
 * [remember] false: nothing is kept between scans, so the "since last time" checks have nothing to compare with.
 */
class PhoneHealthReader(private val context: Context, private val remember: () -> Boolean = { true }) {

    private val prefs by lazy { context.getSharedPreferences("spy_health", Context.MODE_PRIVATE) }
    private val tripwire by lazy { BiometricTripwire(BiometricManager.from(context), prefs) }

    /** How the phone started can't change until it restarts, and asking the chip is slow. */
    @Volatile private var boot: Reading.Read<BootReport>? = null

    suspend fun read(apps: List<AppProfile>): List<HealthCheck> = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        val keep = remember()
        if (!keep) forget()
        val readings = coroutineScope {
            val start = async { boot ?: bounded(CHIP_MS) { startUp() }.also { if (it is Reading.Read) boot = it } }
            val finger = async { if (keep) bounded(CHIP_MS) { tripwire.check(nowMs) } else Reading.NotRead(WhyNot.FIRST_SCAN) }
            val forwarding = async { forwarding() }
            PhoneReadings(
                sdk = Build.VERSION.SDK_INT,
                nowMs = nowMs,
                screenLock = read { context.getSystemService(KeyguardManager::class.java)!!.isDeviceSecure },
                developerOptions = global("development_settings_enabled"),
                usbDebugging = global("adb_enabled"),
                wifiDebugging = global("adb_wifi_enabled"),
                userCerts = userCerts(),
                playProtect = if (installed("com.google.android.gms")) global("package_verifier_user_consent") else Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE),
                restrictions = read { users()!!.userRestrictions.let { b -> b.keySet().filter { k -> b.getBoolean(k) }.toSet() } },
                privateDns = if (Build.VERSION.SDK_INT < 28) Reading.NotRead(WhyNot.ANDROID_TOO_OLD) else privateDns(),
                proxy = proxy(),
                keyboards = keyboards(),
                securityPatch = read { Build.VERSION.SECURITY_PATCH.orEmpty() },
                playSystem = playSystem(),
                sims = sims(nowMs, keep),
                spaces = spaces(),
                boot = start.await(),
                biometrics = finger.await(),
                forwarding = forwarding.await(),
            )
        }
        PhoneHealth.checks(readings, apps.filter { it.packageName != context.packageName })
    }

    /** The owner says a change was theirs, so stop showing it. Only does something for the two checks that remember. */
    fun thatWasMe(checkId: String) {
        when (checkId) {
            "new_biometric" -> tripwire.thatWasMe()
            "sim" -> prefs.edit().remove(SIM_CHANGED_AT).apply()
        }
    }

    /** For a wipe, or when the user turns remembering off. */
    fun forget() {
        tripwire.forget()
        prefs.edit().clear().apply()
    }

    // ---- Settings -----------------------------------------------------------------------------

    private fun global(key: String): Reading<String?> = read { Settings.Global.getString(context.contentResolver, key) }

    private fun privateDns(): Reading<PrivateDns> = read {
        val cr = context.contentResolver
        PrivateDns(Settings.Global.getString(cr, "private_dns_mode"), Settings.Global.getString(cr, "private_dns_specifier"))
    }

    /** A phone-wide proxy, or the one the current Wi-Fi network sets for every app. ":0" is how Android writes "none". */
    private fun proxy(): Reading<String?> = read {
        val cr = context.contentResolver
        val host = Settings.Global.getString(cr, "global_http_proxy_host")
        listOf(
            Settings.Global.getString(cr, "http_proxy"),
            host?.takeIf { it.isNotBlank() }?.let { "$it:${Settings.Global.getString(cr, "global_http_proxy_port").orEmpty()}" },
            Settings.Global.getString(cr, "global_proxy_pac_url"),
            System.getProperty("http.proxyHost")?.takeIf { it.isNotBlank() }?.let { "$it:${System.getProperty("http.proxyPort").orEmpty()}" },
        ).firstOrNull { !it.isNullOrBlank() && it != ":0" }
    }

    private fun keyboards(): Reading<Keyboards> = read {
        Keyboards(
            current = PowerRules.packageIn(Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)),
            enabled = context.getSystemService(InputMethodManager::class.java)!!.enabledInputMethodList.map { it.packageName }.toSet(),
        )
    }

    /** "user:" marks certificates someone added; the rest came with Android. */
    private fun userCerts(): Reading<List<String>> = read {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        store.aliases().toList().filter { it.startsWith("user:") }.map { alias ->
            val subject = (store.getCertificate(alias) as? X509Certificate)?.subjectX500Principal?.name.orEmpty()
            Regex("""(?:^|,)(?:CN|O)=((?:\\.|[^,\\])+)""").find(subject)?.groupValues?.get(1)?.replace("\\", "") ?: "no name"
        }
    }

    private fun playSystem(): Reading<String> {
        if (Build.VERSION.SDK_INT < 29) return Reading.NotRead(WhyNot.ANDROID_TOO_OLD)
        // The name Settings itself uses on this phone, then the two usual ones.
        val own = read { Resources.getSystem().run { getString(getIdentifier("config_defaultModuleMetadataProvider", "string", "android")) } }
        val names = listOfNotNull((own as? Reading.Read)?.value?.takeIf { it.isNotBlank() }, "com.google.android.modulemetadata", "com.android.modulemetadata")
        val version = names.distinct().firstNotNullOfOrNull { n -> (read { context.packageManager.getPackageInfo(n, 0).versionName } as? Reading.Read)?.value }
        return version?.let { Reading.Read(it) } ?: Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE)
    }

    private fun installed(pkg: String): Boolean = read { context.packageManager.getPackageInfo(pkg, 0) } is Reading.Read

    private fun users(): UserManager? = context.getSystemService(UserManager::class.java)

    private fun spaces(): Reading<Spaces> = read {
        val um = users()!!
        // On some phones the system itself is user 0 and the owner is user 10, so "not the system user" isn't "extra user".
        val ownerIsTen = android.os.Process.myUid() / PER_USER == 10 && Build.VERSION.SDK_INT >= 31 && UserManager.isHeadlessSystemUserMode()
        Spaces(
            extraProfiles = (um.userProfiles.size - 1).coerceAtLeast(0),
            extraUsersPossible = UserManager.supportsMultipleUsers(),
            isMainUser = um.isSystemUser || ownerIsTen,
        )
    }

    // ---- Phone calls and SIMs -----------------------------------------------------------------

    private fun phone(): Reading<TelephonyManager> = when {
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) -> Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE)
        context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED -> Reading.NotRead(WhyNot.NEEDS_PERMISSION)
        else -> read { context.getSystemService(TelephonyManager::class.java)!! }
    }

    @SuppressLint("MissingPermission") // phone() checked it
    private fun activeSims(): List<SubscriptionInfo> =
        context.getSystemService(SubscriptionManager::class.java)!!.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }

    private suspend fun forwarding(): Reading<Boolean> {
        val tm = when (val p = phone()) { is Reading.Read -> p.value; is Reading.NotRead -> return p }
        return read {
            val lines = activeSims().map { tm.createForSubscriptionId(it.subscriptionId) }.ifEmpty { return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE) }
            withTimeoutOrNull(CALL_MS) { lines.any { callsAreForwarded(it) } } ?: return Reading.NotRead(WhyNot.TIMED_OUT)
        }
    }

    /** The phone keeps its own small number for each SIM it has seen, so a swap shows even with the same carrier. */
    private fun sims(nowMs: Long, keep: Boolean): Reading<Sims> {
        val tm = when (val p = phone()) { is Reading.Read -> p.value; is Reading.NotRead -> return p }
        return read {
            val active = activeSims()
            val names = active.map { s ->
                val name = tm.createForSubscriptionId(s.subscriptionId).simOperatorName?.takeIf { it.isNotBlank() }
                    ?: s.carrierName?.toString()?.takeIf { it.isNotBlank() } ?: "carrier not named"
                if (Build.VERSION.SDK_INT >= 28 && s.isEmbedded) "$name (eSIM)" else name
            }
            if (!keep) return Reading.Read(Sims(names, null))
            val ids = active.map { it.subscriptionId }.sorted().joinToString(",")
            val before = prefs.getString(SIM_IDS, null)
            val edit = prefs.edit().putString(SIM_IDS, ids)
            if (before != null && before != ids) edit.putLong(SIM_CHANGED_AT, nowMs)
            edit.commit()
            val changedAt = prefs.getLong(SIM_CHANGED_AT, -1).takeIf { it >= 0 }
            Sims(names, if (before == null) null else HealthMemory.stillShown(changedAt, nowMs))
        }
    }

    // ---- The security chip --------------------------------------------------------------------

    /** Makes a throwaway key and reads what the chip signed about it. No serial number or device id is asked for. */
    private fun startUp(): Reading<BootReport> {
        val challenge = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        try {
            val spec = KeyGenParameterSpec.Builder(CHIP_ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setAttestationChallenge(challenge)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply { initialize(spec) }.generateKeyPair()
            return Attestation.read(store.getCertificateChain(CHIP_ALIAS).orEmpty().filterIsInstance<X509Certificate>(), challenge)
        } finally {
            read { store.deleteEntry(CHIP_ALIAS) }
        }
    }

    /**
     * Keystore calls can hang on a faulty chip and can't be interrupted, so they run on their own: Stop, or the time
     * limit, lets the scan move on and the stray call finishes unseen.
     */
    private suspend fun <T> bounded(ms: Long, block: () -> Reading<T>): Reading<T> {
        val work = CoroutineScope(Dispatchers.IO).async {
            when (val r = read(block)) { is Reading.Read -> r.value; is Reading.NotRead -> r }
        }
        return withTimeoutOrNull(ms) { work.await() } ?: Reading.NotRead(WhyNot.TIMED_OUT)
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val CHIP_ALIAS = "rfwatch_health_startup"
        const val SIM_IDS = "sim_ids"
        const val SIM_CHANGED_AT = "sim_changed_at"
        const val CHIP_MS = 20_000L
        const val CALL_MS = 3_000L
        const val PER_USER = 100_000
    }
}
