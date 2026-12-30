package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.InstallSource.*
import com.rfwatch.core.cs.spy.VerdictLevel.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Addresses in the code, add-on files, hidden and removed apps, and the small signs. */
class SpyScorerSignsTest {

    private val now = 1_800_000_000_000L
    private val sampleKey = "61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81"

    private fun app(source: InstallSource = PLAY, on: Set<Power> = emptySet(), vararg perms: String = arrayOf("INTERNET")) = AppProfile(
        "com.example.app", "Example", install = InstallInfo(source, firstInstallMs = now - 200 * 24 * 3600_000L), hashes = Reading.Read(ApkHashes("a", "b", "c")),
        requested = perms.map { "android.permission.$it" }.toSet(), granted = perms.map { "android.permission.$it" }.toSet(),
        powers = Power.entries.associateWith { if (it in on) PowerState.ON else PowerState.OFF },
    )

    private fun judge(a: AppProfile, vararg m: IndicatorMatch, id: AppIdentity = AppIdentity()) = SpyScorer.assess(a, m.toList(), id, now)
    private val real = AppIdentity(cert = CertCheck.MATCHES, confirmed = true)

    private fun address(family: String = "ExampleSpy", c: ThreatCategory = ThreatCategory.STALKERWARE, strong: Boolean = true, year: Int? = 2026, old: Boolean = false, families: Int = 1) =
        AddressMatch("$family.example".lowercase(), FamilyInfo(family, c), if (strong) MatchStrength.STRONG else MatchStrength.WEAK, year, old, families)
    private fun AppProfile.with(vararg a: AddressMatch) = copy(addresses = Reading.Read(a.toList()))
    private fun SpyVerdict.points(part: String) = evidence.filter { part in it.text }.also { assertTrue("$part: $evidence", it.isNotEmpty()) }.sumOf { it.points }
    private fun SpyVerdict.words() = (evidence.map { it.text } + headline).joinToString("\n")

    // ---- Addresses

    @Test fun aListedAddressIsWorthALookAndNeverMore() {
        for (c in ThreatCategory.entries) for (source in InstallSource.entries) {
            val v = judge(app(source).with(address(c = c), address("Second", c), address("Third", c)))
            assertEquals("$c $source", LOOK, v.level)
            assertEquals("30 points for all of them", 30, v.points("internet address"))
            assertTrue(v.words(), "isn't proof" in v.words())
        }
        assertEquals("Holds an address that is on the known list", judge(app().with(address())).headline)
        assertEquals("a well-known app that Play vouches for only by name", LOOK, judge(app().with(address()), id = AppIdentity(confirmed = true)).level)
        assertEquals("what it can do is said first", "Can follow your location", judge(app(FILE, perms = arrayOf("ACCESS_BACKGROUND_LOCATION")).with(address())).headline)
    }

    @Test fun honestKindsAreNamedCalmly() {
        for (c in ThreatCategory.entries.filter { it.honest }) for (name in listOf("Example", "Call recorder apps")) {
            val v = judge(app().with(address(name, c)))
            assertEquals(LOOK, v.level)
            assertFalse(v.words(), Regex("(?i)spyware|malware|stalk|harmful").containsMatchIn(v.words()))
        }
    }

    @Test fun weakAndOldAddressesAreShownAndNotCounted() {
        val plain = judge(app())
        for ((a, why) in listOf(address(strong = false) to "Honest apps can use", address(year = 2014, old = true) to "last seen in use in 2014", address(year = null, old = true) to "doesn't say when")) {
            val v = judge(app().with(a))
            assertEquals(ORDINARY, v.level)
            assertEquals(plain.score, v.score)
            assertEquals(0, v.points(why))
        }
    }

    @Test fun anAppThatCarriesAListIsNotPointedAt() {
        val five = Array(5) { address("Family$it", families = 5) }
        val v = judge(app().with(*five))
        assertEquals(ORDINARY, v.level)
        assertEquals(EvidenceGroup.ORIGIN, v.evidence.single { "5 different names" in it.text }.group)
        assertFalse(v.words(), "family0.example" in v.words())
        assertEquals("no credit for it either", judge(app(FILE)).score, judge(app(FILE).with(*five)).score)
        assertEquals("four is still counted", LOOK, judge(app().with(*Array(4) { address("Family$it", families = 4) })).level)
    }

    @Test fun onlyTheRealMakerOrTheUntouchedPhoneIsExempt() {
        assertEquals(ORDINARY, judge(app().with(address()), id = real).level)
        val builtIn = app(BUILT_IN).copy(isSystem = true, signedByPlatform = true)
        assertEquals(ORDINARY, judge(builtIn.with(address())).level)
        assertEquals("replaced since", LOOK, judge(builtIn.copy(isUpdatedSystem = true).with(address())).level)
        assertEquals("not the phone maker's", LOOK, judge(builtIn.copy(signedByPlatform = false, startVerified = true).with(address())).level)
        assertEquals("only the same maker as another app", LOOK, judge(app().with(address()), id = AppIdentity(sameMaker = true)).level)
    }

    @Test fun anAddressIsNotCountedTwiceForOneFamily() {
        val name = IndicatorMatch(IndicatorKind.PACKAGE, "x", FamilyInfo("ExampleSpy", ThreatCategory.STALKERWARE), MatchStrength.STRONG)
        assertEquals(judge(app(FILE), name), judge(app(FILE).with(address()), name))
        assertEquals(KNOWN_SPYWARE, judge(app(FILE), name).level)
        // A shared name on an app from Play is shown and not pointed at. The address must not get lost with it.
        val shared = name.copy(strength = MatchStrength.WEAK)
        assertEquals(ORDINARY, judge(app(), shared).level)
        assertEquals(LOOK, judge(app().with(address()), shared).level)
    }

