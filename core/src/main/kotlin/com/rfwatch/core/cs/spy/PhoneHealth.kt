package com.rfwatch.core.cs.spy

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** SAME and CHANGED are since the last scan. CHANGED also covers every fingerprint and face being removed. */
enum class BiometricState { NONE_SET_UP, SAME, CHANGED }

/** [mode] is Android's own word: "off", "opportunistic", "hostname", or null when never chosen. */
data class PrivateDns(val mode: String?, val host: String?)

data class Keyboards(val current: String?, val enabled: Set<String>)

/** [names]: one per SIM in slot order, carrier names only. [changed] null: nothing to compare with. [ready]: see [SimChange]. */
data class Sims(val names: List<String>, val changed: Boolean?, val ready: Boolean = true)

/** [extraProfiles]: work profiles, cloned apps and the like that Android lets us see. */
data class Spaces(val extraProfiles: Int, val extraUsersPossible: Boolean, val isMainUser: Boolean)

/** Raw answers about the phone itself. What each app may do comes with the apps. */
data class PhoneReadings(
    val sdk: Int,
    val nowMs: Long,
    val screenLock: Reading<Boolean> = NOT_READ,
    val biometrics: Reading<BiometricState> = NOT_READ,
    /** True only when Android reports that all calls are being sent on. */
    val forwarding: Reading<Boolean> = NOT_READ,
    val developerOptions: Reading<String?> = NOT_READ,
    val usbDebugging: Reading<String?> = NOT_READ,
    val wifiDebugging: Reading<String?> = NOT_READ,
    val boot: Reading<BootReport> = NOT_READ,
    /** Names of certificates someone added. */
    val userCerts: Reading<List<String>> = NOT_READ,
    val playProtect: Reading<String?> = NOT_READ,
    val restrictions: Reading<Set<String>> = NOT_READ,
    val privateDns: Reading<PrivateDns> = NOT_READ,
    val proxy: Reading<String?> = NOT_READ,
    val keyboards: Reading<Keyboards> = NOT_READ,
    val securityPatch: Reading<String> = NOT_READ,
    val playSystem: Reading<String> = NOT_READ,
    val sims: Reading<Sims> = NOT_READ,
    val spaces: Reading<Spaces> = NOT_READ,
    /** Set up by a workplace that owns the phone, with a separate work profile. Android 11 and newer can say. */
    val companyOwned: Reading<Boolean> = NOT_READ,
    /** False when the owner turned remembering off, so nothing can be compared or promised. */
    val remembers: Boolean = true,
) {
    private companion object { val NOT_READ = Reading.NotRead(WhyNot.FAILED) }
}

/**
 * Turns raw readings into checks a person can act on.
 *
 * GOOD needs an answer that can be trusted on this Android version. LOOK is often innocent, so it always ends with a
 * question the owner can answer. RISK is only for a value that leaves the phone open by itself. [HealthCheck.found]
 * never holds an age or a date of checking: the change tracker compares it between scans.
 */
object PhoneHealth {

    /** Android 17 tells every app that developer options and debugging are off, whatever the truth. */
    const val HIDES_DEBUGGING_FROM = 37

    private const val PATCH_OLD_DAYS = 183L
    private const val PLAY_SYSTEM_OLD_DAYS = 365L

    /** [Reading.NotRead.detail] when there is no SIM to ask about. */
    const val NO_SIM = "no SIM"

    /**
     * What to call a web proxy, or null for none. [script]: address of a script that picks the proxy; Android then runs it
     * on the phone at a port that changes with every restart, so the port isn't worth telling. Only the script's host is
     * named, because the rest of an address can hold a password.
     */
    fun proxyName(host: String?, port: String?, script: String?): String? = when {
        !script.isNullOrBlank() -> quietly { java.net.URI(script.trim()).host }?.let { "a script at $it" } ?: "a script"
        host.isNullOrBlank() -> null
        host.trim().lowercase() in THIS_PHONE -> "an app on this phone"
        else -> host.trim() + port?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.let { ":$it" }.orEmpty()
    }

    private val THIS_PHONE = setOf("localhost", "127.0.0.1", "::1", "[::1]")

