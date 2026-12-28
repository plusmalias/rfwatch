package com.rfwatch.app.repo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WipeGateTest {
    private val gate = WipeGate()
    private val rows = ArrayList<String>()

    @Test fun workHalfWayThroughFinishesBeforeTheWipeAndLeavesNothingBehind() = runTest {
        val slowWrite = CompletableDeferred<Unit>()
        launch { gate.run { rows += "alert"; slowWrite.await(); rows += "event" } }
        runCurrent()
        launch { gate.wipe { rows.clear() } }
        runCurrent()
        assertEquals("the wipe waits", listOf("alert"), rows)
        slowWrite.complete(Unit)
        runCurrent()
        assertEquals(emptyList<String>(), rows)
    }

    @Test fun workArrivingDuringAWipeIsSkippedAndLaterWorkRuns() = runTest {
        val clearing = CompletableDeferred<Unit>()
        launch { gate.wipe { clearing.await() } }
        runCurrent()
        assertNull(gate.run { rows += "late"; 1 })
        clearing.complete(Unit)
        runCurrent()
        assertEquals(1, gate.run { 1 })
        assertEquals(emptyList<String>(), rows)
    }

    @Test fun failuresDoNotLeaveTheGateShut() = runTest {
        runCatching { gate.run { error("db") } }
        runCatching { gate.wipe { error("db") } }
        assertEquals(1, gate.run { 1 })
        assertEquals(2, gate.wipe { 2 })
    }
}
