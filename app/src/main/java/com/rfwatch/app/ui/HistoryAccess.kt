package com.rfwatch.app.ui

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update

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

/** A reason what the screens show may not be the whole saved history. MainActivity shows a notice for each. */
internal enum class HistoryProblem(val title: String, val text: String) {
    UNREADABLE(
        "Saved history can't be read",
        "Devices, alerts and events may be missing from these screens. RF Watch keeps trying. Check that the phone has free storage.",
    ),
    UNSAVED(
        "New records aren't being saved",
        "Scanning and alerts still work, but what is found now may be missing from the history later. Check that the phone has free storage.",
    ),
    LOCKED(
        "Saved history is locked",
        "The phone didn't give RF Watch the key to it, so these screens start empty. Your saved history is still on the phone. " +
            "Restart the phone to try again. Anything recorded until then is lost when the app closes.",
    ),
    ;

    companion object {
        fun of(readsFailing: Boolean, savesFailing: Boolean, locked: Boolean) = listOfNotNull(
            LOCKED.takeIf { locked }, UNREADABLE.takeIf { readsFailing }, UNSAVED.takeIf { savesFailing },
        )
    }
}

/**
 * Which history lists can't be read. A list that fails stays named here until a read of it works, also after its
 * screen is left: [recheck] goes on trying it with its entry in [reads].
 */
internal class HistoryHealth(private val reads: Map<String, suspend () -> Unit>, private val retryMs: Long = 5_000) {
    private val _failing = MutableStateFlow<Set<String>>(emptySet())
    val failing: StateFlow<Set<String>> = _failing

    /** [list], tried again every [retryMs] when it fails, instead of ending with an exception. */
    fun <T> watch(name: String, list: Flow<T>): Flow<T> =
        list.onEach { _failing.update { it - name } }.retryWhen { e, _ ->
            if (e !is Exception || e is CancellationException) return@retryWhen false
            _failing.update { it + name }
            delay(retryMs)
            true
        }

    /** Runs until cancelled. */
    suspend fun recheck() {
        while (true) {
            _failing.first { it.isNotEmpty() }
            delay(retryMs)
            for (name in _failing.value) {
                val read = reads[name]
                if (read == null || historyOrNull({}) { read() } != null) _failing.update { it - name }
            }
        }
    }
}
