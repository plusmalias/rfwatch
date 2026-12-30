package com.rfwatch.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.ui.screens.effectiveKind
import com.rfwatch.app.repo.RfWatchRepository
import com.rfwatch.app.data.ObservationEntity
import com.rfwatch.core.cs.FollowerScore
import com.rfwatch.core.df.EmitterEstimate
import com.rfwatch.core.df.SweepResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A finished report that couldn't be opened at once. A wipe deletes its files, so none from before one is kept or opened. */
internal class HeldReport<T : Any>(private val wipes: StateFlow<Int>) {
    private val _ready = MutableStateFlow<T?>(null)
    val ready: StateFlow<T?> = _ready

    /** Builds a report and gives it to [open], or keeps it when that returns false. False if everything was wiped meanwhile. */
    suspend fun make(build: suspend () -> T, open: (T) -> Boolean): Boolean {
        val before = wipes.value
        val report = build()
        if (wipes.value != before) return false
        if (!open(report)) _ready.value = report
        return true
    }

    fun take(): T? = _ready.value.also { _ready.value = null }

    /** Runs until cancelled. */
    suspend fun dropAtWipe() { wipes.drop(1).collect { _ready.value = null } }
}

/** Exposes repository state to Compose and forwards user-driven DF actions. */
class RfWatchViewModel(private val repo: RfWatchRepository, private val appContext: android.content.Context) : ViewModel() {

    val heading = repo.heading
    val userLocation = repo.userLocation
    val contacts = repo.contacts
    val sweep = repo.sweep
    val sweepLive = repo.sweepLive
    val hunt = repo.hunt
    fun setHuntTarget(deviceId: String?) = repo.setHuntTarget(deviceId)
    val hasCompass: Boolean get() = repo.hasCompass
    val room = repo.roomFindings
    val cell = repo.cellAssessment
    val cellHistory = repo.cellHistory
    val cellHandovers = repo.cellHandovers
    val rfEnv = repo.rfEnv
    val wifiPosture = repo.wifiPosture
    val gnssIntegrity = repo.gnssIntegrity
    val magReading = repo.magReading
    val hasMagnetometer: Boolean get() = repo.hasMagnetometer
    fun startMagSweep() = repo.startMagSweep()
    fun stopMagSweep() = repo.stopMagSweep()
    fun resetMagBaseline() = repo.resetMagBaseline()
    val lawEncounter = repo.lawEncounter
    val positions = repo.positions
    val drones = repo.drones
    val bleScanState = repo.bleScanState
    val scanHealth = repo.scanHealth
    val followers = repo.followers
    val homeStatus = repo.homeStatus
    suspend fun ensureHomeLoaded() = repo.ensureHomeLoaded()
    val walkTrack = repo.walkTrack
    val radarTracker get() = repo.radarTracker
    val locateTracker get() = repo.locateTracker
    fun cadenceText(addr: String): String? = repo.cadenceText(addr)
    suspend fun buildMapItems(sinceMs: Long): List<com.rfwatch.core.map.MapItem> = repo.buildMapItems(sinceMs)

    /** One-shot request from another screen (car sweep, radar) to open Hunt on a device. */
    val huntRequest = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** Cross-screen device navigation (Details / Locate / Hunt / Map); MainActivity routes it. */
    private val _deviceNav = MutableStateFlow<DeviceNav?>(null)
    val deviceNav: StateFlow<DeviceNav?> = _deviceNav
    fun openDevice(deviceId: String, dest: DeviceDest) {
        if (dest == DeviceDest.HUNT) huntRequest.value = deviceId
        _deviceNav.value = DeviceNav(deviceId, dest)
    }
    /** Opens the Devices tab with [filter] applied (status chips on Radar use this). */
    private val _devicesRequest = MutableStateFlow(0L)
    val devicesRequest: StateFlow<Long> = _devicesRequest
    fun openDevicesWith(filter: DeviceFilter) {
        _deviceFilter.value = filter.copy(sort = _deviceFilter.value.sort)
        _devicesRequest.value = System.nanoTime()
    }
    /** Called by the Devices screen: an unconsumed request would reopen Devices after every rotation or unlock. */
    fun consumeDevicesRequest() { _devicesRequest.value = 0L }

    /** Called by the screen that handled [nav]. */
    fun consumeNav(nav: DeviceNav) { _deviceNav.compareAndSet(nav, null) }

    /** Live radar contact for [id], or one rebuilt from the stored row when it is not live now. */
    fun contactFor(id: String): LiveContact? = contacts.value[id] ?: devices.value.firstOrNull { it.id == id }?.let { d ->
        LiveContact(
            id = d.id,
            band = runCatching { com.rfwatch.core.model.Band.valueOf(d.band) }.getOrDefault(com.rfwatch.core.model.Band.BLE),
            label = d.displayName ?: d.id, classification = d.classification,
            lastRssi = d.lastRssi, lastSeenMs = d.lastSeenMs, brand = d.brand, category = d.category,
            kind = d.effectiveKind(), model = d.model,
        )
    }

