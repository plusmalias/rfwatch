package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.ChangeLevel.LISTED
import com.rfwatch.core.cs.spy.ChangeLevel.LOOK_NOW
import com.rfwatch.core.cs.spy.ChangeLevel.WORTH_A_LOOK
import com.rfwatch.core.cs.spy.ChangeType.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DAY = 24 * 3600_000L
private const val T0 = 1_760_000_000_000L
private const val CERT_A = "AA11"
private const val CERT_B = "BB22"
private const val P = "android.permission."

class ScanDiffTest {

    private val allOff = Power.entries.associateWith { PowerState.OFF }

    private fun app(
        pkg: String = "com.example.app", source: InstallSource = InstallSource.PLAY, installed: Long = T0 - 100 * DAY,
        certs: List<String> = listOf(CERT_A), icon: IconState = IconState.VISIBLE, system: Boolean = false, enabled: Boolean = true,
        granted: Set<String> = emptySet(), requested: Set<String> = granted + "android.permission.INTERNET", version: Long = 1,
        vararg powers: Pair<Power, PowerState>,
    ) = AppProfile(
        packageName = pkg, label = pkg.substringAfterLast('.'), versionCode = version, isSystem = system, enabled = enabled, icon = icon,
        install = InstallInfo(if (system) InstallSource.BUILT_IN else source, null, installed, installed), certSha256 = certs,
        requested = requested, granted = granted, powers = allOff + powers,
    )

    private fun check(id: String, state: HealthState, found: String, packages: List<String> = emptyList()) =
        HealthCheck(id, id, state, found, "", packages = packages)

    private fun snap(vararg apps: AppProfile, at: Long = T0, health: List<HealthCheck> = emptyList(), scanner: Int = 1, system: String = "b1") =
        ScanSnapshot.of(apps.toList(), health, at, scanner, system)

    private fun changes(old: ScanSnapshot, new: ScanSnapshot) = ScanDiff.diff(old, new).changes
    private fun changes(old: AppProfile, new: AppProfile) = changes(snap(old), snap(new, at = T0 + DAY))
    private fun List<AppChange>.brief() = map { it.type to it.level }

    // ---- Starting point ----

    @Test fun firstScanIsAStartingPointAndReportsNothing() {
        assertEquals(ChangeReport(null, emptyList()), ScanDiff.diff(null, snap(app())))
    }

    @Test fun nothingChanged() {
        val r = ScanDiff.diff(snap(app()), snap(app(), at = T0 + DAY))
        assertEquals(T0, r.sinceMs)
        assertEquals(emptyList<AppChange>(), r.changes)
    }

    @Test fun anUpdateOrANewNameIsNotAChange() {
        assertEquals(emptyList<AppChange>(), changes(app(), app(version = 9).copy(label = "Renamed")))
    }

    // ---- New, gone and reinstalled apps ----

    @Test fun newStoreAppIsOnlyListed() {
        val c = changes(snap(), snap(app(granted = setOf(P + "RECORD_AUDIO", P + "CAMERA")))).single()
        assertEquals(INSTALLED to LISTED, c.type to c.level)
        assertEquals("New app: from the Play Store, can use the mic", ScanDiff.sentence(c))
    }

    @Test fun newAppLevels() {
        fun level(a: AppProfile) = changes(snap(), snap(a)).single().level
        assertEquals("hidden, not from a store", LOOK_NOW, level(app(source = InstallSource.FILE, icon = IconState.NONE)))
        assertEquals("hidden, origin not known", LOOK_NOW, level(app(source = InstallSource.UNKNOWN, icon = IconState.SWITCHED_OFF)))
        assertEquals("Google adds helpers with no icon", WORTH_A_LOOK, level(app(icon = IconState.NONE)))
        assertEquals("from a file", WORTH_A_LOOK, level(app(source = InstallSource.FILE)))
        assertEquals("from a computer", WORTH_A_LOOK, level(app(source = InstallSource.COMPUTER)))
        assertEquals("F-Droid and the like", LISTED, level(app(source = InstallSource.OTHER_STORE)))
        assertEquals("reads the screen", LOOK_NOW, level(app(powers = arrayOf(Power.ACCESSIBILITY to PowerState.ON))))
        assertEquals("offers it, but it's off", LISTED, level(app(powers = arrayOf(Power.ACCESSIBILITY to PowerState.AVAILABLE))))
        assertEquals("location in the background", WORTH_A_LOOK, level(app(granted = setOf(P + "ACCESS_BACKGROUND_LOCATION"))))
        assertEquals("built in, no icon is normal", LISTED, level(app(system = true, icon = IconState.NONE)))
    }

