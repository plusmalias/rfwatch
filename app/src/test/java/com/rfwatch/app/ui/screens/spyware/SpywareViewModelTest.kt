package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SpywareViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private class Scanner(var answer: suspend ((ScanStep, Int, Int) -> Unit) -> Reading<ScanReport>) : SpywareScanner {
        override suspend fun scan(onProgress: (ScanStep, Int, Int) -> Unit) = answer(onProgress)
        override fun lastReport(): ScanReport? = null
    }

    private class Memory : MemoryPart {
        val marks = HashSet<String>()
        var saves = true
        override fun lastScanMs(): Long? = at(12, 9)
        override var remember = true
        override fun recentChanges(): Reading<List<AppChange>> = Reading.Read(emptyList())
        override fun trusted(apps: List<AppReport>) = marks.toSet()
        override fun setTrusted(pkg: String, certSha256: String, on: Boolean) = saves.also { if (it) if (on) marks += pkg else marks -= pkg }
        val wasMe = ArrayList<String>()
        override fun thatWasMe(checkId: String) { check(saves); wasMe += checkId }
        var deletes = true
        override fun wipe() = deletes.also { if (it) marks.clear() }
    }

    private val good = report(app("a", VerdictLevel.LOOK), app("spy", VerdictLevel.KNOWN_SPYWARE, ThreatCategory.STALKERWARE))
    private fun TestScope.vm(scanner: Scanner, memory: MemoryPart? = null) =
        SpywareViewModel(SpywareParts(scanner, memory = memory), { NOW }, dispatcher).also { runCurrent() }

    @Test fun `a finished scan shows its report`() = runTest(dispatcher) {
        val vm = vm(Scanner { Reading.Read(good) }, Memory())
        assertEquals(ScanState.Idle(at(12, 9)), vm.scan.value)
        vm.startScan(); runCurrent()
        assertEquals(ScanState.Done, vm.scan.value)
        assertEquals(1, vm.view.value!!.known.size)
    }

    @Test fun `failing in any way is no result, and the earlier report is kept`() = runTest(dispatcher) {
        val scanner = Scanner { Reading.Read(good) }
        val vm = vm(scanner)
        vm.startScan(); runCurrent()
        listOf<suspend () -> Reading<ScanReport>>({ error("broken") }, { Reading.NotRead(WhyNot.TIMED_OUT) }, { Reading.Read(report()) }).forEach { bad ->
            scanner.answer = { bad() }
            vm.startScan(); runCurrent()
            assertIs<ScanState.Failed>(vm.scan.value)
            assertEquals(good, vm.view.value!!.report)
        }
        vm.showLastReport()
        assertEquals(ScanState.Done, vm.scan.value)
    }

    @Test fun `stop stops, and a late call from the old scan changes nothing`() = runTest(dispatcher) {
        lateinit var late: (ScanStep, Int, Int) -> Unit
        val scanner = Scanner { late = it; it(ScanStep.APP_FILES, 3, 9); awaitCancellation() }
        val vm = vm(scanner)
        vm.startScan(); runCurrent()
        assertEquals(3, (vm.scan.value as ScanState.Running).done)
        vm.stopScan(); runCurrent()
        late(ScanStep.APP_FILES, 4, 9)
        assertEquals(ScanState.Stopped, vm.scan.value)
        val old = late
        vm.startScan(); runCurrent()
        old(ScanStep.PHONE_HEALTH, 1, 1)
        assertEquals(ScanStep.APP_FILES, (vm.scan.value as ScanState.Running).step)
        vm.stopScan(); runCurrent()
    }

    @Test fun `a second press doesn't start a second scan`() = runTest(dispatcher) {
        var scans = 0
        val gate = CompletableDeferred<Unit>()
        val vm = vm(Scanner { scans++; gate.await(); Reading.Read(good) })
        vm.startScan(); vm.startScan(); runCurrent(); vm.startScan(); runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals(1, scans)
    }

    @Test fun `mine is saved, shown, and refused for known spyware`() = runTest(dispatcher) {
        val memory = Memory()
        val vm = vm(Scanner { Reading.Read(good) }, memory)
        vm.startScan(); runCurrent()
        vm.setMine("spy", true); runCurrent()
        assertTrue(memory.marks.isEmpty())
        vm.setMine("a", true); runCurrent()
        assertEquals(listOf("a"), vm.view.value!!.marked.map { it.packageName })
        memory.saves = false
        vm.setMine("a", false); runCurrent()
        assertTrue(vm.notSaved.value)
        val said = ArrayList<Boolean>()
        memory.deletes = false
        vm.forgetScans { said += it }; runCurrent()
        memory.deletes = true
        vm.forgetScans { said += it }; runCurrent()
        assertEquals(listOf(false, true), said)
        assertTrue(vm.view.value!!.marked.isEmpty())
    }

    @Test fun `that was me is saved, and the check stops asking`() = runTest(dispatcher) {
        val finger = HealthCheck("new_biometric", "New fingerprint or face", HealthState.LOOK, "Changed since an earlier scan", "One was added. Was it you?")
        val debug = HealthCheck("usb_debugging", "USB debugging", HealthState.LOOK, "On", "It's on.")
        val memory = Memory().also { it.saves = false }
        val vm = vm(Scanner { Reading.Read(good.copy(health = listOf(finger, debug))) }, memory)
        vm.startScan(); runCurrent()
        val said = ArrayList<Boolean>()
        vm.thatWasMe(finger.id) { said += it }; runCurrent()
        assertEquals(2, vm.view.value!!.healthToLookAt)
        memory.saves = true
        // Marking an app at the same moment loses neither.
        vm.thatWasMe(finger.id) { said += it }; vm.setMine("a", true); runCurrent()
        assertEquals(listOf(false, true), said)
        assertEquals(listOf("new_biometric"), memory.wasMe)
        val now = vm.view.value!!
        assertEquals(1, now.healthToLookAt)
        assertEquals(listOf("a"), now.marked.map { it.packageName })
        val c = now.report.health.first()
        assertEquals(HealthState.GOOD, c.state)
        assertTrue("You said this was you" in c.found && "Was it you" !in c.meaning)
    }

    /** Everything the screens hold about this phone goes with the wipe, also what a slower job was about to put back. */
    @Test fun `a wipe takes everything off the screen, and nothing brings it back`() = runTest(dispatcher) {
        val wipes = MutableStateFlow(0)
        val memory = Memory()
        val vm = SpywareViewModel(SpywareParts(Scanner { Reading.Read(good) }, memory = memory, wipes = wipes), { NOW }, dispatcher)
        runCurrent()
        vm.startScan(); runCurrent()
        vm.loadMemory(); runCurrent()
        assertNotNull(vm.memory.value)
        memory.saves = false
        vm.setMine("a", true); runCurrent()
        vm.open(SpywarePage.App("a")); vm.keepSpot(SpywarePage.App("a").key, ScrollSpot(3, 0))
        // Begun just before the wipe, finished after it.
        vm.setMine("a", true); vm.loadMemory(); vm.lookForTrackers()
        wipes.value = 1; runCurrent()
        assertNull(vm.view.value)
        assertNull(vm.memory.value)
        assertFalse(vm.notSaved.value)
        assertEquals(ScrollSpot(), vm.spot(SpywarePage.App("a").key))
        assertEquals(ScanState.Idle(null), vm.scan.value)
        assertEquals(listOf<SpywarePage>(SpywarePage.Home), vm.pages.value)
        assertEquals(TrackerState.NotRun, vm.trackers.value)
    }

    @Test fun `a wipe while the last report is being read leaves nothing`() = runTest(dispatcher) {
        val wipes = MutableStateFlow(0)
        var kept: ScanReport? = good
        val scanner = object : SpywareScanner {
            override suspend fun scan(onProgress: (ScanStep, Int, Int) -> Unit) = Reading.Read(good)
            override fun lastReport() = kept
        }
        // The wipe comes while the marks are being read for the old report.
        val memory = object : MemoryPart by Memory() {
            override fun trusted(apps: List<AppReport>): Set<String> { kept = null; wipes.value = 1; return emptySet() }
        }
        val vm = SpywareViewModel(SpywareParts(scanner, memory = memory, wipes = wipes), { NOW }, dispatcher)
        runCurrent()
        assertNull(vm.view.value)
        assertEquals(ScanState.Idle(null), vm.scan.value)
    }

    @Test fun `a message about one app isn't shown on the next`() = runTest(dispatcher) {
        val memory = Memory().also { it.saves = false }
        val vm = vm(Scanner { Reading.Read(good) }, memory)
        vm.startScan(); runCurrent()
        vm.open(SpywarePage.App("a"))
        vm.setMine("a", true); runCurrent()
        assertTrue(vm.notSaved.value)
        vm.back(); vm.open(SpywarePage.App("b"))
        assertFalse(vm.notSaved.value)
    }

    @Test fun `back goes one page up, then leaves`() = runTest(dispatcher) {
        val vm = vm(Scanner { Reading.Read(good) })
        vm.open(SpywarePage.LookAt); vm.open(SpywarePage.App("a")); vm.open(SpywarePage.App("a"))
        vm.keepSpot("look", ScrollSpot(4, 2))
        assertTrue(vm.back())
        assertEquals(SpywarePage.LookAt, vm.pages.value.last())
        assertEquals(4, vm.spot("look").index)
        assertTrue(vm.back())
        assertEquals(0, vm.spot("look").index)
        assertFalse(vm.back())
    }

    @Test fun `apps whose files couldn't be read are not counted as checked for trackers`() = runTest(dispatcher) {
        val trackers = object : TrackerPart {
            override val credit = ""
            override suspend fun scanAll(apps: List<AppProfile>, onProgress: (Int, Int) -> Unit) =
                apps.associate { it.packageName to if (it.packageName == "a") Reading.Read(emptyList<TrackerHit>()) else Reading.NotRead(WhyNot.FAILED) }
        }
        val vm = SpywareViewModel(SpywareParts(Scanner { Reading.Read(good) }, trackers = trackers), { NOW }, dispatcher)
        vm.startScan(); runCurrent()
        vm.lookForTrackers(); runCurrent()
        val done = assertIs<TrackerState.Done>(vm.trackers.value)
        assertEquals(1, done.checked)
        assertEquals(setOf("spy"), done.notRead)
    }

    @Test fun `a list test that breaks says the list doesn't work`() = runTest(dispatcher) {
        val db = object : DbPart {
            override suspend fun info(): DbInfo = error("damaged")
            override suspend fun selfTest(): Boolean = error("damaged")
        }
        val vm = SpywareViewModel(SpywareParts(Scanner { Reading.Read(good) }, db = db), { NOW }, dispatcher)
        assertNull(vm.selfTest.value)
        vm.testList(); vm.loadDbInfo(); runCurrent()
        assertEquals(false, vm.selfTest.value)
        assertIs<Reading.NotRead>(vm.db.value)
    }

    // ---- Paired devices, the diary, what monitoring noticed, and what was looked at

    private class Paired(var answer: suspend () -> Reading<List<PairedDevice>>) : PairedPart {
        val mine = HashSet<String>()
        var keeps = true
        override suspend fun read() = answer().let { r -> if (r is Reading.Read) Reading.Read(r.value.map { it.copy(mine = it.id in mine) }) else r }
        override fun setMine(id: String, on: Boolean) { if (keeps) if (on) mine += id else mine -= id }
    }
    private class Watch : WatchPart {
        var broken = false
        var keeps = true
        private var on = false
        override fun notes(): Reading<List<WatchNote>> = if (broken) error("broken") else Reading.Read(emptyList())
        override var daily: Boolean
            get() = on
            set(v) { if (keeps) on = v }
        override fun lastDaily(): Reading<Long>? = Reading.Read(NOW)
    }
    private class Looks : LooksPart {
        val dates = HashMap<String, Long>()
        override var ticket = 0
        override fun looked(): Reading<Map<String, Long>> = Reading.Read(dates.toMap())
        override fun markLooked(id: String, ticket: Int) = (ticket == this.ticket).also { if (it) dates[id] = NOW }
        override fun wipe() = true.also { ticket++; dates.clear() }
    }
    private val headphones = PairedDevice("x", "Headphones", PairedKind.HEADPHONES, NOW, isNew = true)
    private fun TestScope.more(paired: PairedPart? = null, diary: DiaryPart? = null, watch: WatchPart? = null, looks: LooksPart? = null, wipes: MutableStateFlow<Int> = MutableStateFlow(0)) =
        SpywareViewModel(SpywareParts(Scanner { Reading.Read(good) }, paired = paired, diary = diary, watch = watch, wipes = wipes), { NOW }, dispatcher, looks).also { runCurrent() }

    @Test fun `a part that breaks says so, and never looks empty`() = runTest(dispatcher) {
        val vm = more(Paired { error("broken") }, object : DiaryPart { override suspend fun read(): Reading<SensorDiary> = error("broken") }, Watch().apply { broken = true })
        assertNull(vm.paired.value)
        vm.loadPaired(); vm.loadDiary(); vm.loadNoticed(); runCurrent()
        assertIs<Reading.NotRead>(vm.paired.value)
        assertIs<Reading.NotRead>(vm.diary.value)
        assertIs<Reading.NotRead>(vm.noticed.value!!.notes)
        // Trouble with the notes doesn't hide when it last compared.
        assertEquals(Reading.Read(NOW), vm.noticed.value!!.last)
    }

    @Test fun `mine is read back, so what wasn't kept isn't shown as kept`() = runTest(dispatcher) {
        val part = Paired { Reading.Read(listOf(headphones)) }
        val vm = more(part)
        val said = ArrayList<Boolean>()
        vm.setPairedMine("x", true) { said += it }; runCurrent()
        assertTrue(vm.paired.value!!.valueOrNull()!!.single().mine)
        part.keeps = false
        vm.setPairedMine("x", false) { said += it }; runCurrent()
        assertTrue(vm.paired.value!!.valueOrNull()!!.single().mine)
        assertEquals(listOf(true, false), said)
    }

    @Test fun `an older reading that ends later doesn't undo a newer one`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        val vm = more(Paired { if (reads++ == 0) { gate.await(); Reading.Read(emptyList()) } else Reading.Read(listOf(headphones)) })
        vm.loadPaired(); runCurrent()
        vm.loadPaired(); runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals(1, vm.paired.value!!.valueOrNull()!!.size)
    }

    @Test fun `the daily switch shows what was really kept`() = runTest(dispatcher) {
        val part = Watch()
        val vm = more(watch = part)
        val said = ArrayList<Boolean>()
        vm.setDaily(true) { said += it }; runCurrent()
        assertEquals(true, vm.noticed.value!!.daily)
        part.keeps = false
        vm.setDaily(false) { said += it }; runCurrent()
        assertEquals(true, vm.noticed.value!!.daily)
        assertEquals(listOf(true, false), said)
    }

    @Test fun `a wipe clears these too, and a reading begun before it doesn't come back`() = runTest(dispatcher) {
        val wipes = MutableStateFlow(0)
        val gate = CompletableDeferred<Unit>()
        val looks = Looks()
        val vm = more(Paired { Reading.Read(listOf(headphones)) }, object : DiaryPart { override suspend fun read(): Reading<SensorDiary> { gate.await(); return Reading.Read(SensorDiary(emptyList(), emptyList())) } }, Watch(), looks, wipes)
        vm.loadPaired(); vm.loadNoticed(); vm.markLooked("chats"); vm.loadDiary(); runCurrent()
        assertEquals(setOf("chats"), vm.looked.value!!.valueOrNull()!!.keys)
        looks.wipe(); wipes.value = 1; runCurrent()
        gate.complete(Unit); runCurrent()
        listOf(vm.paired.value, vm.diary.value, vm.noticed.value, vm.looked.value).forEach(::assertNull)
    }

    @Test fun `without these parts nothing is asked or shown`() = runTest(dispatcher) {
        val vm = more()
        vm.loadPaired(); vm.loadDiary(); vm.loadNoticed(); vm.loadLooked(); vm.markLooked("x"); vm.setDaily(true); vm.setPairedMine("x", true); runCurrent()
        listOf(vm.paired.value, vm.diary.value, vm.noticed.value, vm.looked.value).forEach(::assertNull)
    }
}
