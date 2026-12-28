package com.rfwatch.app.monitor

/**
 * Whether the user wants monitoring on. Only the user's own start and stop change it, and it is kept in
 * [save]/[saved], so a crash, a phone restart or an app update does not undo either.
 */
internal class MonitorChoice(saved: Boolean? = null, private val save: (Boolean) -> Unit = {}) {
    /** Null until the user has started or stopped it for the first time. */
    @Volatile var wanted: Boolean? = saved
        private set
    @Volatile private var startPending = false

    /** Whether the app may start monitoring by itself. */
    val mayAutoStart: Boolean get() = wanted != false

    fun stoppedByUser() { startPending = false; set(false) }
    fun startRequested() { startPending = true; set(true) }

    /** True once for each start request. */
    fun takeStartRequest(): Boolean = startPending.also { startPending = false }

    private fun set(on: Boolean) { wanted = on; save(on) }
}
