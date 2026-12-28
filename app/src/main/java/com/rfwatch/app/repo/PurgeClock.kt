package com.rfwatch.app.repo

import kotlin.math.abs

/**
 * What the retention purge remembers about the phone clock between runs, so that one wrong date
 * (set by hand, or a bad network time) cannot erase the whole history as "too old".
 * All values are wall-clock ms; 0 = none.
 */
internal data class PurgeClock(
    /** Clock at the last purge that was allowed. */
    val trustedMs: Long = 0L,
    /** First and latest reading of a far-ahead clock that nothing has confirmed yet. */
    val doubtFromMs: Long = 0L,
    val doubtLastMs: Long = 0L,
) {
    class Decision(val purge: Boolean, val next: PurgeClock)

    /**
     * A clock up to [MAX_LEAP_MS] ahead of the last trusted one is believed (a clock that is behind
     * only purges less). Further ahead, someone may be back after a long break or the date may be
     * wrong, so the purge waits for a satellite time ([gpsMs]) that agrees, or for the clock to have
     * run on for [CONFIRM_MS] without being corrected.
     */
    fun check(nowMs: Long, gpsMs: Long?): Decision {
        val gpsAgrees = gpsMs?.let { abs(nowMs - it) <= GPS_TOLERANCE_MS }
        val accept = Decision(true, PurgeClock(trustedMs = nowMs))
        if (gpsAgrees == true || trustedMs == 0L || nowMs - trustedMs <= MAX_LEAP_MS) return accept
        if (gpsAgrees == false) return Decision(false, PurgeClock(trustedMs))
        // Corrected backwards or leapt again since the last look: start waiting afresh.
        val sameClock = doubtFromMs != 0L && nowMs - doubtLastMs in 0..MAX_DOUBT_STEP_MS
        if (sameClock && nowMs - doubtFromMs >= CONFIRM_MS) return accept
        return Decision(false, PurgeClock(trustedMs, if (sameClock) doubtFromMs else nowMs, nowMs))
    }

    fun encode() = "$trustedMs,$doubtFromMs,$doubtLastMs"

    companion object {
        private const val DAY_MS = 24 * 60 * 60_000L
        const val MAX_LEAP_MS = 2 * DAY_MS
        const val GPS_TOLERANCE_MS = DAY_MS
        const val CONFIRM_MS = 3 * DAY_MS
        const val MAX_DOUBT_STEP_MS = 30 * DAY_MS

        fun decode(text: String?): PurgeClock {
            val n = text?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
            return if (n.size == 3) PurgeClock(n[0], n[1], n[2]) else PurgeClock()
        }
    }
}