    /** From "CN=name,O=maker". Whoever made the certificate chose the words, so they are cut short and made plain. */
    fun certName(subject: String): String {
        val value = CERT_NAME.find(subject.take(1000))?.groupValues?.get(1).orEmpty().replace("\\", "")
        val plain = value.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim()
        return if (plain.length > 60) plain.take(60) + "..." else plain.ifEmpty { "no name" }
    }

    private val CERT_NAME = Regex("""(?:^|,)(?:CN|O)=((?:\\.|[^,\\])+)""")

    /** Best first. Always one entry per check, whatever failed. */
    fun checks(r: PhoneReadings, apps: List<AppProfile>): List<HealthCheck> = CHECKS.map { (id, title, build) ->
        val check = quietly { build(Row(id, title), r, apps) } ?: Row(id, title).couldNot(WhyNot.FAILED, "Couldn't read this", "Something went wrong reading it. Try the scan again.")
        check.copy(opens = HealthIntents.intents(check).firstOrNull()?.let { it.component ?: it.action })
    }

    private class Row(val id: String, val title: String) {
        fun good(found: String, meaning: String, packages: List<String> = emptyList()) = HealthCheck(id, title, HealthState.GOOD, found, meaning, packages = packages)
        fun look(found: String, meaning: String, packages: List<String> = emptyList()) = HealthCheck(id, title, HealthState.LOOK, found, meaning, packages = packages)
        fun risk(found: String, meaning: String) = HealthCheck(id, title, HealthState.RISK, found, meaning)
        fun couldNot(why: WhyNot, found: String, meaning: String) = HealthCheck(id, title, HealthState.COULD_NOT_CHECK, found, meaning, why)
        /** [byHand]: where the owner can see it for themselves. */
        fun couldNot(n: Reading.NotRead, byHand: String) = couldNot(n.why, reason(n.why), byHand)
    }

    private fun reason(why: WhyNot) = when (why) {
        WhyNot.ANDROID_HIDES_IT -> "Android hides this from apps"
        WhyNot.ANDROID_TOO_OLD -> "This version of Android can't tell us"
        WhyNot.NEEDS_PERMISSION -> "Needs the phone permission"
        WhyNot.NOT_ON_THIS_PHONE -> "Not on this phone"
        WhyNot.FIRST_SCAN -> "First scan, nothing to compare with"
        WhyNot.TIMED_OUT -> "The phone took too long to answer"
        WhyNot.BLUETOOTH_OFF -> "Bluetooth is off, so Android gives no answer"
        WhyNot.FORMAT_NOT_RECOGNISED -> "The answer was in a form we don't know"
        else -> "Couldn't read this"
    }

    private data class Check(val id: String, val title: String, val build: Row.(PhoneReadings, List<AppProfile>) -> HealthCheck)

