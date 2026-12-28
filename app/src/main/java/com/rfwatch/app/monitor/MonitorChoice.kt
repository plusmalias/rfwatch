package com.rfwatch.app.monitor

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the user wants monitoring on. Only the user's own start and stop change it, apart from the very
 * first run (see [ran]). It is kept in [save]/[saved], so a crash, a phone restart or an app update does not undo it.
 */
internal class MonitorChoice(saved: Boolean? = null, private val save: (Boolean) -> Unit = {}) {
    private val _state = MutableStateFlow(saved)
    /** Null until monitoring has run, or the user has started or stopped it, for the first time. */
    val state: StateFlow<Boolean?> = _state.asStateFlow()
    val wanted: Boolean? get() = _state.value
    @Volatile private var startPending = false

    /** Whether the app may start monitoring by itself. */
    val mayAutoStart: Boolean get() = wanted != false

    fun stoppedByUser() { startPending = false; set(false) }
    fun startRequested() { startPending = true; set(true) }

    /** True once for each start request. */
    fun takeStartRequest(): Boolean = startPending.also { startPending = false }

    /**
     * Monitoring runs. The app starts it by itself on first use; from then on it is meant to be on, also if a
     * permission is taken away later. Never undoes a stop, even one made while it was starting.
     */
    @Synchronized fun ran() { if (wanted == null) set(true) }

    @Synchronized private fun set(on: Boolean) { _state.value = on; save(on) }
}
