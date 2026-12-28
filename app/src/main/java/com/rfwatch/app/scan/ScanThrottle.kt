package com.rfwatch.app.scan

/**
 * Sliding-window rate limiter for OS-throttled scan starts (pure, thread-safe, JVM-testable).
 *
 * Android silently drops BLE scans when an app calls `BluetoothLeScanner.startScan()` more than
 * 5 times in 30 s (the scan "starts" but never delivers results; API 33+ may report
 * SCAN_FAILED_SCANNING_TOO_FREQUENTLY). [BleScanner] uses `ScanRateLimiter(4, 30_000)` — one start
 * of headroom below the platform limit — and records every real `startScan()` call, including the
 * legacy fallback.
 */
class ScanRateLimiter(private val maxStarts: Int, private val windowMs: Long) {
    init {
        require(maxStarts > 0) { "maxStarts must be > 0" }
        require(windowMs > 0) { "windowMs must be > 0" }
    }

    private val starts = ArrayDeque<Long>()

    @Synchronized
    private fun prune(nowMs: Long) {
        while (starts.isNotEmpty() && nowMs - starts.first() >= windowMs) starts.removeFirst()
    }

    /** 0 if a start is allowed now, otherwise how long to wait until the oldest start leaves the window. */
    @Synchronized
    fun delayUntilAllowed(nowMs: Long): Long {
        prune(nowMs)
        if (starts.size < maxStarts) return 0L
        return (starts.first() + windowMs - nowMs).coerceAtLeast(1L)
    }

    @Synchronized
    fun record(nowMs: Long) {
        prune(nowMs)
        starts.addLast(nowMs)
    }

    /** Atomically checks and records. */
    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean {
        if (delayUntilAllowed(nowMs) > 0L) return false
        record(nowMs)
        return true
    }

    @Synchronized
    fun startsInWindow(nowMs: Long): Int { prune(nowMs); return starts.size }
}

/** Exponential backoff with a cap (pure). */
class Backoff(private val baseMs: Long, private val maxMs: Long, private val factor: Double = 2.0) {
    init { require(baseMs > 0 && maxMs >= baseMs && factor >= 1.0) }
    private var attempt = 0

    @Synchronized
    fun next(): Long {
        var d = baseMs.toDouble()
        for (i in 0 until attempt) { d *= factor; if (d >= maxMs) break }
        if (d < maxMs) attempt++
        return d.coerceAtMost(maxMs.toDouble()).toLong()
    }

    @Synchronized fun reset() { attempt = 0 }
    @get:Synchronized val attempts: Int get() = attempt
}

/**
 * Wi-Fi `startScan()` scheduler mirroring the platform throttle (Android 9+):
 *  - foreground apps (importance ≤ FOREGROUND_SERVICE, which includes RFWatch's monitoring
 *    service): 4 scans per 2-minute window, per app;
 *  - background apps: 1 scan per 30 minutes (shared across all background apps — we can only
 *    track our own, so this is a best effort);
 *  - if the user disabled "Wi-Fi scan throttling" in Developer Options (`isScanThrottleEnabled()`
 *    false, API 30+), only [minIntervalMs] applies.
 * Results produced by other apps' / the system's scans still arrive passively via
 * SCAN_RESULTS_AVAILABLE, so a throttled scanner is not blind, just slower.
 */
class WifiScanScheduler(
    val minIntervalMs: Long = 30_000L,
    private val foregroundMax: Int = 4,
    private val foregroundWindowMs: Long = 2 * 60_000L + 5_000L, // small guard band over 2 min
    private val backgroundIntervalMs: Long = 30 * 60_000L,
) {
    private val fg = ScanRateLimiter(foregroundMax, foregroundWindowMs)
    @Volatile private var lastStartMs: Long = Long.MIN_VALUE / 2

    @Synchronized
    fun delayUntilAllowed(nowMs: Long, foreground: Boolean, throttleEnabled: Boolean): Long {
        val sinceLast = nowMs - lastStartMs
        val minGap = (minIntervalMs - sinceLast).coerceAtLeast(0L)
        if (!throttleEnabled) return minGap
        val policyGap = if (foreground) fg.delayUntilAllowed(nowMs)
        else (backgroundIntervalMs - sinceLast).coerceAtLeast(0L)
        return maxOf(minGap, policyGap)
    }

    @Synchronized
    fun record(nowMs: Long) {
        lastStartMs = nowMs
        fg.record(nowMs)
    }

    fun startsInWindow(nowMs: Long): Int = fg.startsInWindow(nowMs)
}

/** Why a scanner is (not) producing data — surfaced to the UI / diagnostics. */
enum class ScanStatus {
    STOPPED,
    STARTING,
    OK,
    /** A runtime permission is missing; see [ScanHealth.missingPermissions]. Polls until granted. */
    PERMISSION_MISSING,
    /** Bluetooth / Wi-Fi switched off. */
    RADIO_OFF,
    /** Location services off — Wi-Fi/BLE/cell results are empty or filtered by the OS. */
    LOCATION_OFF,
    /** No hardware / service on this device (no BLE, no telephony, no RTT, emulator). */
    UNSUPPORTED,
    /** Waiting for a scan slot so the OS throttle is not tripped. */
    THROTTLED,
    /** A start failed; retrying with exponential backoff. */
    BACKING_OFF,
}

data class ScanHealth(
    val status: ScanStatus = ScanStatus.STOPPED,
    val detail: String = "",
    val missingPermissions: List<String> = emptyList(),
    /** Scan starts in the current throttle window (BLE: 30 s, Wi-Fi: 2 min). */
    val startsInWindow: Int = 0,
    /** Starts rejected or deferred because of throttling (lifetime of the flow). */
    val throttledCount: Int = 0,
    val lastStartMs: Long = 0L,
    val lastResultMs: Long = 0L,
    /** BLE only: true while hardware ScanFilters are used (screen off). */
    val filtered: Boolean = false,
)
