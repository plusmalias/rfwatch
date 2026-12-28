package com.rfwatch.core.cs

/** A known stalkerware / watchware family from the bundled indicator list. */
data class StalkerwareFamily(val name: String, val type: String, val aliases: String)

/**
 * Bundled indicators from AssoEchap/stalkerware-indicators (CC BY 4.0) — the list used by
 * Coalition Against Stalkerware members: package names and APK signing-certificate SHA-1s.
 */
object StalkerwareDb {
    // Map `+`: the right-hand map wins, so the curated family lists (packages.tsv / certificates.tsv)
    // are added last and their family names replace the generic sample / MVT labels.
    // Package names are matched exactly (Android package names are case-sensitive).
    private val packages by lazy {
        load("spyware_packages.tsv") { c -> c[0].trim().takeIf(::isPackageName)!! to StalkerwareFamily(c[1].trim(), c[2].trim(), "") } +
            load("packages.tsv") { c -> c[0].trim().takeIf(::isPackageName)!! to StalkerwareFamily(c[1].trim(), c[2].trim(), c.getOrElse(3) { "" }.trim()) }
    }
    private val certs by lazy {
        load("sample_certificates.tsv") { c -> hexKey(c[0], 40)!!.uppercase() to StalkerwareFamily(c[1].trim(), c[2].trim(), "") } +
            load("certificates.tsv") { c -> hexKey(c[0], 40)!!.uppercase() to StalkerwareFamily(c[1].trim(), c[2].trim(), "") }
    }
    private val apkHashes by lazy {
        load("apk_sha256.tsv") { c -> hexKey(c[0], 64)!! to StalkerwareFamily(c[1].trim(), c[2].trim(), c.getOrElse(3) { "" }.trim()) }
    }

    fun byPackage(pkg: String): StalkerwareFamily? = packages[pkg.trim()]
    /** Signing-certificate SHA-1, as hex in any case, with or without ':' separators. */
    fun byCertSha1(sha1Hex: String): StalkerwareFamily? = hexKey(sha1Hex, 40)?.let { certs[it.uppercase()] }
    /** Exact APK file match (stalkerware samples + mercenary-spyware samples from MVT indicators). */
    fun byApkSha256(sha256Hex: String): StalkerwareFamily? = hexKey(sha256Hex, 64)?.let { apkHashes[it] }

    /** Lower-case hex digest of exactly [len] digits with separators / whitespace removed, else null. */
    internal fun hexKey(raw: String, len: Int): String? {
        val h = raw.filter { it != ':' && it != '-' && it != ' ' && it != '\t' }.lowercase()
        return if (h.length == len && h.all { it in '0'..'9' || it in 'a'..'f' }) h else null
    }

    private val PACKAGE_RE = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private fun isPackageName(s: String) = PACKAGE_RE.matches(s)
    val familyCount: Int get() = (packages.values + certs.values + apkHashes.values).map { it.name }.toSet().size
    val packageCount: Int get() = packages.size
    val certificateCount: Int get() = certs.size
    val apkHashCount: Int get() = apkHashes.size

    private fun <V> load(file: String, parse: (List<String>) -> Pair<String, V>): Map<String, V> {
        val out = HashMap<String, V>()
        StalkerwareDb::class.java.getResourceAsStream("/stalkerware/$file")?.bufferedReader()?.useLines { lines ->
            lines.map { it.trimEnd('\r') }.filter { it.isNotBlank() && !it.trimStart().startsWith("#") }.forEach { line ->
                runCatching { parse(line.split('\t')) }.getOrNull()?.let { (k, v) -> out.putIfAbsent(k, v) }
            }
        }
        return out
    }
}

/** Neutral facts about one installed app, gathered by the Android layer. */
data class AppFacts(
    val packageName: String,
    val label: String,
    val certSha1: List<String> = emptyList(),
    /** SHA-256 of the installed base APK (null if not computed, e.g. system apps). */
    val apkSha256: String? = null,
    val isSystem: Boolean = false,
    val installer: String? = null,
    val hasLauncherIcon: Boolean = true,
    val accessibilityEnabled: Boolean = false,
    val deviceAdminActive: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val grantedPermissions: Set<String> = emptySet(),
    val firstInstallMs: Long = 0,
    val lastUpdateMs: Long = 0,
)

enum class AppRisk { CRITICAL, HIGH, MEDIUM, LOW }

data class AppAssessment(val facts: AppFacts, val score: Int, val risk: AppRisk, val family: StalkerwareFamily?, val reasons: List<String>)

/**
 * Scores installed apps for stalkerware. A package or signing certificate on the indicator list is
 * CRITICAL outright. Otherwise risk comes from the combination stalkerware needs to work — reading
 * the screen (Accessibility), resisting removal (device admin), reading notifications, hiding its
 * icon, being sideloaded, and holding SMS / call-log / microphone / location access — each point
 * explained. Legitimate apps (password managers, launchers) can score MEDIUM; judge the reasons.
 */
object StalkerwareScorer {

