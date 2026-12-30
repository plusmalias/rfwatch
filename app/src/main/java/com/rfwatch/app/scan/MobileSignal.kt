package com.rfwatch.app.scan

/** The latest tower reading for the radio card. An old one says nothing about now. Times are from the boot clock. */
internal class MobileSignal {
    /** [measured]: a fresh reading exists. With no [dbm], it showed no tower in use. */
    data class Reading(val dbm: Int?, val measured: Boolean)

    private class Held(val reading: Reading, val atMs: Long)
    @Volatile private var held: Held? = null

    /** [connected]: the phone reported a tower in use. [dbm] is null when it gave no usable signal value. */
    fun update(dbm: Int?, connected: Boolean, elapsedMs: Long) {
        held = Held(Reading(dbm.takeIf { connected }, measured = dbm != null || !connected), elapsedMs)
    }

    fun read(elapsedMs: Long): Reading =
        held?.takeIf { elapsedMs - it.atMs <= CELL_INFO_MAX_AGE_MS }?.reading ?: Reading(null, measured = false)

    fun clear() { held = null }
}