    private val CHECKS: List<Check> = listOf(
        app("accessibility", "Accessibility access", Power.ACCESSIBILITY, "Settings, Accessibility",
            "An app with this can often read what's on your screen, and some can see what you type or tap for you. It's what spyware asks for most. Did you turn it on?"),
        app("notifications", "Apps that read your notifications", Power.NOTIFICATIONS, "Settings, Notifications, then the access list",
            "It can see messages and login codes as they arrive. Smartwatch apps need this too. Did you turn it on?"),
        app("usage_access", "Apps that see which apps you use", Power.USAGE_ACCESS, "Settings, Apps, Special app access",
            "It can tell which apps you open, and when. Did you turn it on?"),
        app("screen_capture", "Apps that can record your screen without asking", Power.SILENT_SCREEN_CAPTURE, "Settings, Apps",
            "Android normally asks every time. Skipping that question usually takes a computer. Did you set this up?"),
        app("device_admin", "Apps that are hard to remove", Power.DEVICE_ADMIN, "Settings, Security, Device admin apps",
            "A device admin app can lock or erase the phone, and has to be switched off before it can be removed. Did you allow it?"),
        Check("managed", "Someone else manages this phone") { r, apps -> managed(r, apps) },
        Check("screen_lock", "Screen lock") { r, _ -> when (val s = r.screenLock) {
            is Reading.Read -> if (s.value) good("On", "The phone needs a PIN, pattern or password. If someone else knows it, change it.")
                else risk("Off", "Anyone who picks up the phone can open it and install things.")
            is Reading.NotRead -> couldNot(s, "Look in Settings, Security.")
        } },
        Check("new_biometric", "New fingerprint or face") { r, _ -> biometric(r) },
        Check("call_forwarding", "Call forwarding") { r, _ -> forwarding(r.forwarding) },
        Check("debugging", "Control from a computer") { r, _ -> debugging(r) },
        Check("system", "The phone's own system") { r, _ -> system(r.boot) },
        Check("ca_certificates", "Added security certificates") { r, _ -> when (val c = r.userCerts) {
            is Reading.Read -> if (c.value.isEmpty()) good("None", "Only the certificates that came with Android are trusted.")
                else look("${c.value.size} added: ${short(c.value)}", "Whoever added this may be able to read some of your internet traffic. Workplaces and some ad blockers add one. Did you add it?")
            is Reading.NotRead -> couldNot(c, "Look in Settings under Security, Encryption and credentials, Trusted credentials, User.")
        } },
        Check("play_protect", "Google Play Protect") { r, _ -> playProtect(r.playProtect) },
        Check("outside_store", "Apps from outside a store") { _, apps -> outsideStore(apps) },
        app("install_apps", "Apps that can install other apps", Power.INSTALL_APPS, "Settings, Apps, Special app access, Install unknown apps",
            "It can offer you apps that don't come from a store. Did you turn it on?", quiet = true),
        app("overlay", "Apps that draw over others", Power.OVERLAY, "Settings, Apps, Special app access, Display over other apps",
            "It can cover the screen or hide what you're tapping. Chat bubbles use this too. Did you turn it on?", quiet = true),
        Check("restrictions", "Rules set on this phone") { r, _ -> restrictions(r.restrictions) },
        app("vpn", "VPN apps", Power.VPN, "Settings, Network and internet, VPN",
            "Your internet traffic can pass through this app. Did you set it up?"),
        Check("private_dns", "Private DNS") { r, _ -> dns(r) },
        Check("proxy", "Web proxy") { r, _ -> when (val p = r.proxy) {
            is Reading.Read -> if (p.value.isNullOrBlank()) good("None", "Web traffic isn't being sent through another computer by a phone setting.")
                else look("Set to ${p.value}", "Your web traffic goes through it first, so whoever runs it may see which sites you visit. Did you set this up?")
            is Reading.NotRead -> couldNot(p, "Look in Settings under your Wi-Fi network, Advanced options.")
        } },
        Check("keyboard", "Your keyboard") { r, apps -> keyboard(r.keyboards, apps) },
        Check("default_apps", "Your default apps") { r, apps -> defaults(r, apps) },
        app("all_files", "Apps with access to all files", Power.ALL_FILES, "Settings, Apps, Special app access, All files access",
            "It can read your photos, downloads and documents. File managers need this. Did you turn it on?", quiet = true),
        Check("security_update", "Security update") { r, _ -> age(r.securityPatch, r.nowMs, PATCH_OLD_DAYS, "six months",
            "Known holes in Android are fixed up to this date.", "Look in Settings, About phone, Android version.") },
        Check("play_system_update", "Google Play system update") { r, _ -> age(r.playSystem, r.nowMs, PLAY_SYSTEM_OLD_DAYS, "a year",
            "Parts of Android that Google updates separately are fixed up to this date.", "Look in Settings, About phone, Android version.") },
        app("always_run", "Apps allowed to always run", Power.BATTERY_EXEMPT, "Settings, Battery, or the app's own page",
            "It keeps working while the phone sleeps. Did you allow it?", quiet = true),
        app("mock_location", "Apps that can fake your location", Power.MOCK_LOCATION, "Settings, System, Developer options",
            "It can tell other apps you're somewhere else. This is normally used by app makers. Did you set it up?"),
        Check("sim", "SIM cards") { r, _ -> sims(r) },
        Check("other_profile", "Work profile or cloned apps") { r, _ -> when (val s = r.spaces) {
            is Reading.Read -> if (s.value.extraProfiles == 0) good("None found", "Android didn't show us a second set of apps for this user. A Private Space wouldn't show here.")
                else look("There's a second set of apps on this phone", "This can be a work profile, cloned apps or a locked folder. Its apps were not checked. Did you set it up?")
            is Reading.NotRead -> couldNot(s, "Look in Settings, Passwords and accounts, for a Work tab.")
        } },
        Check("other_users", "Private Space and other users") { r, _ -> otherUsers(r) },
    )

