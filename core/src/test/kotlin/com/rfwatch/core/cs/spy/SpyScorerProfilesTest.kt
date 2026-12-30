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
    private val identities = AppIdentityDb()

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
        val (sha256, sha1) = signer(pkg, r.getValue("truth"), cert, system)
        val app = AppProfile(
            packageName = pkg, label = r.getValue("label"), iconLabels = listOf(r.getValue("launcher_label")).filter { it.isNotBlank() },
            isSystem = system, signedByPlatform = sha256 == listOf(PHONE_MAKER),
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
            certSha256 = sha256, certSha1 = sha1,
            hashes = Reading.Read(ApkHashes("", "", "")),
            targetSdk = r["target_sdk"].orEmpty().toIntOrNull() ?: 0, debugSigned = cert == "debug",
            accessibilityUnblocked = AppRules.accessibilityUnblocked(34, if (source == "installer_file") 3 else 0, "a11y" in on),
            requested = asked, granted = set("perms").map { "android.permission.$it" }.toSet(),
            powers = powers,
            accessibility = buildSet {
                if ("screen" in scope || "typing" in scope) add(AccessibilityAbility.READS_SCREEN)
                if ("typing" in scope) add(AccessibilityAbility.SEES_KEYS)
                if ("gestures" in scope) add(AccessibilityAbility.TAPS_FOR_YOU)
            },
            selfStart = SelfStart(atBoot = "boot" in set("starts"), serviceTypes = set("fgs")),
        )
        return Row(r.getValue("id"), r.getValue("truth"), r.getValue("split"), app, identities.identify(app, setOf(PHONE_MAKER)))
    }

    /**
     * The signature the app would really have. An honest app carries its maker's: the real one where [AppIdentityDb] holds it,
     * else one nobody has a record of. A spy app never carries the maker's.
     */
    private fun signer(pkg: String, truth: String, cert: String, system: Boolean): Pair<List<String>, List<String>> {
        if (cert == "testkey") return listOf(TEST_KEY) to listOf("61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81")
        if (cert == "maker" && system && pkg.startsWith("com.android.")) return listOf(PHONE_MAKER) to emptyList()
        val held = if (truth == "spy" || cert == "debug") null else records.firstOrNull { it.first.matches(pkg) }?.second
        val key = held ?: ApkHasher.hex(java.security.MessageDigest.getInstance("SHA-256").digest("$pkg $truth".toByteArray()))
        return if (key.length == 40) emptyList<String>() to listOf(key) else listOf(key) to emptyList()
    }

    private val records by lazy {
        checkNotNull(javaClass.getResourceAsStream("/spyware/apps/good_certs.tsv")).bufferedReader().readLines().filter { it.isNotEmpty() && it[0] != '#' }
            .map { it.split('\t') }.map { AppIdentityDb.Wildcard(it[0]) to it[2].substringBefore(',') }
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
     *
     * With the real [AppIdentityDb] in place of a stand-in for its copycat check: the same, 12 of 12 and 3 of 12. That isn't an
     * independent result for the copycat words, because their own tests use some of these names.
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
        const val TEST_KEY = "A40DA80A59D170CAA950CF15C18C454D47A39B26989D8B640ECD745BA71BF5DC"
        val PHONE_MAKER = "CD".repeat(32)
        /** Visible, few permissions, or on Play and no stronger than a backup app. Only the known list can catch these. */
        val KNOWN_MISSES = setOf("s10-mspy-lite-play", "s24-tospy-totok")
        /** Honest, with every power a spy app wants switched on. The owner most likely did it, so "look at this" is fair. */
        val KNOWN_FLAGGED = setOf("h08-keymapper-play", "h09-keymapper-github", "h10-kdeconnect-fdroid", "h21-headwind-mdm", "h29-macrodroid")
    }
}