    @Test fun newAppSaysWhereItCameFromAndWhatItCanDo() {
        val c = changes(snap(), snap(app(
            source = InstallSource.FILE, icon = IconState.NONE, granted = setOf(P + "READ_SMS", P + "RECORD_AUDIO", P + "CAMERA"),
            powers = arrayOf(Power.OVERLAY to PowerState.ON, Power.NOTIFICATIONS to PowerState.ON),
        ))).single()
        assertEquals("from a file, no icon, can read your notifications, can draw over other apps, can read your text messages, and 1 more", c.after)
    }

    @Test fun removedApp() {
        assertEquals(listOf(REMOVED to LISTED), changes(snap(app()), snap()).brief())
        assertEquals("a hidden app someone took off again", listOf(REMOVED to WORTH_A_LOOK),
            changes(snap(app(source = InstallSource.FILE, icon = IconState.NONE)), snap()).brief())
    }

    @Test fun reinstalledAppIsNotNewAndNotRemoved() {
        val c = changes(app(), app(installed = T0 + 5, source = InstallSource.PLAY)).single()
        assertEquals(REINSTALLED to LISTED, c.type to c.level)
        assertEquals(listOf(REINSTALLED to WORTH_A_LOOK, SOURCE_CHANGED to WORTH_A_LOOK),
            changes(app(), app(installed = T0 + 5, source = InstallSource.FILE)).brief())
    }

    @Test fun reinstalledWhileTheClockWasSetBackIsStillNoticed() {
        assertEquals(listOf(REINSTALLED to LISTED), changes(app(), app(installed = T0 - 900 * DAY)).brief())
    }

    @Test fun missingInstallTimesAndBuiltInAppsAreNeverReinstalled() {
        assertEquals(emptyList<AppChange>(), changes(app(), app(installed = 0)))
        assertEquals(emptyList<AppChange>(), changes(app(installed = -1), app()))
        assertEquals(emptyList<AppChange>(), changes(app(system = true), app(system = true, installed = T0 + 5)))
    }

    // ---- Powers ----

    @Test fun powerSwitchedOnAndOff() {
        val off = app(powers = arrayOf(Power.ACCESSIBILITY to PowerState.AVAILABLE))
        val on = app(powers = arrayOf(Power.ACCESSIBILITY to PowerState.ON))
        assertEquals(listOf(POWER_ON to LOOK_NOW), changes(off, on).brief())
        assertEquals(listOf(POWER_OFF to LISTED), changes(on, off).brief())
        assertEquals("Can now use accessibility access, which can let it read your screen", ScanDiff.sentence(changes(off, on).single()))
        assertEquals("offered or not, it's off", emptyList<AppChange>(), changes(off, app()))
    }

    @Test fun anUnreadPowerIsNeverAChange() {
        for (p in Power.entries) for (known in listOf(PowerState.ON, PowerState.OFF, PowerState.AVAILABLE)) {
            val read = app(powers = arrayOf(p to known))
            val unread = app(powers = arrayOf(p to PowerState.UNKNOWN))
            assertEquals("$p $known, then unread", emptyList<AppChange>(), changes(read, unread))
            assertEquals("$p unread, then $known", emptyList<AppChange>(), changes(unread, read))
        }
        val noAnswerAtAll = app().copy(powers = emptyMap())
        assertEquals(emptyList<AppChange>(), changes(noAnswerAtAll, app(powers = arrayOf(Power.VPN to PowerState.ON))))
    }

