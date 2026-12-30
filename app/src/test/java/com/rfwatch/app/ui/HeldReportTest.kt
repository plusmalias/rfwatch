package com.rfwatch.app.ui

import androidx.lifecycle.Lifecycle
import com.rfwatch.app.mayOpenReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class HeldReportTest {
    private val wipes = MutableStateFlow(0)
    private val held = HeldReport<String>(wipes)
    private val opened = ArrayList<String>()

    @Test fun `opens by itself only in front and unlocked`() {
        for (state in Lifecycle.State.entries) assertEquals(state == Lifecycle.State.RESUMED, mayOpenReport(state, locked = false), "$state")
        for (state in Lifecycle.State.entries) assertFalse(mayOpenReport(state, locked = true), "$state")
    }

    @Test fun `a report that opened is not offered again`() = runTest {
        assertTrue(held.make({ "report" }) { opened += it; true })
        assertEquals(listOf("report"), opened)
        assertNull(held.ready.value)
    }

    @Test fun `one that couldn't open is kept and offered once`() = runTest {
        assertTrue(held.make({ "report" }) { false })
        assertEquals("report", held.ready.value)
        assertEquals("report", held.take())
        assertNull(held.ready.value)
        assertNull(held.take())
    }

    @Test fun `a wipe drops the one that is waiting`() = runTest {
        backgroundScope.launch { held.dropAtWipe() }
        runCurrent()
        held.make({ "report" }) { false }
        runCurrent()
        assertEquals("report", held.ready.value)
        wipes.value++
        runCurrent()
        assertNull(held.ready.value)
    }

    @Test fun `a report being made during a wipe is neither opened nor kept`() = runTest {
        assertFalse(held.make({ wipes.value++; "report" }) { opened += it; true })
        assertEquals(emptyList(), opened)
        assertNull(held.ready.value)
    }
}