    /** Every id [checks] can return, in order. */
    val IDS: List<String> get() = CHECKS.map { it.id }

    // ---- Checks about apps --------------------------------------------------------------------

    /**
     * [quiet]: powers that plenty of ordinary apps hold. Asking about every one would teach people to ignore the
     * list, so only an app that also came from outside a store or has no icon is worth a look.
     */
    private fun app(id: String, title: String, power: Power, where: String, meaning: String, quiet: Boolean = false) =
        Check(id, title) { r, apps ->
            if (apps.isEmpty()) return@Check couldNot(WhyNot.FAILED, "Couldn't read the app list", "Look in $where.")
            val on = apps.filter { it.has(power) }
            val added = on.filter { !it.isSystem }
            val unread = apps.count { unread(it, power) }
            val suffix = if (unread > 0) ". ${countOf(unread)} couldn't be read" else ""
            val toAsk = if (quiet) added.filter(::unusual) else added
            when {
                toAsk.isNotEmpty() -> look(countOf(toAsk.size) + suffix, meaning, toAsk.map { it.packageName }.sorted())
                unread > 0 -> {
                    val tooOld = r.sdk < PowerRules.APP_OPS_READABLE_FROM && PowerRules.OP_POWERS.any { it.power == power }
                    if (tooOld) couldNot(WhyNot.ANDROID_TOO_OLD, reason(WhyNot.ANDROID_TOO_OLD), "Android 11 and newer can. Look in $where.")
                    else couldNot(WhyNot.FAILED, "${countOf(unread)} couldn't be read", (if (on.isEmpty()) "None of the others has this." else "Nothing stood out in the others that have this.") + " Look in $where.")
                }
                added.isNotEmpty() -> good("${countOf(added.size)}, all with an icon and from a store", meaning.substringBeforeLast(". ") + ".", added.map { it.packageName }.sorted())
                on.isNotEmpty() -> good("Only apps that came with the phone", "No app that was added later has this.")
                else -> good("None", "No app has this.")
            }
        }

    private fun unread(a: AppProfile, p: Power) = (a.powers[p] ?: PowerState.UNKNOWN) == PowerState.UNKNOWN

    private fun countOf(n: Int) = if (n == 1) "1 app" else "$n apps"

    private fun unusual(a: AppProfile) = a.icon != IconState.VISIBLE || cameFromOutside(a) || a.install.source == InstallSource.UNKNOWN

    private fun cameFromOutside(a: AppProfile) = a.install.source == InstallSource.FILE || a.install.source == InstallSource.COMPUTER

    private fun Row.managed(r: PhoneReadings, apps: List<AppProfile>): HealthCheck {
        val where = "Look in Settings, Security, for a line saying the phone is managed."
        if (apps.isEmpty()) return couldNot(WhyNot.FAILED, "Couldn't read the app list", where)
        val whole = apps.filter { it.has(Power.DEVICE_OWNER) }
        val profile = apps.filter { it.has(Power.PROFILE_OWNER) }
        return when {
            whole.isNotEmpty() -> look("An app manages the whole phone", "It can set rules, install apps and erase the phone. That's normal on a phone from work or school. Is this one?", whole.map { it.packageName })
            profile.isNotEmpty() -> look("An app manages this profile", "It can set rules and install apps here. That's normal in a work profile, or on a child's phone. Did you agree to it?", profile.map { it.packageName })
            r.companyOwned.valueOrNull() == true -> look("It's set up as a work phone", "It has a separate work profile, and the workplace that owns the phone can set some rules for all of it. Is this one from work?")
            r.companyOwned.let { it is Reading.NotRead && it.why != WhyNot.ANDROID_TOO_OLD } -> couldNot(WhyNot.FAILED, "Couldn't read this", where)
            apps.any { unread(it, Power.DEVICE_OWNER) || unread(it, Power.PROFILE_OWNER) } -> couldNot(WhyNot.FAILED, "Couldn't read this for every app", where)
            else -> good("No one", "No app has been put in charge of this phone.")
        }
    }

