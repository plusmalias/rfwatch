package com.rfwatch.app.ui.screens.spyware

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.rfwatch.core.cs.spy.AppChange
import com.rfwatch.core.cs.spy.DbInfo
import com.rfwatch.core.cs.spy.HealthMemory
import com.rfwatch.core.cs.spy.LeftBehind
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.SensorDiary
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a list was scrolled to, so coming back lands on the same row. */
data class ScrollSpot(val index: Int = 0, val offset: Int = 0)

data class ListChoices(val filter: AppFilter? = null, val query: String = "", val sort: AppSort = AppSort.IMPORTANT)

/**
 * Owned by the activity, so a scan keeps going and its result stays when the person opens another tab or
 * turns the phone. Held in memory only: closing the app forgets the result.
 */
class SpywareViewModel(
    val parts: SpywareParts,
    private val clock: () -> Long = System::currentTimeMillis,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    /** When each thing was last looked at by hand. Null: no dates, and no button to keep one. */
    val looks: LooksPart? = null,
) : ViewModel() {

    private val _scan = MutableStateFlow<ScanState>(ScanState.Idle(null))
    val scan: StateFlow<ScanState> = _scan

    /** The newest finished report. Kept when a later scan is stopped or fails. */
    private val _view = MutableStateFlow<ReportView?>(null)
    val view: StateFlow<ReportView?> = _view

    private val _pages = MutableStateFlow<List<SpywarePage>>(listOf(SpywarePage.Home))
    val pages: StateFlow<List<SpywarePage>> = _pages

    private val _choices = MutableStateFlow(ListChoices())
    val choices: StateFlow<ListChoices> = _choices

    private val _trackers = MutableStateFlow<TrackerState>(TrackerState.NotRun)
    val trackers: StateFlow<TrackerState> = _trackers

    private val _check = MutableStateFlow<CheckState>(CheckState.Empty)
    val check: StateFlow<CheckState> = _check

    private val _db = MutableStateFlow<Reading<DbInfo>?>(null)
    val db: StateFlow<Reading<DbInfo>?> = _db

    private val _selfTest = MutableStateFlow<Boolean?>(null)
    val selfTest: StateFlow<Boolean?> = _selfTest

    /** True once a mark couldn't be saved, so the page can say so. */
    private val _notSaved = MutableStateFlow(false)
    val notSaved: StateFlow<Boolean> = _notSaved

    data class Memory(val remember: Boolean, val earlier: Reading<List<AppChange>>)

    /** Null until read: it is on disk and encrypted. */
    private val _memory = MutableStateFlow<Memory?>(null)
    val memory: StateFlow<Memory?> = _memory

    /** The four below are null until asked for. What couldn't be read says so, and is never an empty list. */
    private val _paired = MutableStateFlow<Reading<List<PairedDevice>>?>(null)
    val paired: StateFlow<Reading<List<PairedDevice>>?> = _paired

    private val _diary = MutableStateFlow<Reading<SensorDiary>?>(null)
    val diary: StateFlow<Reading<SensorDiary>?> = _diary

    private val _noticed = MutableStateFlow<Noticed?>(null)
    val noticed: StateFlow<Noticed?> = _noticed

    private val _looked = MutableStateFlow<Reading<Map<String, Long>>?>(null)
    val looked: StateFlow<Reading<Map<String, Long>>?> = _looked

    private val spots = HashMap<String, ScrollSpot>()
    private var scanJob: Job? = null
    @Volatile private var scanNumber = 0
    private var trackerJob: Job? = null
    private var checkJob: Job? = null

    /** Every job that reads or keeps something about this phone. A wipe ends them all, so none can put back what was wiped. */
    private var held = SupervisorJob(viewModelScope.coroutineContext[Job])
    private fun launchHeld(block: suspend CoroutineScope.() -> Unit): Job = viewModelScope.launch(held, block = block)

    init {
        // The scanner may hold a report from before this screen existed, such as after a crash of the activity.
        launchHeld {
            val old = attempt { parts.scanner.lastReport() }
            if (old != null) {
                val v = viewOf(old)
                if (_scan.value is ScanState.Idle) { _view.value = v; _scan.value = ScanState.Done }
            } else {
                val last = attempt { withContext(work) { parts.memory?.lastScanMs() } }
                _scan.update { if (it is ScanState.Idle) ScanState.Idle(last) else it }
            }
        }
    }

    init { viewModelScope.launch { parts.wipes.drop(1).collect { forgetEverything() } } }

    /** Everything was wiped in Settings: what this screen holds goes with it. */
    private fun forgetEverything() {
        scanNumber++
        held.cancel()
        held = SupervisorJob(viewModelScope.coroutineContext[Job])
        _view.value = null
        _memory.value = null
        _notSaved.value = false
        _paired.value = null
        _diary.value = null
        _noticed.value = null
        _looked.value = null
        spots.clear()
        _trackers.value = TrackerState.NotRun
        _check.value = CheckState.Empty
        _choices.value = ListChoices()
        _pages.value = listOf(SpywarePage.Home)
        _scan.value = ScanState.Idle(null)
    }

    // ---- Scanning

    fun startScan() {
        if (scanJob?.isActive == true) return
        trackerJob?.cancel()
        val number = ++scanNumber
        _scan.value = ScanState.Running(ScanStep.APP_LIST, 0, 0, emptyList())
        scanJob = launchHeld {
            val result = try {
                withContext(work) {
                    parts.scanner.scan { step, done, total ->
                        // A late call from a stopped scan must not bring it back, or move the next one along.
                        _scan.update { if (it is ScanState.Running && number == scanNumber) it.advance(step, done, total) else it }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Reading.NotRead(WhyNot.FAILED)
            }
            when (result) {
                is Reading.NotRead -> _scan.value = ScanState.Failed(result.why)
                // Every phone has apps, so an empty list means the reading failed.
                is Reading.Read -> if (result.value.apps.isEmpty()) _scan.value = ScanState.Failed(WhyNot.FAILED) else {
                    _view.value = viewOf(result.value)
                    _trackers.value = TrackerState.NotRun
                    _scan.value = ScanState.Done
                }
            }
        }
    }

    fun stopScan() {
        val job = scanJob ?: return
        if (!job.isActive) return
        job.cancel()
        _scan.value = ScanState.Stopped
    }

    /** From "Scan stopped" or "No result" back to the last finished report. */
    fun showLastReport() { if (_view.value != null && _scan.value !is ScanState.Running) _scan.value = ScanState.Done }

    private suspend fun viewOf(report: ScanReport): ReportView = withContext(work) {
        val memory = parts.memory
        val mine = if (memory == null) emptySet() else
            attempt { memory.trusted(report.apps) }.orEmpty()
        ReportView(report, mine, clock(), parts.activity::canStartItself)
    }

    // ---- "Yes, it's mine"

    fun setMine(packageName: String, on: Boolean) {
        val report = _view.value?.report ?: return
        val app = report.apps.firstOrNull { it.app.packageName == packageName } ?: return
        if (on && !app.canBeMine) return
        launchHeld {
            val saved = attempt { withContext(work) { parts.memory?.setTrusted(packageName, app.app.certSha256.firstOrNull().orEmpty(), on) } }
            _notSaved.value = saved != true
            refresh()
        }
    }

    /** "That was me", for a phone health check that asked. [said] gets false when it couldn't be saved. */
    fun thatWasMe(checkId: String, said: (Boolean) -> Unit) {
        val memory = parts.memory ?: return
        launchHeld {
            val saved = attempt { withContext(work) { memory.thatWasMe(checkId) } } != null
            if (saved) refresh { HealthMemory.wasMe(it, checkId) }
            said(saved)
        }
    }

    fun loadMemory() { launchHeld { readMemory() } }

    private suspend fun readMemory() {
        val m = parts.memory ?: return
        _memory.value = attempt { withContext(work) { Memory(m.remember, m.recentChanges()) } }
    }

    fun setRemember(on: Boolean) = changeMemory { it.remember = on }
    /** [done] is told whether it is really gone. */
    fun forgetScans(done: (Boolean) -> Unit = {}) {
        var gone = false
        changeMemory({ done(gone) }) { gone = it.wipe() }
    }

    private fun changeMemory(after: () -> Unit = {}, change: (MemoryPart) -> Unit) {
        launchHeld {
            attempt { withContext(work) { parts.memory?.let(change) } }
            after()
            readMemory()
            refresh()
        }
    }

    /** Works the rows out again, from the newest report. Nothing comes back after a wipe. */
    private suspend fun refresh(change: (ScanReport) -> ScanReport = { it }) {
        while (true) {
            val now = _view.value ?: return
            if (_view.compareAndSet(now, viewOf(change(now.report)))) return
        }
    }

    // ---- Paired devices, the diary, what monitoring noticed, and what was looked at by hand

    /** Only the newest reading counts: an older one that ends later must not put back what was there before a change. */
    private val newest = HashMap<String, Int>()
    private suspend fun <T> readInto(name: String, into: MutableStateFlow<T?>, read: suspend () -> T, failed: T): T {
        val number = newest.merge(name, 1, Int::plus)
        val answer = attempt { withContext(work) { read() } } ?: failed
        if (newest[name] == number) into.value = answer
        return answer
    }

    private suspend fun readPaired(part: PairedPart) = readInto("paired", _paired, { part.read() }, Reading.NotRead(WhyNot.FAILED))
    fun loadPaired() { parts.paired?.let { launchHeld { readPaired(it) } } }

    /** [said] gets false when it can't be seen to have been kept. */
    fun setPairedMine(id: String, on: Boolean, said: (Boolean) -> Unit = {}) {
        val part = parts.paired ?: return
        launchHeld {
            val tried = attempt { withContext(work) { part.setMine(id, on) } } != null
            val now = readPaired(part)
            said(tried && now.valueOrNull()?.firstOrNull { it.id == id }?.mine == on)
        }
    }

    fun loadDiary() { parts.diary?.let { launchHeld { readInto("diary", _diary, { it.read() }, Reading.NotRead(WhyNot.FAILED)) } } }

    private suspend fun readNoticed(part: WatchPart) = readInto(
        "noticed", _noticed,
        {
            // Each on its own, so that trouble with one never hides what the other found.
            Noticed(
                attempt { part.notes() } ?: Reading.NotRead(WhyNot.FAILED), attempt { part.daily },
                try { part.lastDaily() } catch (e: CancellationException) { throw e } catch (e: Exception) { Reading.NotRead(WhyNot.FAILED) },
            )
        },
        Noticed(Reading.NotRead(WhyNot.FAILED), null, Reading.NotRead(WhyNot.FAILED)),
    )
    fun loadNoticed() { parts.watch?.let { launchHeld { readNoticed(it) } } }

    fun setDaily(on: Boolean, said: (Boolean) -> Unit = {}) {
        val part = parts.watch ?: return
        launchHeld {
            attempt { withContext(work) { part.daily = on } }
            said(readNoticed(part).daily == on)
        }
    }

    private suspend fun readLooked(part: LooksPart) = readInto("looked", _looked, { part.looked() }, Reading.NotRead(WhyNot.FAILED))
    fun loadLooked() { looks?.let { launchHeld { readLooked(it) } } }

    fun markLooked(id: String, said: (Boolean) -> Unit = {}) {
        val part = looks ?: return
        val ticket = part.ticket
        launchHeld {
            val saved = attempt { withContext(work) { part.markLooked(id, ticket) } } == true
            readLooked(part)
            said(saved)
        }
    }

    // ---- Trackers

    /** Slow the first time, so it runs only when asked for, and not while a scan is reading the same files. */
    fun lookForTrackers() {
        val reader = parts.trackers ?: return
        val report = _view.value?.report ?: return
        if (trackerJob?.isActive == true || _scan.value is ScanState.Running) return
        val apps = report.apps.map { it.app }.filterNot { it.isBuiltIn() || it.leftBehind == LeftBehind.REMOVED }
        _trackers.value = TrackerState.Running(0, apps.size)
        trackerJob = launchHeld {
            try {
                _trackers.value = withContext(work) {
                    val all = reader.scanAll(apps) { done, total -> _trackers.update { if (it is TrackerState.Running) TrackerState.Running(done, total) else it } }
                    val read = apps.mapNotNull { app -> (all[app.packageName] as? Reading.Read)?.let { app to it.value } }
                    TrackerState.Done(
                        read.filter { it.second.isNotEmpty() }.map { (app, hits) -> trackedApp(app, hits) }
                            .sortedWith(compareBy({ it.tier?.ordinal ?: 9 }, { -it.hits.first().invasiveness }, { it.label.lowercase() })),
                        read.size, apps.mapTo(HashSet()) { it.packageName } - read.map { it.first.packageName }.toSet(),
                    )
                }
            } catch (e: CancellationException) {
                _trackers.value = TrackerState.NotRun
                throw e
            } catch (e: Exception) {
                _trackers.value = TrackerState.Failed
            }
        }
    }

    // ---- Links and files

    fun checkText(text: String) = check { it.checkText(text) }
    fun checkFile(file: Uri) = check { it.checkFile(file) }

    private fun check(ask: suspend (LinkPart) -> Reading<CheckAnswer>) {
        val links = parts.links ?: return
        checkJob?.cancel()
        _check.value = CheckState.Working
        checkJob = launchHeld {
            _check.value = when (val r = attempt { withContext(work) { ask(links) } } ?: Reading.NotRead(WhyNot.FAILED)) {
                is Reading.Read -> CheckState.Answer(r.value)
                is Reading.NotRead -> CheckState.NotChecked(r.why, r.detail)
            }
        }
    }

    fun forgetCheck() { checkJob?.cancel(); _check.value = CheckState.Empty }

    // ---- The list

    fun loadDbInfo() {
        if (_db.value is Reading.Read) return
        viewModelScope.launch {
            _db.value = attempt { withContext(work) { parts.db?.info() } }?.let { Reading.Read(it) } ?: Reading.NotRead(WhyNot.FAILED)
        }
    }

    fun testList() {
        val db = parts.db ?: return
        // A test that throws is a list that doesn't work.
        viewModelScope.launch { _selfTest.value = attempt { withContext(work) { db.selfTest() } } ?: false }
    }

    // ---- Moving around

    fun open(page: SpywarePage) {
        _notSaved.value = false
        _pages.update { if (it.last() == page) it else it.filterNot { p -> p == page && p != SpywarePage.Home } + page }
    }

    /** False on the first page: the caller leaves the tab. */
    fun back(): Boolean {
        val now = _pages.value
        if (now.size == 1) return false
        _notSaved.value = false
        spots.remove(now.last().key)
        if (now.last() == SpywarePage.Links) forgetCheck()
        _pages.value = now.dropLast(1)
        return true
    }

    /** All apps, already filtered. */
    fun openApps(filter: AppFilter?) {
        _choices.value = ListChoices(filter)
        spots.remove(SpywarePage.AllApps.key)
        open(SpywarePage.AllApps)
    }

    fun choose(change: (ListChoices) -> ListChoices) { _choices.update(change); spots.remove(SpywarePage.AllApps.key) }

    fun spot(key: String): ScrollSpot = spots[key] ?: ScrollSpot()
    fun keepSpot(key: String, spot: ScrollSpot) { if (_pages.value.any { it.key == key }) spots[key] = spot }

    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    class Factory(private val looks: () -> LooksPart? = { null }, private val parts: () -> SpywareParts) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SpywareViewModel(parts(), looks = looks()) as T
    }
}