    @Test fun addressesThatWereNotReadSayNothing() = assertEquals(judge(app()), judge(app().copy(addresses = Reading.NotRead(WhyNot.TIMED_OUT))))

    // ---- Add-on files

    @Test fun anAddOnMatchIsASmallSignInItsOwnWords() {
        for (c in ThreatCategory.entries) {
            val m = listOf(IndicatorKind.APK_SHA256, IndicatorKind.APK_SHA1, IndicatorKind.APK_MD5).map { IndicatorMatch(it, "x", FamilyInfo("Example", c), MatchStrength.WEAK, addOn = true) }.toTypedArray()
            val v = judge(app(FILE), *m)
            assertEquals("$c", ORDINARY, v.level)
            assertEquals("one line for the three fingerprints of one file", 9, v.points("add-on files"))
            assertFalse(v.words(), "same name" in v.words() || "signature" in v.words())
            assertEquals(ORDINARY, judge(app(BUILT_IN).copy(isSystem = true), *m).level)
            if (c.honest) assertFalse(v.words(), Regex("(?i)spyware|malware|stalk|harmful").containsMatchIn(v.words()))
            val worst = app(FILE, on = Power.entries.toSet() - Power.DEVICE_OWNER)
            assertTrue("never red", judge(worst, *m).level == LOOK)
        }
    }

    // ---- Small signs

    @Test fun smallSignsStaySmall() {
        val plain = judge(app(FILE)).score
        fun adds(source: InstallSource = FILE, change: AppProfile.() -> AppProfile) = judge(app(source).change()).score - judge(app(source)).score
        assertEquals(8, plain)
        assertEquals(8, adds { copy(targetSdk = 22) })
        assertEquals(4, judge(app(OTHER_STORE).copy(targetSdk = 15)).points("very old Android"))
        for (sdk in listOf(0, 23, 35)) assertEquals("$sdk", 0, adds { copy(targetSdk = sdk) })
        assertEquals(8, adds { copy(debugSigned = true) })
        assertEquals("the group has a limit", 12, adds { copy(debugSigned = true, targetSdk = 19) })
        assertEquals("the sample key is counted once", adds { copy(certSha1 = listOf(sampleKey)) }, adds { copy(certSha1 = listOf(sampleKey), debugSigned = true) })
        assertEquals(8, adds { copy(accessibilityUnblocked = true) })
        assertEquals(9, adds { copy(leftBehind = LeftBehind.HIDDEN) })
        assertEquals(5, adds { copy(leftBehind = LeftBehind.REMOVED) })
        val builtIn = app(BUILT_IN).copy(isSystem = true)
        assertEquals("built-in apps", judge(builtIn), judge(builtIn.copy(targetSdk = 19, debugSigned = true, accessibilityUnblocked = true)))
    }

    /**
     * RF Watch is signed with a debug key itself, and it holds what a detector needs. The reader leaves this app out, but another
     * copy or an app like it must not be pointed at for that alone. As in the offline and Play editions, it never asks for internet.
     */
    @Test fun anAppLikeRfWatchStaysOrdinary() {
        for (source in listOf(FILE, COMPUTER)) {
            val a = app(source, perms = arrayOf("ACCESS_BACKGROUND_LOCATION", "ACCESS_FINE_LOCATION", "RECORD_AUDIO", "CAMERA", "RECEIVE_BOOT_COMPLETED"))
                .copy(debugSigned = true, targetSdk = 34, selfStart = SelfStart(atBoot = true, serviceTypes = setOf("location", "microphone")))
            val v = judge(a)
            assertEquals("$source ${v.score}", ORDINARY, v.level)
            assertTrue("a test key counts", v.score > judge(a.copy(debugSigned = false)).score)
        }
    }

    // ---- Hidden and removed apps

    @Test fun aRemovedAppIsNeverAboveALook() {
        val gone = app(UNKNOWN).copy(leftBehind = LeftBehind.REMOVED, requested = emptySet(), granted = emptySet(), hashes = Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE), enabled = false)
        assertEquals("on its own it is only mentioned", ORDINARY, judge(gone).level)
        for (c in ThreatCategory.entries) for (k in IndicatorKind.entries) {
            val v = judge(gone, IndicatorMatch(k, "x", FamilyInfo("Example", c), MatchStrength.STRONG))
            assertEquals("$c $k", LOOK, v.level)
            assertEquals("Removed, but its data was kept", v.headline)
            assertTrue(v.words(), "its data was kept" in v.evidence.joinToString { it.text } && "Example" in v.words())
        }
        val v = judge(gone)
        assertFalse(v.words(), "no app icon" in v.words() || "disabled" in v.words() || "file wasn't read" in v.words())
    }

    @Test fun aHiddenAppIsJudgedAsNormal() {
        val hidden = app(FILE).copy(leftBehind = LeftBehind.HIDDEN)
        assertEquals(KNOWN_SPYWARE, judge(hidden, IndicatorMatch(IndicatorKind.PACKAGE, "x", FamilyInfo("Example", ThreatCategory.STALKERWARE), MatchStrength.STRONG)).level)
        assertEquals(ORDINARY, judge(hidden).level)
        assertEquals("credits stay", -10, judge(hidden.copy(install = InstallInfo(PLAY))).points("Google Play"))
    }
}