    private fun Row.outsideStore(apps: List<AppProfile>): HealthCheck {
        if (apps.isEmpty()) return couldNot(WhyNot.FAILED, "Couldn't read the app list", "Look in Settings, Apps. Each app's page says where it came from.")
        val added = apps.filter { !it.isSystem }
        val outside = added.filter(::cameFromOutside)
        val unsure = added.count { it.install.source == InstallSource.UNKNOWN }
        return when {
            outside.isNotEmpty() -> look(countOf(outside.size), "Installed from a file or a computer, so no store looked at it first. Spyware is usually put on this way. Did you install it?", outside.map { it.packageName }.sorted())
            unsure > 0 -> couldNot(WhyNot.ANDROID_HIDES_IT, "Android doesn't say where ${countOf(unsure)} came from", "The rest came from a store or with the phone.")
            else -> good("None", "Every app came from a store or with the phone.")
        }
    }

    private fun Row.keyboard(k: Reading<Keyboards>, apps: List<AppProfile>): HealthCheck = when (k) {
        is Reading.NotRead -> couldNot(k, "Look in Settings, System, Keyboard.")
        is Reading.Read -> {
            val known = apps.associateBy { it.packageName }
            val all = (listOfNotNull(k.value.current) + k.value.enabled.sorted()).distinct()
            val added = all.filter { known[it]?.isSystem != true }
            val current = k.value.current?.let { known[it]?.label ?: it }
            when {
                current == null -> couldNot(WhyNot.FAILED, "Couldn't tell which keyboard you use", "Look in Settings, System, Keyboard.")
                added.isEmpty() -> good(current, "It came with the phone, and no other keyboard was added.")
                else -> look(
                    if (k.value.current in added) current else "$current, and ${added.size} added",
                    "A keyboard sees everything you type, including passwords. Did you install it?", added,
                )
            }
        }
    }

    private val DEFAULTS = listOf(
        Power.DEFAULT_SMS to "Messages", Power.DEFAULT_PHONE to "Phone", Power.LAUNCHER to "Home screen",
        Power.BROWSER to "Browser", Power.ASSISTANT to "Assistant", Power.AUTOFILL to "Passwords and autofill",
    )

    private fun Row.defaults(r: PhoneReadings, apps: List<AppProfile>): HealthCheck {
        val held = DEFAULTS.mapNotNull { (p, name) -> apps.firstOrNull { it.has(p) }?.let { name to it } }
        if (held.isEmpty()) return couldNot(WhyNot.FAILED, "Couldn't read your default apps", "Look in Settings, Apps, Default apps.")
        val found = held.joinToString(", ") { (name, a) -> "$name: ${a.label}" }
        val packages = held.map { it.second.packageName }.distinct()
        val odd = held.map { it.second }.filter { !it.isSystem && unusual(it) }
        val missed = DEFAULTS.filter { (p, _) -> apps.none { it.has(p) } && apps.any { unread(it, p) } }.map { it.second }
        val note = (if (missed.isEmpty()) "" else "We couldn't read this one: ${missed.joinToString(", ")}. ") + "Android doesn't tell us which app screens your calls."
        val promise = if (r.remembers) "We'll tell you if one changes. " else ""
        return if (odd.isEmpty() && missed.any { it == "Messages" || it == "Phone" }) couldNot(WhyNot.FAILED, "Couldn't read: ${missed.joinToString(", ")}", "Look in Settings, Apps, Default apps. The ones we could read: $found.")
        else if (odd.isEmpty()) good(found, "These see your messages, calls or browsing. $promise$note", packages)
        else look(found, "One of these came from outside a store or has no icon, and it sees your messages, calls or browsing. $note Did you choose it?", odd.map { it.packageName }.distinct())
    }