    /** Map shows only what the Devices filters let through (shared filter) when true. */
    val mapUsesDeviceFilter = MutableStateFlow(false)

    /** Runs a history action for a button: if storage fails, says [failed] instead of closing the app. */
    private fun launchHistory(failed: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            historyOrNull({ e ->
                android.util.Log.e("RFWatchDb", failed, e)
                android.widget.Toast.makeText(appContext, "$failed. Check that the phone has free storage, then try again.", android.widget.Toast.LENGTH_LONG).show()
            }) { block() }
        }
    }

    /** Saves a finished check to the event log; [kind] is one of [com.rfwatch.app.repo.CheckKinds]. */
    fun logCheck(kind: String, detail: String) = launchHistory(CHECK_NOT_SAVED) { repo.logCheck(kind, detail) }
    fun logUltrasonicCheck(r: com.rfwatch.core.cs.UltrasonicResult) = launchHistory(CHECK_NOT_SAVED) { repo.logUltrasonicCheck(r) }

    /** A report someone asked for: of one device, or of everything for null. */
    data class ReportRequest(val deviceId: String?)
    private val _reportRequest = MutableStateFlow<ReportRequest?>(null)
    val reportRequest: StateFlow<ReportRequest?> = _reportRequest
    private val _reportBusy = MutableStateFlow(false)
    val reportBusy: StateFlow<Boolean> = _reportBusy

    /** Asks for an evidence report. MainActivity first says what is in it, whichever screen asked, then opens the share sheet. */
    @Suppress("UNUSED_PARAMETER") // [context] and [onReady]: the Devices tab still passes them
    fun exportEvidence(context: android.content.Context, deviceId: String?, onReady: (android.content.Intent) -> Unit) = requestReport(deviceId)
    fun requestReport(deviceId: String?) { if (!_reportBusy.value) _reportRequest.value = ReportRequest(deviceId) }
    fun cancelReport() { _reportRequest.value = null }

    private val heldReport = HeldReport<android.content.Intent>(repo.wipes)
    init { viewModelScope.launch { heldReport.dropAtWipe() } }
    /** The share-sheet intent of a report finished while the app was away or locked, for MainActivity to offer. */
    val readyReport: StateFlow<android.content.Intent?> = heldReport.ready
    /** The person chose to share it or not: either way it is offered once. */
    fun takeReadyReport(): android.content.Intent? = heldReport.take()

    /** The person has read the warning: builds the report. [open] shows its share sheet, or returns false if it can't be shown now. */
    fun makeReport(open: (android.content.Intent) -> Boolean) {
        val deviceId = (_reportRequest.value ?: return).deviceId
        _reportRequest.value = null
        if (!_reportBusy.compareAndSet(false, true)) return
        val context = appContext
        viewModelScope.launch {
            try {
                if (!heldReport.make({ repo.evidenceIntent(context, deviceId) }, open)) {
                    android.widget.Toast.makeText(context, "No report was made. Nothing was shared.", android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { // e.g. storage full
                android.util.Log.e("RFWatchExport", "report failed", e)
                android.widget.Toast.makeText(context.applicationContext, "Report failed. Nothing was shared.", android.widget.Toast.LENGTH_LONG).show()
            } finally {
                _reportBusy.value = false
            }
        }
    }
    suspend fun refreshPositions(ids: Collection<String>) = repo.refreshPositions(ids)
    suspend fun locateData(deviceId: String) = repo.locateData(deviceId)
    val scanSession = repo.scanSession

    private val historyHealth = HistoryHealth(
        mapOf(
            "devices" to { repo.deviceFlow.first() },
            "alerts" to { repo.alertFlow.first() },
            "events" to { repo.eventFlow.first() },
            "checks" to { repo.latestChecks.first() },
            "fakeWifi" to { repo.latestFakeWifi.first() },
        ),
    )
    /** Why lists may be incomplete, so an empty one doesn't pass for "nothing found". */
    internal val historyProblems: StateFlow<List<HistoryProblem>> = combine(
        historyHealth.failing, repo.historySaveFailing, com.rfwatch.app.data.RfWatchDatabase.historyLocked,
    ) { failing, savesFailing, locked -> HistoryProblem.of(failing.isNotEmpty(), savesFailing, locked) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** Run while the app is on screen. */
    suspend fun recheckHistory() = historyHealth.recheck()

    val devices = historyHealth.watch("devices", repo.deviceFlow).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Devices-tab filter; lives here so it survives tab switches. */
    private val _deviceFilter = MutableStateFlow(DeviceFilter())
    val deviceFilter: StateFlow<DeviceFilter> = _deviceFilter
    fun updateDeviceFilter(change: (DeviceFilter) -> DeviceFilter) = _deviceFilter.update(change)

    /** Re-evaluates time windows while no new rows arrive (e.g. scanning stopped). */
    private val filterClock = flow { while (true) { emit(System.currentTimeMillis()); delay(15_000) } }

    /** Filtered, sorted Devices-tab page, computed off the main thread. */
    val deviceView: StateFlow<DeviceListView> =
        combine(devices, _deviceFilter, filterClock) { list, filter, _ ->
            applyDeviceFilter(list, filter, System.currentTimeMillis())
        }
            .conflate()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DeviceListView())

    /** The event log's lists. Null until they have been read. */
    val alertsOrNull: StateFlow<List<com.rfwatch.app.data.AlertEntity>?> =
        historyHealth.watch("alerts", repo.alertFlow).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val eventsOrNull: StateFlow<List<com.rfwatch.app.data.EventEntity>?> =
        historyHealth.watch("events", repo.eventFlow).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** As [eventsOrNull], but empty until it has been read. */
    val events: StateFlow<List<com.rfwatch.app.data.EventEntity>> = eventsOrNull
        .map { it.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Newest saved result of each Protect check, by kind. Null until it has been read. */
    val latestChecksOrNull: StateFlow<Map<String, com.rfwatch.app.data.EventEntity>?> = historyHealth.watch("checks", repo.latestChecks)
        .map { rows -> rows.associateBy { it.kind } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** As [latestChecksOrNull], but empty until it has been read. */
    val latestChecks: StateFlow<Map<String, com.rfwatch.app.data.EventEntity>> = latestChecksOrNull
        .map { it.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Newest saved fake Wi-Fi finding, or an empty list when there is none. Null until it has been read. */
    val latestFakeWifiOrNull: StateFlow<List<com.rfwatch.app.data.EventEntity>?> = historyHealth.watch("fakeWifi", repo.latestFakeWifi)
        .map<List<com.rfwatch.app.data.EventEntity>, List<com.rfwatch.app.data.EventEntity>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun startSweep(deviceId: String, guided: Boolean = false) = repo.startSweep(deviceId, guided)
    fun setGuidedHeading(deg: Double) = repo.setGuidedHeading(deg)
    fun finishSweep(): SweepResult? = repo.finishSweep()

    fun estimate(deviceId: String, onResult: (EmitterEstimate) -> Unit) {
        launchHistory("Couldn't work out a position") { onResult(repo.estimatePosition(deviceId)) }
    }

    fun contactList(): List<LiveContact> = contacts.value.values.sortedByDescending { it.lastRssi }

    suspend fun recentObservations(deviceId: String): List<ObservationEntity> =
        repo.recentObservations(deviceId)

    suspend fun refreshMapEstimates() = repo.refreshMapEstimates()
    fun logRadarReport(ids: List<String>) { viewModelScope.launch { runCatching { repo.logRadarReport(ids) }.onFailure { android.util.Log.e("RFWatchRadar", "report failed", it) } } }
    suspend fun sameDeviceHints(id: String) = runCatching { repo.sameDeviceHints(id) }.getOrDefault(emptyList())
    fun logDuplicateReport() { viewModelScope.launch { runCatching { repo.logDuplicateReport() } } }
    fun logIdReport() { viewModelScope.launch { runCatching { repo.logIdReport() }.onFailure { android.util.Log.e("RFWatchId", "report failed", it) } } }

    fun startScanSession() {
        launchHistory("Session not started") { repo.startScanSession() }
    }

    fun saveScanSession(onSaved: (Boolean) -> Unit = {}) {
        launchHistory("Session not saved") { onSaved(repo.saveScanSession()) }
    }

    fun clearScanSession(onCleared: (Boolean) -> Unit = {}) {
        launchHistory("Session not cleared") { onCleared(repo.clearScanSession()) }
    }

    fun setDeviceFlags(id: String, own: Boolean? = null, trusted: Boolean? = null) {
        launchHistory("Change not saved") { repo.setDeviceFlags(id, own, trusted) }
    }

    fun setNickname(id: String, nickname: String?) {
        launchHistory("Name not saved") { repo.setNickname(id, nickname) }
    }

    fun analyzeFollower(deviceId: String, onResult: (FollowerScore) -> Unit) {
        launchHistory("Couldn't check movement") { onResult(repo.analyzeFollower(deviceId)) }
    }

    private companion object { const val CHECK_NOT_SAVED = "Result not saved to the event log" }

    class Factory(private val repo: RfWatchRepository, private val appContext: android.content.Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = RfWatchViewModel(repo, appContext) as T
    }
}
