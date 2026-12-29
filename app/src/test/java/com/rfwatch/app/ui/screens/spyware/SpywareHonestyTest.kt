package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.AppActivity
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.CertCheck
import com.rfwatch.core.cs.spy.ChangeReport
import com.rfwatch.core.cs.spy.DbInfo
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.HealthState
import com.rfwatch.core.cs.spy.IndicatorKind
import com.rfwatch.core.cs.spy.IndicatorMatch
import com.rfwatch.core.cs.spy.FamilyInfo
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.PhoneHealth
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ThreatCategory
import com.rfwatch.core.cs.spy.VerdictLevel
import com.rfwatch.core.cs.spy.WhyNot
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A check that failed, or never ran, must not read as good news on any page, and nobody may be accused by a match that was overruled. */
class SpywareHonestyTest {
    private val failed = Gap("Files of these apps", WhyNot.FAILED, listOf("a"))

    @Test fun `the list of apps to look at never says none found after a failed check`() {
        val broken = view(report(app("a"), gaps = listOf(Gap("The list of known spyware", WhyNot.FAILED))).copy(db = DbInfo("", emptyMap(), 0)))
        assertFalse("found" in SpywareWords.knownNone(broken), SpywareWords.knownNone(broken))
        assertTrue("couldn't be opened" in SpywareWords.knownNone(broken))
        val partly = view(report(app("a"), gaps = listOf(failed)))
        assertTrue("in what we could check" in SpywareWords.knownNone(partly))
        assertTrue("in what we could check" in SpywareWords.lookNone(partly))
        assertEquals("No known spyware found. New or hidden spyware can be missed.", SpywareWords.knownNone(view(report(app("a")))))
    }

    @Test fun `phone health that never ran says so`() {
        assertEquals("Phone health wasn't checked.", SpywareWords.healthNote(view(report(app("a"), gaps = listOf(Gap("Phone health", WhyNot.FAILED))))))
    }

    @Test fun `no tracking code found is never said of apps nobody could read`() {
        assertTrue(SpywareWords.trackersDone(TrackerState.Done(emptyList(), 0, setOf("a", "b"))).startsWith("Not checked"))
        assertFalse("found" in SpywareWords.trackersDone(TrackerState.Done(emptyList(), 0, emptySet())))
        assertEquals("No known tracking code found in 3 apps.", SpywareWords.trackersDone(TrackerState.Done(emptyList(), 3, setOf("a"))))
    }

    /** Android 8 and 9 keep no record of background services, so an empty list there means nothing was recorded, not that nothing ran. */
    @Test fun `an Android without background records never says that no app ran`() {
        val old = Reading.Read(BackgroundReport(at(20, 8), NOW, listOf(AppActivity("a", timesOpened = 2)), gaps = listOf(Gap("Which apps kept running with the screen off", WhyNot.ANDROID_TOO_OLD))))
        val v = view(report(app("a"), background = old))
        assertNull(v.seenRunning)
        assertEquals("This Android version doesn't say", SpywareWords.runningNote(v))
        val new = Reading.Read(BackgroundReport(at(20, 8), NOW, listOf(AppActivity("a", timesOpened = 2))))
        assertEquals("0 apps ran in the background", SpywareWords.runningNote(view(report(app("a"), background = new))))
    }

    @Test fun `powers that were never read are not called off`() {
        val unread = AppProfile("a", "A") // reading its powers failed, so there are none at all
        assertTrue("Read your screen" in SpywareWords.powersNotRead(unread))
        assertTrue("in what we could check" in SpywareWords.canDoNothing(unread))
    }

    @Test fun `a class name is never shown as the reason`() {
        assertEquals("Not checked. It didn't work this time.", SpywareWords.changesNotRead(Reading.NotRead(WhyNot.FAILED, "IllegalStateException")))
        assertEquals("Unlock the phone once, then scan again.", SpywareWords.changesNotRead(Reading.NotRead(WhyNot.PHONE_LOCKED, "Unlock the phone once, then scan again.")))
    }

    private fun match(category: ThreatCategory, strength: MatchStrength, kind: IndicatorKind) =
        IndicatorMatch(kind, "x", FamilyInfo("Some$category", category), strength)

    /** The scorer sets a name match aside when the app carries its real maker's signature. The page must not bring the accusation back. */
    @Test fun `a match the scorer set aside is not told as the truth`() {
        val copied = match(ThreatCategory.STALKERWARE, MatchStrength.STRONG, IndicatorKind.PACKAGE)
        val real = app("com.chat").let { it.copy(matches = listOf(copied), identity = it.identity.copy(what = "A chat app.", cert = CertCheck.MATCHES)) }
        assertEquals("A chat app.", SpywareWords.whatItIs(real))
        assertNull(real.mainMatch)
        val honest = match(ThreatCategory.REMOTE_ACCESS, MatchStrength.STRONG, IndicatorKind.CERT_SHA1)
        val dual = real.copy(matches = listOf(copied, honest), verdict = real.verdict.copy(level = VerdictLevel.KNOWN_DUAL_USE))
        assertEquals("Remote control app", SpywareWords.rowNote(dual))
        assertTrue(SpywareWords.whatItIs(dual)!!.contains("tech help"))
    }

    @Test fun `a shared signature isn't called a shared name`() {
        val r = app("a", VerdictLevel.LOOK).copy(matches = listOf(match(ThreatCategory.STALKERWARE, MatchStrength.WEAK, IndicatorKind.CERT_SHA1)))
        assertFalse("name" in SpywareWords.whatItIs(r)!!, SpywareWords.whatItIs(r))
    }
}
