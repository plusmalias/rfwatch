package com.rfwatch.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
        val unreadable = ArrayList<Boolean>()
        val rows = flow {
            opens++
            if (opens <= 3) throw IllegalStateException("cannot open")
            emit(listOf("a"))
        }.retryingHistory(retryMs = 5_000) { unreadable += it }
        assertEquals(listOf(listOf("a")), rows.take(1).toList())
        assertEquals(4, opens)
        assertEquals(15_000, currentTime)
        assertTrue(unreadable.first())
        assertFalse(unreadable.last())
    }

    @Test fun `a list that keeps failing waits between tries and stops when nobody is looking`() = runTest {
        var opens = 0
        val job = launch { flow<Int> { opens++; throw IllegalStateException("cannot open") }.retryingHistory(5_000) {}.collect {} }
        advanceTimeBy(60_001)
        assertEquals(13, opens)
        job.cancel()
        advanceTimeBy(60_000)
        assertEquals(13, opens)
    }
}
