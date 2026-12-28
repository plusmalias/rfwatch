package com.rfwatch.app.ui.onboarding

/**
 * Pure decision logic for the first-run onboarding: which pages exist on this Android version,
 * which runtime permissions each disclosure page asks for, and which page comes next given what
 * has already been granted. No Android types here so it is fully covered by JVM unit tests.
 *
 * Google Play "User Data" policy: each permission page is an in-app prominent disclosure shown
 * immediately BEFORE the matching system prompt, and every page can be declined without
 * blocking the app (reduced mode).
 */

/** Page order is the enum order. */
enum class OnboardingPage {
    /** What RFWatch does. */
    WELCOME,
    /** Honest limits of passive detection. */
    LIMITS,
    /** Safety: someone may check this phone → discreet mode, support numbers. */
    SAFETY,
    /** (a) Nearby devices / Bluetooth + Wi-Fi + precise (foreground) location. */
    NEARBY,
    /** (b) Notifications (Android 13+ runtime permission). */
    NOTIFICATIONS,
    /** (c) Background location: separate, later, opt-in; only after foreground location (Android 10+). */
    BACKGROUND_LOCATION,
    /** (d) Phone state for cell-tower checks: optional. */
    PHONE_STATE,
    /** (e) Installed-apps list (QUERY_ALL_PACKAGES) for the stalkerware check: in-app consent toggle. */
    STALKERWARE,
    /** Summary + finish. */
    DONE,
}

/** Permission name strings (same values as android.Manifest.permission.*), kept literal so this file stays pure JVM. */
object OnboardingPerms {
    const val FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION"
    const val BACKGROUND_LOCATION = "android.permission.ACCESS_BACKGROUND_LOCATION"
    const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES"
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val READ_PHONE_STATE = "android.permission.READ_PHONE_STATE"
}

/**
 * @param declared runtime permissions declared in the merged manifest, or null to assume all are.
 *   A page whose permissions are not declared is skipped: requesting an undeclared permission is
 *   denied instantly by the system, so its disclosure page would be a dead end. (The Play build
 *   does not declare ACCESS_BACKGROUND_LOCATION or READ_PHONE_STATE.)
 */
class OnboardingPlanner(val sdkInt: Int, val declared: Set<String>? = null) {

    /** Runtime permissions requested from [page]'s system prompt on this SDK (empty for info pages). */
    fun permissionsFor(page: OnboardingPage): List<String> = when (page) {
        OnboardingPage.NEARBY -> buildList {
            // Android 12+ requires COARSE alongside FINE so the user can pick precise vs approximate.
            add(OnboardingPerms.FINE_LOCATION)
            add(OnboardingPerms.COARSE_LOCATION)
            if (sdkInt >= S) {
                add(OnboardingPerms.BLUETOOTH_SCAN)
                add(OnboardingPerms.BLUETOOTH_CONNECT)
            }
            if (sdkInt >= TIRAMISU) add(OnboardingPerms.NEARBY_WIFI_DEVICES)
        }
        OnboardingPage.NOTIFICATIONS -> if (sdkInt >= TIRAMISU) listOf(OnboardingPerms.POST_NOTIFICATIONS) else emptyList()
        OnboardingPage.BACKGROUND_LOCATION -> if (sdkInt >= Q) listOf(OnboardingPerms.BACKGROUND_LOCATION) else emptyList()
        OnboardingPage.PHONE_STATE -> listOf(OnboardingPerms.READ_PHONE_STATE)
        else -> emptyList()
    }

    /** Every runtime permission any page may ask for on this SDK. */
    fun allPermissions(): List<String> = OnboardingPage.entries.flatMap { permissionsFor(it) }.distinct()

    /** Whether [page] exists at all on this Android version. */
    fun isApplicable(page: OnboardingPage): Boolean = when (page) {
        // Below Android 13 notifications need no runtime permission.
        OnboardingPage.NOTIFICATIONS -> sdkInt >= TIRAMISU
        // Below Android 10 foreground location already covers background use.
        OnboardingPage.BACKGROUND_LOCATION -> sdkInt >= Q && isDeclared(OnboardingPerms.BACKGROUND_LOCATION)
        OnboardingPage.PHONE_STATE -> isDeclared(OnboardingPerms.READ_PHONE_STATE)
        else -> true
    }

    private fun isDeclared(permission: String): Boolean = declared == null || permission in declared

    fun hasForegroundLocation(granted: Set<String>): Boolean =
        OnboardingPerms.FINE_LOCATION in granted || OnboardingPerms.COARSE_LOCATION in granted

    /** True when the nearby-scanning group is at least partly granted (enough to start monitoring). */
    fun canMonitor(granted: Set<String>): Boolean = permissionsFor(OnboardingPage.NEARBY).any { it in granted }

    /** True when every permission of [page] is already granted (nothing to ask). */
    fun isSatisfied(page: OnboardingPage, granted: Set<String>): Boolean {
        val perms = permissionsFor(page)
        return perms.isNotEmpty() && perms.all { it in granted }
    }

    /** Should [page] be shown given the current grants? */
    fun shouldShow(page: OnboardingPage, granted: Set<String>): Boolean {
        if (!isApplicable(page)) return false
        return when (page) {
            // Separate, later step and only once foreground location is held (Android requires this order).
            OnboardingPage.BACKGROUND_LOCATION -> hasForegroundLocation(granted) && !isSatisfied(page, granted)
            OnboardingPage.NEARBY, OnboardingPage.NOTIFICATIONS, OnboardingPage.PHONE_STATE -> !isSatisfied(page, granted)
            // Info pages, the stalkerware consent (always reviewable/revocable) and DONE always show.
            else -> true
        }
    }

    /** First page to show. */
    fun first(granted: Set<String>): OnboardingPage = next(null, granted)

    /** The page after [current] (null = start). Always terminates at [OnboardingPage.DONE]. */
    fun next(current: OnboardingPage?, granted: Set<String>): OnboardingPage {
        if (current == OnboardingPage.DONE) return OnboardingPage.DONE
        val start = if (current == null) 0 else current.ordinal + 1
        return OnboardingPage.entries.drop(start).firstOrNull { shouldShow(it, granted) } ?: OnboardingPage.DONE
    }

    /** The shown page before [current], or null when [current] is the first (Back then leaves the flow). */
    fun previous(current: OnboardingPage, granted: Set<String>): OnboardingPage? =
        OnboardingPage.entries.take(current.ordinal).lastOrNull { shouldShow(it, granted) }

    /** Pages currently in the flow (for the "step n of m" indicator). */
    fun visiblePages(granted: Set<String>): List<OnboardingPage> = OnboardingPage.entries.filter { shouldShow(it, granted) }

    /** 1-based step of [page] and the total, or the closest position if [page] is no longer in the flow. */
    fun progress(page: OnboardingPage, granted: Set<String>): Pair<Int, Int> {
        val pages = visiblePages(granted)
        val idx = pages.indexOf(page).takeIf { it >= 0 } ?: pages.count { it.ordinal < page.ordinal }
        return (idx + 1).coerceAtMost(pages.size) to pages.size
    }

    /**
     * Android 11+ never shows an in-app dialog for background location: requesting it (alone)
     * sends the user to the system settings page, where they pick "Allow all the time".
     */
    fun backgroundLocationViaSettings(): Boolean = sdkInt >= R

    /** Android 13+ asks separately for notifications; earlier versions grant them at install. */
    fun notificationsNeedRuntimePermission(): Boolean = sdkInt >= TIRAMISU

    private companion object {
        const val Q = 29
        const val R = 30
        const val S = 31
        const val TIRAMISU = 33
    }
}
