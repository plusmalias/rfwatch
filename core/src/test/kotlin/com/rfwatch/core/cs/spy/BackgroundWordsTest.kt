package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class BackgroundWordsTest {
    private val zone = ZoneId.of("Australia/Sydney")
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private val min = 60_000L
    private val hour = 60 * min
    private val now = at(28, 18)
    private val report = BackgroundReport(at(18, 9, 14), now, emptyList())
    private val mic = "android.permission.RECORD_AUDIO"
    private val fine = "android.permission.ACCESS_FINE_LOCATION"
    private val always = "android.permission.ACCESS_BACKGROUND_LOCATION"

    private fun app(
        name: String, types: Set<String> = emptySet(), granted: Set<String> = emptySet(), boot: Boolean = false,
        source: InstallSource = InstallSource.PLAY, icon: IconState = IconState.VISIBLE, system: Boolean = false,
        powers: Map<Power, PowerState> = emptyMap(), target: Int = 34, enabled: Boolean = true, stopped: Boolean = false,
    ) = AppProfile(
        "pkg.$name", name, isSystem = system, icon = icon, install = InstallInfo(source), granted = granted, targetSdk = target,
        powers = powers, selfStart = SelfStart(boot, types), enabled = enabled, stopped = stopped,
    )

    private fun run(start: Long?, end: Long?, off: Long, types: Set<String> = emptySet(), known: Boolean = end != null) =
        ServiceRun("p", "S", start, end, known, off, types)

    private fun activity(vararg runs: ServiceRun, opened: Int = 0, last: Long? = null, data: Long? = null, shared: Int = 0) =
        AppActivity("p", runs.toList(), last, opened, data, shared, runs.sumOf { it.screenOffMs })

    private fun recorded(app: AppProfile, a: AppActivity?) = BackgroundWords.recorded(app, a, report, zone)

    // ---- recorded ----

    @Test fun aKnownRunSaysHowLong() {
        val lines = recorded(app("a"), activity(run(at(28, 1), at(28, 8), 6 * hour + 12 * min), opened = 1, last = at(28, 9, 5)))
        assertEquals("Ran 6 h 12 min while the screen was off", lines[0])
        assertTrue(lines.toString(), "Opened once, at 9:05 am today" in lines)
    }

    @Test fun anUnknownEndSaysUpToAndMayStillBeRunning() {
        val lines = recorded(app("a"), activity(run(at(27, 14, 10), null, 9 * hour)))
        assertEquals("Ran for up to 9 h while the screen was off", lines[0])
        assertTrue(lines.toString(), "Started at 2:10 pm yesterday. No stop recorded, so it may still be running." in lines)
    }

    @Test fun aRunFromBeforeTheRecordsIsNotGivenAStart() {
        assertTrue("Was already running when the records begin. No stop recorded, so it may still be running." in
            recorded(app("a"), activity(run(null, null, 90 * hour))))
        assertTrue("Was already running when the records begin. Stopped at 2:10 pm on Tue 22 Dec." in
            recorded(app("a"), activity(run(null, at(22, 14, 10), 90 * hour))))
        assertTrue("Was already running when the records begin. Going until the phone went off at 2:10 pm on Tue 22 Dec." in
            recorded(app("a"), activity(run(null, at(22, 14, 10), 90 * hour, known = false))))
    }

    @Test fun aRunWhoseStartTheClockHidIsNotCalledAlreadyRunning() {
        val moved = report.copy(clockChanged = true)
        for (end in listOf(null, at(28, 9))) {
            val lines = BackgroundWords.recorded(app("a"), activity(run(null, end, 0).copy(startUnclear = true)), moved, zone)
            assertTrue(lines.toString(), lines.none { "already running" in it })
            assertTrue(lines.toString(), lines.any { it.startsWith("When it started isn't known, because the phone's clock was changed.") && ("may still be running" in it) == (end == null) })
            assertTrue(lines.toString(), BackgroundWords.CLOCK_CHANGED in lines)
        }
        assertFalse(BackgroundWords.CLOCK_CHANGED in recorded(app("a"), activity(run(1, 2, 0))))
    }

    @Test fun shortRunsWithTheScreenOnClaimNothingAboutTheScreen() {
        assertEquals("Ran in the background 2 times", recorded(app("a"), activity(run(1, 2, 0), run(3, 4, 0)))[0])
    }

    @Test fun micServiceIsAllowedNotUsed() {
        val lines = recorded(app("a", granted = setOf(mic)), activity(run(at(28, 1), at(28, 2), hour, setOf("microphone"))))
        assertTrue(lines.toString(), "What ran is allowed to use the microphone. Android doesn't say if it did." in lines)
    }

    @Test fun micServiceWithoutThePermissionIsNotCalledAllowed() {
        val lines = recorded(app("a"), activity(run(at(28, 1), at(28, 2), hour, setOf("microphone"))))
        assertTrue(lines.toString(), lines.none { "microphone" in it })
    }

    @Test fun musicAndMapsGetTheirOrdinaryReason() {
        val music = recorded(app("music"), activity(run(at(28, 1), at(28, 5), 4 * hour, setOf("mediaPlayback")), opened = 4, last = at(28, 1)))
        assertTrue(music.toString(), "What ran is the kind used for music and other sound" in music)
        val maps = recorded(app("maps", granted = setOf(fine)), activity(run(at(28, 1), at(28, 5), hour, setOf("location")), opened = 2, last = at(28, 1)))
        assertTrue(maps.toString(), maps.any { it.startsWith("What ran is allowed to use your location, as maps and fitness apps do.") })
    }

    /** Spyware can call its service a music player. The app's own word must not calm anyone down. */
    @Test fun aHiddenAppGetsNoOrdinaryReason() {
        val a = activity(run(at(28, 1), at(28, 5), 4 * hour, setOf("mediaPlayback", "location")))
        val lines = recorded(app("x", granted = setOf(fine), icon = IconState.NONE, source = InstallSource.FILE), a)
        assertTrue(lines.toString(), "What ran says it's for playing sound" in lines)
        assertTrue(lines.toString(), lines.none { "as maps" in it || "kind used" in it })
    }

    @Test fun ranButNeverOpenedIsSaidForAppsTheOwnerAdded() {
        val a = activity(run(at(28, 1), at(28, 5), hour))
        assertTrue("Not opened since the records begin" in recorded(app("a"), a))
        assertFalse("Not opened since the records begin" in recorded(app("a", system = true), a))
    }

    @Test fun dataIsAnAmountAndSharedCountsSaySo() {
        assertTrue("Used 40 MB of data" in recorded(app("a"), activity(data = 40_400_000)))
        assertTrue("Used 1.2 GB of data, counted together with 3 other apps" in recorded(app("a"), activity(data = 1_234_000_000, shared = 3)))
        assertTrue("Used 9.5 MB of data, counted together with 1 other app" in recorded(app("a"), activity(data = 9_500_000, shared = 1)))
        assertTrue("not read is not zero, and says nothing here", recorded(app("a"), activity(opened = 1, last = now)).none { "data" in it })
    }

    @Test fun noRecordIsNotNothing() {
        assertEquals(listOf("Android has no record of this app in that time"), recorded(app("a"), null))
        assertEquals(listOf("Android has no record of this app in that time"), recorded(app("a"), activity()))
    }

    // ---- what it could do ----

    @Test fun allowedLinesNeedThePermissionAndTheServiceType() {
        val a = app("a", types = setOf("microphone", "camera"), granted = setOf(mic), boot = true)
        assertEquals(listOf("Starts itself when the phone turns on", "Allowed to use the microphone in the background"), BackgroundWords.allowed(a))
        assertEquals("mic permission alone is for when it's open", emptyList<String>(), BackgroundWords.allowed(app("b", granted = setOf(mic))))
    }

    /** Android only insists on the service type for apps built for 11 and up, so old apps can use the mic without saying so. */
    @Test fun oldAppsDontHaveToDeclareTheMicrophone() {
        assertTrue("Allowed to use the microphone in the background" in BackgroundWords.allowed(app("old", granted = setOf(mic), target = 26)))
        assertTrue("target not known", BackgroundWords.allowed(app("b", granted = setOf(mic), target = 0)).isEmpty())
    }

    @Test fun locationAllTheTimeIsStrongerThanAService() {
        assertEquals(listOf("Allowed to see your location all the time"), BackgroundWords.allowed(app("a", setOf("location"), setOf(fine, always))))
        assertEquals(listOf("Allowed to use your location in the background, once it has been opened"), BackgroundWords.allowed(app("a", setOf("location"), setOf(fine))))
    }

    @Test fun powersThatKeepItRunning() {
        val on = PowerState.ON
        val lines = BackgroundWords.allowed(app("a", powers = mapOf(
            Power.ACCESSIBILITY to on, Power.NOTIFICATIONS to on, Power.SILENT_SCREEN_CAPTURE to on, Power.BATTERY_EXEMPT to on)))
        assertEquals(listOf(
            "Allowed to record the screen without asking", "Kept running by Android, as an accessibility service",
            "Kept running by Android, to read your notifications", "Allowed to keep running when Android saves battery"), lines)
        assertTrue("offered but switched off", BackgroundWords.allowed(app("a", powers = mapOf(Power.ACCESSIBILITY to PowerState.AVAILABLE))).isEmpty())
    }

    @Test fun switchedOffAndStoppedAppsDontStartThemselves() {
        assertEquals(listOf("Switched off, so it can't run"), BackgroundWords.allowed(app("a", boot = true, enabled = false)))
        val stopped = app("a", types = setOf("microphone"), granted = setOf(mic), boot = true, stopped = true)
        assertEquals("Stopped, so it can't start itself until someone opens it", BackgroundWords.allowed(stopped)[0])
        assertTrue(BackgroundWords.allowed(stopped).none { "Starts itself" in it })
        assertFalse(BackgroundWords.canStartItself(stopped))
        assertTrue(BackgroundWords.canStartItself(app("a", boot = true)))
    }

    // ---- order ----

    private val spy = app("System Sync", setOf("microphone", "location"), setOf(mic, fine, always), true, InstallSource.FILE, IconState.NONE)
    private val spyRan = activity(run(at(20, 1), null, 90 * hour, setOf("microphone", "location")))
    private val music = app("Music", setOf("mediaPlayback"), setOf(mic))
    private val musicRan = activity(run(at(27, 20), at(28, 6), 10 * hour, setOf("mediaPlayback")), opened = 9, last = at(28, 6))
    private val maps = app("Maps", setOf("location"), setOf(fine, always, mic))
    private val mapsRan = activity(run(at(28, 8), at(28, 10), 30 * min, setOf("location")), opened = 5, last = at(28, 8))
    private val notes = app("Notes")
    private val phone = app("Phone Services", setOf("microphone", "location"), setOf(mic, fine, always), true, system = true, icon = IconState.NONE)
    private val phoneRan = activity(run(null, null, 100 * hour))
    private val own = app("RF Watch", setOf("location"), setOf(fine, always, mic), source = InstallSource.FILE)
    private val ownRan = activity(run(null, null, 100 * hour, setOf("location")))

    private fun order(vararg items: Pair<AppProfile, AppActivity?>) =
        BackgroundWords.mostTellingFirst(items.toList(), own.packageName, { it.first }, { it.second }).map { it.first.label }

    @Test fun theHiddenRecorderComesBeforeMusicAndMaps() {
        assertEquals(
            listOf("System Sync", "Maps", "Music", "Notes", "RF Watch", "Phone Services"),
            order(phone to phoneRan, own to ownRan, notes to null, music to musicRan, maps to mapsRan, spy to spyRan),
        )
    }

    @Test fun aSpyCallingItselfAMusicPlayerStillComesFirst() {
        val disguised = spy.copy(selfStart = SelfStart(true, setOf("mediaPlayback")))
        val ran = activity(run(at(20, 1), null, 90 * hour, setOf("mediaPlayback")))
        assertEquals(listOf("System Sync", "Maps", "Music"), order(music to musicRan, maps to mapsRan, disguised to ran))
    }

    @Test fun withoutUsageAccessTheOrderComesFromWhatAppsCouldDo() {
        assertEquals("System Sync", order(notes to null, music to null, spy to null)[0])
    }

    @Test fun rowLinePrefersWhatWasRecorded() {
        assertEquals("Ran for up to 3 days 18 h while the screen was off", BackgroundWords.rowLine(spy, spyRan, report, zone))
        assertEquals("Allowed to see your location all the time", BackgroundWords.rowLine(spy.copy(selfStart = SelfStart()), null, report, zone))
        assertEquals("Starts itself when the phone turns on", BackgroundWords.rowLine(spy, null, null, zone))
        assertEquals("Opened 2 times, last at 6 pm today", BackgroundWords.rowLine(notes, activity(opened = 2, last = now), report, zone))
        assertEquals("No sign that it starts itself", BackgroundWords.rowLine(notes, null, null, zone))
    }

    // ---- the rest ----

    @Test fun periodSaysWhatAndroidKept() {
        assertEquals("From 9:14 am on Fri 18 Dec to now. That's the oldest record Android kept.", BackgroundWords.period(report, zone))
    }

    @Test fun durations() {
        assertEquals("less than a minute", BackgroundWords.duration(59_000))
        assertEquals("1 min", BackgroundWords.duration(min))
        assertEquals("6 h", BackgroundWords.duration(6 * hour + 20_000))
        assertEquals("47 h 59 min", BackgroundWords.duration(48 * hour - min))
        assertEquals("2 days", BackgroundWords.duration(48 * hour))
        assertEquals("3 days 4 h", BackgroundWords.duration(76 * hour + 5 * min))
    }

    @Test fun amounts() {
        assertEquals("less than 1 KB", BackgroundWords.amount(12))
        assertEquals("350 KB", BackgroundWords.amount(350_400))
        assertEquals("1 MB", BackgroundWords.amount(999_999))
        assertEquals("1.2 MB", BackgroundWords.amount(1_249_000))
        assertEquals("10 MB", BackgroundWords.amount(9_990_000))
    }

    @Test fun appsThatCouldExplainALiveSensorHaveSomethingRunningNow() {
        val r = report.copy(apps = listOf(
            AppActivity("rec", listOf(run(at(28, 17), null, 0, setOf("microphone")))),
            AppActivity("old", listOf(run(at(28, 1), at(28, 2), 0, setOf("microphone")))),
            AppActivity("maps", listOf(run(at(28, 17), null, 0, setOf("location")))),
        ))
        assertEquals(listOf("rec"), BackgroundWords.mayBeUsing(SensorKind.MICROPHONE, r))
        assertEquals("The microphone is on. Android doesn't tell us which app. Recorder had something running that is allowed to use it.",
            BackgroundWords.withPossible("The microphone is on. Android doesn't tell us which app.", listOf("Recorder")))
        assertEquals("Line.", BackgroundWords.withPossible("Line.", emptyList()))
    }

    @Test fun nothingSaysWhatItMustNot() {
        val never = Regex("(?i)\\b(clean|safe|protected|all clear|infected|hacked|threat|danger|tracked|recorded you|spied)\\b|\u2014|!")
        val all = listOf(spy to spyRan, music to musicRan, maps to mapsRan, phone to phoneRan, own to ownRan, notes to null)
            .flatMap { (a, r) -> recorded(a, r) + BackgroundWords.allowed(a) + BackgroundWords.rowLine(a, r, report, zone) }
        assertEquals(emptyList<String>(), all.filter { never.containsMatchIn(it) })
    }
}