    @Test fun builtInAppsRankOneStepLower() {
        fun level(p: Power) = changes(app(system = true), app(system = true, powers = arrayOf(p to PowerState.ON))).single().level
        assertEquals(WORTH_A_LOOK, level(Power.DEVICE_ADMIN))
        assertEquals(LISTED, level(Power.USAGE_ACCESS))
    }

    // ---- Permissions ----

    @Test fun permissionSwitchedOnAndOff() {
        val asks = setOf(P + "READ_SMS")
        val c = changes(app(requested = asks), app(requested = asks, granted = asks)).single()
        assertEquals(PERMISSION_ON to WORTH_A_LOOK, c.type to c.level)
        assertEquals("Can now read your text messages", ScanDiff.sentence(c))
        assertEquals("Can no longer read your text messages", ScanDiff.sentence(changes(app(requested = asks, granted = asks), app(requested = asks)).single()))
    }

    @Test fun twoPermissionsForOneThingAreOneChange() {
        val both = setOf(P + "ACCESS_FINE_LOCATION", P + "ACCESS_COARSE_LOCATION")
        assertEquals(1, changes(app(requested = both), app(requested = both, granted = both)).size)
        assertEquals("precise to approximate", 0, changes(app(requested = both, granted = both), app(requested = both, granted = setOf(P + "ACCESS_COARSE_LOCATION"))).size)
    }

    @Test fun ordinaryPermissionsAreIgnored() {
        assertEquals(emptyList<AppChange>(), changes(app(), app(granted = setOf(P + "VIBRATE", "com.example.app.OWN"))))
    }

    @Test fun anEmptyPermissionListIsAFailedReadUnlessTheAppWasUpdated() {
        val sms = setOf(P + "READ_SMS")
        val unread = app(requested = emptySet())
        assertEquals(emptyList<AppChange>(), changes(app(granted = sms), unread))
        assertEquals(emptyList<AppChange>(), changes(unread, app(granted = sms)))
        assertEquals("an update that starts asking", listOf(PERMISSION_ON to WORTH_A_LOOK), changes(unread, app(granted = sms, version = 2)).brief())
    }

    /** When Android won't give an app's details, its permission list and its certificate are both empty. */
    @Test fun anAppWhoseDetailsCouldNotBeReadGainsAndLosesNothing() {
        val sms = setOf(P + "READ_SMS")
        val read = app(granted = sms, powers = arrayOf(Power.OVERLAY to PowerState.ON))
        val noDetails = app(requested = emptySet(), certs = emptyList())
        assertEquals("read, then not", emptyList<AppChange>(), changes(read, noDetails))
        assertEquals("not read, then read", emptyList<AppChange>(), changes(noDetails, read))
        assertEquals("and updated in between", emptyList<AppChange>(), changes(noDetails, app(granted = sms, version = 2)))
    }

    // ---- Certificate, icon, source ----

    /** The reader calls an app's icon visible when Android wouldn't say, and puts that in its gaps. */
    @Test fun iconsThatCouldNotBeReadAreNotBackAndThenGone() {
        val hidden = app(icon = IconState.NONE)
        for (gap in listOf(Gap(AppRules.ICONS_GAP, WhyNot.FAILED), Gap(AppRules.ICONS_GAP, WhyNot.FAILED, listOf(hidden.packageName)))) {
            val first = snap(hidden)
            val unread = ScanSnapshot.of(listOf(app()), emptyList(), T0 + DAY, 1, "b1", listOf(gap)).fillGapsFrom(first)
            assertEquals(emptyList<AppChange>(), changes(first, unread))
            assertEquals(emptyList<AppChange>(), changes(unread, snap(hidden, at = T0 + 2 * DAY)))
        }
        val otherApp = Gap(AppRules.ICONS_GAP, WhyNot.FAILED, listOf("com.other"))
        assertEquals(IconState.VISIBLE, ScanSnapshot.of(listOf(app()), emptyList(), T0, gaps = listOf(otherApp)).apps.single().icon)
    }

    @Test fun certificateChanged() {
        val c = changes(app(), app(certs = listOf(CERT_B))).single()
        assertEquals(CERT_CHANGED to LOOK_NOW, c.type to c.level)
        assertEquals(CERT_A to CERT_B, c.before to c.after)
    }

