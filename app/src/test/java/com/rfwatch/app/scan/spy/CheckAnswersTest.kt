package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckAnswersTest {
    private val spy = FamilyInfo("SpyThing", ThreatCategory.STALKERWARE)
    private val list = mapOf(
        "spything.example.com" to DomainMatch("spything.example.com", spy, MatchStrength.STRONG, "S", ""),
        "old-host.com" to DomainMatch("old-host.com", FamilyInfo("OldBank", ThreatCategory.BANKER), MatchStrength.WEAK, "S", "2019"),
        "family.com" to DomainMatch("family.com", FamilyInfo("KidFinder", ThreatCategory.PARENTAL), MatchStrength.STRONG, "S", ""),
    )
    private fun text(t: String) = CheckAnswers.text(t, list::get)
    private fun answer(t: String) = text(t).valueOrNull()!!

    @Test fun aListedLinkIsRed() {
        val a = answer("look https://spything.example.com/login")
        assertEquals(VerdictLevel.KNOWN_SPYWARE, a.level)
        assertEquals("Don't open this link", a.title)
        assertTrue(a.details.any { "SpyThing" in it })
    }

    @Test fun anOldAddressIsAWarningAndNeverAFinding() {
        val a = answer("https://old-host.com/pay")
        assertEquals(VerdictLevel.LOOK, a.level)
        assertTrue(a.details.toString(), a.details.any { "OldBank" in it && "someone else now" in it })
        assertFalse("it is on the list, so don't say it isn't", a.details.any { "Not on our list" in it })
        // The same address without https:// in front of it, in the middle of a message.
        assertEquals(VerdictLevel.LOOK, answer("your parcel is waiting at old-host.com today").level)
    }

    @Test fun anHonestAppsAddressIsNotCalledSpyware() = assertEquals(VerdictLevel.KNOWN_DUAL_USE, answer("https://family.com").level)

    @Test fun anUnknownLinkIsNotCalledSafe() {
        val a = answer("https://news.example.org/a")
        assertEquals(VerdictLevel.ORDINARY, a.level)
        assertEquals("Not on our list", a.title)
    }

    @Test fun theWorstLinkInAMessageDecides() {
        val a = answer("https://news.example.org https://old-host.com https://spything.example.com")
        assertEquals(VerdictLevel.KNOWN_SPYWARE, a.level)
        assertTrue(a.details.first().startsWith("spything.example.com"))
        assertEquals(3, a.details.size)
        assertTrue("which of them isn't listed", a.details.last().contains("news.example.org"))
    }

    /** The title and the colour must come from the same link. */
    @Test fun anOpenlySoldAppDoesNotHideSpywareNamedAfterIt() {
        val a = answer("https://family.com https://spything.example.com")
        assertEquals(VerdictLevel.KNOWN_SPYWARE, a.level)
        assertEquals("Don't open this link", a.title)
    }

    @Test fun noLinkIsNoAnswer() = assertEquals(LinkCheck.NOTHING_FOUND, (text("hello there") as Reading.NotRead).detail)

    @Test fun aLongMessageSaysItWasCutShort() {
        val a = answer("https://news.example.org " + "x ".repeat(LinkCheck.MAX_TEXT))
        assertTrue(LinkCheck.CUT_SHORT in a.details)
        assertEquals("the part that wasn't read may hold the link that matters", CheckAnswers.PARTLY, a.title)
        assertEquals(VerdictLevel.LOOK, a.level)
        assertEquals(VerdictLevel.KNOWN_SPYWARE, answer("https://spything.example.com " + "x ".repeat(LinkCheck.MAX_TEXT)).level)
    }

    @Test(expected = IllegalStateException::class) fun aBrokenListIsNotNotListed() {
        CheckAnswers.text("https://news.example.org") { error("damaged") }
    }

    // ---- Files

    private val hashes = Reading.Read(ApkHashes("AB", "CD", "EF"))
    private fun app(vararg asks: String, icon: IconState = IconState.VISIBLE, read: Reading<ApkHashes> = hashes, certs: List<ByteArray> = listOf(byteArrayOf(1))) = ApkFile.profile(
        ApkFacts("com.some.app", "Some app", requested = asks.map { "android.permission.$it" }, signers = certs, manifest = ManifestWalk().apply { if (icon == IconState.VISIBLE) launcher() }), read,
    )
    private fun ManifestWalk.launcher() {
        open("activity", ".Main"); open("intent-filter", null)
        open("action", "android.intent.action.MAIN"); open("category", "android.intent.category.LAUNCHER")
        close("intent-filter"); close("activity")
    }
    private fun file(app: AppProfile, vararg m: IndicatorMatch, id: AppIdentity = AppIdentity()) = CheckAnswers.file(app, m.toList(), id, 1_000L)

    @Test fun aListedFileIsRed() {
        val a = file(app(), IndicatorMatch(IndicatorKind.APK_SHA256, "AB", spy, MatchStrength.STRONG, source = "Example Labs"))
        assertEquals(VerdictLevel.KNOWN_SPYWARE, a.level)
        assertEquals(CheckAnswers.BAD_FILE, a.title)
        assertTrue("whoever listed it is named beside the match", "Listed by Example Labs" in a.technical)
    }

    @Test fun anUnlistedFileIsNeverNothingUnusual() {
        val a = file(app("READ_SMS", "ACCESS_FINE_LOCATION"))
        assertEquals(VerdictLevel.ORDINARY, a.level)
        assertEquals("Not on our list", a.title)
        assertTrue(a.details.toString(), a.details.last().let { "read messages" in it && "see your location" in it })
        assertFalse(a.details.any { "Nothing unusual" in it || "installed from a file" in it })
    }

    @Test fun aNameThatOnlyMatchesIsNotConfirmed() =
        assertEquals(VerdictLevel.LOOK, file(app(), IndicatorMatch(IndicatorKind.PACKAGE, "com.some.app", spy, MatchStrength.WEAK)).level)

    @Test fun aCopyOfAWellKnownAppIsPointedOut() {
        val a = file(app(), id = AppIdentity(what = "Chat", cert = CertCheck.DIFFERENT, imitates = "It uses the name of a popular app, but someone else made it"))
        assertEquals(VerdictLevel.LOOK, a.level)
        assertTrue(a.details.any { "someone else made it" in it })
    }

    @Test fun aFileThatWasHalfReadIsNotNotListed() {
        for (a in listOf(file(app(read = Reading.NotRead(WhyNot.FAILED))), file(app(certs = emptyList())))) {
            assertEquals(VerdictLevel.LOOK, a.level)
            assertEquals(CheckAnswers.PARTLY, a.title)
        }
    }
}
