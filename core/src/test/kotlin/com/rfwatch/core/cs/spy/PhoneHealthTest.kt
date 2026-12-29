package com.rfwatch.core.cs.spy

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneHealthTest {
    private val now = LocalDate.of(2026, 12, 29).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun <T> ok(v: T) = Reading.Read(v)
    private fun no(w: WhyNot) = Reading.NotRead(w)

    private fun app(pkg: String, vararg on: Power, system: Boolean = false, source: InstallSource = InstallSource.PLAY, icon: IconState = IconState.VISIBLE, unknown: Set<Power> = emptySet()) =
        AppProfile(pkg, pkg.substringAfterLast('.'), isSystem = system, install = InstallInfo(source), icon = icon,
            powers = Power.entries.associateWith { if (it in on) PowerState.ON else if (it in unknown) PowerState.UNKNOWN else PowerState.OFF })

    private val ordinary = listOf(
        app("com.sys.messages", Power.DEFAULT_SMS, Power.DEFAULT_PHONE, Power.LAUNCHER, Power.OVERLAY, system = true, source = InstallSource.BUILT_IN),
        app("com.shop.notes"),
    )

    /** A phone where every reading worked and nothing stands out. */
    private val quiet = PhoneReadings(
        sdk = 36, nowMs = now, screenLock = ok(true), biometrics = ok(BiometricState.SAME), forwarding = ok(false),
        developerOptions = ok("0"), usbDebugging = ok("0"), wifiDebugging = ok("0"),
        boot = ok(BootReport(BootState.VERIFIED, true, "00")), userCerts = ok(emptyList()), playProtect = ok("1"),
        restrictions = ok(emptySet()), privateDns = ok(PrivateDns("opportunistic", null)), proxy = ok(null),
        keyboards = ok(Keyboards("com.sys.messages", setOf("com.sys.messages"))), securityPatch = ok("2026-11-05"),
        playSystem = ok("2026-10-01"), sims = ok(Sims(listOf("Telstra"), false)), spaces = ok(Spaces(0, true, true)),
    )

    private fun check(id: String, r: PhoneReadings = quiet, apps: List<AppProfile> = ordinary) = PhoneHealth.checks(r, apps).single { it.id == id }

    @Test fun ordinaryPhone() {
        val states = PhoneHealth.checks(quiet, ordinary).groupBy({ it.state }, { it.id })
        assertNull(states[HealthState.RISK])
        assertNull(states[HealthState.LOOK], "nothing to look at: ${states[HealthState.LOOK]}")
        // The three things no app can be sure about.
        assertEquals(listOf("call_forwarding", "other_users"), states[HealthState.COULD_NOT_CHECK])
    }

    @Test fun debuggingIsNeverGoodOnAndroid17() {
        for (sdk in 37..40) {
            val c = check("debugging", quiet.copy(sdk = sdk))
            assertEquals(HealthState.COULD_NOT_CHECK, c.state)
            assertEquals(WhyNot.ANDROID_HIDES_IT, c.why)
            assertTrue("Settings, System, Developer options" in c.meaning)
            assertEquals("android.settings.APPLICATION_DEVELOPMENT_SETTINGS", c.opens)
        }
        assertEquals(HealthState.GOOD, check("debugging").state)
        // A yes can be believed on any version.
        assertEquals(HealthState.LOOK, check("debugging", quiet.copy(sdk = 37, usbDebugging = ok("1"))).state)
    }

    @Test fun debuggingPartlyRead() {
        assertEquals(HealthState.COULD_NOT_CHECK, check("debugging", quiet.copy(wifiDebugging = no(WhyNot.FAILED))).state)
        assertEquals("On: USB debugging, Developer options", check("debugging", quiet.copy(usbDebugging = ok("1"), developerOptions = ok("1"), wifiDebugging = no(WhyNot.FAILED))).found)
        assertEquals("Developer options are on", check("debugging", quiet.copy(developerOptions = ok("1"))).found)
        // Never written means never turned on.
        assertEquals(HealthState.GOOD, check("debugging", quiet.copy(sdk = 29, usbDebugging = ok(null), wifiDebugging = ok(null), developerOptions = ok(null))).state)
    }

    @Test fun nothingReadIsNothingGood() {
        val all = PhoneHealth.checks(PhoneReadings(sdk = 36, nowMs = now), emptyList())
        assertEquals(PhoneHealth.IDS, all.map { it.id })
        assertTrue(all.all { it.state == HealthState.COULD_NOT_CHECK && it.why != null }, all.filter { it.state != HealthState.COULD_NOT_CHECK }.toString())
    }

    @Test fun oneThrowingCheckLeavesTheRest() {
        val bad = object : AbstractList<String>() {
            override val size get() = throw IllegalStateException()
            override fun get(index: Int) = throw IllegalStateException()
        }
        val all = PhoneHealth.checks(quiet.copy(userCerts = ok(bad)), ordinary)
        assertEquals(PhoneHealth.IDS.size, all.size)
        assertEquals(HealthState.COULD_NOT_CHECK to WhyNot.FAILED, all.single { it.id == "ca_certificates" }.let { it.state to it.why })
        assertEquals(HealthState.GOOD, all.single { it.id == "screen_lock" }.state)
    }

    @Test fun appPowers() {
        assertEquals("None", check("accessibility").found)
        val c = check("accessibility", apps = ordinary + app("com.b", Power.ACCESSIBILITY) + app("com.a", Power.ACCESSIBILITY))
        assertEquals(HealthState.LOOK, c.state)
        assertEquals("2 apps", c.found)
        assertEquals(listOf("com.a", "com.b"), c.packages)
        val builtIn = check("accessibility", apps = listOf(app("com.sys", Power.ACCESSIBILITY, system = true)))
        assertEquals(HealthState.GOOD to "Only apps that came with the phone", builtIn.state to builtIn.found)
    }

    @Test fun commonPowersOnlyAskAboutUnusualApps() {
        val shop = app("com.chat", Power.OVERLAY)
        assertEquals(HealthState.GOOD, check("overlay", apps = ordinary + shop).state)
        assertEquals(listOf("com.chat"), check("overlay", apps = ordinary + shop).packages)
        val hidden = app("com.h", Power.OVERLAY, icon = IconState.SWITCHED_OFF)
        val file = app("com.f", Power.OVERLAY, source = InstallSource.FILE)
        assertEquals(listOf("com.f", "com.h"), check("overlay", apps = ordinary + shop + hidden + file).packages)
        // Notification access is always worth a question.
        assertEquals(HealthState.LOOK, check("notifications", apps = ordinary + app("com.chat", Power.NOTIFICATIONS)).state)
    }

    @Test fun unreadPowersAreNotGood() {
        val hidden = app("com.x", unknown = setOf(Power.USAGE_ACCESS))
        val old = check("usage_access", quiet.copy(sdk = 29), ordinary + hidden)
        assertEquals(HealthState.COULD_NOT_CHECK to WhyNot.ANDROID_TOO_OLD, old.state to old.why)
        assertEquals(WhyNot.FAILED, check("usage_access", apps = ordinary + hidden).why)
        // Something found stays found, with the hole mentioned.
        val both = check("usage_access", apps = ordinary + hidden + app("com.y", Power.USAGE_ACCESS))
        assertEquals("1 app. 1 app couldn't be read", both.found)
        // An app the reader said nothing about is not a "no".
        assertEquals(HealthState.COULD_NOT_CHECK, check("vpn", apps = listOf(AppProfile("com.z", "Z"))).state)
    }

    @Test fun managedPhone() {
        assertEquals(HealthState.LOOK, check("managed", apps = ordinary + app("com.mdm", Power.DEVICE_OWNER)).state)
        assertEquals("An app manages this profile", check("managed", apps = ordinary + app("com.mdm", Power.PROFILE_OWNER)).found)
        assertEquals(HealthState.COULD_NOT_CHECK, check("managed", apps = ordinary + app("com.q", unknown = setOf(Power.DEVICE_OWNER))).state)
    }

    @Test fun whereAppsCameFrom() {
        val c = check("outside_store", apps = ordinary + app("com.f", source = InstallSource.FILE) + app("com.c", source = InstallSource.COMPUTER) + app("com.u", source = InstallSource.UNKNOWN))
        assertEquals(HealthState.LOOK to listOf("com.c", "com.f"), c.state to c.packages)
        assertEquals(HealthState.COULD_NOT_CHECK, check("outside_store", apps = ordinary + app("com.u", source = InstallSource.UNKNOWN)).state)
    }

    @Test fun startUpReport() {
        fun s(state: BootState, locked: Boolean, key: String = "00") = check("system", quiet.copy(boot = ok(BootReport(state, locked, key)))).state
        val graphene = KnownSystems.GRAPHENEOS.first()
        assertEquals(HealthState.GOOD, s(BootState.VERIFIED, true))
        assertEquals(HealthState.LOOK, s(BootState.VERIFIED, false))
        assertEquals(HealthState.LOOK, s(BootState.UNVERIFIED, false))
        assertEquals(HealthState.RISK, s(BootState.FAILED, true))
        assertEquals(HealthState.LOOK, s(BootState.SELF_SIGNED, true))
        assertEquals(HealthState.GOOD, s(BootState.SELF_SIGNED, true, graphene))
        assertEquals("GrapheneOS, locked", check("system", quiet.copy(boot = ok(BootReport(BootState.SELF_SIGNED, true, graphene)))).found)
        assertEquals(HealthState.LOOK, s(BootState.SELF_SIGNED, false, graphene))
        assertNull(check("system").opens)
    }

    @Test fun callForwarding() {
        val off = check("call_forwarding")
        assertEquals(HealthState.COULD_NOT_CHECK, off.state)
        assertTrue("*#21#" in off.meaning && "*#62#" in off.meaning)
        assertTrue("*#21#" in check("call_forwarding", quiet.copy(forwarding = no(WhyNot.NEEDS_PERMISSION))).meaning)
        assertEquals(HealthState.LOOK, check("call_forwarding", quiet.copy(forwarding = ok(true))).state)
        val dial = HealthIntents.intents(off)
        assertEquals(HealthIntent("android.intent.action.DIAL", data = "tel:*%2321%23"), dial.first())
        assertTrue(dial.none { it.action == "android.settings.SETTINGS" })
        val tablet = check("call_forwarding", quiet.copy(forwarding = no(WhyNot.NOT_ON_THIS_PHONE)))
        assertEquals(emptyList(), HealthIntents.intents(tablet))
        assertNull(tablet.opens)
    }

    @Test fun biometrics() {
        assertEquals(HealthState.LOOK, check("new_biometric", quiet.copy(biometrics = ok(BiometricState.CHANGED))).state)
        assertEquals(HealthState.GOOD, check("new_biometric", quiet.copy(biometrics = ok(BiometricState.NONE_SET_UP))).state)
        val first = check("new_biometric", quiet.copy(biometrics = no(WhyNot.FIRST_SCAN)))
        assertEquals(HealthState.COULD_NOT_CHECK to WhyNot.FIRST_SCAN, first.state to first.why)
    }

    @Test fun updateAge() {
        assertEquals(HealthState.GOOD to "5 November 2026", check("security_update").let { it.state to it.found })
        assertEquals(HealthState.LOOK, check("security_update", quiet.copy(securityPatch = ok("2026-06-01"))).state)
        assertEquals(HealthState.GOOD, check("security_update", quiet.copy(securityPatch = ok("2026-07-01"))).state)
        // A clock set wrong is not the phone's fault.
        assertEquals(HealthState.GOOD, check("security_update", quiet.copy(securityPatch = ok("2027-03-01"))).state)
        assertEquals("1 October 2026", check("play_system_update", quiet.copy(playSystem = ok("2026-10"))).found)
        for (junk in listOf("", "unknown", "2026-13-01", "20261105", "2026-11-055"))
            assertEquals(HealthState.COULD_NOT_CHECK, check("security_update", quiet.copy(securityPatch = ok(junk))).state, junk)
        assertEquals(LocalDate.of(2026, 11, 1), PhoneHealth.parseDate("2026-11-01 (vendor)"))
    }

    @Test fun networkSettings() {
        assertEquals("Set to dns.example.net", check("private_dns", quiet.copy(privateDns = ok(PrivateDns("hostname", "dns.example.net")))).found)
        assertEquals(HealthState.GOOD, check("private_dns", quiet.copy(privateDns = ok(PrivateDns(null, null)))).state)
        assertEquals(HealthState.COULD_NOT_CHECK, check("private_dns", quiet.copy(privateDns = ok(PrivateDns("new_mode", null)))).state)
        assertEquals(HealthState.LOOK, check("proxy", quiet.copy(proxy = ok("10.0.0.2:8080"))).state)
        assertEquals("2 added: mitmproxy, Acme", check("ca_certificates", quiet.copy(userCerts = ok(listOf("mitmproxy", "Acme")))).found)
        assertTrue(check("ca_certificates", quiet.copy(userCerts = ok(listOf("a", "b", "c", "d")))).found.endsWith("a, b, c and 1 more"))
    }

    @Test fun playProtect() {
        assertEquals(HealthState.LOOK, check("play_protect", quiet.copy(playProtect = ok("-1"))).state)
        assertEquals(HealthState.COULD_NOT_CHECK, check("play_protect", quiet.copy(playProtect = ok(null))).state)
        assertEquals(HealthState.COULD_NOT_CHECK, check("play_protect", quiet.copy(playProtect = no(WhyNot.NOT_ON_THIS_PHONE))).state)
    }

    @Test fun rules() {
        assertEquals("Blocked: removing apps, erasing the phone", check("restrictions", quiet.copy(restrictions = ok(setOf("no_factory_reset", "no_uninstall_apps")))).found)
        // Advanced Protection sets this one, and it helps the owner.
        assertEquals(HealthState.GOOD, check("restrictions", quiet.copy(restrictions = ok(setOf("no_install_unknown_sources_globally")))).state)
    }

    @Test fun keyboards() {
        val typed = app("com.shop.keys", Power.KEYBOARD)
        assertEquals(HealthState.LOOK to "keys", check("keyboard", quiet.copy(keyboards = ok(Keyboards("com.shop.keys", setOf("com.shop.keys", "com.sys.messages")))), ordinary + typed).let { it.state to it.found })
        val spare = check("keyboard", quiet.copy(keyboards = ok(Keyboards("com.sys.messages", setOf("com.shop.keys", "com.sys.messages")))), ordinary + typed)
        assertEquals("messages, and 1 added" to listOf("com.shop.keys"), spare.found to spare.packages)
        assertEquals(HealthState.COULD_NOT_CHECK, check("keyboard", quiet.copy(keyboards = ok(Keyboards(null, emptySet())))).state)
    }

    @Test fun defaultAppsAndSimsAreNamedSoASwapShows() {
        assertEquals("Messages: messages, Phone: messages, Home screen: messages", check("default_apps").found)
        val swapped = listOf(app("com.sys.messages", Power.DEFAULT_PHONE, system = true), app("com.evil", Power.DEFAULT_SMS, source = InstallSource.FILE))
        assertEquals(HealthState.LOOK to listOf("com.evil"), check("default_apps", apps = swapped).let { it.state to it.packages })
        assertEquals("SIM 1: Telstra, SIM 2: Optus (eSIM)", check("sim", quiet.copy(sims = ok(Sims(listOf("Telstra", "Optus (eSIM)"), true)))).found)
        assertEquals(HealthState.LOOK, check("sim", quiet.copy(sims = ok(Sims(emptyList(), true)))).state)
        assertEquals(HealthState.GOOD, check("sim", quiet.copy(sims = ok(Sims(listOf("Telstra"), null)))).state)
    }

    @Test fun placesWeCannotSee() {
        assertEquals(HealthState.LOOK, check("other_profile", quiet.copy(spaces = ok(Spaces(1, true, true)))).state)
        assertEquals(HealthState.GOOD, check("other_users", quiet.copy(sdk = 33, spaces = ok(Spaces(0, false, true)))).state)
        assertEquals(HealthState.COULD_NOT_CHECK, check("other_users", quiet.copy(sdk = 35, spaces = ok(Spaces(0, false, true)))).state)
        assertTrue("main user" in check("other_users", quiet.copy(spaces = ok(Spaces(0, true, false)))).meaning)
    }

    /** Every wording at once: turn everything on, then make everything unreadable for every reason. */
    private fun everyOutcome(): List<HealthCheck> {
        val on = Power.entries.toTypedArray()
        val spy = listOf(app("com.sys", system = true), app("com.spy", *on, source = InstallSource.FILE, icon = IconState.NONE))
        val bad = quiet.copy(screenLock = ok(false), biometrics = ok(BiometricState.CHANGED), forwarding = ok(true), usbDebugging = ok("1"),
            boot = ok(BootReport(BootState.UNVERIFIED, false, "")), userCerts = ok(listOf("x")), playProtect = ok("0"), restrictions = ok(setOf("no_control_apps")),
            privateDns = ok(PrivateDns("hostname", null)), proxy = ok("h:1"), keyboards = ok(Keyboards("com.spy", emptySet())), securityPatch = ok("2020-01-01"),
            playSystem = ok("2020-01-01"), sims = ok(Sims(listOf("A"), true)), spaces = ok(Spaces(1, true, false)))
        val unread = WhyNot.entries.flatMap { w ->
            val n = no(w)
            PhoneHealth.checks(PhoneReadings(37, now, n, n, n, n, n, n, n, n, n, n, n, n, n, n, n, n, n), ordinary)
        }
        val boots = BootState.entries.flatMap { s -> listOf(true, false).map { check("system", quiet.copy(boot = ok(BootReport(s, it, "")))) } }
        return PhoneHealth.checks(quiet, ordinary) + PhoneHealth.checks(bad, spy) + PhoneHealth.checks(quiet, ordinary + app("com.shop", *on)) + unread + boots
    }

    @Test fun wording() {
        val banned = Regex("""\b(clean|safe|protected|all clear|infected|hacked|threat|danger|dangerous)\b""", RegexOption.IGNORE_CASE)
        for (c in everyOutcome()) {
            for (t in listOf(c.title, c.found, c.meaning)) {
                assertTrue(t.isNotBlank(), c.id)
                assertNull(banned.find(t.replace("safe mode", "")), "${c.id}: $t")
                assertFalse('\u2014' in t || '!' in t, "${c.id}: $t")
            }
            if (c.state == HealthState.LOOK) assertTrue(c.meaning.endsWith("?"), "${c.id} must end with a question: ${c.meaning}")
            if (c.state == HealthState.COULD_NOT_CHECK) assertNotNull(c.why, c.id) else assertNull(c.why, c.id)
        }
    }

    @Test fun everyCheckHasScreensExceptTheOneWithout() {
        for (c in PhoneHealth.checks(quiet, ordinary)) {
            val list = HealthIntents.intents(c)
            if (c.id == "system") assertTrue(list.isEmpty()) else assertTrue(list.isNotEmpty(), c.id)
            assertTrue(list.all { (it.action != null) != (it.component != null) }, c.id)
            assertEquals(list.firstOrNull()?.let { it.component ?: it.action }, c.opens)
        }
    }
}
