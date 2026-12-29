package com.rfwatch.core.cs.spy

/** [timeNotRead]: apps Android gave no install time for, so they can't be ruled in or out. */
data class InstalledSince(val apps: List<AppProfile>, val timeNotRead: List<AppProfile>)

/**
 * "What was installed since [sinceMs]", for someone who remembers when the phone was out of their hands. It needs no
 * earlier scan. Newest first; built-in apps are left out.
 *
 * It can't show an app that has been removed again, and an app installed while the clock was wrong has the wrong time.
 */
fun installedSince(apps: List<AppProfile>, sinceMs: Long): InstalledSince {
    val added = apps.filter { !it.isSystem }
    return InstalledSince(
        apps = added.filter { it.install.firstInstallMs > 0 && it.install.firstInstallMs >= sinceMs }
            .sortedWith(compareByDescending<AppProfile> { it.install.firstInstallMs }.thenBy { it.label.lowercase() }),
        timeNotRead = added.filter { it.install.firstInstallMs <= 0 }.sortedBy { it.label.lowercase() },
    )
}

/**
 * Apps someone added that have no icon to open them with. Honest ones exist (keyboards, plug-ins, helpers from Google),
 * so this is a list to look through and not a finding. Apps that didn't come from a store are first. Switched-off apps
 * are left out: they have no icon for that reason alone.
 */
fun appsWithNoIcon(apps: List<AppProfile>): List<AppProfile> =
    apps.filter { !it.isSystem && it.enabled && it.icon != IconState.VISIBLE }.sortedWith(
        compareBy<AppProfile> { it.install.source == InstallSource.PLAY || it.install.source == InstallSource.OTHER_STORE }
            .thenByDescending { it.install.firstInstallMs }.thenBy { it.label.lowercase() },
    )

/** A page of Android's Settings. [forApp]: hand it the package, so it opens at that app. */
data class SettingsPage(val action: String? = null, val component: String? = null, val forApp: Boolean = false)

object SettingsPages {
    val APP_INFO = SettingsPage("android.settings.APPLICATION_DETAILS_SETTINGS", forApp = true)

    /**
     * Where one power is switched off, best page first. Phones differ in which of these they have, so each list ends
     * with the app's own info page, which every phone has. That page also holds Android's own Uninstall button.
     */
    fun forPower(p: Power): List<SettingsPage> = when (p) {
        Power.ACCESSIBILITY -> pages("ACCESSIBILITY_SETTINGS")
        Power.NOTIFICATIONS -> pages("ACTION_NOTIFICATION_LISTENER_SETTINGS")
        Power.DEVICE_ADMIN -> listOf(SettingsPage(component = "com.android.settings/com.android.settings.Settings\$DeviceAdminSettingsActivity")) + pages("SECURITY_SETTINGS")
        Power.DEVICE_OWNER, Power.PROFILE_OWNER -> pages("ENTERPRISE_PRIVACY_SETTINGS", "SECURITY_SETTINGS")
        Power.USAGE_ACCESS -> perApp("USAGE_ACCESS_SETTINGS") + pages("USAGE_ACCESS_SETTINGS")
        Power.OVERLAY -> perApp("action.MANAGE_OVERLAY_PERMISSION") + pages("action.MANAGE_OVERLAY_PERMISSION")
        Power.INSTALL_APPS -> perApp("MANAGE_UNKNOWN_APP_SOURCES") + pages("MANAGE_UNKNOWN_APP_SOURCES")
        Power.ALL_FILES -> perApp("MANAGE_APP_ALL_FILES_ACCESS_PERMISSION") + pages("MANAGE_ALL_FILES_ACCESS_PERMISSION")
        Power.WRITE_SETTINGS -> perApp("action.MANAGE_WRITE_SETTINGS") + pages("action.MANAGE_WRITE_SETTINGS")
        Power.VPN -> pages("VPN_SETTINGS")
        Power.MOCK_LOCATION -> pages("APPLICATION_DEVELOPMENT_SETTINGS")
        Power.BATTERY_EXEMPT -> pages("IGNORE_BATTERY_OPTIMIZATION_SETTINGS")
        Power.KEYBOARD -> pages("INPUT_METHOD_SETTINGS")
        Power.DEFAULT_SMS, Power.DEFAULT_PHONE, Power.ASSISTANT, Power.CALL_SCREENING, Power.AUTOFILL,
        Power.LAUNCHER, Power.BROWSER -> pages("MANAGE_DEFAULT_APPS_SETTINGS")
        // Only a computer can give or take this one.
        Power.SILENT_SCREEN_CAPTURE -> emptyList()
    } + APP_INFO

    private fun pages(vararg names: String) = names.map { SettingsPage("android.settings.$it") }
    private fun perApp(name: String) = listOf(SettingsPage("android.settings.$name", forApp = true))
}
