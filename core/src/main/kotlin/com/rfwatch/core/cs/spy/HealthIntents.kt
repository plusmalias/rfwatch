package com.rfwatch.core.cs.spy

/** One screen to try. [component] is "package/class" and wins over [action]; [data] is a URI. */
data class HealthIntent(val action: String? = null, val component: String? = null, val data: String? = null)

/**
 * Where the button on a check goes. Phone makers move and remove screens, so there is a list: try each in turn, and if
 * none opens, the check's own text says where to look. Empty: there is no screen for it, so show no button.
 */
object HealthIntents {

    fun intents(check: HealthCheck): List<HealthIntent> {
        val list = SCREENS[check.id].orEmpty()
        // Nothing to open for something this phone doesn't have.
        return if (list.isEmpty() || check.state == HealthState.COULD_NOT_CHECK && check.why == WhyNot.NOT_ON_THIS_PHONE) emptyList()
        // Never fall back to the general settings page from the dialler: the user is after a phone call there.
        else if (check.id == "call_forwarding") list else (list + SETTINGS).distinct()
    }

    private fun a(action: String) = HealthIntent(action = action)
    private fun c(component: String) = HealthIntent(component = component)

    private val SETTINGS = a("android.settings.SETTINGS")
    private val SECURITY = a("android.settings.SECURITY_SETTINGS")
    private val DEVELOPER = a("android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
    private val APPS = a("android.settings.MANAGE_APPLICATIONS_SETTINGS")
    private val ABOUT = a("android.settings.DEVICE_INFO_SETTINGS")
    private val MANAGED = a("android.settings.ENTERPRISE_PRIVACY_SETTINGS")
    private val NETWORK = a("android.settings.WIRELESS_SETTINGS")

    private val SCREENS: Map<String, List<HealthIntent>> = mapOf(
        "accessibility" to listOf(a("android.settings.ACCESSIBILITY_SETTINGS")),
        "notifications" to listOf(a("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")),
        "usage_access" to listOf(a("android.settings.USAGE_ACCESS_SETTINGS")),
        "screen_capture" to listOf(APPS),
        "device_admin" to listOf(c("com.android.settings/com.android.settings.Settings\$DeviceAdminSettingsActivity"), SECURITY),
        "managed" to listOf(MANAGED, SECURITY),
        "screen_lock" to listOf(a("android.app.action.SET_NEW_PASSWORD"), SECURITY),
        "new_biometric" to listOf(a("android.settings.COMBINED_BIOMETRICS_SETTINGS"), a("android.settings.FINGERPRINT_SETTINGS"), SECURITY),
        // Filled in, not dialled: the owner presses call.
        "call_forwarding" to listOf(HealthIntent(action = "android.intent.action.DIAL", data = "tel:*%2321%23"), a("android.intent.action.DIAL")),
        "debugging" to listOf(DEVELOPER, ABOUT),
        "ca_certificates" to listOf(a("com.android.settings.TRUSTED_CREDENTIALS_USER"), SECURITY),
        "play_protect" to listOf(
            c("com.google.android.gms/com.google.android.gms.security.settings.VerifyAppsSettingsActivity"),
            a("com.google.android.gms.settings.VERIFY_APPS_SETTINGS"), SECURITY,
        ),
        "outside_store" to listOf(APPS),
        "install_apps" to listOf(a("android.settings.MANAGE_UNKNOWN_APP_SOURCES"), APPS),
        "overlay" to listOf(a("android.settings.action.MANAGE_OVERLAY_PERMISSION"), APPS),
        "restrictions" to listOf(MANAGED, SECURITY),
        "vpn" to listOf(a("android.settings.VPN_SETTINGS"), NETWORK),
        "private_dns" to listOf(NETWORK),
        "proxy" to listOf(a("android.settings.WIFI_SETTINGS"), NETWORK),
        "keyboard" to listOf(a("android.settings.INPUT_METHOD_SETTINGS")),
        "default_apps" to listOf(a("android.settings.MANAGE_DEFAULT_APPS_SETTINGS"), APPS),
        "all_files" to listOf(a("android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION"), APPS),
        "security_update" to listOf(a("android.settings.SYSTEM_UPDATE_SETTINGS"), ABOUT),
        "play_system_update" to listOf(a("android.settings.MODULE_UPDATE_VERSIONS"), a("android.settings.MODULE_UPDATE_SETTINGS"), ABOUT),
        "always_run" to listOf(a("android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"), APPS),
        "mock_location" to listOf(DEVELOPER),
        "sim" to listOf(a("android.settings.MANAGE_ALL_SIM_PROFILES_SETTINGS"), a("android.settings.MOBILE_NETWORK_LIST"), NETWORK),
        "other_profile" to listOf(a("android.settings.SYNC_SETTINGS")),
        "other_users" to listOf(a("android.settings.USER_SETTINGS")),
    )
}
