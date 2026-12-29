package com.rfwatch.core.cs.spy

/**
 * How Android's answers about an app's special access become a [PowerState]. Usage access, drawing over apps and the
 * like are switched on through app-ops, so a granted-permission flag alone misses every one the owner turned on.
 */
object PowerRules {

    /** AppOpsManager's mode numbers, which have not changed since Android 8. */
    const val ALLOWED = 0
    const val IGNORED = 1
    const val ERRORED = 2
    const val DEFAULT = 3
    const val FOREGROUND = 4

    /** Before Android 11 the system refuses app-op questions about any app but the one asking. */
    const val APP_OPS_READABLE_FROM = 30

    /**
     * [permission]: what an app must ask for before its owner can switch this on; null when there is no such permission.
     * [exists]: first Android version that has the power at all.
     */
    data class OpPower(val power: Power, val ops: List<String>, val permission: String?, val exists: Int = 26, val plain: String)

    val OP_POWERS: List<OpPower> = listOf(
        OpPower(Power.USAGE_ACCESS, listOf("android:get_usage_stats"), "android.permission.PACKAGE_USAGE_STATS", plain = "usage access"),
        OpPower(Power.OVERLAY, listOf("android:system_alert_window"), "android.permission.SYSTEM_ALERT_WINDOW", plain = "drawing over other apps"),
        OpPower(Power.INSTALL_APPS, listOf("android:request_install_packages"), "android.permission.REQUEST_INSTALL_PACKAGES", plain = "installing other apps"),
        OpPower(Power.ALL_FILES, listOf("android:manage_external_storage"), "android.permission.MANAGE_EXTERNAL_STORAGE", exists = 30, plain = "access to all files"),
        OpPower(Power.WRITE_SETTINGS, listOf("android:write_settings"), "android.permission.WRITE_SETTINGS", plain = "changing phone settings"),
        // Nothing to ask for: VPN apps are recognised by the service they offer, see [PowerFacts.offered].
        OpPower(Power.VPN, listOf("android:activate_vpn", "android:activate_platform_vpn"), null, plain = "VPN"),
        OpPower(Power.SILENT_SCREEN_CAPTURE, listOf("android:project_media"), null, plain = "recording the screen without asking"),
        OpPower(Power.MOCK_LOCATION, listOf("android:mock_location"), "android.permission.ACCESS_MOCK_LOCATION", plain = "faking the location"),
    )

    /**
     * DEFAULT means "no choice recorded", and Android then falls back to the permission itself. A mode of null is a
     * refused question, and so is [granted] null. [offers]: the app asks for this power or has the part that uses it.
     */
    fun fromMode(mode: Int?, granted: Boolean?, offers: Boolean): PowerState = when (mode) {
        ALLOWED, FOREGROUND -> PowerState.ON
        DEFAULT -> when (granted) { true -> PowerState.ON; false -> notOn(offers); null -> PowerState.UNKNOWN }
        IGNORED, ERRORED -> notOn(offers)
        else -> PowerState.UNKNOWN
    }

    /** Several ops can carry one power (two kinds of VPN): on if any is on, unknown if any is unknown, else off. */
    fun combine(states: List<PowerState>): PowerState =
        COMBINE_ORDER.firstOrNull { it in states } ?: PowerState.UNKNOWN

    /** For powers held by naming the app in one setting or list. An app without the part needed ([offers] false) can't hold it. */
    fun fromList(holders: Reading<Set<String>>, pkg: String, offers: Boolean?): PowerState = when (holders) {
        is Reading.Read -> if (pkg in holders.value) PowerState.ON else notOn(offers == true)
        is Reading.NotRead -> if (offers == false) PowerState.OFF else PowerState.UNKNOWN
    }

    /** Android answers these for one named app at a time. */
    val ASKED_PER_APP: Set<Power> = setOf(Power.DEVICE_OWNER, Power.PROFILE_OWNER, Power.BATTERY_EXEMPT)

    private fun notOn(offers: Boolean) = if (offers) PowerState.AVAILABLE else PowerState.OFF
    private val COMBINE_ORDER = listOf(PowerState.ON, PowerState.UNKNOWN, PowerState.AVAILABLE, PowerState.OFF)

    /** Packages named in a "pkg/Class:pkg2/Class2" settings value. Exact names: "com.a" must not match "com.a.b". */
    fun packagesIn(componentList: String?): Set<String> = componentList.orEmpty().split(':')
        .mapNotNull { c -> c.trim().substringBefore('/', "").takeIf { it.isNotEmpty() } }.toSet()

    /** The package in a setting that holds one component, or a bare package name. */
    fun packageIn(component: String?): String? =
        component?.trim()?.substringBefore('/')?.takeIf { it.isNotEmpty() && it != "null" }

    /**
     * AccessibilityServiceInfo capability and event bits. An app that is told about every text change can follow what is
     * typed, whether or not it may read the rest of the screen, so that counts as seeing keys.
     */
    fun abilities(capabilities: Int, eventTypes: Int): Set<AccessibilityAbility> = buildSet {
        if (capabilities and CAN_READ_WINDOWS != 0) add(AccessibilityAbility.READS_SCREEN)
        if (capabilities and CAN_FILTER_KEYS != 0 || eventTypes and TEXT_CHANGED != 0) add(AccessibilityAbility.SEES_KEYS)
        if (capabilities and CAN_TAP != 0) add(AccessibilityAbility.TAPS_FOR_YOU)
        if (capabilities and CAN_SCREENSHOT != 0) add(AccessibilityAbility.TAKES_SCREENSHOTS)
    }

