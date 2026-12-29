package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * A whole ordinary phone against the real lists. Every app that is wrongly pointed at sends somebody looking for a stalker who
 * isn't there, so when this fails, fix the rule or the list, not the phone.
 */
class OrdinaryPhoneTest {

    private val now = 1_800_000_000_000L
    private val day = 24 * 3600_000L
    private val phoneMaker = "CD".repeat(32)
    private val testKey = "A40DA80A59D170CAA950CF15C18C454D47A39B26989D8B640ECD745BA71BF5DC"
    private val identities = AppIdentityDb()

    private fun lines(file: String) = checkNotNull(javaClass.getResourceAsStream("/spyware/$file")).bufferedReader().readLines()
        .filter { it.isNotEmpty() && it[0] != '#' }.map { it.split('\t') }

    private val records by lazy { lines("apps/good_certs.tsv").map { AppIdentityDb.Wildcard(it[0]) to it[2].substringBefore(',') } }
    /** Samsung signs its apps with one key: our list has it for three of them. */
    private fun maker(pkg: String) = if (pkg.startsWith("com.samsung.") || pkg.startsWith("com.sec.")) "com.samsung.android.oneconnect" else pkg
    private fun unknownKey(pkg: String) = ApkHasher.hex(MessageDigest.getInstance("SHA-256").digest(pkg.toByteArray()))

    private class Row(val open: Boolean, val app: AppProfile)

    private val phone: List<Row> by lazy {
        lines("ordinary_phone.tsv").map { c ->
            fun words(i: Int) = c.getOrElse(i) { "" }.split(' ').filter { it.isNotEmpty() }
            val pkg = c[1]; val system = c[3] == "built_in"; val on = words(5).map { Power.valueOf(it) }
            val maker = system && (pkg == "android" || pkg.startsWith("com.android.")) && pkg !in setOf("com.android.vending", "com.android.chrome", "com.android.cts.ctsshim")
            val key = when { maker -> phoneMaker; pkg == "com.android.cts.ctsshim" -> testKey; else -> records.firstOrNull { it.first.matches(maker(pkg)) }?.second ?: unknownKey(maker(pkg)) }
            val perms = words(7).map { "android.permission.$it" }.toSet()
            Row(c[0] == "open", AppProfile(
                packageName = pkg, label = c[2], isSystem = system, isUpdatedSystem = system && !maker && key != testKey, signedByPlatform = maker,
                icon = if (c[4] == "none") IconState.NONE else IconState.VISIBLE,
                install = when (c[3]) {
                    "built_in" -> InstallInfo(InstallSource.BUILT_IN, "com.android.vending".takeIf { !maker }, 1, now - day)
                    "play" -> InstallInfo(InstallSource.PLAY, "com.android.vending", now - 200 * day, now - day)
                    "store" -> InstallInfo(InstallSource.OTHER_STORE, "org.fdroid.fdroid", now - 200 * day, now - day)
                    else -> InstallInfo(InstallSource.FILE, "com.google.android.packageinstaller", now - 200 * day, now - day)
                },
                certSha256 = listOf(key).filter { it.length == 64 }, certSha1 = if (key == testKey) listOf("61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81") else listOf(key).filter { it.length == 40 },
                hashes = Reading.Read(ApkHashes(unknownKey("$pkg file"), unknownKey("$pkg file").take(40), unknownKey("$pkg file").take(32))),
                requested = perms, granted = perms,
                powers = Power.entries.associateWith { if (it in on) PowerState.ON else PowerState.OFF },
                accessibility = words(6).map { AccessibilityAbility.valueOf(it) }.toSet(),
                selfStart = SelfStart(atBoot = true, serviceTypes = words(8).toSet(), declaresJobs = true),
            ))
        }
    }

    /** What the scan does with a whole phone, less the reading. */
    private fun scan(change: (AppProfile) -> AppProfile = { it }): Map<String, AppReport> {
        val apps = phone.map { change(it.app) }
        val builtIn = identities.builtInCerts(apps)
        return SpyScorer.withInstallers(apps.map { a ->
            val m = IndicatorDb.match(a); val id = identities.identify(a, builtIn)
            AppReport(a, id, m, SpyScorer.assess(a, m, id, now))
        }).associateBy { it.app.packageName }
    }

    private fun pointedAt(what: String, change: (AppProfile) -> AppProfile = { it }): Set<String> {
        val open = phone.filter { it.open }.map { it.app.packageName }.toSet()
        val wrong = scan(change).values.filter { it.verdict.level != VerdictLevel.ORDINARY && it.app.packageName !in open }
        println("$what: ${wrong.size} of ${phone.size - open.size} ordinary apps pointed at")
        wrong.forEach { println("   ${it.app.packageName} ${it.verdict.level} ${it.verdict.score} \"${it.verdict.headline}\" ${it.identity.imitates.orEmpty()} ${it.verdict.evidence.filter { e -> e.points != 0 }.map { e -> e.points }}") }
        return wrong.map { it.app.packageName }.toSet()
    }

    @Test fun nothingOrdinaryIsPointedAt() {
        assertTrue(phone.size >= 120)
        assertEquals(emptySet<String>(), pointedAt("as it is"))
    }

    /** We hold a certificate for a few hundred apps only, and makers change theirs. */
    @Test fun nothingOrdinaryIsPointedAtWhenWeKnowNoCertificate() {
        assertEquals(emptySet<String>(), pointedAt("no certificate known") { a ->
            if (a.signedByPlatform || a.certSha256 == listOf(testKey) || a.install.source == InstallSource.FILE) a else a.copy(certSha256 = listOf(unknownKey(maker(a.packageName))), certSha1 = emptyList())
        })
    }

    /**
     * What a phone-copying app brings has no origin we can check. Without a certificate record either, these few hold as much as a
     * spy would, and we can't tell them from a copy. "Worth a look" is the honest answer; a record of their certificates would settle it.
     */
    private val unsettled = setOf("com.teslacoilsw.launcher", "com.microsoft.launcher", "org.malwarebytes.antimalware", "com.bitdefender.security", "com.amazon.dee.app")

    @Test fun littleIsPointedAtOnAPhoneJustMovedTo() {
        for (mover in listOf("com.sec.android.easyMover", "com.vivo.easyshare", "com.motorola.migrate", "com.huawei.KoBackup"))
            assertEquals(unsettled, pointedAt("moved with $mover") { a ->
                if (a.isSystem) a else a.copy(install = InstallInfo(AppRules.installSource(InstallFacts(false, mover, mover)), mover, now - 2 * day, now - 2 * day))
            })
    }

    @Test fun appsSoldOpenlyAreNamedCalmly() {
        val reports = scan()
        for (r in phone.filter { it.open }.map { reports.getValue(it.app.packageName) }) {
            println("open: ${r.app.label} ${r.verdict.level} \"${r.verdict.headline}\" " + r.verdict.evidence.filter { it.group == EvidenceGroup.KNOWN_MATCH }.joinToString(" ") { it.text })
            assertEquals(r.app.label, VerdictLevel.KNOWN_DUAL_USE, r.verdict.level)
            val words = (r.verdict.evidence.map { it.text } + r.verdict.headline).joinToString("\n")
            assertFalse(words, Regex("(?i)spyware|malware|stalk|harmful").containsMatchIn(words))
            assertTrue(words, "Did you set it up?" in words)
        }
        assertEquals("Location tracking app", reports.getValue("com.life360.android.safetymapd").verdict.headline)
        assertEquals("On a list of call recorder apps", reports.getValue("com.catalinagroup.callrecorder").verdict.headline)
    }
}