    // ---- Checks about the phone ---------------------------------------------------------------

    private fun Row.biometric(r: PhoneReadings): HealthCheck {
        val b = r.biometrics
        val limit = "We can't see whose it is, or anything added before the first scan."
        return when (b) {
            is Reading.NotRead -> if (!r.remembers) couldNot(b.why, REMEMBER_OFF, "With it on, we can tell you if a fingerprint or face is added later. For now, look in Settings, Security.")
                else if (b.why == WhyNot.FIRST_SCAN) couldNot(b, "From the next scan on, we can tell you if a fingerprint or face was added. Until then, look in Settings, Security.")
                else couldNot(b, "Look in Settings, Security, for fingerprints or faces you don't know.")
            is Reading.Read -> when (b.value) {
                BiometricState.CHANGED -> look("Changed since an earlier scan", "A fingerprint or face was added, or they were all removed. Someone who knows your PIN can add their own. $limit Was it you?")
                BiometricState.SAME -> good("Nothing new since the last scan", limit)
                BiometricState.NONE_SET_UP -> good("None set up", "No one can open this phone with a fingerprint or face that Android rates as strong. Some phones have a simpler face unlock we can't see.")
            }
        }
    }

    private fun Row.forwarding(f: Reading<Boolean>): HealthCheck {
        val dial = "To check, open the phone app, type *#21# and press call. Then do the same with *#62#, which shows where calls go when your phone is off. " +
            "*#62# often shows your voicemail number, and that's normal. Some carriers use other codes."
        return when (f) {
            is Reading.Read -> if (f.value) look("Your calls are being sent to another number", "Someone else may be getting them. $dial Did you set this up?")
                // The phone only knows what was set on it: forwarding set up with the carrier can be missed.
                else couldNot(WhyNot.ANDROID_HIDES_IT, "No sign of it, but the phone doesn't always know", dial)
            is Reading.NotRead -> when {
                f.why == WhyNot.NOT_ON_THIS_PHONE -> couldNot(f.why, "This device doesn't make calls", "There's nothing to check.")
                f.detail == NO_SIM -> couldNot(f.why, "No SIM ready", "This can only be checked with a working SIM in the phone. $dial")
                else -> couldNot(f, dial)
            }
        }
    }

    private fun Row.debugging(r: PhoneReadings): HealthCheck {
        val on = listOf("USB debugging" to r.usbDebugging, "Wireless debugging" to r.wifiDebugging, "Developer options" to r.developerOptions)
            .filter { (_, v) -> v.valueOrNull() == "1" }.map { it.first }
        val where = "Look in Settings, System, Developer options, for USB debugging and Wireless debugging. If Developer options isn't there, they're off."
        val failed = listOf(r.usbDebugging, r.wifiDebugging, r.developerOptions).filterIsInstance<Reading.NotRead>().firstOrNull()
        return when {
            on == listOf("Developer options") && failed != null -> look("Developer options are on", "They're off on a new phone, and they come before a computer can be connected. We couldn't read whether one can be. $where Did you turn them on?")
            on == listOf("Developer options") -> look("Developer options are on", "They're off on a new phone. By themselves they don't let anyone in, but they come before a computer can be connected. Did you turn them on?")
            on.isNotEmpty() -> look("On: ${on.joinToString(", ")}", "A computer you've said yes to can install apps and copy data from this phone. Did you turn this on?")
            // "0" on Android 17 is what every app is told, so it says nothing.
            r.sdk >= HIDES_DEBUGGING_FROM -> couldNot(WhyNot.ANDROID_HIDES_IT, reason(WhyNot.ANDROID_HIDES_IT), "From Android 17, every app is told this is off, even when it's on. $where")
            failed != null -> couldNot(failed, where)
            else -> good("Off", "A computer can't control this phone through a cable or Wi-Fi.")
        }
    }