    @Test fun aNewKeySignedOffByTheOldOneIsNotAChange() {
        assertEquals(emptyList<AppChange>(), changes(app(), app(certs = listOf(CERT_B, CERT_A))))
        assertEquals(emptyList<AppChange>(), changes(app(certs = listOf(CERT_A, CERT_B)), app(certs = listOf(CERT_B, CERT_A))))
        assertEquals("letter case", emptyList<AppChange>(), changes(app(certs = listOf("aa11")), app()))
        assertEquals("unread", emptyList<AppChange>(), changes(app(), app(certs = emptyList())))
        assertEquals("unread", emptyList<AppChange>(), changes(app(certs = emptyList()), app()))
    }

    @Test fun aSharedOldKeyDoesNotExcuseADifferentSigner() {
        assertEquals(listOf(CERT_CHANGED to LOOK_NOW), changes(app(certs = listOf(CERT_A, "CC33")), app(certs = listOf(CERT_B, "CC33"))).brief())
    }

    @Test fun builtInCertificateMattersMostWhenTheSystemWasNotUpdated() {
        val old = app(system = true); val new = app(system = true, certs = listOf(CERT_B))
        assertEquals(listOf(CERT_CHANGED to LOOK_NOW), changes(snap(old), snap(new)).brief())
        assertEquals(listOf(CERT_CHANGED to WORTH_A_LOOK), changes(snap(old), snap(new, system = "b2")).brief())
    }

    @Test fun iconGoneAndBack() {
        assertEquals(listOf(ICON_GONE to LOOK_NOW), changes(app(), app(icon = IconState.NONE)).brief())
        assertEquals(listOf(ICON_BACK to LISTED), changes(app(icon = IconState.SWITCHED_OFF), app()).brief())
        assertEquals("hidden either way", emptyList<AppChange>(), changes(app(icon = IconState.NONE), app(icon = IconState.SWITCHED_OFF)))
        assertEquals("switched off by the owner", emptyList<AppChange>(), changes(app(), app(icon = IconState.NONE, enabled = false)))
    }

    @Test fun installSourceChanged() {
        val c = changes(app(), app(source = InstallSource.FILE)).single()
        assertEquals(SOURCE_CHANGED to WORTH_A_LOOK, c.type to c.level)
        assertEquals("Now from a file. Before: from the Play Store", ScanDiff.sentence(c))
        assertEquals(listOf(SOURCE_CHANGED to LISTED), changes(app(source = InstallSource.FILE), app()).brief())
        assertEquals(emptyList<AppChange>(), changes(app(), app(source = InstallSource.UNKNOWN)))
        assertEquals(emptyList<AppChange>(), changes(app(source = InstallSource.UNKNOWN), app()))
    }

    // ---- The phone ----

    private fun phone(old: HealthCheck, new: HealthCheck, scanner: Int = 1) =
        changes(snap(health = listOf(old)), snap(health = listOf(new), scanner = scanner))

    @Test fun phoneSettingChanged() {
        val c = phone(check("adb", HealthState.GOOD, "Off"), check("adb", HealthState.LOOK, "On")).single()
        assertEquals(AppChange(":phone:adb", "adb", PHONE_SETTING, "Off", "On", WORTH_A_LOOK, T0), c)
        assertEquals(LOOK_NOW, phone(check("a", HealthState.LOOK, "x"), check("a", HealthState.RISK, "y")).single().level)
        assertEquals(LISTED, phone(check("a", HealthState.RISK, "x"), check("a", HealthState.GOOD, "y")).single().level)
    }

    @Test fun phoneCheckThatFailedIsNotAChange() {
        val good = check("a", HealthState.GOOD, "Off"); val failed = check("a", HealthState.COULD_NOT_CHECK, "")
        assertEquals(emptyList<AppChange>(), phone(good, failed))
        assertEquals(emptyList<AppChange>(), phone(failed, check("a", HealthState.RISK, "On")))
        assertEquals("a check this version adds", emptyList<AppChange>(), phone(good, check("b", HealthState.RISK, "On")))
    }