    private const val CAN_READ_WINDOWS = 1
    private const val CAN_FILTER_KEYS = 8
    private const val CAN_TAP = 32
    private const val CAN_SCREENSHOT = 128
    private const val TEXT_CHANGED = 0x10
}

/**
 * Everything read once per scan about who holds which power. [on] covers the powers Android keeps in one setting or
 * list; the rest are asked about app by app.
 */
data class PowerFacts(
    val sdk: Int,
    /** Who holds each listed power now. A missing entry counts as unread. */
    val on: Map<Power, Reading<Set<String>>>,
    /**
     * Apps that have the part a power needs, so the owner could be talked into switching it on. A power is only in here
     * if the list was read. Default-app powers are left out: nearly every app could be some default.
     */
    val offered: Map<Power, Set<String>> = emptyMap(),
    /** What each switched-on accessibility service may do, by package. */
    val abilities: Map<String, Set<AccessibilityAbility>> = emptyMap(),
) {
    /**
     * Every [Power] gets an answer for one app. [opMode], [granted] and [holds] ask Android about this app only: a null
     * or an exception from them is a refused question, never a "no".
     */
    fun powersOf(
        pkg: String,
        requested: Set<String>,
        opMode: (String) -> Int?,
        granted: (String) -> Boolean,
        holds: (Power) -> Boolean?,
    ): Map<Power, PowerState> {
        val out = LinkedHashMap<Power, PowerState>()
        for (p in Power.entries) {
            val op = PowerRules.OP_POWERS.firstOrNull { it.power == p }
            out[p] = when {
                op != null -> opPower(op, pkg, requested, opMode, granted)
                p in PowerRules.ASKED_PER_APP -> when (quietly { holds(p) }) {
                    true -> PowerState.ON
                    // The app itself asks for this one, so the owner may be shown the question at any time.
                    false -> if (p == Power.BATTERY_EXEMPT && BATTERY_PERMISSION in requested) PowerState.AVAILABLE else PowerState.OFF
                    null -> PowerState.UNKNOWN
                }
                else -> PowerRules.fromList(on[p] ?: UNREAD, pkg, offered[p]?.contains(pkg))
            }
        }
        return out
    }

    private fun opPower(o: PowerRules.OpPower, pkg: String, requested: Set<String>, opMode: (String) -> Int?, granted: (String) -> Boolean): PowerState {
        val offers = o.permission?.let { it in requested } ?: offered[o.power]?.contains(pkg)
        return when {
            sdk < o.exists -> PowerState.OFF
            // The owner can't switch it on for an app that never asks. Any other app may hold it, and Android won't say.
            sdk < PowerRules.APP_OPS_READABLE_FROM -> if (offers == false) PowerState.OFF else PowerState.UNKNOWN
            else -> PowerRules.combine(o.ops.map { op ->
                PowerRules.fromMode(quietly { opMode(op) }, if (o.permission == null) false else quietly { granted(o.permission) }, offers == true)
            })
        }
    }

    /** What the reader could not find out for the whole phone. App-by-app refusals are added by the reader. */
    fun gaps(): List<Gap> = buildList {
        if (sdk < PowerRules.APP_OPS_READABLE_FROM) {
            val hidden = PowerRules.OP_POWERS.filter { sdk >= it.exists }.joinToString(", ") { it.plain }
            add(Gap("$SWITCHED_ON: $hidden", WhyNot.ANDROID_TOO_OLD))
        }
        val opPowers = PowerRules.OP_POWERS.map { it.power }.toSet()
        for (p in Power.entries) if (p !in opPowers && p !in PowerRules.ASKED_PER_APP) {
            val r = on[p] ?: UNREAD
            if (r is Reading.NotRead) add(Gap(LIST_POWER_NAMES.getValue(p), r.why))
        }
    }

    companion object {
        /** The app reader and the power reader name the apps that Android refused to answer for with this ending. */
        const val OF_THESE_APPS = "special powers of these apps"

        /** Which powers a gap is about, so that a health check on the same power isn't counted beside it. */
        internal fun powersIn(gap: Gap): Set<Power> = when {
            gap.what.startsWith(SWITCHED_ON) -> PowerRules.OP_POWERS.mapTo(HashSet()) { it.power }
            gap.what.endsWith(OF_THESE_APPS, ignoreCase = true) -> Power.entries.toSet()
            else -> LIST_POWER_NAMES.filterValues { it == gap.what }.keys
        }

        private const val SWITCHED_ON = "Which apps have these switched on"
        private val UNREAD = Reading.NotRead(WhyNot.FAILED)
        private const val BATTERY_PERMISSION = "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
        private val LIST_POWER_NAMES = mapOf(
            Power.ACCESSIBILITY to "Apps with accessibility access",
            Power.NOTIFICATIONS to "Apps that can read notifications",
            Power.DEVICE_ADMIN to "Device admin apps",
            Power.KEYBOARD to "Your keyboard",
            Power.DEFAULT_SMS to "Your default SMS app",
            Power.DEFAULT_PHONE to "Your default phone app",
            Power.ASSISTANT to "Your assistant app",
            Power.CALL_SCREENING to "Your call screening app",
            Power.AUTOFILL to "Your autofill app",
            Power.LAUNCHER to "Your home screen app",
            Power.BROWSER to "Your default browser",
        )
    }
}

/** Null instead of an exception, but never for cancellation. */
internal inline fun <T> quietly(block: () -> T): T? = try {
    block()
} catch (e: kotlin.coroutines.cancellation.CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
