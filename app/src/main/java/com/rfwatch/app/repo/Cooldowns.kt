package com.rfwatch.app.repo

/** Wi-Fi results can be up to 120 s old when they arrive; anything later than this means the clock was set back. */
private const val CLOCK_TOLERANCE_MS = 150_000L

/** Whether [periodMs] has passed since [lastMs]. A wall clock set back must not silence alerts until it catches up. */
internal fun cooledDown(nowMs: Long, lastMs: Long?, periodMs: Long): Boolean {
    val gap = nowMs - (lastMs ?: return true)
    return gap >= periodMs || gap < -CLOCK_TOLERANCE_MS
}

/** Per-key cooldown in which a quiet log entry never holds back a later loud alert. */
internal class LoudAwareCooldown(private val periodMs: Long) {
    private val lastAny = HashMap<String, Long>()
    private val lastLoud = HashMap<String, Long>()

    fun allow(key: String, nowMs: Long, loud: Boolean): Boolean {
        if (!cooledDown(nowMs, (if (loud) lastLoud else lastAny)[key], periodMs)) return false
        lastAny[key] = nowMs
        if (loud) lastLoud[key] = nowMs
        return true
    }

    fun clear() { lastAny.clear(); lastLoud.clear() }
}
