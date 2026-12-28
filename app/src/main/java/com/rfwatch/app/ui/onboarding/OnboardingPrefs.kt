package com.rfwatch.app.ui.onboarding

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Onboarding persistence in the shared "rfwatch_settings" file. All keys are prefixed `onboarding_`.
 */
object OnboardingPrefs {
    private const val PREFS = "rfwatch_settings"

    /** Bump when disclosure wording/permissions change materially so existing users see it again. */
    const val CURRENT_VERSION = 1

    const val KEY_COMPLETED_VERSION = "onboarding_completed_version"
    const val KEY_COMPLETED_AT = "onboarding_completed_at"
    const val KEY_STALKERWARE_CONSENT = "onboarding_stalkerware_consent"
    const val KEY_STALKERWARE_CONSENT_AT = "onboarding_stalkerware_consent_at"
    const val KEY_BACKGROUND_DECLINED = "onboarding_background_location_declined"

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isDone(c: Context): Boolean = prefs(c).getInt(KEY_COMPLETED_VERSION, 0) >= CURRENT_VERSION

    fun markDone(c: Context) {
        prefs(c).edit()
            .putInt(KEY_COMPLETED_VERSION, CURRENT_VERSION)
            .putLong(KEY_COMPLETED_AT, System.currentTimeMillis())
            .apply()
    }

    /**
     * Re-open the setup / privacy disclosures (e.g. from Settings → "Permissions & privacy setup").
     * MainActivity observes this via [rememberOnboardingDone] and shows the flow immediately.
     * Existing consent and grants are kept; the flow skips permissions that are already granted.
     */
    fun reopen(c: Context) {
        prefs(c).edit().remove(KEY_COMPLETED_VERSION).apply()
    }

    fun setBackgroundDeclined(c: Context, declined: Boolean) {
        prefs(c).edit().putBoolean(KEY_BACKGROUND_DECLINED, declined).apply()
    }
}

/**
 * Explicit, persisted consent for reading the installed-apps list (QUERY_ALL_PACKAGES) for the
 * stalkerware check. Off until the user turns it on in the onboarding disclosure page (or the
 * inline [StalkerwareConsentCard]). Code that enumerates installed apps must gate on [isGranted].
 */
object StalkerwareConsent {
    fun isGranted(context: Context): Boolean =
        OnboardingPrefs.prefs(context).getBoolean(OnboardingPrefs.KEY_STALKERWARE_CONSENT, false)

    fun set(context: Context, granted: Boolean) {
        OnboardingPrefs.prefs(context).edit()
            .putBoolean(OnboardingPrefs.KEY_STALKERWARE_CONSENT, granted)
            .putLong(OnboardingPrefs.KEY_STALKERWARE_CONSENT_AT, System.currentTimeMillis())
            .apply()
    }
}

/** Runtime-permission queries backed by [OnboardingPlanner]. */
object OnboardingPermissions {
    fun planner(c: Context): OnboardingPlanner = OnboardingPlanner(Build.VERSION.SDK_INT, declaredPermissions(c))

    /** Permissions declared in this build's merged manifest, or null if they can't be read. */
    fun declaredPermissions(c: Context): Set<String>? = runCatching {
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            c.packageManager.getPackageInfo(c.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        } else {
            c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_PERMISSIONS)
        }
        info.requestedPermissions?.toSet()
    }.getOrNull()

    fun isGranted(c: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(c, permission) == PackageManager.PERMISSION_GRANTED

    /** The subset of the onboarding permissions currently granted. */
    fun granted(c: Context, planner: OnboardingPlanner = planner(c)): Set<String> =
        planner.allPermissions().filter { isGranted(c, it) }.toSet()

    /** Enough of the nearby-scanning group is granted to run the monitor service (reduced mode otherwise). */
    fun canMonitor(c: Context): Boolean {
        val p = planner(c)
        return p.canMonitor(granted(c, p))
    }
}

/**
 * Observes onboarding completion so [OnboardingPrefs.reopen] (from anywhere) brings the flow back.
 */
@Composable
fun rememberOnboardingDone(): State<Boolean> {
    val context = LocalContext.current.applicationContext
    val state = remember { mutableStateOf(OnboardingPrefs.isDone(context)) }
    DisposableEffect(context) {
        val prefs = OnboardingPrefs.prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == OnboardingPrefs.KEY_COMPLETED_VERSION) state.value = OnboardingPrefs.isDone(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        state.value = OnboardingPrefs.isDone(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}
