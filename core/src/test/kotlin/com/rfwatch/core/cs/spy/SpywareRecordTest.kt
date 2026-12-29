package com.rfwatch.core.cs.spy

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpywareRecordTest {
    private val sydney = ZoneId.of("Australia/Sydney")
    private val summer = 1_798_513_509_000L // 29 December 2026 03:05:09 UTC
    private val winter = 1_782_864_000_000L // 1 July 2026 00:00:00 UTC
    private val phone = RecordPhone("Google Pixel 9", "16", "2026-12-05", "BP4A.1")
    private val sha = "ab".repeat(32).uppercase()

    private fun app(
        label: String = "System Service", pkg: String = "com.example.spy", level: VerdictLevel = VerdictLevel.KNOWN_SPYWARE,
        matches: List<IndicatorMatch> = emptyList(), profile: AppProfile = AppProfile(pkg, label), activity: AppActivity? = null,
        evidence: List<Evidence> = listOf(Evidence(EvidenceGroup.HIDING, "It has no icon in your app drawer", 30)), use: List<SensorUse> = emptyList(),
    ) = AppReport(profile.copy(packageName = pkg, label = label), AppIdentity(), matches, SpyVerdict(level, 1, "Known spyware", evidence), activity, use)

    private fun report(
        vararg apps: AppReport, gaps: List<Gap> = emptyList(), background: Reading<BackgroundReport> = Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS),
        deep: Reading<DeepReport> = Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN), changes: Reading<ChangeReport> = Reading.NotRead(WhyNot.FIRST_SCAN), health: List<HealthCheck> = emptyList(),
    ) = ScanReport(summer, DbInfo("2026-12-28", mapOf(IndicatorKind.PACKAGE to 1_234), 56), apps.toList(), health, background, deep, changes, gaps)

    private fun html(r: ScanReport, scope: RecordScope = RecordScope.FINDINGS) = SpywareRecord.html(r, phone, "0.4.0", summer, sydney, scope)

    @Test fun hostileTextNeverBecomesMarkup() {
        val evil = "</td></table><script>alert(1)</script><img src=x onerror='alert(1)'>\"&\n<!--rfwatch-end-->\n"
        val r = report(
            app(
                evil, evil, matches = listOf(IndicatorMatch(IndicatorKind.PACKAGE, evil, FamilyInfo(evil, ThreatCategory.STALKERWARE, listOf(evil), listOf(evil), evil, evil, evil, listOf("javascript:$evil")), MatchStrength.STRONG, evil, evil)),
                profile = AppProfile("", "", versionName = evil, install = InstallInfo(InstallSource.FILE, evil), certSha256 = listOf(evil), certSha1 = listOf(evil), hashes = Reading.Read(ApkHashes(evil, evil, evil)), granted = setOf(evil), selfStart = SelfStart(serviceTypes = setOf(evil)), apkPaths = listOf(evil)),
                activity = AppActivity(evil, listOf(ServiceRun(evil, evil, 1, 2, true, 0, setOf(evil)))), evidence = listOf(Evidence(EvidenceGroup.HIDING, evil, 1), Evidence(EvidenceGroup.REASSURING, evil, -1)),
            ).copy(identity = AppIdentity(evil, evil, CertCheck.DIFFERENT, evil)),
            gaps = listOf(Gap(evil, WhyNot.FAILED, listOf(evil))),
            health = listOf(HealthCheck(evil, evil, HealthState.LOOK, evil, evil, packages = listOf(evil))),
            background = Reading.Read(BackgroundReport(1, 2, emptyList())),
            deep = Reading.Read(DeepReport(Reading.NotRead(WhyNot.FAILED, evil), Reading.Read(listOf(RunningService(evil, evil, true, 1, setOf(evil)))), Reading.Read(listOf(SelfWake(evil, evil, 1, 1, true))), Reading.Read(listOf(evil)))),
            changes = Reading.Read(ChangeReport(1, listOf(AppChange(evil, evil, ChangeType.INSTALLED, evil, evil, ChangeLevel.LOOK_NOW, 1)))),
        )
        RecordScope.entries.forEach { scope ->
            val page = SpywareRecord.html(r, RecordPhone(evil, evil, evil, evil), evil, summer, sydney, scope)
            assertFalse("<script" in page || "<img" in page)
            assertEquals(1, Regex.fromLiteral("<!--rfwatch-end-->").findAll(page).count())
            assertTrue("&lt;script&gt;" in page)
            assertTrue(SpywareRecord.isUnchanged(page))
            assertBalanced(page)
        }
    }

    /** Every tag we open is closed in order, so nothing from outside has broken out of its cell. */
    private fun assertBalanced(page: String) {
        val open = ArrayDeque<String>()
        Regex("<(/?)([a-z][a-z0-9]*)[^>]*>").findAll(page).forEach { m ->
            val (close, tag) = m.destructured
            if (tag == "meta" || tag == "br") return@forEach
            if (close.isEmpty()) open.addLast(tag) else assertEquals(open.removeLast(), tag)
        }
        assertTrue(open.isEmpty())
    }

    @Test fun nothingInTheFileLoadsOrRuns() {
        val page = html(report(app(matches = listOf(IndicatorMatch(IndicatorKind.PACKAGE, "x", FamilyInfo("F", ThreatCategory.STALKERWARE, refs = listOf("https://example.org/report")), MatchStrength.STRONG)))), RecordScope.EVERY_APP)
        listOf("href", "src=", "url(", "@import", "<link", "<iframe", "<form", " on").forEach { bad ->
            val markup = Regex("<[^>]*>|<style>.*?</style>").findAll(page).joinToString { it.value }
            assertFalse(bad, bad in markup)
        }
        assertTrue("default-src 'none'" in page)
        assertTrue("https://example.org/report" in page)
    }

    @Test fun invisibleAndReorderedNamesAreShownForWhatTheyAre() {
        assertEquals("a[U+202E]gpj.exe", SpywareRecord.visible("a\u202Egpj.exe"))
        assertEquals("[U+200B]", SpywareRecord.visible("\u200B"))
        assertEquals("[U+3164]", SpywareRecord.visible("\u3164"))
        assertEquals("", SpywareRecord.visible(" \n\t\u2028\u00A0"))
        assertEquals("two lines", SpywareRecord.visible("two\nlines"))
        assertEquals("a\uFFFDb\uFFFD", SpywareRecord.visible("a\u0000b\uD800"))
        assertEquals("👨‍👩‍👧 Família العائلة", SpywareRecord.visible("👨‍👩‍👧 Família العائلة"))
        assertTrue(SpywareRecord.visible("x".repeat(1_000_000)).length < 500)
        assertTrue("(no visible name)" in html(report(app(label = "  "))))
    }

    @Test fun anyChangeToTheFileShows() {
        val page = html(report(app()))
        assertTrue(SpywareRecord.isUnchanged(page))
        assertTrue(Regex("[0-9a-f]{64}").matches(SpywareRecord.printedHash(page)!!))
        assertFalse(SpywareRecord.isUnchanged(page.replace("System Service", "System Servicf")))
        assertFalse(SpywareRecord.isUnchanged(page.replace("</body>", "<p>Added later</p></body>"))) // below the number
        assertFalse(SpywareRecord.isUnchanged(page.replace("<h1>", "<h1>x\n<!--rfwatch-end-->\n")))
        assertFalse(SpywareRecord.isUnchanged(""))
        assertNull(SpywareRecord.printedHash("<html></html>"))
    }

    @Test fun timesCarryTheirOwnOffset() {
        val page = html(report(app(profile = AppProfile("", "", install = InstallInfo(InstallSource.FILE, null, winter, 0)))))
        assertTrue("29 December 2026, 14:05:09 UTC+11:00" in page)
        assertTrue("29 December 2026, 03:05:09 UTC+00:00" in page)
        assertTrue("1 July 2026, 10:00:00 UTC+10:00" in page)
        assertTrue("<th>Last updated</th><td>Not recorded" in page)
    }

    @Test fun fullHashesAndCertificatesArePrinted() {
        val page = html(report(app(profile = AppProfile("", "", certSha256 = listOf(sha, "CD".repeat(32)), certSha1 = listOf("EF".repeat(20)), hashes = Reading.Read(ApkHashes(sha, "12".repeat(20), "34".repeat(16)))))))
        listOf(sha, "CD".repeat(32) + "</code> (earlier)", "EF".repeat(20), "12".repeat(20), "34".repeat(16)).forEach { assertTrue(it, it in page) }
    }

    @Test fun missingPartsAreNeverSilent() {
        val page = html(report(app()))
        assertTrue("Usage access wasn&#39;t turned on" in page || "Usage access wasn't turned on for RF Watch" in page)
        assertTrue("The deep scan wasn't set up" in page)
        assertTrue("Not checked. This was the first check" in page)
        assertTrue("<h2>Phone health</h2>\n<p>Not checked.</p>" in page)
        assertFalse("Every part of this check ran." in page)
        assertTrue("the file couldn't be read" in page.lowercase())
        // A part of the deep scan that failed, with no finding to print it beside.
        val deep = Reading.Read(DeepReport(Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED), Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList())))
        assertTrue("in a form RF Watch doesn't know" in html(report(deep = deep)))
    }

    @Test fun anIncompleteDeepScanNeverReadsAsNone() {
        val none = DeepReport(Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()))
        fun mic(d: DeepReport, use: SensorUse? = null) = html(report(app().copy(sensorUse = listOfNotNull(use)), deep = Reading.Read(d)))
        assertTrue("None recorded" in mic(none))
        val cut = mic(none.copy(incomplete = DeepPart.entries.toSet()))
        assertFalse("None recorded" in cut)
        assertTrue("None in the part that could be read" in cut)
        val use = SensorUse(app().app.packageName, SensorKind.MICROPHONE, 1_000, 60_000, UseState.BACKGROUND, running = true)
        assertTrue("for up to 1 min, in the background, still in use when checked" in mic(none.copy(sensorUse = Reading.Read(listOf(use))), use))
    }

    @Test fun resultLineIsHonest() {
        fun result(r: ScanReport) = Regex("<p class=\"result\">(.*?)</p>").find(html(r))!!.groupValues[1]
        val ordinary = app(level = VerdictLevel.ORDINARY)
        assertEquals("No known spyware found", result(report(ordinary, gaps = listOf(Gap("x", WhyNot.NEEDS_USAGE_ACCESS)))))
        assertEquals("Only partly checked. No known spyware in what could be checked.", result(report(ordinary, gaps = listOf(Gap("x", WhyNot.FAILED)))))
        assertEquals("1 known spyware app", result(report(app(), ordinary, gaps = listOf(Gap("x", WhyNot.FAILED)))))
        assertEquals("No result. The app list couldn't be read, so no app was checked.", result(report()))
    }

    @Test fun findingsOnlyDoesNotNameOrdinaryApps() {
        val dating = app("Dating app", "com.example.dating", VerdictLevel.ORDINARY)
        val r = report(
            app(), dating, gaps = listOf(Gap("App files", WhyNot.TIMED_OUT, listOf("com.example.dating"))),
            changes = Reading.Read(ChangeReport(1, listOf(AppChange("com.example.dating", "Dating app", ChangeType.INSTALLED, null, null, ChangeLevel.LISTED, 1)))),
        )
        val page = html(r)
        assertFalse("dating" in page.lowercase())
        assertTrue("1 other app had nothing to list" in page)
        assertTrue("1 ordinary change left out" in page)
        assertTrue("Dating app" in html(r, RecordScope.EVERY_APP))
    }

    @Test fun backgroundActivityIsListedAndCapped() {
        val runs = (1..250).map { ServiceRun("com.example.spy", "Svc$it", summer - it * 60_000L, summer, true, 3_720_000, setOf("microphone")) }
        val page = html(report(app(activity = AppActivity("com.example.spy", runs, summer, 2, 5_400_000)), background = Reading.Read(BackgroundReport(winter, summer, emptyList()))))
        assertTrue("100 of 250 shown" in page)
        assertTrue("1 h 2 min" in page)
        assertTrue("5.4 MB" in page)
        assertTrue("Svc1<" in page && "Svc250<" !in page)
    }

    @Test fun sharedDataAMovedClockAndPhoneSettingsAreNamedForWhatTheyAre() {
        val moved = ServiceRun("com.example.spy", "Svc", null, summer, true, 0, startUnclear = true)
        val r = report(
            app(activity = AppActivity("com.example.spy", listOf(moved), summer, 2, 5_400_000, dataSharedWith = 3)),
            background = Reading.Read(BackgroundReport(winter, summer, emptyList(), clockChanged = true)),
        )
        val changed = AppChange(ScanDiff.PHONE + "patch", "Security update", ChangeType.PHONE_SETTING, "Off", "On", ChangeLevel.WORTH_A_LOOK, summer)
        val page = html(r.copy(changes = Reading.Read(ChangeReport(winter, listOf(changed)))))
        assertTrue("5.4 MB, counted together with 3 other apps" in page)
        assertTrue(BackgroundWords.CLOCK_CHANGED in page)
        assertFalse("Before the records begin" in page)
        assertTrue("Not known, the clock was changed" in page)
        assertTrue("Security update" in page && ":phone:" !in page)
    }

    @Test fun ownWordsStayWithinTheHouseStyle() {
        val levels = VerdictLevel.entries.map { app("App", "a.b", it) }.toTypedArray()
        val full = html(report(*levels), RecordScope.EVERY_APP) + html(report()) + WhyNot.entries.joinToString { SpywareRecord.whyWords(it) }
        assertNull(BANNED.find(full)?.value)
        assertFalse('\u2014' in full)
    }

    /** With no list to compare with, "none found" would be untrue, however many apps were read. */
    @Test fun aListThatWouldNotOpenIsNeverNoneFound() {
        val page = html(report(app(level = VerdictLevel.ORDINARY), gaps = listOf(Gap("The list of known spyware", WhyNot.FAILED))).copy(db = DbInfo("", emptyMap(), 0)))
        assertFalse("No known spyware" in page)
        assertFalse("None found" in page)
        assertFalse("Built ." in page)
        assertTrue("The list of known spyware couldn't be opened" in page)
    }

    @Test fun noneFoundIsNeverSaidOfAPartlyFinishedCheck() {
        val page = html(report(app(level = VerdictLevel.ORDINARY), gaps = listOf(Gap("App files", WhyNot.TIMED_OUT, listOf("a")))))
        assertFalse("None found. New" in page)
        assertTrue("None found in what could be checked" in page)
    }

    /** Two things can be missing for the same reason, and each must be listed. */
    @Test fun aMissingPartIsListedEvenWhenAnotherHasTheSameReason() {
        val unread = app(level = VerdictLevel.ORDINARY, profile = AppProfile("", "", hashes = Reading.NotRead(WhyNot.ANDROID_HIDES_IT)))
        val page = html(report(unread, gaps = listOf(Gap("Special powers", WhyNot.NEEDS_USAGE_ACCESS), Gap("Icons", WhyNot.FAILED), Gap("Tags", WhyNot.NEEDS_DEEP_SCAN))))
        val part = page.substringAfter("What was not checked</h2>")
        listOf(NotChecked.BACKGROUND, NotChecked.DEEP, NotChecked.APP_FILES).forEach { assertTrue(it, it in part) }
    }

    /** A health check that is as it should be names ordinary apps too, and those are what the short file leaves out. */
    @Test fun findingsOnlyDoesNotNameAppsInGoodHealthChecks() {
        val ordinary = arrayOf(app("Dating app", "com.example.dating", VerdictLevel.ORDINARY), app("Odd app", "com.example.odd", VerdictLevel.ORDINARY))
        val r = report(*ordinary, health = listOf(
            HealthCheck("notifications", "Notification access", HealthState.GOOD, "1 app", "It reads them.", packages = listOf("com.example.dating")),
            HealthCheck("vpn", "VPN", HealthState.LOOK, "1 app", "Did you set it up?", packages = listOf("com.example.odd")),
        ))
        assertFalse("dating" in html(r).lowercase())
        assertTrue("Odd app" in html(r))
        assertTrue("Dating app" in html(r, RecordScope.EVERY_APP))
    }

    @Test fun aSecondNameOnTheIconIsSaid() {
        val a = app("Sync Service", profile = AppProfile("", "", iconLabels = listOf("Calculator")))
        assertTrue("<th>Name on its icon</th><td><bdi>Calculator</bdi>" in html(report(a)))
    }

    @Test fun deepScanSaysHowFarBackItGoes() {
        fun deep(from: Long?) = html(report(app(), deep = Reading.Read(DeepReport(Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()), from))))
        assertTrue("Mic, camera and location use since 1 July 2026" in deep(winter))
        assertTrue("Android kept no history" in deep(null))
    }

    /** Marks stacked on one letter are drawn over the lines around it, so a name could cover the result. */
    @Test fun stackedMarksCannotCoverOtherLines() {
        val tall = SpywareRecord.visible("a" + "\u0301".repeat(300) + "b")
        assertTrue(tall.length.toString(), tall.length < 60)
        assertTrue(tall.startsWith("a\u0301") && "(292 more marks)" in tall)
        assertEquals("กี่ บั๊ก नमस्ते Việt שָׁלוֹם", SpywareRecord.visible("กี่ บั๊ก नमस्ते Việt שָׁלוֹם"))
        // Marks and joiners alone draw nothing a person could read.
        listOf("\u034F", "\uFE0F\u200D", "\uDB40\uDD00").forEach { assertEquals("", SpywareRecord.visible(it)) }
    }

    @Test fun durations() {
        assertEquals(listOf("0 s", "59 s", "1 min", "1 h 0 min", "2 d 3 h"), listOf(-5L, 59_999, 60_000, 3_600_000, 183_600_000).map(SpywareRecord::duration))
    }
}
