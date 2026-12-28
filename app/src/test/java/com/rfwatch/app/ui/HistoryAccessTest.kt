package com.rfwatch.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

/** Storage can fail at any time (phone full, damaged file). None of these may end the app. */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryAccessTest {
    @Test
    fun `each history problem gets its own notice`() {
        assertEquals(emptyList<HistoryProblem>(), HistoryProblem.of(readsFailing = false, savesFailing = false, locked = false))
        assertEquals(listOf(HistoryProblem.UNSAVED), HistoryProblem.of(readsFailing = false, savesFailing = true, locked = false))
        assertEquals(HistoryProblem.entries.toSet(), HistoryProblem.of(readsFailing = true, savesFailing = true, locked = true).toSet())
    }


    @Test fun `a failed read or write is reported, not thrown`() = runTest {
        val seen = ArrayList<Exception>()
        assertNull(historyOrNull({ seen += it }) { throw IOException("disk full") })
        assertEquals("disk full", seen.single().message)
        assertEquals(7, historyOrNull({ seen += it }) { 7 })
        assertEquals(1, seen.size)
    }

    @Test fun `leaving a screen still cancels its work`() = runTest {
        val seen = ArrayList<Exception>()
        assertFailsWith<CancellationException> { historyOrNull({ seen += it }) { throw CancellationException("left") } }
        assertTrue(seen.isEmpty())
    }

    @Test fun `a list that cannot be read is tried again until it can`() = runTest {
        var opens = 0
        val health = HistoryHealth(emptyMap())
        val named = ArrayList<Set<String>>()
        val rows = flow {
            named += health.failing.value
            opens++
            if (opens <= 3) throw IllegalStateException("cannot open")
            emit(listOf("a"))
        }
        assertEquals(listOf(listOf("a")), health.watch("events", rows).take(1).toList())
        assertEquals(4, opens)
        assertEquals(15_000, currentTime)
        assertEquals(setOf("events"), named.last())
        assertTrue(health.failing.value.isEmpty())
    }

    @Test fun `leaving the screen of a failing list keeps the notice until a read works`() = runTest {
        var storageWorks = false
        var reads = 0
        val health = HistoryHealth(mapOf("events" to { reads++; check(storageWorks) }))
        val rechecking = launch { health.recheck() }
        val screen = launch { health.watch("events", flow<Int> { error("cannot open") }).collect {} }
        advanceTimeBy(1_000)
        screen.cancel()
        advanceTimeBy(60_000)
        assertEquals(setOf("events"), health.failing.value)
        storageWorks = true
        advanceTimeBy(5_001)
        assertTrue(health.failing.value.isEmpty())
        val readsWhenFixed = reads
        advanceTimeBy(600_000)
        assertEquals(readsWhenFixed, reads) // nothing is polled while all is well
        rechecking.cancel()
    }
}
