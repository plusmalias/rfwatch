package com.rfwatch.app.repo

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

/** Remembers whether the latest save failed because of storage, so the UI can say that history is not being kept. */
internal class SaveHealth(private val isStorageError: (Exception) -> Boolean = { it is android.database.SQLException }) {
    private val _failing = MutableStateFlow(false)
    val failing: StateFlow<Boolean> = _failing.asStateFlow()

    /** Runs one save. Its failure is noted and still thrown; cancellation and other errors say nothing about storage. */
    suspend fun <T> track(save: suspend () -> T): T {
        val result = try {
            save()
        } catch (e: Exception) {
            if (isStorageError(e)) _failing.value = true
            throw e
        }
        _failing.value = false
        return result
    }
}