    @Test fun sameStateDifferentFinding() {
        assertEquals(WORTH_A_LOOK, phone(check("ca", HealthState.LOOK, "1 certificate"), check("ca", HealthState.LOOK, "2 certificates")).single().level)
        assertEquals(LISTED, phone(check("dns", HealthState.GOOD, "Automatic"), check("dns", HealthState.GOOD, "Off")).single().level)
        assertEquals("only older", emptyList<AppChange>(), phone(check("p", HealthState.LOOK, "Last update 3 weeks ago"), check("p", HealthState.LOOK, "Last update 2 months ago")))
        assertEquals("reworded by a new version of RF Watch", emptyList<AppChange>(), phone(check("dns", HealthState.GOOD, "Off"), check("dns", HealthState.GOOD, "Switched off"), scanner = 2))
    }

    /** An update that has only got old, or a stricter new version of RF Watch: nobody touched the phone. */
    @Test fun aCheckThatIsJudgedDifferentlyIsNotShownAsASettingThatMoved() {
        val fresh = check("patch", HealthState.GOOD, "5 June 2026"); val old = check("patch", HealthState.LOOK, "5 June 2026")
        val c = phone(fresh, old).single()
        assertEquals(WORTH_A_LOOK to null, c.level to c.before)
        assertEquals("Worth a look now: 5 June 2026", ScanDiff.sentence(c))
        assertEquals("judged by a new version of RF Watch", emptyList<AppChange>(), phone(fresh, old, scanner = 2))
        assertEquals("back to ordinary", emptyList<AppChange>(), phone(old, fresh))
    }

    @Test fun checksThatListAppsAreNotReportedTwice() {
        val none = check("a11y", HealthState.GOOD, "None"); val one = check("a11y", HealthState.LOOK, "1 app", listOf("com.example.app"))
        assertEquals(emptyList<AppChange>(), phone(none, one))
        assertEquals(emptyList<AppChange>(), phone(one, none))
    }

    // ---- Order ----

    @Test fun aSystemUpdateDoesNotBuryOneNewHiddenApp() {
        val before = (1..60).map { app("com.android.part$it", system = true) }
        val after = before.map {
            it.copy(certSha256 = listOf(CERT_B), versionCode = 2, install = it.install.copy(firstInstallMs = T0), icon = IconState.NONE,
                powers = it.powers + (Power.ACCESSIBILITY to PowerState.ON), granted = setOf(P + "READ_SMS"))
        }
        for (source in listOf(InstallSource.FILE, InstallSource.PLAY)) {
            val hidden = app("zz.hidden.app", source = source, icon = IconState.NONE, installed = T0 + 1)
            val r = changes(snap(*before.toTypedArray()), snap(*after.toTypedArray(), hidden, at = T0 + DAY, system = "b2"))
            assertEquals("$source", "zz.hidden.app", r.first().packageName)
            assertTrue(r.size > 200)
            assertFalse(r.drop(1).any { it.level == LOOK_NOW })
        }
    }

    @Test fun worstFirstWhateverOrderAndroidListsAppsIn() {
        val old = snap(app("a.a"), app("a.b"), app("a.c"))
        val new = arrayOf(
            app("a.a", granted = setOf(P + "CAMERA")), app("a.b", powers = arrayOf(Power.VPN to PowerState.ON)), app("a.c", certs = listOf(CERT_B)),
        )
        val expected = listOf(LOOK_NOW, WORTH_A_LOOK, LISTED)
        assertEquals(expected, changes(old, snap(*new)).map { it.level })
        assertEquals(changes(old, snap(*new)), changes(old, snap(*new.reversedArray())))
    }

    @Test fun clockSetBackwards() {
        val r = ScanDiff.diff(snap(app(), at = T0), snap(app(), app("b.b"), at = T0 - 30 * DAY))
        assertEquals("never says it compared with the future", T0 - 30 * DAY, r.sinceMs)
        assertEquals(listOf(INSTALLED), r.changes.map { it.type })
    }

