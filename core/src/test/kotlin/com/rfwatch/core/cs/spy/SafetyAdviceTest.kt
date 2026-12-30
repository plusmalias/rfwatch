package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyAdviceTest {
    private fun app(level: VerdictLevel, category: ThreatCategory? = null, strength: MatchStrength = MatchStrength.STRONG, profile: AppProfile = AppProfile("a.b", "App")) = AppReport(
        profile, AppIdentity(),
        listOfNotNull(category?.let { IndicatorMatch(IndicatorKind.PACKAGE, "a.b", FamilyInfo("Fam", it), strength) }),
        SpyVerdict(level, 0, "", emptyList()),
    )

    private fun report(vararg apps: AppReport) = ScanReport(
        0, DbInfo("2026-12-28", emptyMap(), 0), apps.toList(), emptyList(),
        Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS), Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN), Reading.NotRead(WhyNot.FIRST_SCAN), emptyList(),
    )

    private fun Advice.words() = (listOfNotNull(heading, text, warning) + (steps + removal).flatMap { listOf(it.title, it.text) } + contacts.flatMap { listOf(it.name, it.reach, it.about) }).joinToString("\n")

    @Test fun ordinaryAppsGetNoAdvice() {
        assertNull(SafetyAdvice.forApp(app(VerdictLevel.ORDINARY)))
        assertNull(SafetyAdvice.forReport(report(app(VerdictLevel.ORDINARY))))
        assertNull(SafetyAdvice.forReport(report()))
    }

    @Test fun anythingAPartnerCouldInstallIsNeverRemovedFirst() {
        // The list's hacking tools are a remote control payload and the apps police leave behind: proof, both of them.
        listOf(ThreatCategory.STALKERWARE, ThreatCategory.RAT, ThreatCategory.HACKTOOL, ThreatCategory.OTHER, null).forEach {
            val a = SafetyAdvice.forApp(app(VerdictLevel.KNOWN_SPYWARE, it))!!
            assertEquals("Don't remove it yet", a.heading)
            assertEquals("Remove it when you're ready", a.steps.last().title)
            assertTrue(SafetyAdvice.RESPECT in a.contacts)
        }
        // The kind comes from a strong match only: a weak "banker" name must not lead to "Remove this app".
        assertEquals("Don't remove it yet", SafetyAdvice.forApp(app(VerdictLevel.KNOWN_SPYWARE, ThreatCategory.BANKER, MatchStrength.WEAK))!!.heading)
    }

    /** Spyware that reads files or the screen can see a saved record, so the way that leaves nothing behind comes first. */
    @Test fun savingWarnsThatTheFileCanBeSeen() {
        val step = SafetyAdvice.forApp(app(VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STALKERWARE))!!.steps.first { it.title == "Save a record" }
        assertTrue(step.text, step.text.startsWith("Photos of these pages, taken with another phone") && "may see the file too" in step.text)
    }

    /** Several kinds on the list only push ads or sign people up to paid texts. */
    @Test fun adsAreNotCalledTheft() = assertFalse("steal" in SafetyAdvice.forApp(app(VerdictLevel.KNOWN_SPYWARE, ThreatCategory.ADWARE))!!.words())

    @Test fun governmentSpywareKeepsThePhoneAsItIs() =
        listOf(ThreatCategory.MERCENARY, ThreatCategory.STATE).forEach {
            assertEquals("Keep this phone as it is", SafetyAdvice.forApp(app(VerdictLevel.KNOWN_SPYWARE, it))!!.heading)
        }

    /** These are on our list for certain, so "many ordinary apps look like this" would be wrong. */
    @Test fun unwantedAppsGetTheirOwnAdvice() {
        for (c in listOf(ThreatCategory.ADWARE, ThreatCategory.HACKTOOL, ThreatCategory.OTHER)) {
            val a = SafetyAdvice.forApp(app(VerdictLevel.LOOK, c))!!
            assertFalse("$c", "Many ordinary apps" in a.text)
            assertTrue("$c", SafetyAdvice.RESPECT in a.contacts)
            assertEquals("Work out what it is first", SafetyAdvice.forApp(app(VerdictLevel.LOOK, c, MatchStrength.WEAK))!!.heading)
        }
        assertEquals("Work out who put it here", SafetyAdvice.forApp(app(VerdictLevel.LOOK, ThreatCategory.HACKTOOL))!!.heading)
        assertEquals("a hacking tool comes before ads", "Work out who put it here", SafetyAdvice.forReport(report(app(VerdictLevel.LOOK, ThreatCategory.ADWARE), app(VerdictLevel.LOOK, ThreatCategory.HACKTOOL)))!!.heading)
    }

    @Test fun theMostCarefulAdviceWinsForTheWholeScan() {
        val banker = app(VerdictLevel.KNOWN_SPYWARE, ThreatCategory.BANKER)
        val stalker = app(VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STALKERWARE)
        assertEquals("Remove this app", SafetyAdvice.forReport(report(app(VerdictLevel.LOOK), banker))!!.heading)
        assertEquals("Don't remove it yet", SafetyAdvice.forReport(report(banker, stalker))!!.heading)
        assertEquals("Keep this phone as it is", SafetyAdvice.forReport(report(banker, stalker, app(VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STATE)))!!.heading)
        assertEquals("Did you set it up?", SafetyAdvice.forReport(report(app(VerdictLevel.LOOK), app(VerdictLevel.KNOWN_DUAL_USE, ThreatCategory.PARENTAL)))!!.heading)
    }

    @Test fun removalFollowsThePowersTheAppHas() {
        fun titles(p: AppProfile) = SafetyAdvice.removal(p).map { it.title }
        val none = Power.entries.associateWith { PowerState.OFF }
        val plain = titles(AppProfile("a.b", "App", powers = none))
        assertFalse("Turn off device admin" in plain)
        assertFalse("Turn off accessibility" in plain)
        assertTrue("Uninstall the app" in plain)

        val admin = titles(AppProfile("a.b", "App", powers = none + (Power.DEVICE_ADMIN to PowerState.ON) + (Power.ACCESSIBILITY to PowerState.UNKNOWN)))
        assertTrue(admin.indexOf("Turn off device admin") in 0 until admin.indexOf("Uninstall the app"))
        assertTrue("Turn off accessibility" in admin) // Android wouldn't say, so the step stays
        assertTrue("Turn off device admin" in titles(AppProfile("a.b", "App"))) // powers never read

        assertTrue("Turn the app off" in titles(AppProfile("a.b", "App", isSystem = true)))
        assertEquals("This phone or profile is managed by the app", titles(AppProfile("a.b", "App", powers = none + (Power.DEVICE_OWNER to PowerState.ON))).first())
    }

    /** The steps wait behind a tap. That someone may notice must be read without one. */
    @Test fun everyCardThatSaysHowToRemoveWarnsInViewThatItCanBeNoticed() {
        for (l in VerdictLevel.entries) for (c in ThreatCategory.entries + null) for (s in MatchStrength.entries) {
            val a = SafetyAdvice.forApp(app(l, c, s)) ?: continue
            assertTrue("$l $c", a.removal.isNotEmpty())
            assertTrue("$l $c: ${a.text}", "may notice" in a.text + a.warning.orEmpty())
        }
    }

    @Test fun wordsStayWithinTheHouseStyle() {
        val all = VerdictLevel.entries.flatMap { l -> (ThreatCategory.entries + null).mapNotNull { c -> SafetyAdvice.forApp(app(l, c)) } }.joinToString("\n") { it.words() }
        assertNull(BANNED.find(all)?.value)
        assertFalse('\u2014' in all)
        assertFalse("0458" in all) // only seen second-hand
        assertNotNull(Regex("\\b000\\b").find(all))
    }
}

/** Words the app never uses about a result. "danger" is allowed in safety advice only. */
internal val BANNED = Regex("\\b(clean|safe|protected|all clear|infected|hacked|threat)\\b", RegexOption.IGNORE_CASE)
