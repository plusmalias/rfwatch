package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerSummaryTest {

    private fun hit(category: String, level: Int, name: String = category) = TrackerHit(name, name, name, category, level, "Does a thing.")
    private val broker = hit("location_broker", 5, "Broker")
    private val crash = hit("crash", 1, "Crash")
    private val ads = hit("advertising", 3, "Ads")
    private val location = "android.permission.ACCESS_COARSE_LOCATION"

    private fun app(name: String, vararg hits: TrackerHit, granted: Set<String> = emptySet()) =
        AppProfile("com.$name", name, granted = granted) to Reading.Read(hits.toList())

    private fun failed(name: String) = AppProfile("com.$name", name) to Reading.NotRead(WhyNot.FAILED)

    @Test fun headlineCountsAppsNotTrackers() {
        val s = TrackerSummary.of(listOf(app("a", broker, ads, crash), app("b", broker, hit("location_broker", 5, "Other")), app("c", crash), app("d"), failed("e")))
        assertEquals("2 of 4 apps contain a company known for collecting or selling location data", s.headline)
        assertEquals(listOf(
            "2 of 4 apps contain a company known for collecting or selling location data",
            "1 of 4 apps contains an advertising or profiling company",
            "2 of 4 apps contain common services such as usage counts, notifications and crash reports",
        ), s.lines)
        assertEquals("1 app couldn't be read.", s.notReadLine)
        assertEquals(setOf("com.e"), s.notRead.keys)
    }

    @Test fun worstAppsComeFirst() {
        val s = TrackerSummary.of(listOf(
            app("crashes", crash), app("adsOnly", ads), app("brokerNoAccess", broker, ads, crash), app("brokerWithAccess", broker, granted = setOf(location)),
            app("records", hit("session_replay", 4)), app("follows", hit("location_ads", 4)), app("reported", hit("abusive", 5)), app("nothing"),
        ))
        assertEquals(listOf("brokerWithAccess", "brokerNoAccess", "reported", "follows", "records", "adsOnly", "crashes"), s.apps.map { it.label })
        assertEquals(listOf("Broker", "Ads", "Crash"), s.apps[1].hits.map { it.name })
    }

    @Test fun saysWhetherTheAppIsAllowedWhatTheTrackerNeeds() {
        fun access(hit: TrackerHit, vararg granted: String) = TrackerSummary.of(listOf(app("a", hit, granted = granted.toSet()))).apps.single().access
        assertEquals("This app can see your location.", access(broker, location))
        assertEquals("This app isn't allowed to see your location.", access(broker, "android.permission.CAMERA"))
        assertEquals("This app can use the mic.", access(hit("audio_beacon", 4), "android.permission.RECORD_AUDIO"))
        assertEquals("This app isn't allowed to use the mic.", access(hit("audio_beacon", 4), location))
        assertEquals(null, access(crash, location))
    }

    @Test fun findingNoneNeverSoundsLikeProof() {
        val none = TrackerSummary.of(listOf(app("a"), app("b")))
        assertEquals("None from our list found", none.headline)
        assertTrue(none.lines.isEmpty() && none.apps.isEmpty() && none.notReadLine == null)
        val unread = TrackerSummary.of(listOf(failed("a"), failed("b")))
        assertEquals("Not checked. No app files could be read.", unread.headline)
        assertEquals("2 apps couldn't be read.", unread.notReadLine)
        assertEquals("Not checked. No app files could be read.", TrackerSummary.of(emptyList()).headline)
    }

    @Test fun wordsFollowTheHouseRules() {
        val words = TrackerKind.entries.map { it.phrase } + TrackerSummary.INTRO + TrackerSummary.LIMITS + TrackerSummary.NONE_FOUND +
            TrackerSummary.CREDIT + TrackerDb.bundled.trackers.map { it.whatItDoes }
        val banned = Regex("\\b(clean|safe|protected|all clear|infected|hacked|threat|danger)\\b|\u2014|!", RegexOption.IGNORE_CASE)
        for (w in words) assertFalse(w, banned.containsMatchIn(w))
        for (link in listOf("exodus-privacy", "opendatacommons.org/licenses/odbl", "AppManager", "GPL-3.0")) assertTrue(link, link in TrackerSummary.CREDIT)
    }
}
