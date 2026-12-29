package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.InstallSource.*
import com.rfwatch.core.cs.spy.VerdictLevel.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpyScorerTest {

    private val now = 1_800_000_000_000L
    private val day = 24 * 3600_000L
    private val testKey = "61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81"
    private val net = arrayOf("INTERNET", "RECEIVE_BOOT_COMPLETED")
    private val readsAll = setOf(AccessibilityAbility.READS_SCREEN, AccessibilityAbility.SEES_KEYS)

    private fun app(
        label: String = "Example", source: InstallSource = PLAY, installer: String? = null, icon: IconState = IconState.VISIBLE, on: Set<Power> = emptySet(),
        perms: Array<String> = net, pkg: String = "com.example.app", days: Int = 200, a11y: Set<AccessibilityAbility> = if (Power.ACCESSIBILITY in on) readsAll else emptySet(),
    ) = AppProfile(
        pkg, label, icon = icon, install = InstallInfo(source, installer, firstInstallMs = now - days * day), hashes = Reading.Read(ApkHashes("a", "b", "c")),
        requested = perms.map { "android.permission.$it" }.toSet(), granted = perms.map { "android.permission.$it" }.toSet(),
        powers = Power.entries.associateWith { if (it in on) PowerState.ON else PowerState.OFF }, accessibility = a11y,
    )

    private fun match(c: ThreatCategory, s: MatchStrength = MatchStrength.STRONG, k: IndicatorKind = IndicatorKind.PACKAGE, name: String = "ExampleSpy") =
        IndicatorMatch(k, "x", FamilyInfo(name, c), s)

    private fun judge(a: AppProfile, vararg m: IndicatorMatch, cert: CertCheck = CertCheck.NO_RECORD, imitates: String? = null, confirmed: Boolean = cert == CertCheck.MATCHES) =
        SpyScorer.assess(a, m.toList(), AppIdentity(cert = cert, imitates = imitates, confirmed = confirmed), now)

    private val everything = Power.entries.toSet() - Power.DEVICE_OWNER - Power.PROFILE_OWNER
    private val allPerms = net + arrayOf("READ_SMS", "RECEIVE_SMS", "READ_CALL_LOG", "READ_CONTACTS", "RECORD_AUDIO", "CAMERA", "ACCESS_FINE_LOCATION", "ACCESS_BACKGROUND_LOCATION", "PROCESS_OUTGOING_CALLS")

    // ---- Known apps

    @Test fun strongMatchIsKnownSpywareWhateverTheAppLooksLike() {
        (ThreatCategory.entries - unwanted.keys).filterNot { it.honest }.forEach { c ->
            IndicatorKind.entries.forEach { k -> assertEquals("$c $k", KNOWN_SPYWARE, judge(app(), match(c, k = k)).level) }
        }
        assertEquals("Known spyware", judge(app(), match(ThreatCategory.STALKERWARE)).headline)
        assertEquals("Steals bank logins", judge(app(), match(ThreatCategory.BANKER)).headline)
    }

    private val unwanted = mapOf(
        ThreatCategory.ADWARE to "On a list of apps that show aggressive ads", ThreatCategory.HACKTOOL to "A hacking tool", ThreatCategory.OTHER to "On a list of apps to be careful with",
    )

    @Test fun unwantedAppsAreWorthALookButNeverCalledSpyware() {
        val worst = app(on = everything - Power.DEVICE_ADMIN, perms = allPerms, source = FILE, icon = IconState.SWITCHED_OFF)
        unwanted.forEach { (c, headline) -> IndicatorKind.entries.forEach { k -> listOf(app(), worst, app(source = BUILT_IN).copy(isSystem = true, signedByPlatform = true)).forEach { a ->
            val v = judge(a, match(c, k = k, name = "Example"))
            assertEquals("$c $k", LOOK, v.level)
            assertEquals(headline, v.headline)
            assertTrue(v.evidence.any { it.group == EvidenceGroup.KNOWN_MATCH && "Example" in it.text })
            assertFalse("$c", (v.evidence.map { it.text } + v.headline).any { "spyware" in it.lowercase() || "malware" in it.lowercase() })
        } } }
        val hacking = judge(app(), match(ThreatCategory.HACKTOOL, k = IndicatorKind.APK_SHA256)).evidence.map { it.text }
        assertTrue("$hacking", hacking.any { "If you didn't" in it })
        assertEquals("whoever controls the phone comes first", "Controls this whole phone", judge(app(on = setOf(Power.DEVICE_OWNER)), match(ThreatCategory.ADWARE)).headline)
    }

    @Test fun spywareWinsOverUnwanted() {
        unwanted.keys.forEach { c ->
            val v = judge(app(), match(c, k = IndicatorKind.APK_SHA256), match(ThreatCategory.STALKERWARE, k = IndicatorKind.CERT_SHA1))
            assertEquals(KNOWN_SPYWARE, v.level)
            assertEquals("Known spyware", v.headline)
            assertEquals("a file that matches says more than a name", LOOK, judge(app(), match(ThreatCategory.PARENTAL, MatchStrength.WEAK), match(c, k = IndicatorKind.APK_SHA256)).level)
        }
    }

    @Test fun anUnconfirmedNameSaysWhatItIsTheNameOf() {
        val file = app(source = FILE)
        fun headline(c: ThreatCategory) = judge(file, match(c, MatchStrength.WEAK)).headline
        assertEquals("Same name as an app with aggressive ads, not confirmed", headline(ThreatCategory.ADWARE))
        assertEquals("Same name as a hacking tool, not confirmed", headline(ThreatCategory.HACKTOOL))
        assertEquals("Same name as a scam app, not confirmed", headline(ThreatCategory.FRAUD))
        assertEquals("Same name as known malware, not confirmed", headline(ThreatCategory.BANKER))
        assertEquals("Same name as known spyware, not confirmed", headline(ThreatCategory.STALKERWARE))
    }

    /** The list has Android's public test key under this heading; every custom Android is full of apps signed with it. */
    @Test fun aKeyEveryoneSharesIsNotCalledHarmful() {
        val v = judge(app(source = FILE), match(ThreatCategory.OTHER, MatchStrength.WEAK, IndicatorKind.CERT_SHA1, "Shared or public signing key"))
        assertEquals(ORDINARY, v.level)
        assertFalse(v.evidence.any { "harmful" in it.text })
        assertTrue(v.evidence.any { "many unrelated apps" in it.text })
    }

    @Test fun honestAppsAreNeverCalledSpyware() {
        ThreatCategory.entries.filter { it.honest }.forEach { c ->
            val v = judge(app(on = everything, perms = allPerms, source = FILE, icon = IconState.SWITCHED_OFF), match(c, name = "Family Finder"))
            assertEquals(KNOWN_DUAL_USE, v.level)
            assertTrue(v.evidence.any { "someone may be using this to follow you" in it.text })
            assertFalse((v.evidence.map { it.text } + v.headline).any { "spyware" in it.lowercase() || "malware" in it.lowercase() })
        }
    }

    @Test fun spywareWinsOverDualUse() {
        val v = judge(app(), match(ThreatCategory.PARENTAL), match(ThreatCategory.STALKERWARE, k = IndicatorKind.CERT_SHA1))
        assertEquals(KNOWN_SPYWARE, v.level)
        assertEquals("Known spyware", v.headline)
    }

    @Test fun weakMatchNeverGoesAboveLook() {
        val worst = app(on = everything, perms = allPerms, source = FILE, icon = IconState.SWITCHED_OFF)
        ThreatCategory.entries.forEach { c -> IndicatorKind.entries.forEach { k ->
            assertEquals("$c $k", LOOK, judge(worst, match(c, MatchStrength.WEAK, k), imitates = "It copies Android").level)
        } }
    }

    @Test fun sharedNameIsAskedAboutOnlyWhenItMeansSomething() {
        val file = app(source = FILE); val play = app(); val weak = MatchStrength.WEAK
        assertEquals(LOOK, judge(file, match(ThreatCategory.STALKERWARE, weak)).level)
        assertEquals("Same name as known spyware, not confirmed", judge(file, match(ThreatCategory.STALKERWARE, weak)).headline)
        assertEquals("a store's own app with a common name", ORDINARY, judge(play, match(ThreatCategory.STALKERWARE, weak)).level)
        assertEquals("a location tracker is worth asking about from anywhere", LOOK, judge(file, match(ThreatCategory.TRACKING, weak)).level)
        assertEquals("a call recorder isn't", ORDINARY, judge(play, match(ThreatCategory.OTHER, weak)).level)
        assertEquals("a shared signature proves little", ORDINARY, judge(file, match(ThreatCategory.STALKERWARE, weak, IndicatorKind.CERT_SHA1)).level)
    }

    @Test fun realMakersSignatureClearsACopiedNameButNotACopiedFile() {
        val whatsapp = app("WhatsApp", pkg = "com.whatsapp", perms = net + arrayOf("READ_CONTACTS", "RECORD_AUDIO", "CAMERA", "RECEIVE_SMS"))
        MatchStrength.entries.forEach { assertEquals(ORDINARY, judge(whatsapp, match(ThreatCategory.BANKER, it), cert = CertCheck.MATCHES).level) }
        assertEquals(KNOWN_SPYWARE, judge(whatsapp, match(ThreatCategory.BANKER, k = IndicatorKind.APK_SHA256), cert = CertCheck.MATCHES).level)
        assertEquals("the signature proves it really is the tracking app", KNOWN_DUAL_USE, judge(app(), match(ThreatCategory.TRACKING), cert = CertCheck.MATCHES).level)
    }

    /** The bundled list marks every openly sold app as weak, so being sure it is that app must not turn into "nothing unusual". */
    @Test fun anAppSoldOpenlyIsNamedOnceWeAreSureItIsThatApp() {
        val weak = match(ThreatCategory.TRACKING, MatchStrength.WEAK, name = "Life360")
        for (v in listOf(judge(app(), weak, cert = CertCheck.MATCHES), judge(app(), weak, confirmed = true), judge(app(source = PLAY), weak))) {
            assertEquals(KNOWN_DUAL_USE, v.level)
            assertEquals("Location tracking app", v.headline)
            assertTrue(v.evidence.any { "Did you set it up?" in it.text })
        }
        assertEquals("only the name fits", "May be a location tracking app", judge(app(source = FILE), weak).headline)
        assertEquals("a shared signature isn't a name", ORDINARY, judge(app(), match(ThreatCategory.TRACKING, MatchStrength.WEAK, IndicatorKind.CERT_SHA1), cert = CertCheck.MATCHES).level)
    }

    @Test fun aConfirmedAppIsNotBlamedForANameMalwareCopied() {
        val v = judge(app(), match(ThreatCategory.BANKER, MatchStrength.WEAK), confirmed = true)
        assertEquals(ORDINARY, v.level)
        assertFalse(v.evidence.any { it.group == EvidenceGroup.KNOWN_MATCH })
        assertEquals("a file on the list is that file, whatever it is called", KNOWN_SPYWARE, judge(app(), match(ThreatCategory.BANKER, k = IndicatorKind.APK_SHA256), confirmed = true).level)
    }

    // ---- Ordinary phones

    @Test fun appsPeopleRelyOnAreOrdinary() {
        val ordinary = mapOf(
            "keyboard" to app(on = setOf(Power.KEYBOARD), perms = net + arrayOf("RECORD_AUDIO", "READ_CONTACTS")),
            "keyboard from F-Droid" to app(on = setOf(Power.KEYBOARD), source = OTHER_STORE, installer = "org.fdroid.fdroid", perms = arrayOf("READ_CONTACTS")),
            "password manager" to app(on = setOf(Power.ACCESSIBILITY, Power.AUTOFILL, Power.OVERLAY), perms = net + "CAMERA"),
            "password manager from its website" to app(on = setOf(Power.ACCESSIBILITY, Power.AUTOFILL, Power.OVERLAY), source = FILE, perms = net + "CAMERA", days = 3),
            "watch app" to app(
                on = setOf(Power.NOTIFICATIONS, Power.BATTERY_EXEMPT),
                perms = net + arrayOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS", "READ_CALL_LOG", "READ_CONTACTS", "ACCESS_FINE_LOCATION", "ACCESS_BACKGROUND_LOCATION", "CAMERA", "REQUEST_COMPANION_RUN_IN_BACKGROUND"),
            ),
            "bank" to app(perms = net + arrayOf("CAMERA", "ACCESS_FINE_LOCATION", "READ_CONTACTS", "READ_PHONE_STATE", "RECEIVE_SMS")),
            "home screen" to app(on = setOf(Power.LAUNCHER, Power.NOTIFICATIONS, Power.USAGE_ACCESS), perms = net + "READ_CONTACTS"),
            "messages app" to app(on = setOf(Power.DEFAULT_SMS), source = OTHER_STORE, perms = net + arrayOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS", "READ_CONTACTS", "CAMERA", "RECORD_AUDIO")),
            "phone app" to app(on = setOf(Power.DEFAULT_PHONE, Power.OVERLAY), source = OTHER_STORE, perms = net + arrayOf("READ_CALL_LOG", "READ_CONTACTS", "RECORD_AUDIO")),
            "add-on without an icon" to app(icon = IconState.NONE, days = 2, perms = net + "CAMERA"),
            "moved from an old phone" to app(source = UNKNOWN, installer = "com.sec.android.easyMover", days = 1, perms = net + arrayOf("CAMERA", "RECORD_AUDIO", "READ_CONTACTS", "ACCESS_FINE_LOCATION")),
        )
        ordinary.forEach { (what, a) -> judge(a).let { assertEquals("$what ${it.score} ${it.headline}", ORDINARY, it.level) } }
    }

    @Test fun oneThingAloneIsNeverEnough() {
        (Power.entries - Power.DEVICE_OWNER).forEach { p -> assertEquals("$p", ORDINARY, judge(app(on = setOf(p))).level) }
        allPerms.forEach { p -> listOf(PLAY, OTHER_STORE, FILE, COMPUTER, UNKNOWN).forEach { s -> assertEquals("$p $s", ORDINARY, judge(app(source = s, perms = arrayOf("INTERNET", p))).level) } }
        assertEquals("no icon", ORDINARY, judge(app(source = FILE, icon = IconState.NONE)).level)
    }

    @Test fun jobsExplainPowersOnlyForAppsThatDontHide() {
        val a = app(on = setOf(Power.DEFAULT_SMS), perms = net + arrayOf("READ_SMS", "READ_CONTACTS"), source = FILE)
        assertEquals(ORDINARY, judge(a).level)
        assertEquals(LOOK, judge(a.copy(icon = IconState.SWITCHED_OFF)).level)
        assertEquals(LOOK, judge(a, imitates = "It calls itself \"System Service\", like a part of Android").level)
    }

    // ---- Unknown spies

    @Test fun hiddenAppThatReadsYouIsWorthALook() {
        val v = judge(app("Sync", source = FILE, icon = IconState.SWITCHED_OFF, on = setOf(Power.ACCESSIBILITY)))
        assertEquals(LOOK, v.level)
        assertEquals("Hidden, and reads your screen", v.headline)
        assertTrue(v.evidence.first().group == EvidenceGroup.HIDING)
    }

    @Test fun storeDoesNotExcuseAnAppThatHides() {
        val v = judge(app(icon = IconState.SWITCHED_OFF, on = setOf(Power.NOTIFICATIONS)))
        assertEquals(LOOK, v.level)
        assertTrue(v.evidence.any { it.group == EvidenceGroup.REASSURING && it.points == 0 && "Google Play" in it.text })
    }

    @Test fun wrongSignatureOnAnAppFromAFileIsWorthALook() {
        assertEquals("Not from its real maker", judge(app("WhatsApp", source = FILE), cert = CertCheck.DIFFERENT).headline)
        assertEquals("our record is more likely out of date", ORDINARY, judge(app("WhatsApp"), cert = CertCheck.DIFFERENT).level)
    }

    @Test fun whoeverControlsTheWholePhoneIsAlwaysShown() {
        val v = judge(app(on = setOf(Power.DEVICE_OWNER, Power.DEVICE_ADMIN)), cert = CertCheck.MATCHES)
        assertEquals(LOOK, v.level)
        assertEquals("Controls this whole phone", v.headline)
    }

    @Test fun installingRecentlyTipsOnlyAnAppThatWasAlreadyUnusual() {
        val a = app(source = FILE, icon = IconState.NONE, perms = net + "ACCESS_FINE_LOCATION")
        fun score(days: Int) = judge(a.copy(install = a.install.copy(firstInstallMs = now - days * day))).score
        assertTrue(score(5) > score(90))
        assertEquals("a clock set back must not count as recent", score(90), score(-5))
    }

    // ---- Built-in apps

    private fun builtIn(platform: Boolean, updated: Boolean = false, icon: IconState = IconState.NONE, on: Set<Power> = emptySet(), key: String = "AA") =
        app("Settings Helper", BUILT_IN, icon = icon, on = on, perms = allPerms).copy(isSystem = true, isUpdatedSystem = updated, signedByPlatform = platform, certSha1 = listOf(key))

    @Test fun builtInAppsAreHeldToADifferentBar() {
        assertEquals("maker's own", ORDINARY, judge(builtIn(true, on = everything)).level)
        assertEquals("maker's own, updated", ORDINARY, judge(builtIn(true, updated = true, on = setOf(Power.ACCESSIBILITY, Power.NOTIFICATIONS))).level)
        assertEquals("no icon and every permission is normal here", ORDINARY, judge(builtIn(false)).level)
        assertEquals("Google's own hidden parts", ORDINARY, judge(builtIn(false, updated = true, on = setOf(Power.DEVICE_ADMIN, Power.NOTIFICATIONS, Power.USAGE_ACCESS)), cert = CertCheck.MATCHES).level)
        assertEquals("sample keys on a custom Android", ORDINARY, judge(builtIn(true, on = everything, key = testKey)).level)
    }

    @Test fun aWellKnownAppDoingItsJobIsOrdinaryUnlessItHides() {
        val antivirus = app(on = setOf(Power.ACCESSIBILITY, Power.DEVICE_ADMIN, Power.NOTIFICATIONS, Power.USAGE_ACCESS), perms = allPerms)
        assertEquals("one we don't know", LOOK, judge(antivirus).level)
        val v = judge(antivirus, confirmed = true)
        assertEquals(ORDINARY, v.level)
        assertTrue("what it holds is still said", v.evidence.any { "read your screen" in it.text })
        assertEquals("its icon was switched off", LOOK, judge(antivirus.copy(icon = IconState.SWITCHED_OFF), confirmed = true).level)
        assertEquals("it controls the phone", LOOK, judge(antivirus.copy(powers = antivirus.powers + (Power.DEVICE_OWNER to PowerState.ON)), confirmed = true).level)
        assertEquals("on the list of apps that get misused", KNOWN_DUAL_USE, judge(antivirus, match(ThreatCategory.PARENTAL, MatchStrength.WEAK), confirmed = true).level)
    }

    @Test fun aKnownMakersAddOnIsNotHiddenButOneThatSwitchedItsIconOffIs() {
        val plugin = app("Watch Plugin", OTHER_STORE, "com.samsung.android.app.watchmanager", IconState.NONE, setOf(Power.NOTIFICATIONS), allPerms + "REQUEST_COMPANION_RUN_IN_BACKGROUND")
        fun level(a: AppProfile, same: Boolean) = SpyScorer.assess(a, emptyList(), AppIdentity(sameMaker = same), now).level
        assertEquals(LOOK, level(plugin, false))
        assertEquals(ORDINARY, level(plugin, true))
        assertEquals(LOOK, level(plugin.copy(icon = IconState.SWITCHED_OFF), true))
    }

    /** A person who moved phones with any maker's own tool, not only the ones the scorer used to know. */
    @Test fun appsFromAnyPhoneCopierHaveNoSuspectOrigin() {
        AppRules.PHONE_COPIERS.forEach { by ->
            assertEquals(by, UNKNOWN, AppRules.installSource(InstallFacts(false, by, by)))
            val v = judge(app("Chat", UNKNOWN, by, perms = allPerms))
            assertTrue(by, v.evidence.any { "copied across" in it.text })
            assertEquals(by, 0, v.evidence.filter { it.group == EvidenceGroup.ORIGIN }.sumOf { it.points })
        }
    }

    /** TalkBack, SafetyCore and the like: updated through Play, no icon, and we don't hold every Google certificate. */
    @Test fun aBuiltInAppWeKnowIsOrdinaryWithoutACertificateRecord() {
        val talkBack = builtIn(false, updated = true, on = setOf(Power.ACCESSIBILITY)).copy(packageName = "com.google.android.marvin.talkback", label = "TalkBack")
        assertEquals("nobody we know", LOOK, judge(talkBack).level)
        assertEquals(ORDINARY, judge(talkBack, confirmed = true).level)
        assertEquals("a known app that switched its icon off", LOOK, judge(talkBack.copy(icon = IconState.SWITCHED_OFF), confirmed = true).level)
        assertEquals("whoever controls the phone is still shown", LOOK, judge(talkBack.copy(powers = talkBack.powers + (Power.DEVICE_OWNER to PowerState.ON)), confirmed = true).level)
    }

    /** Seen on a ZTE P660: system CTS shims signed with the AOSP testkey, which the indicator list also has for AllTracker. */
    @Test fun emptyTestPartIsOrdinary() {
        val shim = builtIn(false, key = testKey).copy(packageName = "com.android.cts.ctsshim", label = "com.android.cts.ctsshim", requested = emptySet(), granted = emptySet())
        val v = judge(shim, match(ThreatCategory.STALKERWARE, MatchStrength.WEAK, IndicatorKind.CERT_SHA1, "AllTracker"), imitates = "Its package name copies the ones Android uses")
        assertEquals(ORDINARY, v.level)
    }

    @Test fun builtInAppsCanStillBeWorthALook() {
        assertEquals("not the maker's, hidden, reads the screen", LOOK, judge(builtIn(false, on = setOf(Power.ACCESSIBILITY))).level)
        assertEquals("replaced, signed with a key anyone has", LOOK, judge(builtIn(true, updated = true, on = setOf(Power.ACCESSIBILITY), key = testKey)).level)
        assertEquals("maker's key, but hiding and reading", LOOK, judge(builtIn(true, updated = true, icon = IconState.SWITCHED_OFF, on = setOf(Power.ACCESSIBILITY))).level)
    }

    // ---- What couldn't be read

    @Test fun missingFactsAreSaidButNeverCounted() {
        val base = app(source = FILE, icon = IconState.NONE, perms = net + "READ_SMS")
        val gaps = base.copy(powers = Power.entries.associateWith { PowerState.UNKNOWN }, hashes = Reading.NotRead(WhyNot.FAILED))
        assertEquals(judge(base).score, judge(gaps).score)
        assertEquals(judge(base).level, judge(gaps).level)
        val said = judge(gaps).evidence.filter { it.points == 0 }.joinToString { it.text }
        assertTrue(said, "Android wouldn't say whether it can read your screen" in said && "Its file wasn't read" in said)
        assertEquals("no record of the installer", judge(app(source = UNKNOWN)).score, judge(app(source = UNKNOWN, installer = null)).score)
        assertEquals("an empty permission list may be a failed read", 0, judge(app(source = FILE, perms = emptyArray())).evidence.count { "internet" in it.text })
    }

    @Test fun unknownOriginIsNotTreatedAsOutsideAStore() {
        val chatPerms = net + arrayOf("RECEIVE_SMS", "READ_CONTACTS", "RECORD_AUDIO", "CAMERA", "ACCESS_FINE_LOCATION", "READ_MEDIA_IMAGES")
        listOf(null, "com.sec.android.easyMover").forEach { by ->
            val v = judge(app("Chat", UNKNOWN, by, days = 2, perms = chatPerms, on = setOf(Power.KEYBOARD)))
            assertEquals("$by ${v.score}", ORDINARY, v.level)
            assertFalse(v.evidence.any { "from a store" in it.text })
        }
        assertTrue(judge(app("Chat", FILE, perms = chatPerms)).evidence.any { "didn't come from a store" in it.text })
    }

    // ---- Apps that bring others in

    @Test fun whatBroughtASpyInIsWorthALookToo() {
        fun report(a: AppProfile, vararg m: IndicatorMatch, cert: CertCheck = CertCheck.NO_RECORD) = AppReport(a, AppIdentity(cert = cert), m.toList(), judge(a, *m, cert = cert))
        val spy = report(app("Wi-Fi Service", FILE, "com.example.dropper", pkg = "com.example.spy"), match(ThreatCategory.STALKERWARE))
        val dropper = report(app("Pulse", FILE, pkg = "com.example.dropper"))
        val fine = report(app("Notes", FILE, "com.example.shop", pkg = "com.example.notes"))
        val shop = report(app("Shop", FILE, pkg = "com.example.shop"))
        val out = SpyScorer.withInstallers(listOf(spy, dropper, fine, shop)).associate { it.app.label to it.verdict }
        assertEquals(LOOK, out.getValue("Pulse").level)
        assertTrue(out.getValue("Pulse").evidence.any { "Wi-Fi Service" in it.text })
        assertEquals(ORDINARY, out.getValue("Shop").level)
        assertEquals(KNOWN_SPYWARE, out.getValue("Wi-Fi Service").level)
        val known = SpyScorer.withInstallers(listOf(spy, report(app("Browser", pkg = "com.example.dropper"), cert = CertCheck.MATCHES)))
        val chat = report(app("Chat", pkg = "com.example.dropper")).copy(identity = AppIdentity(confirmed = true))
        assertEquals("nor is a well-known chat app that a file was opened in", ORDINARY, SpyScorer.withInstallers(listOf(spy, chat))[1].verdict.level)
        assertEquals("a browser from a known maker installs what it is told to", ORDINARY, known[1].verdict.level)
    }

    // ---- Words

    @Test fun everySentenceReadsWellAndPromisesNothing() {
        val never = Regex("(?i)\\b(clean|safe|safely|protected|all clear|infected|hacked|threat|danger|dangerous)\\b|!|\u2014|\\b(null|true|false)\\b|[A-Z]+_[A-Z]+")
        val seen = ArrayList<SpyVerdict>()
        for (source in InstallSource.entries) for (icon in IconState.entries) for (cert in CertCheck.entries) for (system in listOf(false, true)) for (on in listOf(emptySet(), everything, Power.entries.toSet())) {
            val a = app(source = source, icon = icon, on = on, perms = allPerms, days = 3).copy(isSystem = system, isUpdatedSystem = system, certSha1 = listOf(testKey), hashes = Reading.NotRead(WhyNot.FAILED))
            seen += judge(a, cert = cert, imitates = "It calls itself \"Settings\"")
        }
        for (c in ThreatCategory.entries) for (k in IndicatorKind.entries) for (s in MatchStrength.entries) for (cert in CertCheck.entries) seen += judge(app(source = FILE), match(c, s, k), cert = cert)
        seen.forEach { v ->
            assertTrue(v.headline, v.headline.isNotBlank() && v.headline.length <= 75 && !never.containsMatchIn(v.headline))
            v.evidence.forEach { assertTrue(it.text, (it.text.endsWith(".") || it.text.endsWith("?")) && !never.containsMatchIn(it.text) && ".." !in it.text) }
            assertEquals("no sentence twice", v.evidence.size, v.evidence.map { it.text }.toSet().size)
            assertEquals("evidence adds up to the score", v.score, v.evidence.sumOf { it.points }.coerceAtLeast(0))
        }
    }
}
