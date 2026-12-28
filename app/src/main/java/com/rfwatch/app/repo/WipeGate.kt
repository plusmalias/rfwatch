package com.rfwatch.app.repo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps "wipe all data" from racing work that saves records in several steps. Such work runs in
 * [run]; [wipe] lets what has begun finish, so its rows are deleted too, and holds off new work
 * until the wipe is over. Without this a step that was waiting would save its rows afterwards.
 */
internal class WipeGate {
    private val running = MutableStateFlow(0)
    private var wiping = false
    private val oneWipe = Mutex()

    /** Runs [block], or skips it and returns null while a wipe is under way. */
    suspend fun <T> run(block: suspend () -> T): T? {
        synchronized(this) {
            if (wiping) return null
            running.value++
        }
        try {
            return block()
        } finally {
            synchronized(this) { running.value-- }
        }
    }

    suspend fun <T> wipe(block: suspend () -> T): T = oneWipe.withLock {
        synchronized(this) { wiping = true }
        try {
            running.first { it == 0 }
            block()
        } finally {
            synchronized(this) { wiping = false }
        }
    }
}
