package com.rfwatch.app.scan.spy.watch

import android.content.Intent
import com.rfwatch.app.alerts.phoneChangedWords
import com.rfwatch.app.data.crypto.KeyMissingException
import com.rfwatch.app.scan.spy.RememberSwitch
import com.rfwatch.app.scan.spy.ScanMemory
import com.rfwatch.app.scan.spy.Seal
import com.rfwatch.app.scan.spy.SealedFile
import com.rfwatch.core.cs.spy.*
import java.io.File
import java.security.ProviderException
import java.util.concurrent.Executor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real files and rules. Android's answers, its events and its job planner are faked. */
class SpyWatchTest {
    @get:Rule val folder = TemporaryFolder()

    /** The encryption itself is tested with ScanMemory. This only has to be unreadable as text, and lose its key. */
    private class XorSeal : Seal {
        var key = true
        var down = false
        private fun flip(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x5A).toByte() }
        override fun seal(plain: ByteArray): ByteArray { if (down) throw ProviderException("down"); key = true; return flip(plain) }
        override fun open(sealed: ByteArray): ByteArray { if (down) throw ProviderException("down"); if (!key) throw KeyMissingException(); return flip(sealed) }
        override fun forget() { key = false }
        override fun isTransient(e: Throwable) = false
    }

    private class FakePhone : WatchPhone {
        val apps = LinkedHashMap<String, AppProfile>()
        var a11y: Reading<Set<String>> = Reading.Read(emptySet())
        var listeners: Reading<Set<String>> = Reading.Read(emptySet())
        var asked = 0
        var during: () -> Unit = {}
        override fun signers(): Reading<Map<String, SignedApp>> { asked++; return Reading.Read(apps.mapValues { SignedApp(it.value.certSha256, it.value.label) }) }
        override fun app(pkg: String): Reading<AppProfile> { asked++; during(); return apps[pkg]?.let { Reading.Read(it) } ?: Reading.NotRead(WhyNot.FAILED) }
        override fun withFile(app: AppProfile) = app
        override fun label(pkg: String) = apps[pkg]?.label
        override fun accessibility(): Reading<Set<String>> { asked++; return a11y }
        override fun notificationAccess(): Reading<Set<String>> { asked++; return listeners }
    }

    private class FakeEvents : WatchEvents {
        var listener: ((WatchEvent) -> Unit)? = null
        var starts = 0
        override fun start(on: (WatchEvent) -> Unit) { starts++; listener = on }
        override fun stop() { listener = null }
        fun send(e: WatchEvent) { listener?.invoke(e) }
    }

    /** Outlives the app, like Android's own planner. */
    private class FakeJob : DailyJob {
        var planned = false
        var timesPlanned = 0
        var broken = false
        override fun keep() { if (broken) throw IllegalArgumentException("no such service"); if (!planned) { planned = true; timesPlanned++ } }
        override fun cancel() { planned = false }
    }

    private class FakeSettings : WatchSettings { override var daily = true; override var problem: WhyNot? = null }

    private val hour = 3600_000L
    private val t0 = 1_760_000_000_000L
    private var clock = t0
    private val phone = FakePhone()
    private val events = FakeEvents()
    private val job = FakeJob()
    private val settings = FakeSettings()
    private val listed = HashSet<String>()
    private val seal = XorSeal()
    private val switch = object : RememberSwitch { override var on = true }
    private var unlocked = true
    private val shown = HashSet<Int>()
    private var notices = 0
    private var reads = 0
    private var whileReading: () -> Unit = {}
    private val scanPath by lazy { File(folder.root, "memory") }
    private val path by lazy { File(folder.root, "watch") }
    private val memory by lazy { ScanMemory(SealedFile({ scanPath }, XorSeal(), sleep = {}), switch, { unlocked }, { false }, 1, "b1") }
    private val atOnce = Executor { it.run() }

    /** A new one each time stands for the app having been closed in between. */
    private fun watch(allowed: Boolean = true, live: Executor = atOnce, onTheList: (AppProfile) -> Boolean = { it.packageName in listed }) = SpyWatch(
        allowed,
        WatchPhoneParts(phone, events, job, settings, onTheList, { reads++; whileReading(); Reading.Read(WatchedApps(phone.apps.values.toList(), emptyList())) },
            notice = { notices++; shown += 1 }, clearNotice = { shown.clear() }),
        WatchStore(SealedFile({ path }, seal, sleep = {}), { memory.remember }, { unlocked }, { clock }), memory, live, atOnce, { clock },
    )

    private fun app(pkg: String, cert: String = "AA", vararg on: Power) = AppProfile(
        packageName = pkg, label = "Name of $pkg", certSha256 = listOf(cert), install = InstallInfo(InstallSource.PLAY, null, t0, t0),
        requested = setOf("x"), powers = Power.entries.associateWith { if (it in on) PowerState.ON else PowerState.OFF },
    )
    private fun install(a: AppProfile) { phone.apps[a.packageName] = a; events.send(WatchEvent.Added(a.packageName)) }
    private fun update(a: AppProfile) { phone.apps[a.packageName] = a; events.send(WatchEvent.Updated(a.packageName)) }
    private fun remove(pkg: String) { phone.apps -= pkg; events.send(WatchEvent.Removed(pkg)) }
    private fun a11y(vararg on: String) { phone.a11y = Reading.Read(on.toSet()); events.send(WatchEvent.Accessibility) }
    private fun scan() = runBlocking { memory.compareAndSave(phone.apps.values.toList(), emptyList(), clock) }
    private fun SpyWatch.kinds() = (notes() as Reading.Read).value.map { it.kind }
    private fun SpyWatch.runJob() { var done = false; runDaily { done = true }; assertTrue(done) }

    @Test fun aNewAppGivesOneNotice() {
        val w = watch().apply { start() }
        assertEquals(0, notices)
        install(app("a.a"))
        assertEquals(1, notices)
        assertEquals(WatchNote(WatchKind.APP_ADDED, t0, "a.a", "Name of a.a"), (w.notes() as Reading.Read).value.single())
    }

    @Test fun anUpdateWithTheSameKeyGivesNoneAndANewSignerGivesOne() {
        phone.apps["a.a"] = app("a.a")
        val w = watch().apply { start() }
        update(app("a.a"))
        update(app("a.a").copy(certSha256 = emptyList())) // couldn't be read
        update(app("a.a"))
        assertEquals(0, notices)
        update(app("a.a", "BB"))
        assertEquals(1, notices)
        assertEquals(listOf(WatchKind.NEW_SIGNER), w.kinds())
        update(app("a.a", "BB"))
        assertEquals(1, notices)
    }

    @Test fun anAppRemovedAndPutBackWithAnotherKeyIsANewSigner() {
        phone.apps["a.a"] = app("a.a")
        val w = watch().apply { start() }
        remove("a.a")
        install(app("a.a", "BB"))
        assertEquals(listOf(WatchKind.NEW_SIGNER, WatchKind.APP_ADDED, WatchKind.APP_REMOVED), w.kinds())
        assertEquals("Name of a.a", (w.notes() as Reading.Read).value.last().label)
    }

    @Test fun anUpdateIsNotARemoval() {
        fun of(action: String, replacing: Boolean, pkg: String? = "a.a") = WatchEvent.of(action, pkg, replacing, "me")
        assertNull(of(Intent.ACTION_PACKAGE_REMOVED, true))
        assertNull(of(Intent.ACTION_PACKAGE_ADDED, true))
        assertEquals(WatchEvent.Updated("a.a"), of(Intent.ACTION_PACKAGE_REPLACED, true))
        assertEquals(WatchEvent.Removed("a.a"), of(Intent.ACTION_PACKAGE_REMOVED, false))
        assertEquals(WatchEvent.Added("a.a"), of(Intent.ACTION_PACKAGE_ADDED, false))
        assertNull(of(Intent.ACTION_PACKAGE_ADDED, false, "me"))
        assertNull(of(Intent.ACTION_PACKAGE_ADDED, false, null))
    }

    @Test fun aListedAppIsToldOnceAndAgainWhenItComesBack() {
        phone.apps["a.bad"] = app("a.bad")
        listed += "a.bad"
        val w = watch().apply { start() }
        repeat(3) { update(app("a.bad")); clock += 24 * hour }
        assertEquals(1, notices)
        remove("a.bad"); install(app("a.bad"))
        assertEquals(listOf(WatchKind.ON_THE_LIST, WatchKind.APP_ADDED, WatchKind.APP_REMOVED, WatchKind.ON_THE_LIST), w.kinds())
    }

    @Test fun aBrokenListStillTellsThatTheAppIsNew() {
        val w = watch(onTheList = { throw IndicatorDbException("damaged") }).apply { start() }
        install(app("a.a"))
        assertEquals(listOf(WatchKind.APP_ADDED), w.kinds())
    }

    @Test fun accessibilitySwitchedOnGivesOneAndOffNone() {
        phone.a11y = Reading.Read(setOf("old/old.S"))
        val w = watch().apply { start() }
        assertEquals("what was already on is the starting point", 0, notices)
        a11y("old/old.S", "a.a/a.a.S")
        a11y("a.a/a.a.S", "old/old.S")
        assertEquals(1, notices)
        a11y("old/old.S")
        assertEquals(1, notices)
        a11y("old/old.S", "a.a/a.a.S")
        assertEquals("on again is news again", 2, notices)
        assertEquals(listOf(WatchKind.ACCESSIBILITY_ON, WatchKind.ACCESSIBILITY_ON), w.kinds())
    }

    @Test fun aSettingThatCannotBeReadIsNotSwitchedOff() {
        phone.listeners = Reading.Read(setOf("a.a/a.a.S"))
        watch().start()
        phone.listeners = Reading.NotRead(WhyNot.ANDROID_HIDES_IT); events.send(WatchEvent.NotificationAccess)
        phone.listeners = Reading.Read(setOf("a.a/a.a.S")); events.send(WatchEvent.NotificationAccess)
        assertEquals(0, notices)
        phone.listeners = Reading.Read(setOf("a.a/a.a.S", "b.b/b.b.S")); events.send(WatchEvent.NotificationAccess)
        assertEquals(1, notices)
    }

    @Test fun switchedOnWhileMonitoringWasOffIsNoticedAtTheNextStart() {
        watch().apply { start(); stop() }
        phone.a11y = Reading.Read(setOf("a.a/a.a.S"))
        val w = watch().apply { start() }
        assertEquals(1, notices)
        assertEquals(listOf(WatchKind.ACCESSIBILITY_ON), w.kinds())
    }

    @Test fun tenChangesGiveOneNotice() {
        val w = watch().apply { start() }
        repeat(10) { install(app("a.a$it")) }
        assertEquals("the same notice each time", 1, shown.size)
        assertEquals(10, w.kinds().size)
    }

    @Test fun aRestartKeepsTheDailyCheckAndItsSwitch() {
        phone.apps["a.a"] = app("a.a")
        scan()
        watch().start()
        assertEquals(1, reads)
        clock += 2 * hour
        val again = watch().apply { start() }
        assertEquals("not planned anew, or it might never come round", 1, job.timesPlanned)
        assertEquals("and not due yet", 1, reads)
        clock += 24 * hour
        again.runJob()
        assertEquals(2, reads)
        assertEquals(Reading.Read(clock), again.lastDaily())
        again.daily = false
        assertFalse(job.planned)
        watch().apply { start(); runJob(); assertFalse(daily) }
        assertFalse(job.planned)
        assertEquals(2, reads)
    }

    @Test fun theDailyCheckOnlyRunsWhileMonitoringDoes() {
        phone.apps["a.a"] = app("a.a")
        scan()
        val w = watch()
        w.runJob()
        w.start(); w.stop(); reads = 0
        w.runJob()
        assertEquals(0, reads)
        assertTrue("still there for after a restart", job.planned)
    }

    @Test fun theDailyCheckTellsOnceAndLeavesTheSavedScanAlone() {
        phone.apps["a.a"] = app("a.a")
        scan()
        val saved = scanPath.readBytes()
        phone.apps["a.a"] = app("a.a", "AA", Power.DEVICE_ADMIN)
        phone.apps["a.b"] = app("a.b")
        clock += 24 * hour
        val w = watch().apply { start() }
        assertEquals(1, notices)
        assertEquals(listOf(WatchKind.POWER_ON, WatchKind.APP_ADDED), w.kinds())
        repeat(100) { clock += 24 * hour; w.runJob() }
        assertEquals("also after the notes themselves are gone", 1, notices)
        assertTrue(saved.contentEquals(scanPath.readBytes()))
        val next = (scan() as Reading.Read).value
        assertEquals(setOf(ChangeType.POWER_ON, ChangeType.INSTALLED), next.changes.map { it.type }.toSet())
    }

    @Test fun whatMonitoringToldIsNotToldAgainByTheDailyCheck() {
        phone.apps["a.a"] = app("a.a")
        scan()
        val w = watch().apply { start() }
        install(app("a.b"))
        phone.apps["a.a"] = app("a.a", "AA", Power.ACCESSIBILITY); a11y("a.a/a.a.S")
        assertEquals(2, notices)
        repeat(3) { clock += 24 * hour; w.runJob() }
        assertEquals(2, notices)
    }

    @Test fun withoutSomethingToCompareWithItSaysNothingAndKeepsTheReason() {
        phone.apps["a.a"] = app("a.a")
        val w = watch().apply { start() }
        fun why() = (w.lastDaily() as Reading.NotRead).why
        assertEquals(WhyNot.FIRST_SCAN, why())
        scan(); phone.apps["a.b"] = app("a.b")
        unlocked = false; w.runJob()
        assertEquals(WhyNot.PHONE_LOCKED, why())
        unlocked = true; memory.remember = false; w.runJob()
        assertEquals(WhyNot.NEEDS_PERMISSION, why())
        assertEquals(0, notices)
        assertEquals("it doesn't read the apps for nothing", 0, reads)
    }

    @Test fun nothingIsSavedWhileRememberingIsOff() {
        memory.remember = false
        val w = watch().apply { start() }
        install(app("a.a"))
        assertEquals("a warning still comes", 1, notices)
        assertEquals(listOf(WatchKind.APP_ADDED), w.kinds())
        assertFalse(path.exists())
        assertTrue("nor is 'nothing' claimed later", watch().notes() is Reading.NotRead)
        memory.remember = true
        a11y("b.b/b.b.S")
        assertEquals("what came before stays unwritten", listOf(WatchKind.ACCESSIBILITY_ON), watch().kinds())
    }

    @Test fun nothingReadableIsOnDisk() {
        watch().apply { start() }
        install(app("com.example.secret"))
        assertTrue(path.exists())
        assertFalse("com.example.secret" in path.readText(Charsets.ISO_8859_1))
    }

    @Test fun aFileThatOnlyCannotBeOpenedNowIsNotOverwritten() {
        watch().start(); install(app("a.a"))
        seal.down = true
        val w = watch().apply { start() }
        install(app("a.b"))
        assertEquals(2, notices)
        assertEquals(1, w.kinds().size)
        seal.down = false
        install(app("a.c"))
        assertEquals(listOf("a.c", "a.b", "a.a"), (watch().notes() as Reading.Read).value.map { it.packageName })
    }

    @Test fun aDamagedFileIsNotCalledEmpty() {
        watch().start(); install(app("a.a"))
        path.writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, (watch().notes() as Reading.NotRead).why)
    }

    @Test fun wipeClearsEverything() {
        val w = watch().apply { start() }
        install(app("a.a"))
        assertTrue(w.wipe())
        assertEquals(emptyList<WatchKind>(), w.kinds())
        assertFalse(path.exists())
        assertTrue(shown.isEmpty())
        install(app("a.b"))
        assertEquals("and monitoring goes on", listOf(WatchKind.APP_ADDED), w.kinds())
    }

    @Test fun workStillRunningDuringAWipeLeavesNothingBehind() {
        val w = watch().apply { start() }
        phone.during = { phone.during = {}; w.wipe() }
        install(app("a.a"))
        assertEquals(0, notices)
        assertFalse(path.exists())
        assertEquals(emptyList<WatchKind>(), w.kinds())

        scan(); phone.apps["a.b"] = app("a.b")
        val waiting = ArrayList<Runnable>()
        val late = watch(live = { waiting += it }).apply { start() }
        val before = notices
        events.send(WatchEvent.Added("a.b"))
        late.wipe()
        waiting.toList().forEach { it.run() }
        assertEquals("nor does work that was still waiting", before, notices)
        assertFalse(path.exists())
    }

    @Test fun aWipeDuringTheDailyCheckLeavesNothingBehind() {
        phone.apps["a.a"] = app("a.a")
        scan()
        phone.apps["a.b"] = app("a.b")
        val w = watch()
        whileReading = { whileReading = {}; w.wipe() }
        w.start()
        assertEquals(1, reads)
        assertEquals(0, notices)
        assertFalse(path.exists())
        assertEquals(emptyList<WatchKind>(), w.kinds())
        assertNull(settings.problem)
    }

    @Test fun removingAnAppAgainRightAfterItCameBackIsTold() {
        phone.apps["a.a"] = app("a.a")
        val w = watch().apply { start() }
        remove("a.a"); install(app("a.a")); remove("a.a")
        assertEquals(listOf(WatchKind.APP_REMOVED, WatchKind.APP_ADDED, WatchKind.APP_REMOVED), w.kinds())
    }

    @Test fun startingTwiceListensOnceAndStoppingStopsIt() {
        val w = watch().apply { start(); start() }
        assertEquals(1, events.starts)
        w.stop(); w.stop()
        assertNull(events.listener)
    }

    @Test fun aFailureNeverReachesMonitoring() {
        job.broken = true
        phone.during = { throw NoClassDefFoundError("gone") }
        val w = watch().apply { start() }
        install(app("a.a"))
        phone.during = {}
        install(app("a.b"))
        assertEquals(listOf(WatchKind.APP_ADDED), w.kinds())
        w.stop()
    }

    @Test fun thePlayEditionStartsNothing() {
        val w = watch(allowed = false).apply { start(); daily = true; runJob() }
        install(app("a.a"))
        assertEquals(listOf(0, 0, 0, 0), listOf(events.starts, job.timesPlanned, phone.asked, reads))
        assertFalse(w.daily)
        assertTrue(w.notes() is Reading.NotRead)
    }

    @Test fun theNoticeNamesNoAppAndNeverSaysSpyware() {
        for (discreet in listOf(false, true)) {
            val words = phoneChangedWords(discreet).toList().joinToString(" ")
            for (tell in listOf("spy", "stalk", "tracker", "accessib")) assertFalse(words, words.contains(tell, ignoreCase = true))
            assertTrue(words, words.contains("open the app", ignoreCase = true))
        }
        assertEquals("the wording of every other discreet notice", "Reminder" to "Open the app for details", phoneChangedWords(true))
        assertEquals("Something changed on this phone" to "Open the app to see what changed", phoneChangedWords(false))
    }
}
