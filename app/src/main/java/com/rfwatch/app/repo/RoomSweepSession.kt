package com.rfwatch.app.repo

import android.content.Context
import android.location.LocationManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.location.LocationManagerCompat
import com.rfwatch.app.ui.screens.bleScanGap
import com.rfwatch.app.ui.screens.clockMoved
import com.rfwatch.core.cs.RoomSweepLog
import com.rfwatch.core.cs.RoomSweepRecorder
import com.rfwatch.core.cs.RoomSweepResult
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.model.Band
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun locationIsOn(context: Context): () -> Boolean {
    val manager = context.getSystemService(LocationManager::class.java)
    return { manager != null && LocationManagerCompat.isLocationEnabled(manager) }
}

internal fun screenIsOn(context: Context): () -> Boolean {
    val power = context.applicationContext.getSystemService(PowerManager::class.java)
    return { power?.isInteractive != false }
}

/** Why the sweep can't hear everything right now, or null. That time doesn't count as Bluetooth checked. */
internal fun roomProblem(locationOn: Boolean, screenOn: Boolean, bleGap: String?): String? = when {
    !locationOn -> "Location is off, so Android hides nearby signals"
    !screenOn -> "The screen is off, so Android hides most Bluetooth devices"
    else -> bleGap
}

enum class RoomSave { NONE, SAVED, FAILED }

sealed interface RoomSweepState {
    data object Idle : RoomSweepState
    /** [problem]: why nothing can be heard right now, in plain words, or null. */
    data class Running(val elapsedMs: Long, val heard: Int, val wifiScans: Int, val problem: String?) : RoomSweepState
    data class Done(val result: RoomSweepResult, val save: RoomSave) : RoomSweepState
}

/** Runs one room sweep over what monitoring hears. It does no scanning of its own. */
class RoomSweepSession(private val repo: RfWatchRepository, private val locationOn: () -> Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var stopAsked = false
    private val _state = MutableStateFlow<RoomSweepState>(RoomSweepState.Idle)
    val state: StateFlow<RoomSweepState> = _state.asStateFlow()

    fun start(screenOn: () -> Boolean) {
        if (job?.isActive == true) return
        stopAsked = false
        job = scope.launch { run(screenOn) }
    }

    fun stopEarly() { stopAsked = true }

    /** For "Wipe all data": what was heard must not stay on screen. */
    fun forget() { scope.launch { job?.cancel(); _state.value = RoomSweepState.Idle } }

    private suspend fun run(screenOn: () -> Boolean) {
        val startWall = System.currentTimeMillis()
        val start = SystemClock.elapsedRealtime() // changing the phone's clock must not stretch or cut the sweep
        val recorder = RoomSweepRecorder(startWall, RoomSweepRecorder.PLANNED_MS)
        fun ran() = SystemClock.elapsedRealtime() - start
        var last = 0L
        while (true) {
            val now = System.currentTimeMillis()
            repo.contacts.value.values.forEach { c ->
                val hint = if (c.kind == DeviceKind.CAMERA_IOT) c.model ?: c.category else null
                recorder.onSignal(c.id, c.band, c.label, c.lastRssi, c.lastSeenMs, hint)
            }
            val bands = repo.contacts.value
            repo.roomFindings.value.forEach { recorder.onFinding(it, bands[it.key]?.band ?: Band.WIFI) }
            val health = repo.scanHealth.value
            val problem = roomProblem(locationOn(), screenOn(), bleScanGap(repo.bleScanState.value, health.updatedMs, health.blePerMin, now))
            val elapsed = ran()
            recorder.tick(elapsed - last, problem == null, health.lastWifiScanMs)
            last = elapsed
            _state.value = RoomSweepState.Running(elapsed, recorder.signalsHeard, recorder.wifiScansSoFar, problem)
            if (stopAsked || elapsed >= RoomSweepRecorder.PLANNED_MS) break
            delay(STEP_MS)
        }
        val end = System.currentTimeMillis()
        val result = recorder.finish(ran(), end, clockMoved(end - startWall, ran()))
        _state.value = RoomSweepState.Done(result, RoomSave.NONE)
        val saved = try {
            val mine = repo.deviceFlow.first().filter { it.isOwnDevice || it.isAllowlisted }.mapTo(HashSet()) { it.id }
            val line = RoomSweepLog.line(result, mine) ?: return
            repo.logCheck(CheckKinds.ROOM, line)
            RoomSave.SAVED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // e.g. storage full
            android.util.Log.e("RFWatchRoom", "sweep not saved", e)
            RoomSave.FAILED
        }
        _state.value = RoomSweepState.Done(result, saved)
    }

    private companion object { const val STEP_MS = 500L }
}