    private val SYSTEM_SOUNDING = Regex(
        "^(system|sys|android|google|update|service|sync|wi-?fi|settings|device|security|battery|framework|backup|cloud)" +
            "|(service|services|update|updater|sync|framework|manager|helper|core)$",
        RegexOption.IGNORE_CASE,
    )
    /** Android's published sample signing certificates (SHA-1). Anyone can sign with these. */
    private val PUBLIC_AOSP_KEYS = mapOf(
        "61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81" to "AOSP 'testkey'",
        "27196E386B875E76ADF700E7EA84E4C6EEE33DFA" to "AOSP 'platform' test key",
    )

    private fun aospKey(sha: String): String? = StalkerwareDb.hexKey(sha, 40)?.uppercase()?.let { PUBLIC_AOSP_KEYS[it] }

    private val STORES = setOf("com.android.vending", "com.amazon.venezia", "com.huawei.appmarket", "com.sec.android.app.samsungapps", "com.xiaomi.market", "org.fdroid.fdroid")

    private val PERMISSION_POINTS = listOf(
        "android.permission.READ_SMS" to (10 to "reads SMS messages"),
        "android.permission.RECEIVE_SMS" to (5 to "intercepts incoming SMS"),
        "android.permission.READ_CALL_LOG" to (10 to "reads the call log"),
        "android.permission.PROCESS_OUTGOING_CALLS" to (5 to "sees outgoing calls"),
        "android.permission.RECORD_AUDIO" to (5 to "can record audio"),
        "android.permission.CAMERA" to (3 to "can use the camera"),
        "android.permission.ACCESS_BACKGROUND_LOCATION" to (10 to "tracks location in the background"),
        "android.permission.READ_CONTACTS" to (3 to "reads contacts"),
        "android.permission.PACKAGE_USAGE_STATS" to (8 to "monitors which apps you use"),
        "android.permission.BIND_ACCESSIBILITY_SERVICE" to (0 to "declares an accessibility service"),
        "android.permission.SYSTEM_ALERT_WINDOW" to (3 to "can draw over other apps"),
        "android.permission.READ_PHONE_STATE" to (2 to "reads phone/SIM state"),
    )

    fun assess(f: AppFacts, nowMs: Long): AppAssessment {
        val reasons = ArrayList<String>()
        var score = 0
        fun add(p: Int, why: String) { score += p; reasons += "+$p $why" }

        val family = StalkerwareDb.byPackage(f.packageName)?.also {
            add(100, "package ${f.packageName} is a known ${it.type} app: ${it.name}" + if (it.aliases.isNotBlank()) " (also sold as ${it.aliases})" else "")
        } ?: f.apkSha256?.let { h -> StalkerwareDb.byApkSha256(h)?.also {
            add(100, "APK file SHA-256 $h exactly matches a known ${it.type} sample: ${it.name}" + if (it.aliases.isNotBlank()) " (indicator source: ${it.aliases})" else "")
        } } ?: f.certSha1.firstNotNullOfOrNull { sha ->
            val fam = StalkerwareDb.byCertSha1(sha) ?: return@firstNotNullOfOrNull null
            when {
                // Android's published sample keys: some stalkerware was signed with them, but so are
                // parts of many phone ROMs. A shared public key proves nothing about the app.
                aospKey(sha) != null -> {
                    reasons += "±0 signed with Android's public ${aospKey(sha)} ($sha) — also used by ${fam.name}, but anyone can sign with it, so this is not evidence"
                    null
                }
                // Preinstalled system-image components are judged on package / APK-hash matches only.
                f.isSystem -> {
                    reasons += "±0 preinstalled system app whose certificate also appears for ${fam.name} — not counted (system image)"
                    null
                }
                else -> fam.also { add(100, "signed with certificate $sha belonging to known ${it.type}: ${it.name}") }
            }
        }

        if (f.accessibilityEnabled) add(30, "Accessibility service is ON — it can read everything on screen and what you type")
        if (f.deviceAdminActive) add(25, "is an active device administrator — harder to uninstall, can lock/wipe the phone")
        if (f.notificationListenerEnabled) add(20, "reads all your notifications (messages, 2FA codes)")
        if (f.isSystem) {
            // System apps hold sensitive permissions by design; only user-granted powers above count.
            if (reasons.isEmpty()) reasons += "±0 preinstalled system app — normal system permissions are not counted"
        } else {
            if (!f.hasLauncherIcon) add(20, "has no app-drawer icon (hidden from you)")
            if (f.installer == null || f.installer !in STORES) {
                add(10, "installed outside an app store (installer: ${f.installer ?: "unknown / sideloaded"})")
            }
            if (SYSTEM_SOUNDING.containsMatchIn(f.label)) add(15, "name \"${f.label}\" imitates a system component")
            PERMISSION_POINTS.forEach { (perm, pr) -> if (perm in f.grantedPermissions && pr.first > 0) add(pr.first, pr.second) }
            if (f.firstInstallMs > 0 && nowMs - f.firstInstallMs < 30L * 24 * 3600_000) add(5, "installed in the last 30 days")
        }

        val risk = when {
            family != null -> AppRisk.CRITICAL
            score >= 70 -> AppRisk.HIGH
            score >= 40 -> AppRisk.MEDIUM
            else -> AppRisk.LOW
        }
        return AppAssessment(f, score, risk, family, reasons)
    }
}