    private fun Row.system(b: Reading<BootReport>): HealthCheck {
        val hint = "This is a strong hint, not proof: a system that was replaced on purpose could lie."
        return when (b) {
            is Reading.NotRead -> couldNot(b.why, if (b.why == WhyNot.NOT_ON_THIS_PHONE) "This phone's security chip can't tell us" else reason(b.why),
                "If the phone shows a warning about an unlocked bootloader or a different operating system when it starts, someone has changed it.")
            is Reading.Read -> {
                val known = KnownSystems.name(b.value.bootKey)
                when {
                    b.value.state == BootState.FAILED -> risk("The start-up check failed", "The system on this phone isn't the one that should be there. It may be damaged, or someone may have changed it.")
                    b.value.state == BootState.UNVERIFIED || !b.value.locked -> look("The bootloader is unlocked", "Someone could replace the phone's system without the phone noticing. People do this to install a different Android. Did you?")
                    b.value.state == BootState.VERIFIED -> good("Original and locked", "The security chip says the phone started with its maker's own system. $hint")
                    known != null -> good("$known, locked", "The security chip says the phone started with $known, unchanged. $hint")
                    else -> look("A different system, locked", "The phone runs a system that isn't its maker's, and we don't know this one. Did you install it?")
                }
            }
        }
    }

    private fun Row.playProtect(p: Reading<String?>): HealthCheck {
        val where = "Open Play Store, tap your picture, then Play Protect."
        return when (p) {
            is Reading.NotRead -> if (p.why == WhyNot.NOT_ON_THIS_PHONE) couldNot(p.why, "This phone doesn't have Google Play", "Play Protect comes with Google Play, so there's nothing to check.") else couldNot(p, where)
            is Reading.Read -> when (p.value) {
                "1" -> good("On", "Google's own check looks at your apps. To see its last result: $where")
                "0", "-1" -> look("Off", "Google's own check isn't looking at your apps. Instructions for installing spyware usually say to turn it off. Did you turn it off?")
                else -> couldNot(WhyNot.ANDROID_HIDES_IT, "The phone doesn't say", where)
            }
        }
    }

    /** What a rule stops the owner from doing. Only rules that could keep someone stuck. */
    private val STUCK = linkedMapOf(
        "no_uninstall_apps" to "removing apps", "no_control_apps" to "changing or stopping apps", "no_factory_reset" to "erasing the phone",
        "no_safe_boot" to "starting in safe mode", "no_config_vpn" to "changing the VPN", "disallow_config_private_dns" to "changing private DNS",
        "no_config_credentials" to "changing certificates", "no_config_location" to "changing location settings",
    )

    private fun Row.restrictions(r: Reading<Set<String>>): HealthCheck = when (r) {
        is Reading.NotRead -> couldNot(r, "If a setting is greyed out and says it's blocked by an admin, someone set a rule.")
        is Reading.Read -> {
            val stuck = STUCK.filterKeys { it in r.value }.values.toList()
            when {
                stuck.isNotEmpty() -> look("Blocked: ${stuck.joinToString(", ")}", "A work, school or parental control app usually sets these. Did you agree to it?")
                "no_install_unknown_sources" in r.value || "no_install_unknown_sources_globally" in r.value ->
                    good("Installing from outside a store is blocked", "No rule stops you removing apps or changing settings.")
                else -> good("None", "No rule stops you removing apps, changing settings or erasing the phone.")
            }
        }
    }

