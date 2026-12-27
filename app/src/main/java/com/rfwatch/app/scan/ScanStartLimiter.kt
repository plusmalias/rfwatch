package com.rfwatch.app.scan

/**
 * Spaces out BLE scan starts. Android refuses an app's scan once it has started five within 30 s, so
 * at most [maxStarts] are allowed per [windowMs], and normally never two within [minGapMs]. Times are from a
 * monotonic clock. Not thread-safe; the caller holds its own lock.
 */
class ScanStartLimiter(
    private val maxStarts: Int = 4,
    private val windowMs: Long = 31_000L,
    private val minGapMs: Long = 5_000L,
) {
    private val starts = ArrayDeque<Long>()

    /** How long to wait before the next start is allowed (0 = now). [urgent] skips the gap, never Android's limit. */
    fun delayMs(nowMs: Long, urgent: Boolean = false): Long {
        while (starts.isNotEmpty() && nowMs - starts.first() >= windowMs) starts.removeFirst()
        val gap = if (urgent) 0L else starts.lastOrNull()?.let { it + minGapMs - nowMs } ?: 0L
        val window = if (starts.size >= maxStarts) starts[starts.size - maxStarts] + windowMs - nowMs else 0L
        return maxOf(gap, window, 0L)
    }

    fun onStart(nowMs: Long) { starts.addLast(nowMs) }
}
