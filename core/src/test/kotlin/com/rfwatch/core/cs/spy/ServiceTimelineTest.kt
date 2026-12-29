package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.UsageKind.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceTimelineTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour
    private val t0 = 1_800_000_000_000L

    /** Minutes after [t0]. */
    private fun ev(minute: Long, kind: UsageKind, pkg: String = "android", cls: String? = null) =
        UsageEvent(t0 + minute * min, kind, pkg, cls)

    private fun build(vararg events: UsageEvent, now: Long = 600, days: List<ServiceDay> = emptyList()) =
        ServiceTimeline.build(events.toList(), t0 + now * min, days = days)

    private fun BackgroundReport.app(pkg: String) = apps.single { it.packageName == pkg }
    private fun BackgroundReport.run(pkg: String = "a") = app(pkg).runs.single()

    // ---- plain runs ----

    @Test fun startAndStopMakeOneRunWithItsScreenOffPart() {
        val run = build(
            ev(0, SCREEN_ON), ev(10, SERVICE_START, "a", "S"), ev(20, SCREEN_OFF), ev(50, SCREEN_ON), ev(60, SERVICE_STOP, "a", "S"),
        ).run()
        assertEquals(ServiceRun("a", "S", t0 + 10 * min, t0 + 60 * min, true, 30 * min), run)
    }

    @Test fun noStopStaysOpenAndCountsScreenOffUntilNow() {
        val r = build(ev(0, SERVICE_START, "a", "S"), ev(100, SCREEN_OFF), now = 160)
        assertNull(r.run().endMs)
        assertFalse(r.run().endKnown)
        assertEquals(60 * min, r.run().screenOffMs)
        assertEquals(60 * min, r.screenOffMs)
    }

    @Test fun stopWithoutStartWasAlreadyRunning() {
        val run = build(ev(0, SCREEN_OFF), ev(30, SERVICE_STOP, "a", "S")).run()
        assertNull(run.startMs)
        assertEquals(t0 + 30 * min, run.endMs)
        assertTrue(run.endKnown)
        assertEquals("it ran from the first record to the stop", 30 * min, run.screenOffMs)
    }

    @Test fun aSecondStopIsNotASecondRun() {
        val r = build(ev(0, SERVICE_START, "a", "S"), ev(5, SERVICE_STOP, "a", "S"), ev(6, SERVICE_STOP, "a", "S"))
        assertEquals(1, r.app("a").runs.size)
    }

    @Test fun aSecondStartEndsTheFirstRunAtAnUnknownTime() {
        val runs = build(ev(0, SERVICE_START, "a", "S"), ev(60, SERVICE_START, "a", "S"), ev(70, SERVICE_STOP, "a", "S")).app("a").runs
        assertEquals(listOf(t0 to t0 + 60 * min, t0 + 60 * min to t0 + 70 * min), runs.map { it.startMs to it.endMs })
        assertEquals(listOf(false, true), runs.map { it.endKnown })
    }

    @Test fun startAndStopInTheSameMillisecondKeepTheirOrder() {
        val run = build(ev(5, SERVICE_START, "a", "S"), ev(5, SERVICE_STOP, "a", "S")).run()
        assertEquals(run.startMs, run.endMs)
        assertTrue(run.endKnown)
    }

    // ---- several services ----

    @Test fun servicesAreKeptApartByNameAndByApp() {
        val r = build(
            ev(0, SERVICE_START, "a", "One"), ev(1, SERVICE_START, "a", "Two"), ev(2, SERVICE_START, "b", "One"),
            ev(3, SERVICE_STOP, "a", "One"), ev(9, SERVICE_STOP, "b", "One"),
        )
        assertEquals(mapOf("One" to t0 + 3 * min, "Two" to null), r.app("a").runs.associate { it.service to it.endMs })
        assertEquals(t0 + 9 * min, r.run("b").endMs)
    }

    @Test fun overlappingServicesCountScreenOffTimeOnce() {
        val a = build(
            ev(0, SCREEN_OFF), ev(0, SERVICE_START, "a", "One"), ev(30, SERVICE_START, "a", "Two"),
            ev(60, SERVICE_STOP, "a", "One"), ev(90, SERVICE_STOP, "a", "Two"), ev(100, SERVICE_START, "a", "One"), ev(110, SERVICE_STOP, "a", "One"),
        ).app("a")
        assertEquals(130 * min, a.runs.sumOf { it.screenOffMs })
        assertEquals(100 * min, a.screenOffMs)
    }

    @Test fun alreadyRunningServiceOverlappingAnotherCountsOnce() {
        val a = build(
            ev(0, SCREEN_OFF), ev(10, SERVICE_START, "a", "One"), ev(20, SERVICE_STOP, "a", "One"),
            ev(30, SERVICE_START, "a", "One"), ev(40, SERVICE_STOP, "a", "Two"), ev(50, SERVICE_STOP, "a", "One"),
        ).app("a")
        assertEquals("Two ran 0 to 40, One until 50", 50 * min, a.screenOffMs)
    }

    // ---- restarts ----

    @Test fun shutdownEndsRunsWithoutPretendingToKnowTheStop() {
        val r = build(ev(0, SERVICE_START, "a", "S"), ev(30, SHUTDOWN), ev(300, STARTUP), ev(400, SERVICE_STOP, "a", "S"))
        assertEquals(t0 + 30 * min, r.run().endMs)
        assertFalse(r.run().endKnown)
    }

    @Test fun offTimeStopsCountingWhileThePhoneIsOff() {
        val r = build(ev(0, SERVICE_START, "a", "S"), ev(10, SCREEN_OFF), ev(30, SHUTDOWN), ev(300, STARTUP), ev(310, SCREEN_ON))
        assertEquals(20 * min, r.run().screenOffMs)
        assertEquals(20 * min, r.screenOffMs)
    }

    @Test fun flatBatteryLeavesOnlyAStartup() {
        val run = build(ev(0, SERVICE_START, "a", "S"), ev(10, SCREEN_OFF), ev(25, APP_LEFT, "b"), ev(300, STARTUP)).run()
        assertEquals("the last thing recorded before it died", t0 + 25 * min, run.endMs)
        assertFalse(run.endKnown)
        assertEquals(15 * min, run.screenOffMs)
    }

    /** Android files the startup record when the owner first unlocks, after services that start before that. */
    @Test fun serviceStartedBeforeTheFirstUnlockSurvivesTheStartupRecord() {
        val run = build(ev(0, SHUTDOWN), ev(10, SERVICE_START, "a", "S"), ev(40, STARTUP), ev(50, SERVICE_STOP, "a", "S")).run()
        assertEquals(t0 + 10 * min, run.startMs)
        assertEquals(t0 + 50 * min, run.endMs)
        assertTrue(run.endKnown)
    }

    @Test fun twoShutdownRecordsForOneRestartAreHarmless() {
        val r = build(ev(0, SERVICE_START, "a", "S"), ev(30, SHUTDOWN), ev(30, SHUTDOWN), ev(31, STARTUP), ev(32, SERVICE_START, "a", "S"))
        assertEquals(listOf(t0 + 30 * min, null), r.app("a").runs.map { it.endMs })
    }

    @Test fun aStopAfterARestartIsNotAlreadyRunning() {
        assertTrue(build(ev(0, SHUTDOWN), ev(1, STARTUP), ev(5, SERVICE_STOP, "a", "S")).apps.none { it.runs.isNotEmpty() })
    }

    // ---- clock ----

    @Test fun clockSetBackNeverGivesARunThatEndsBeforeItStarts() {
        val r = build(ev(100, SCREEN_OFF), ev(100, SERVICE_START, "a", "S"), ev(40, SERVICE_STOP, "a", "S"))
        assertNull(r.run().startMs)
        assertTrue("we saw it start, so it wasn't running before the records", r.run().startUnclear)
        assertEquals(t0 + 40 * min, r.run().endMs)
        assertEquals(0L, r.run().screenOffMs)
        assertTrue(r.clockChanged)
    }

    @Test fun aStartInTheFutureIsNotAlreadyRunning() {
        val run = build(ev(0, SCREEN_OFF), ev(100, SERVICE_START, "a", "S"), now = 40).run()
        assertNull(run.startMs)
        assertTrue(run.startUnclear)
        assertFalse(build(ev(30, SERVICE_STOP, "a", "S")).run().startUnclear)
    }

    @Test fun clockSetBackAndForwardDoesNotCountTheJump() {
        val r = build(ev(0, SCREEN_OFF), ev(0, SERVICE_START, "a", "S"), ev(100, APP_LEFT, "b"), ev(10, APP_LEFT, "b"), ev(110, SERVICE_STOP, "a", "S"))
        assertEquals(110 * min, r.run().screenOffMs)
        assertTrue(r.clockChanged)
    }

    @Test fun aRecordFromTheFutureDoesNotInventTime() {
        val r = ServiceTimeline.build(
            listOf(ev(0, SCREEN_OFF), ev(0, SERVICE_START, "a", "S"), ev(0, APP_FRONT, "b"), UsageEvent(t0 + 9000 * day, APP_FRONT, "b"), ev(20, SERVICE_STOP, "a", "S")),
            t0 + 60 * min,
        )
        assertTrue("was ${r.run().screenOffMs}", r.run().screenOffMs <= 60 * min)
        assertTrue(r.app("b").lastOpenedMs!! <= r.toMs)
        assertTrue(r.clockChanged)
    }

    @Test fun recordsSecondsOutOfOrderAreSortedNotCalledAClockChange() {
        val r = ServiceTimeline.build(
            listOf(UsageEvent(t0 + 2_000, SERVICE_STOP, "a", "S"), UsageEvent(t0, SERVICE_START, "a", "S")), t0 + hour,
        )
        assertEquals(t0, r.run().startMs)
        assertFalse(r.clockChanged)
    }

    // ---- opened ----

    @Test fun movingAroundInsideAnAppIsOneOpening() {
        val a = build(
            ev(0, APP_FRONT, "a", "Main"), ev(1, APP_LEFT, "a", "Main"), ev(1, APP_FRONT, "a", "Chat"), ev(5, APP_LEFT, "a", "Chat"),
        ).app("a")
        assertEquals(1, a.timesOpened)
        assertEquals(t0, a.lastOpenedMs)
    }

    @Test fun leavingAndComingBackIsTwoOpenings() {
        val a = build(
            ev(0, APP_FRONT, "a"), ev(1, APP_LEFT, "a"), ev(1, APP_FRONT, "home"), ev(5, APP_LEFT, "home"), ev(5, APP_FRONT, "a"),
        ).app("a")
        assertEquals(2, a.timesOpened)
        assertEquals(t0 + 5 * min, a.lastOpenedMs)
    }

    @Test fun aQuickSystemDialogDoesNotCountAsReopening() {
        val r = ServiceTimeline.build(
            listOf(
                UsageEvent(t0, APP_FRONT, "a"), UsageEvent(t0 + 1_000, APP_LEFT, "a"), UsageEvent(t0 + 1_000, APP_FRONT, "permissions"),
                UsageEvent(t0 + 4_000, APP_LEFT, "permissions"), UsageEvent(t0 + 4_000, APP_FRONT, "a"),
            ),
            t0 + hour,
        )
        assertEquals(1, r.app("a").timesOpened)
    }

    @Test fun anAppWithNoLeaveRecordCanStillBeOpenedAgain() {
        val a = build(ev(0, APP_FRONT, "a"), ev(1, APP_FRONT, "home"), ev(60, APP_FRONT, "a")).app("a")
        assertEquals(2, a.timesOpened)
    }

    @Test fun screenOffWithTheAppInFrontThenUnlockingHoursLaterCountsAgain() {
        val a = build(ev(0, APP_FRONT, "a"), ev(5, APP_LEFT, "a"), ev(5, SCREEN_OFF), ev(300, SCREEN_ON), ev(300, APP_FRONT, "a")).app("a")
        assertEquals(2, a.timesOpened)
        assertEquals(t0 + 300 * min, a.lastOpenedMs)
    }

    // ---- Android's own daily totals ----

    private fun days(pkg: String, vararg ofDay: Pair<Long, Long>) =
        ofDay.map { (d, ms) -> ServiceDay(pkg, t0 + d * day, t0 + (d + 1) * day, ms) }

    /** The case that matters most: something started weeks ago and never stopped leaves no event at all. */
    @Test fun aServiceRunningSinceBeforeTheRecordsIsFoundFromDailyTotals() {
        val r = build(ev(0, SCREEN_OFF), ev(600, SCREEN_ON), now = 3 * 1440, days = days("a", 0L to day, 1L to day, 2L to day - 10 * min))
        assertEquals(ServiceRun("a", null, null, null, false, 600 * min), r.run())
        assertEquals(600 * min, r.app("a").screenOffMs)
    }

    @Test fun dailyTotalsAlreadyExplainedByRunsAddNothing() {
        val r = build(ev(0, SERVICE_START, "a", "S"), now = 2 * 1440, days = days("a", 0L to day, 1L to day))
        assertEquals("S", r.run().service)
    }

    @Test fun alwaysOnServiceIsFoundBesideAShortOne() {
        val a = build(
            ev(0, SCREEN_OFF), ev(10, SERVICE_START, "a", "Short"), ev(20, SERVICE_STOP, "a", "Short"), now = 1440, days = days("a", 0L to day),
        ).app("a")
        assertEquals(setOf("Short", null), a.runs.map { it.service }.toSet())
        assertEquals("counted once", day, a.screenOffMs)
    }

    @Test fun partOfADayIsNotProofOfAlwaysRunning() {
        assertTrue(build(ev(0, SCREEN_ON), now = 1440, days = days("a", 0L to 5 * hour)).apps.isEmpty())
    }

    @Test fun alwaysOnUntilARestartEndsAtTheRestart() {
        val r = build(
            ev(0, SCREEN_OFF), ev(1500, SHUTDOWN), ev(1501, STARTUP), now = 3 * 1440, days = days("a", 0L to day, 1L to hour),
        )
        assertEquals(t0 + 1500 * min, r.run().endMs)
        assertNull(r.run().startMs)
        assertFalse(r.run().endKnown)
        assertEquals(1500 * min, r.app("a").screenOffMs)
    }

    @Test fun alwaysOnAfterARestartHasItsOwnStartSoIsNotDoubled() {
        val r = build(
            ev(0, SHUTDOWN), ev(1, STARTUP), ev(2, SERVICE_START, "a", "S"), now = 3 * 1440, days = days("a", 0L to day, 1L to day, 2L to day),
        )
        assertEquals("S", r.run().service)
    }

    @Test fun stoppedYesterdayAfterDaysOnIsNotStillRunning() {
        val r = build(ev(1500, SERVICE_STOP, "a", "S"), now = 3 * 1440, days = days("a", 0L to day, 1L to 60 * min))
        assertEquals(t0 + 1500 * min, r.run().endMs)
    }

    // ---- the report ----

    @Test fun reportStartsAtTheOldestRecordNotTheOneAskedFor() {
        assertEquals(t0 + 3 * min, build(ev(3, SCREEN_ON), ev(9, SCREEN_OFF)).fromMs)
        val r = ServiceTimeline.build(listOf(ev(3, SCREEN_ON)), t0 + hour, recordsFromMs = t0 - day)
        assertEquals("an older record of a kind we don't use still counts", t0 - day, r.fromMs)
    }

    @Test fun nothingRecordedIsAnEmptyReportEndingNow() {
        val r = ServiceTimeline.build(emptyList(), t0)
        assertEquals(t0, r.fromMs)
        assertEquals(t0, r.toMs)
        assertTrue(r.apps.isEmpty())
    }

    @Test fun allowedTypesComeFromTheManifestOfTheServiceThatRan() {
        val r = ServiceTimeline.build(
            listOf(ev(0, SERVICE_START, "a", "Mic"), ev(0, SERVICE_START, "a", "Sync")), t0 + hour,
        ) { pkg, cls -> if (pkg == "a" && cls == "Mic") setOf("microphone") else emptySet() }
        assertEquals(mapOf("Mic" to setOf("microphone"), "Sync" to emptySet()), r.app("a").runs.associate { it.service to it.allowedTypes })
    }

    @Test fun manyDaysOfRecordsDontTakeLong() {
        val events = (0 until 300_000L).map { i ->
            val kind = listOf(SERVICE_START, SCREEN_OFF, APP_FRONT, SERVICE_STOP, SCREEN_ON, APP_LEFT)[(i % 6).toInt()]
            UsageEvent(t0 + i * 2_000, kind, "p${i / 6 % 200}", "S")
        }
        val began = System.nanoTime()
        assertEquals(200, ServiceTimeline.build(events, t0 + 600_000_000L).apps.size)
        assertTrue((System.nanoTime() - began) / 1_000_000 < 5_000)
    }

    // ---- data ----

    @Test fun dataIsAddedPerAppAndSharedCountsAreMarked() {
        val r = build(ev(0, APP_FRONT, "a"), ev(1, APP_FRONT, "gone"))
        val with = ServiceTimeline.withData(r, mapOf(10 to 500L, 20 to 900L, 99 to 7L), mapOf(10 to listOf("a"), 20 to listOf("x", "y"), 30 to listOf("quiet")))
        assertEquals(500L, with.app("a").dataBytes)
        assertEquals(0, with.app("a").dataSharedWith)
        assertEquals(900L to 1, with.app("x").let { it.dataBytes to it.dataSharedWith })
        assertEquals(900L to 1, with.app("y").let { it.dataBytes to it.dataSharedWith })
        assertNull("an app that is gone has no figure, which is not zero", with.app("gone").dataBytes)
        assertTrue("no activity and no data is not an entry", with.apps.none { it.packageName == "quiet" })
    }

    @Test fun anAppThatRanWithoutDataShowsZero() {
        val r = ServiceTimeline.withData(build(ev(0, APP_FRONT, "a")), mapOf(20 to 5L), mapOf(10 to listOf("a")))
        assertEquals(0L, r.app("a").dataBytes)
    }

    // ---- Android's numbers ----

    @Test fun androidCodesMapToKindsAndUnknownOnesAreIgnored() {
        assertEquals(SERVICE_START, UsageKind.of(19))
        assertEquals(SERVICE_STOP, UsageKind.of(20))
        assertEquals(APP_FRONT, UsageKind.of(1))
        assertNull("end of day, new in Android 17", UsageKind.of(3))
        assertNull(UsageKind.of(4711))
    }

    @Test fun serviceTypeBitsBecomeManifestWords() {
        assertEquals(setOf("location", "microphone"), ServiceTypes.names(8 or 128))
        assertEquals(setOf("specialUse"), ServiceTypes.names(1 shl 30))
        assertEquals(emptySet<String>(), ServiceTypes.names(0))
        assertEquals("not known to this version", emptySet<String>(), ServiceTypes.names(1 shl 20))
        assertEquals("means every type in the manifest", emptySet<String>(), ServiceTypes.names(-1))
    }
}