    private fun Row.dns(r: PhoneReadings): HealthCheck = when (val d = r.privateDns) {
        is Reading.NotRead -> couldNot(d, "Look in Settings, Network and internet, Private DNS.")
        is Reading.Read -> when (d.value.mode) {
            "hostname" -> look("Set to ${d.value.host?.takeIf { it.isNotBlank() } ?: "a server we couldn't read"}", "Whoever runs this server can see the names of the sites you visit. Some ad blockers use one. Did you set it?")
            "off" -> good("Off", "The phone uses whatever your network gives it, which is normal.")
            null, "opportunistic" -> good("Automatic", "This is how Android comes.")
            else -> couldNot(WhyNot.FORMAT_NOT_RECOGNISED, reason(WhyNot.FORMAT_NOT_RECOGNISED), "Look in Settings, Network and internet, Private DNS.")
        }
    }

    private fun Row.age(d: Reading<String>, nowMs: Long, oldDays: Long, oldWords: String, meaning: String, where: String): HealthCheck = when (d) {
        is Reading.NotRead -> couldNot(d, where)
        is Reading.Read -> {
            val date = parseDate(d.value)
            val today = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
            when {
                date == null -> couldNot(WhyNot.FORMAT_NOT_RECOGNISED, reason(WhyNot.FORMAT_NOT_RECOGNISED), where)
                ChronoUnit.DAYS.between(date, today) > oldDays -> look(DAY.format(date), "That's more than $oldWords old. $meaning Newer holes are still open. Is there an update waiting?")
                else -> good(DAY.format(date), meaning)
            }
        }
    }

    private val DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)

    /** "2026-11-05", or "2026-11" as some modules write it. Phone makers may add text after the date. */
    internal fun parseDate(s: String): LocalDate? {
        val m = Regex("""^(\d{4}-\d{2})(-\d{2})?(?!-?\d)""").find(s.trim()) ?: return null
        return quietly { if (m.groupValues[2].isEmpty()) YearMonth.parse(m.groupValues[1]).atDay(1) else LocalDate.parse(m.value) }
    }

    private fun Row.sims(r: PhoneReadings): HealthCheck {
        val s = r.sims
        val where = "Look in Settings, Network and internet, SIMs."
        return when (s) {
            is Reading.NotRead -> if (s.why == WhyNot.NOT_ON_THIS_PHONE) couldNot(s.why, "This device has no SIM slot", "There's nothing to check.") else couldNot(s, where)
            is Reading.Read -> if (!s.value.ready) couldNot(WhyNot.FAILED, "Not ready yet", "In flight mode, or just after a restart, the phone doesn't list every SIM. Scan again later. $where")
            else {
                val names = s.value.names
                val found = if (names.isEmpty()) "No SIM in use" else names.withIndex().joinToString(", ") { (i, n) -> if (names.size == 1) n else "SIM ${i + 1}: $n" }
                // The words have to differ from last time's, or a swap within one carrier looks like no change.
                if (s.value.changed == true) look("$found, changed since an earlier scan", "A SIM or eSIM was added, removed or swapped since an earlier scan. If your phone suddenly loses signal, call your carrier: someone may have moved your number. Was it you?")
                else good(found, if (!r.remembers) "$REMEMBER_OFF, so we can't tell you if it's swapped." else if (s.value.changed == null) "From the next scan on, we'll tell you if it's swapped." else "The same as last time.")
            }
        }
    }

    private fun Row.otherUsers(r: PhoneReadings): HealthCheck {
        val s = r.spaces.valueOrNull() ?: return couldNot(r.spaces as? Reading.NotRead ?: Reading.NotRead(WhyNot.FAILED), "Look in Settings, System, Users.")
        val where = "Look in Settings under System, Users" + if (r.sdk >= PRIVATE_SPACE_FROM) ", and under Security and privacy, Private Space." else "."
        return when {
            !s.isMainUser -> couldNot(WhyNot.ANDROID_HIDES_IT, "You're using this phone as an extra user", "Only this user's apps were checked. The main user has their own apps, and more control. $where")
            !s.extraUsersPossible && r.sdk < PRIVATE_SPACE_FROM -> good("Not possible on this phone", "This phone is set up for one user only.")
            else -> couldNot(WhyNot.ANDROID_HIDES_IT, reason(WhyNot.ANDROID_HIDES_IT), "Any apps in there were not checked. $where")
        }
    }

    private const val PRIVATE_SPACE_FROM = 35

    /** The switch's own name on the "What changed" page. */
    private const val REMEMBER_OFF = "Remember scans is off"

    /** In a fixed order: Android's own can differ from one time to the next. */
    private fun short(all: List<String>) = all.sortedWith(String.CASE_INSENSITIVE_ORDER.then(naturalOrder())).let { names -> names.take(3).joinToString(", ") + if (names.size > 3) " and ${names.size - 3} more" else "" }
}
