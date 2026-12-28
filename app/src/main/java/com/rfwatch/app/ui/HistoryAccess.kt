package com.rfwatch.app.ui

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen

/**
 * Runs a history read or write started from the UI. An exception that escapes a UI coroutine closes the
 * app, and storage can fail at any time (phone full, damaged file), so a failure is reported as null.
 */
internal suspend fun <T : Any> historyOrNull(
    onFailure: (Exception) -> Unit = { Log.w("RFWatchDb", "History not available to this screen", it) },
    block: suspend () -> T,
): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    onFailure(e)
    null
}

/** Keeps a history list alive: a failure is tried again every [retryMs]. [onUnreadable] says whether it is
 * failing now, and false once nobody is collecting. */
internal fun <T> Flow<T>.retryingHistory(retryMs: Long = 5_000, onUnreadable: (Boolean) -> Unit): Flow<T> =
    onEach { onUnreadable(false) }.retryWhen { e, _ ->
        if (e !is Exception || e is CancellationException) return@retryWhen false
        onUnreadable(true)
        delay(retryMs)
        true
    }.onCompletion { onUnreadable(false) }
