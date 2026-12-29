package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerDbTest {

    private fun db(vararg rows: String) = TrackerDb.of(listOf(rows.joinToString("\n").toByteArray()))
    private fun row(id: String, prefixes: String, level: Int = 3, components: String = "", libs: String = "") =
        "$id\tName $id\tMaker\tadvertising\t$level\t$prefixes\t$components\t$libs\tShows adverts.\tx"

    private fun TrackerDb.inClasses(vararg names: String, app: String? = null) =
        matcher(app).apply { names.forEach(::className) }.hits().map { it.id }

    @Test fun bundledListsLoad() {
        val db = TrackerDb.bundled
        assertEquals("trackers.tsv has 442 rows and trackers_extra.tsv 180", 622, db.trackers.size)
        assertEquals(850, db.prefixCount)
        for (t in db.trackers) {
            assertTrue(t.id, t.name.isNotBlank() && t.company.isNotBlank() && t.invasiveness in 1..5)
            assertTrue(t.id, t.whatItDoes.endsWith(".") && t.whatItDoes.length <= 140 && '\u2014' !in t.whatItDoes)
        }
        assertEquals(TrackerKind.entries.toSet(), db.trackers.map { TrackerKind.of(it) }.toSet())
    }

    @Test fun eachFileKeepsItsLicenceNotice() {
        fun text(name: String) = TrackerDb::class.java.getResourceAsStream("/spyware/trackers/$name")!!.bufferedReader().readText()
        assertTrue(text("trackers.tsv").startsWith("# Licence: Open Database License 1.0"))
        assertTrue(text("trackers.LICENCE.txt").contains("https://opendatacommons.org/licenses/odbl/1-0/"))
        assertTrue(text("ODbL-1.0.txt").contains("Share alike"))
        assertTrue(text("trackers_extra.tsv").startsWith("# Licence: GPL-3.0-or-later"))
        assertTrue(text("trackers_extra.LICENCE.txt").contains("Muntashir Al-Islam"))
    }

    @Test fun findsRealTrackersAndNotTheirNeighbours() {
        val db = TrackerDb.bundled
        assertEquals(listOf("Cuebiq"), db.matcher().apply { className("com.cuebiq.cuebiqsdk.model.Collector") }.hits().map { it.name })
        assertEquals(5, db.matcher().apply { className("io.xmode.locationsdk.Service") }.hits().single().invasiveness)
        // TuneIn isn't Tune, HyperLog isn't HyperTrack, fabric8 isn't Fabric.
        assertEquals(emptyList<String>(), db.inClasses(
            "com.tunein.player.Radio", "com.hypertrack.hyperlog.HyperLog", "io.fabric8.kubernetes.Client", "com.google.android.gms.common.GoogleApi",
            "androidx.core.app.ActivityCompat", "kotlin.Unit", "a.b", "a", "", "com.foo.Bar", "okhttp3.OkHttpClient",
        ))
    }

    @Test fun longestSignatureWins() {
        val db = db(row("whole", "com.mix."), row("replay", "com.mix.android.replay."), row("one", "com.mix.android.Special"))
        assertEquals(listOf("replay"), db.inClasses("com.mix.android.replay.a.Rec"))
        assertEquals(listOf("whole"), db.inClasses("com.mix.android.Other"))
        assertEquals(listOf("one"), db.inClasses("com.mix.android.Special\$1"))
        assertEquals("one app can hold several", setOf("whole", "replay", "one"),
            db.inClasses("com.mix.A", "com.mix.android.Special", "com.mix.android.replay.B").toSet())
    }

    @Test fun signaturesEndWhereANamePartEnds() {
        val db = db(row("p", "com.tune."), row("c", "io.radar.sdk.Radar"), row("lib", "com.iab.omid.library"))
        assertEquals(emptyList<String>(), db.inClasses("com.tunein.Radio", "com.tune", "xcom.tune.A", "io.radar.sdk.internal.Radar", "com.iab.omid.libraryx.A"))
        assertEquals(listOf("p"), db.inClasses("com.tune.Tune"))
        assertEquals("a class name start", listOf("c"), db.inClasses("io.radar.sdk.RadarReceiver"))
        assertEquals("a package without its dot", listOf("lib"), db.inClasses("com.iab.omid.library.vendor.Omid"))
    }

    @Test fun neighboursInOnePackageAreEachLookedAt() {
        val db = db(row("c", "io.radar.sdk.Radar"), row("p", "com.tune."))
        assertEquals(listOf("c"), db.inClasses("io.radar.sdk.Alpha", "io.radar.sdk.Radar", "io.radar.sdk.Zulu"))
        assertEquals(listOf("p"), db.inClasses("com.tun.A", "com.tune.A", "com.tune.B", "com.tuner.A"))
    }

    @Test fun manifestAndNativeLibraries() {
        val db = TrackerDb.bundled
        fun hits(use: TrackerDb.Matcher.() -> Unit) = db.matcher().apply(use).hits().map { it.name }
        assertEquals(listOf("Facebook Analytics"), hits { component("com.facebook.internal.FacebookInitProvider") })
        assertEquals("class signatures work on components too", listOf("Gimbal"), hits { component("com.gimbal.android.BootReceiver") })
        assertEquals(listOf("Google AdMob"), hits { metaData("com.google.android.gms.ads.APPLICATION_ID") })
        assertEquals(listOf("Google CrashLytics"), hits { metaData("com.google.firebase.components:com.google.firebase.crashlytics.CrashlyticsRegistrar") })
        assertEquals(emptyList<String>(), hits { metaData("com.google.android.gms.version"); metaData("com.facebook.sdk.ApplicationIdX") })
        assertEquals(1, hits { nativeLib("libsentry.so") }.size)
        assertEquals("a pattern", 1, hits { nativeLib("libBugly-ext.so") }.size)
        assertEquals(emptyList<String>(), hits { nativeLib("libsqlite.so"); nativeLib("libsentryx.so") })
    }

    @Test fun aCompanysOwnAppIsNotAnotherCompany() {
        val db = TrackerDb.bundled
        val ads = "com.google.android.gms.ads.AdView"
        assertEquals(emptyList<String>(), db.inClasses(ads, app = "com.google.android.gms"))
        assertEquals(1, db.inClasses(ads, app = "com.example.torch").size)
        assertEquals("only whole name parts count", 1, db.inClasses(ads, app = "com.googlefake.app").size)
        assertEquals("a location seller is named even in its own app", 1, db.inClasses("com.foursquare.pilgrim.Visit", app = "com.foursquare.robin").size)
        assertEquals("sharing GitHub's name isn't sharing a maker", 1, db.inClasses("com.github.tony19.loggly.Log", app = "com.github.someone").size)
    }

    @Test fun badRowsAreLeftOutAndTheVersionFollowsTheData() {
        val good = row("a", "com.a.")
        assertEquals(1, db("# note", "", good, "short\trow", row("b", "com.b.", level = 9)).trackers.size)
        assertTrue(db(good).version != db(row("a", "com.b.")).version)
        assertEquals(db(good).version, db(good).version)
        assertNotNull(TrackerDb.bundled.byId("exodus-57"))
    }

    @Test fun sentencesSayWhatTheCodeIsForNotWhatItDid() {
        // Only the code was seen. "Uses the microphone" would read as something the app has done to this person.
        val asFact = Regex("^(Uses|Tracks|Listens|Watches|Collects|Builds|Reports|Sends (location|crash)|Works out|Maps|Measures (mobile|where)|Turns|Links|Gives)\\b")
        val bad = TrackerDb.bundled.trackers.filter { asFact.containsMatchIn(it.whatItDoes) }.map { "${it.name}: ${it.whatItDoes}" }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun aSignatureTooBroadToMeanAnythingIsIgnored() {
        assertEquals(emptyList<String>(), db(row("a", "com.")).inClasses("com.foo.Bar"))
    }
}
