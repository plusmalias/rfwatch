package com.rfwatch.app.repo

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class StorageErrorsTest {

    @Test
    fun `one failed save does not end the scan loops`() = runTest {
        val handled = ArrayList<Int>()
        val errors = ArrayList<Exception>()
        var ticks = 0
        coroutineScope {
            launch { repeat(5) { delay(1_000); ticks++ } } // a sibling loop
            launch {
                flowOf(1, 2, 3).collect { n ->
                    skipStorageErrors({ errors += it }, { it is IOException }) {
                        if (n == 2) throw IOException("disk full")
                        handled += n
                    }
                }
            }
        }
        assertEquals(listOf(1, 3), handled)
        assertEquals(1, errors.size)
        assertEquals(5, ticks)
    }

    @Test
    fun `cancellation and programming errors still get through`() = runTest {
        assertFailsWith<CancellationException> { skipStorageErrors({}, { it is IOException }) { throw CancellationException() } }
        assertFailsWith<IllegalStateException> { skipStorageErrors({}, { it is IOException }) { error("bug") } }
    }

    @Test
    fun `start-up waits for storage and then goes on once`() = runTest {
        var tries = 0
        retryStorage(10_000, {}, { it is IOException }) { if (++tries < 4) throw IOException("cannot open") }
        assertEquals(4, tries)
        assertEquals(30_000, testScheduler.currentTime)
    }

    @Test
    fun `a failed save is noted, still thrown, and cleared by the next good one`() = runTest {
        val health = SaveHealth { it is IOException }
        assertEquals(false, health.failing.value)
        assertFailsWith<IOException> { health.track { throw IOException("disk full") } }
        assertEquals(true, health.failing.value)
        // Neither of these says that storage works again.
        assertFailsWith<CancellationException> { health.track { throw CancellationException() } }
        assertFailsWith<IllegalStateException> { health.track { error("bug") } }
        assertEquals(true, health.failing.value)
        assertEquals(7, health.track { 7 })
        assertEquals(false, health.failing.value)
        // Nor do they say that it stopped working.
        assertFailsWith<CancellationException> { health.track { throw CancellationException() } }
        assertEquals(false, health.failing.value)
    }

    @Test
    fun `a skipped record still reports the failure`() = runTest {
        val health = SaveHealth { it is IOException }
        skipStorageErrors({}, { it is IOException }) { health.track { throw IOException("disk full") } }
        assertEquals(true, health.failing.value)
    }
}
