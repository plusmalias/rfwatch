package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.*
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpywareScanTest {
    private val spy = FamilyInfo("SpyThing", ThreatCategory.STALKERWARE)
    private val apps = listOf(AppProfile("com.good", "Good"), AppProfile("com.bad", "Bad"))
    private val info = DbInfo("2026-12-29", mapOf(IndicatorKind.PACKAGE to 1), 1)
    private val logged = ArrayList<ScanReport>()

    private fun parts(
        read: suspend ((ScanStep, Int, Int) -> Unit) -> Reading<List<AppProfile>> = { Reading.Read(apps) },
        list: suspend () -> DbInfo? = { info },
        match: (AppProfile) -> List<IndicatorMatch> = { if (it.packageName == "com.bad") listOf(IndicatorMatch(IndicatorKind.CERT_SHA1, "AA", spy, MatchStrength.STRONG)) else emptyList() },
        background: suspend (Long) -> Reading<BackgroundReport> = { Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS) },
        health: suspend (List<AppProfile>) -> List<HealthCheck> = { emptyList() },
        changes: suspend (List<AppProfile>, List<HealthCheck>, Long) -> Reading<ChangeReport> = { _, _, _ -> Reading.Read(ChangeReport(null, emptyList())) },
        deep: suspend (Long) -> Reading<DeepReport> = { Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN) },
        identifier: (List<AppProfile>) -> (AppProfile) -> AppIdentity = { { AppIdentity() } },
        judge: (AppProfile, List<IndicatorMatch>, AppIdentity, Long) -> SpyVerdict = SpyScorer::assess,
        save: suspend (suspend () -> Unit) -> Boolean = { it(); true },
        now: () -> Long = { 1_000L },
    ) = SpywareScanParts(apps = read, list = list, match = match, identifier = identifier, judge = judge, save = save, secondMs = 5, background = background, deep = deep, health = health, changes = changes, log = { logged += it }, now = now)

    private fun run(p: SpywareScanParts, scan: SpywareScan = SpywareScan(p)) = runBlocking { scan.scan { _, _, _ -> } }

    @Test fun findsKnownSpywareAndKeepsTheReport() {
        val scan = SpywareScan(parts())
        val r = run(parts(), scan).valueOrNull()!!
        assertEquals(listOf("com.bad"), r.known.map { it.app.packageName })
        assertFalse("access that is switched off is not a failure", r.partlyChecked)
        assertEquals(r, scan.lastReport())
        assertEquals(1, logged.size)
        scan.forget()
        assertNull(scan.lastReport())
    }

    @Test fun aChangeThatWasTheOwnersStopsAsking() {
        val sim = HealthCheck("sim", "SIM cards", HealthState.LOOK, "Telstra, changed since an earlier scan", "One was swapped. Was it you?")
        val p = parts(health = { listOf(sim) })
        val scan = SpywareScan(p)
        run(p, scan)
        scan.wasMe("new_biometric")
        assertEquals(sim, scan.lastReport()!!.health.single())
        scan.wasMe("sim")
        assertEquals(HealthState.GOOD, scan.lastReport()!!.health.single().state)
        scan.forget()
        scan.wasMe("sim")
        assertNull(scan.lastReport())
    }

    @Test fun noAppListIsNoResultAtAll() {
        assertTrue(run(parts(read = { Reading.Read(emptyList()) })) is Reading.NotRead)
        assertTrue(run(parts(read = { throw IllegalStateException() })) is Reading.NotRead)
        assertTrue(logged.isEmpty())
    }

    @Test fun aListThatWontOpenIsNeverNothingFound() {
        for (broken in listOf<suspend () -> DbInfo?>({ null }, { throw IllegalStateException() })) {
            val r = run(parts(list = broken)).valueOrNull()!!
            assertTrue(r.partlyChecked)
            assertEquals(0, r.db.total)
        }
    }

    @Test fun oneBadAppDoesNotEndTheScan() {
        val r = run(parts(match = { if (it.packageName == "com.good") error("bad") else listOf(IndicatorMatch(IndicatorKind.CERT_SHA1, "AA", spy, MatchStrength.STRONG)) })).valueOrNull()!!
        assertEquals(1, r.known.size)
        assertEquals(listOf("com.good"), r.gaps.single { it.isFailure }.packages)
    }

    @Test fun anAppTooBigToReadIsNotTheEndOfTheScan() {
        assertTrue(read { throw OutOfMemoryError() } is Reading.NotRead)
    }

    @Test fun everyFailingPartIsReported() {
        val r = run(parts(background = { error("x") }, health = { error("x") }, deep = { Reading.NotRead(WhyNot.TIMED_OUT) }, changes = { _, _, _ -> error("x") })).valueOrNull()!!
        assertEquals(4, r.gaps.count { it.isFailure })
    }

    @Test fun anErrorInOnePartIsAGapNotACrash() {
        val r = run(parts(
            list = { throw NoClassDefFoundError() }, background = { throw OutOfMemoryError() }, health = { throw StackOverflowError() },
            deep = { throw LinkageError() }, changes = { _, _, _ -> throw InternalError() }, identifier = { throw ExceptionInInitializerError() },
        )).valueOrNull()!!
        assertEquals(6, r.gaps.count { it.isFailure })
        assertTrue(run(parts(read = { throw OutOfMemoryError() })) is Reading.NotRead)
    }

    @Test fun aPartThatHangsIsLeftBehind() {
        val never = CountDownLatch(1)
        // One waits politely, one blocks its thread as a stuck system service does.
        val r = run(parts(background = { CompletableDeferred<Reading<BackgroundReport>>().await() }, health = { withContext(Dispatchers.IO) { never.await() }; emptyList() })).valueOrNull()!!
        never.countDown()
        assertEquals(listOf(WhyNot.TIMED_OUT, WhyNot.TIMED_OUT), r.gaps.map { it.why })
        assertEquals("the rest still counts", 1, r.known.size)
        assertEquals(WhyNot.TIMED_OUT, (r.background as Reading.NotRead).why)
    }

    @Test fun aPartThatGivesUpWithItsOwnTimeoutDoesNotEndTheScan() {
        val r = run(parts(deep = { withTimeout(1) { CompletableDeferred<Reading<DeepReport>>().await() } }, identifier = { { withoutWaiting() } })).valueOrNull()!!
        assertEquals(2, r.gaps.count { it.isFailure })
    }
    private fun withoutWaiting(): AppIdentity = throw CancellationException("not ours")

    @Test fun notKnowingWhatAppsAreIsReported() {
        assertTrue(run(parts(identifier = { error("x") })).valueOrNull()!!.partlyChecked)
        val one = run(parts(identifier = { { if (it.packageName == "com.good") error("x") else AppIdentity() } })).valueOrNull()!!
        assertEquals(listOf("com.good"), one.gaps.single { it.isFailure }.packages)
    }

    @Test fun anAppThatCantBeJudgedIsNeverOrdinary() {
        val r = run(parts(judge = { _, _, _, _ -> error("x") })).valueOrNull()!!
        assertEquals("a match with the list still shows", listOf("com.bad"), r.known.map { it.app.packageName })
        assertEquals(listOf("com.good"), r.toLookAt.map { it.app.packageName })
        assertEquals(listOf("com.good", "com.bad"), r.gaps.single { it.isFailure }.packages)
    }

    /** On the list, but not known spyware: that holds when the scoring breaks too. */
    @Test fun anUnwantedAppThatCantBeJudgedIsNotCalledSpyware() {
        for (c in ThreatCategory.entries.filter { it.isUnwanted }) {
            val m = IndicatorMatch(IndicatorKind.CERT_SHA1, "AA", FamilyInfo("Thing", c), MatchStrength.STRONG)
            val r = run(parts(match = { listOf(m) }, judge = { _, _, _, _ -> error("x") })).valueOrNull()!!
            assertTrue("$c", r.known.isEmpty() && r.toLookAt.size == 2)
            assertTrue("$c", r.apps.all { it.verdict.level == VerdictLevel.LOOK && "Thing" in it.verdict.evidence.first().text })
        }
    }

    /** Nothing of it can run, so it is never an alarm, whatever breaks. */
    @Test fun aRemovedAppThatCantBeJudgedIsNotAnAlarm() {
        val m = IndicatorMatch(IndicatorKind.CERT_SHA1, "AA", FamilyInfo("Thing", ThreatCategory.STALKERWARE), MatchStrength.STRONG)
        val gone = AppProfile("com.gone", "Gone").copy(leftBehind = com.rfwatch.core.cs.spy.LeftBehind.REMOVED)
        val r = run(parts(read = { Reading.Read(listOf(gone)) }, match = { listOf(m) }, judge = { _, _, _, _ -> error("x") })).valueOrNull()!!
        assertEquals(VerdictLevel.LOOK, r.apps.single().verdict.level)
        assertTrue("Thing" in r.apps.single().verdict.evidence.first().text)
    }

    @Test fun aWipeThatIsStillGoingEndsTheScanWithAnAnswer() {
        val scan = SpywareScan(parts(save = { false }))
        assertTrue("not left waiting for ever", runBlocking { scan.scan { _, _, _ -> } } is Reading.NotRead)
        assertNull(scan.lastReport())
        assertTrue(logged.isEmpty())
    }

    /** Reading every app can take a minute, and "4 minutes ago" counts from when the dump ran. */
    @Test fun theDeepScanGetsTheTimeItStarts() {
        var clock = 1_000L; var got = 0L
        val p = parts(read = { clock = 90_000L; Reading.Read(apps) }, deep = { got = it; Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN) }, now = { clock })
        assertEquals(1_000L, run(p).valueOrNull()!!.atMs)
        assertEquals(90_000L, got)
    }

    @Test fun aReplacedMemoryFileIsNotAFailedCheck() {
        assertFalse(run(parts(changes = { _, _, _ -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED) })).valueOrNull()!!.partlyChecked)
    }

    @Test fun aWipeDuringTheScanSavesNothing() = runBlocking {
        val reached = CompletableDeferred<Unit>(); val go = CompletableDeferred<Unit>(); var compared = false
        val scan = SpywareScan(parts(health = { reached.complete(Unit); go.await(); emptyList() }, changes = { _, _, _ -> compared = true; Reading.Read(ChangeReport(null, emptyList())) }))
        val job = launch { scan.scan { _, _, _ -> } }
        reached.await(); scan.forget(); go.complete(Unit); job.join()
        assertNull(scan.lastReport())
        assertFalse(compared)
        assertTrue(logged.isEmpty())
    }

    @Test fun stoppingLeavesNoReport() = runBlocking {
        val reached = CompletableDeferred<Unit>()
        val scan = SpywareScan(parts(health = { reached.complete(Unit); CompletableDeferred<List<HealthCheck>>().await() }))
        val job = launch { scan.scan { _, _, _ -> } }
        reached.await()
        job.cancelAndJoin()
        assertNull(scan.lastReport())
        assertTrue(logged.isEmpty())
    }
}
