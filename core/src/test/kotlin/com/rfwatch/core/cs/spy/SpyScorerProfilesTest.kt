package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the scorer over labelled app set-ups taken from public manifests and published reports, as if none of them were
 * on any list. Weights may only be tuned on the `design` rows. The `holdout` rows are for measuring: their results are
 * printed as totals and asserted loosely, so nobody is tempted to fit the scorer to them.
 */
class SpyScorerProfilesTest {

    private val now = 1_800_000_000_000L

    private class Row(val id: String, val truth: String, val split: String, val app: AppProfile, val identity: AppIdentity)

    private val rows: List<Row> by lazy {
        val lines = checkNotNull(javaClass.getResourceAsStream("/spyware/app_profiles.tsv")).bufferedReader().readLines().filterNot { it.startsWith("#") }
        val cols = lines.first().split('\t')
        lines.drop(1).map { l -> toRow(cols.zip(l.split('\t')).toMap()) }
    }

    private fun toRow(r: Map<String, String>): Row {
        fun set(k: String) = r.getValue(k).split(' ').filter { it.isNotEmpty() }.toSet()
        val pkg = r.getValue("package"); val on = set("powers"); val offers = set("declares"); val roles = set("roles"); val scope = set("a11y_scope")
        val source = r.getValue("source"); val cert = r.getValue("cert"); val system = r["system"] == "1"
        val powers = buildMap {
            POWERS.forEach { (word, p) -> put(p, if (word in on) PowerState.ON else if (word in offers) PowerState.AVAILABLE else PowerState.OFF) }
            ROLES.forEach { (word, p) -> put(p, if (word in roles) PowerState.ON else PowerState.OFF) }
        }
        val asked = (set("perms") + set("refused")).map { "android.permission.$it" }.toSet() +
            if ("companion" in roles) setOf("android.permission.REQUEST_COMPANION_RUN_IN_BACKGROUND") else emptySet()
        val app = AppProfile(
            packageName = pkg, label = r.getValue("label"), isSystem = system, signedByPlatform = system && cert == "maker",
            icon = when (r["icon"]) { "removed" -> IconState.SWITCHED_OFF; "never", "tv_only" -> IconState.NONE; else -> IconState.VISIBLE },
            install = InstallInfo(
                source = when (source.substringBefore(':')) {
                    "play" -> InstallSource.PLAY; "open_store" -> InstallSource.OTHER_STORE; "computer" -> InstallSource.COMPUTER
                    "system" -> InstallSource.BUILT_IN; "installer_file", "self", "other_app" -> InstallSource.FILE; else -> InstallSource.UNKNOWN
                },
                installer = when (source.substringBefore(':')) {
                    "play" -> "com.android.vending"; "installer_file" -> "com.google.android.packageinstaller"; "self" -> pkg
                    "other_app" -> source.substringAfter(':'); "restore" -> "com.sec.android.easyMover"; else -> null
                },
                firstInstallMs = now - r.getValue("days").toLong() * 24 * 3600_000,
            ),
            certSha1 = if (cert == "testkey") listOf("61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81") else emptyList(),
            hashes = Reading.Read(ApkHashes("", "", "")),
            requested = asked, granted = set("perms").map { "android.permission.$it" }.toSet(),
            powers = powers,
            accessibility = buildSet {
                if ("screen" in scope || "typing" in scope) add(AccessibilityAbility.READS_SCREEN)
                if ("typing" in scope) add(AccessibilityAbility.SEES_KEYS)
                if ("gestures" in scope) add(AccessibilityAbility.TAPS_FOR_YOU)
            },
            selfStart = SelfStart(atBoot = "boot" in set("starts"), serviceTypes = set("fgs")),
        )
        val check = when (cert) { "verified", "maker" -> CertCheck.MATCHES; "mismatch" -> CertCheck.DIFFERENT; else -> CertCheck.NO_RECORD }
        return Row(r.getValue("id"), r.getValue("truth"), r.getValue("split"), app, AppIdentity(cert = check, imitates = imitates(app.label, r.getValue("launcher_label"), pkg, check)))
    }

    /** Stand-in for AppIdentityDb's copycat check, so this test doesn't depend on that list. */
    private fun imitates(label: String, onIcon: String, pkg: String, cert: CertCheck): String? {
        if (cert == CertCheck.MATCHES) return null
        val names = listOf(label, onIcon).filter { it.isNotBlank() }
        fun words(s: String) = s.filter { Character.getType(it) != Character.FORMAT.toInt() }.replace(Regex("(?i)wi-?fi"), "wifi")
            .replace(Regex("(?<=[a-z])(?=[A-Z][a-z])"), " ").lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val part = names.firstOrNull { n -> words(n).let { w -> w.isNotEmpty() && w.all { it in SYSTEM_WORDS } && !(w.size == 1 && w[0] in ORDINARY_NAMES && onIcon.isBlank()) } }
        return when {
            part != null -> "It calls itself \"$part\", like a part of Android"
            VENDOR_NAMESPACES.any { pkg.startsWith(it) } -> "Its package name copies the ones Android uses"
            names.any { it.lowercase() in FAMOUS } -> "It has the name of a well-known app"
            names.size == 2 && names[0] != names[1] -> "Its icon says \"$onIcon\", but its real name is \"$label\""
            else -> null
        }
    }