    // ---- Filling gaps ----

    @Test fun aChangeEitherSideOfAnUnreadScanIsStillNoticed() {
        val p = Power.ACCESSIBILITY
        val first = snap(app(powers = arrayOf(p to PowerState.OFF)))
        val second = snap(app(powers = arrayOf(p to PowerState.UNKNOWN)), at = T0 + DAY).fillGapsFrom(first)
        assertEquals(emptyList<AppChange>(), changes(first, second))
        assertEquals(listOf(POWER_ON to LOOK_NOW), changes(second, snap(app(powers = arrayOf(p to PowerState.ON)), at = T0 + 2 * DAY)).brief())
    }

    @Test fun everyUnreadValueIsFilled() {
        val full = snap(app(granted = setOf(P + "READ_SMS"), powers = arrayOf(Power.VPN to PowerState.ON)), health = listOf(check("a", HealthState.LOOK, "On")))
        val bare = app(source = InstallSource.UNKNOWN, installed = 0, certs = emptyList(), enabled = false, requested = emptySet()).copy(powers = emptyMap())
        val filled = snap(bare, at = T0 + DAY, health = listOf(check("a", HealthState.COULD_NOT_CHECK, ""))).fillGapsFrom(full)
        assertEquals(full.copy(atMs = T0 + DAY), filled)
        assertEquals("a check left out of this scan is kept too", full.health, snap(app()).fillGapsFrom(full).health)
    }

    @Test fun aFreshInstallTakesNothingFromTheOldOne() {
        val old = snap(app(powers = arrayOf(Power.VPN to PowerState.ON)))
        val new = snap(app(installed = T0 + 5, powers = arrayOf(Power.VPN to PowerState.UNKNOWN))).fillGapsFrom(old)
        assertTrue(Power.VPN in new.apps.single().unread)
        assertTrue(new.apps.single().on.isEmpty())
    }

    @Test fun anAppAndroidLeftOutIsKeptWhenItIsStillThere() {
        val old = snap(app("a.a"), app("a.b"))
        val asked = ArrayList<String>()
        val new = snap(app("a.a")).fillGapsFrom(old) { asked += it; true }
        assertEquals(listOf("a.b"), asked)
        assertEquals(emptyList<AppChange>(), changes(old, new))
        assertEquals(listOf(REMOVED to LISTED), changes(old, snap(app("a.a")).fillGapsFrom(old) { false }).brief())
    }

    @Test fun somethingThisVersionStartedLookingAtIsNotNews() {
        val on = app(granted = setOf(P + "READ_SMS"), powers = arrayOf(Power.VPN to PowerState.ON))
        val old = snap(app()).copy(powersKnown = Power.entries.toSet() - Power.VPN, accessKnown = SensitiveAccess.entries.toSet() - SensitiveAccess.MESSAGES)
        assertEquals(emptyList<AppChange>(), changes(old, snap(on)))
        // The same when the first scan of the new version couldn't read the app either.
        val between = snap(app(requested = emptySet()).copy(powers = emptyMap())).fillGapsFrom(old)
        assertEquals(emptyList<AppChange>(), changes(between, snap(on)))
        assertEquals(emptyList<AppChange>(), changes(snap().fillGapsFrom(old) { true }, snap(on)))
    }

    // ---- Words ----

    @Test fun wordsAreFitForAPerson() {
        val banned = Regex("""\b(clean|safe|protected|all clear|infected|hacked|threat|danger)\b|[!\u2014]""", RegexOption.IGNORE_CASE)
        val said = Power.entries.map { ScanDiff.wordsFor(it) } + SensitiveAccess.entries.map { it.words } + InstallSource.entries.map { ScanDiff.sourceWords(it) } +
            ChangeType.entries.map { ScanDiff.sentence(AppChange("a", "A", it, "x", "y", LISTED, 0)) } + ScanFile.DAMAGED + ScanFile.FROM_NEWER
        for (s in said) assertNull(s, banned.find(s))
        assertEquals("no wording used twice", Power.entries.size, Power.entries.map { ScanDiff.wordsFor(it) }.toSet().size)
    }
}
