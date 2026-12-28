package com.rfwatch.app.repo

import kotlinx.coroutines.delay

/**
 * Runs one step of the monitoring loops. A record that can't be saved (storage full, disk error) is reported to
 * [onError] and skipped: all loops share one job, so letting it through would end monitoring and crash the app.
 * Anything else, including cancellation, still gets through.
 */
internal suspend fun skipStorageErrors(
    onError: (Exception) -> Unit = { android.util.Log.w("RFWatchDb", "Could not save a record; monitoring goes on", it) },
    isStorageError: (Exception) -> Boolean = { it is android.database.SQLException },
    block: suspend () -> Unit,
) {
    try {
        block()
    } catch (e: Exception) {
        if (!isStorageError(e)) throw e
        onError(e)
    }
}

/** Repeats [block] every [retryMs] until storage works, instead of ending monitoring because of it. */
internal suspend fun retryStorage(
    retryMs: Long,
    onError: (Exception) -> Unit = { android.util.Log.w("RFWatchDb", "Saved history not available; trying again", it) },
    isStorageError: (Exception) -> Boolean = { it is android.database.SQLException },
    block: suspend () -> Unit,
) {
    var done = false
    while (true) {
        skipStorageErrors(onError, isStorageError) { block(); done = true }
        if (done) return
        delay(retryMs)
    }
}