    private val judged by lazy {
        val reports = SpyScorer.withInstallers(rows.map { AppReport(it.app, it.identity, emptyList(), SpyScorer.assess(it.app, emptyList(), it.identity, now)) })
        rows.zip(reports) { row, rep -> row to rep.verdict }
    }
    private fun judged(split: String) = judged.filter { it.first.split == split }
    private fun flagged(v: SpyVerdict) = v.level != VerdictLevel.ORDINARY

    @Test fun tuningProfiles() {
        val all = judged("design")
        if (System.getenv("SPY_SCORES") != null) all.sortedBy { it.second.score }.forEach { (r, v) -> println("score ${v.score} ${r.truth} ${r.id} ${v.evidence.filter { it.points != 0 }.groupBy { it.group }.mapValues { e -> e.value.sumOf { it.points } }}") }
        all.filter { (r, v) -> flagged(v) != (r.truth == "spy") }.forEach { (r, v) -> println("tuning  ${r.truth.padEnd(6)} ${r.id.padEnd(28)} ${v.level} ${v.score} \"${v.headline}\"") }
        report("tuning", all)
        val missed = all.filter { (r, v) -> r.truth == "spy" && !flagged(v) }.map { it.first.id }.toSet()
        val alarms = all.filter { (r, v) -> r.truth == "honest" && flagged(v) }.map { it.first.id }.toSet()
        assertEquals("spies that slip through", KNOWN_MISSES, missed)
        assertEquals("honest apps shown under look at these", KNOWN_FLAGGED, alarms)
    }

    /**
     * First run, weights frozen (commit 9525a06, 29 December 2026): 12 of 12 spies and 4 of 12 honest apps shown. The rows were
     * opened after that run to see why. One of the four was a fault, an empty built-in test part, and was fixed; the
     * weights were left alone. So this set is spent: measure the next change of weights on new rows, not on these.
     */
    @Test fun holdoutProfiles() {
        val all = judged("holdout")
        report("holdout", all)
        assertTrue("spies caught", all.count { (r, v) -> r.truth == "spy" && flagged(v) } >= 11)
        assertTrue("honest apps shown", all.count { (r, v) -> r.truth == "honest" && flagged(v) } <= 4)
    }

    @Test fun noUnknownAppIsEverCalledSpyware() {
        judged.forEach { (r, v) -> assertTrue(r.id, v.level == VerdictLevel.LOOK || v.level == VerdictLevel.ORDINARY) }
    }

    private fun report(name: String, all: List<Pair<Row, SpyVerdict>>) = println(
        "$name: " + listOf("spy", "honest", "dual").joinToString(" | ") { t ->
            val g = all.filter { it.first.truth == t }; "$t ${g.count { flagged(it.second) }} of ${g.size} shown as worth a look"
        },
    )

    private companion object {
        val POWERS = mapOf(
            "a11y" to Power.ACCESSIBILITY, "notif" to Power.NOTIFICATIONS, "admin" to Power.DEVICE_ADMIN, "device_owner" to Power.DEVICE_OWNER,
            "profile_owner" to Power.PROFILE_OWNER, "usage" to Power.USAGE_ACCESS, "overlay" to Power.OVERLAY, "install" to Power.INSTALL_APPS,
            "allfiles" to Power.ALL_FILES, "vpn" to Power.VPN, "battery" to Power.BATTERY_EXEMPT,
        )
        val ROLES = mapOf("ime" to Power.KEYBOARD, "sms" to Power.DEFAULT_SMS, "dialer" to Power.DEFAULT_PHONE, "home" to Power.LAUNCHER, "autofill" to Power.AUTOFILL)
        val ORDINARY_NAMES = setOf("clock", "calendar", "camera", "contacts", "gallery", "messaging", "messages", "phone", "calculator", "settings")
        val VENDOR_NAMESPACES = listOf("com.android.", "com.google.", "android.", "com.sec.android.", "com.samsung.", "com.oneplus", "com.huawei", "com.hihonor.", "com.miui.", "com.xiaomi.")
        val FAMOUS = setOf("youtube", "whatsapp", "signal", "telegram", "linkedin", "facebook", "instagram", "chrome", "tiktok")
        val SYSTEM_WORDS = ("android google play samsung huawei honor oneplus xiaomi pixel system sys service services sync update updater updates software utility " +
            "framework core settings setting security secure wifi internet network device health phone tool admin accessibility monitor manager provider " +
            "sistema servico serviço servicios servicio ajustes configuracion configuración actualizacion actualización atualizacao atualização dispositivo del do de seguridad segurança " +
            "systemdienst dienst dienste einstellungen aktualisierung système systeme mise à jour paramètres parametres система системы служба службы настройки обновление 系统 服务 系统服务 设置 更新 系统更新").split(' ').toSet() + ORDINARY_NAMES
        /** Visible, few permissions, or on Play and no stronger than a backup app. Only the known list can catch these. */
        val KNOWN_MISSES = setOf("s10-mspy-lite-play", "s24-tospy-totok")
        /** Honest, with every power a spy app wants switched on. The owner most likely did it, so "look at this" is fair. */
        val KNOWN_FLAGGED = setOf("h08-keymapper-play", "h09-keymapper-github", "h10-kdeconnect-fdroid", "h21-headwind-mdm", "h29-macrodroid")
    }
}
