package com.rfwatch.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LeaveTimerTest {
    private val t = LeaveTimer(relockAfterMs = 30_000)

    @Test
    fun `rotation does not relock, even when every exit locks`() {
        t.onStop(1_000, configChange = true)
        assertFalse(t.onStart(1_200, lockOnEveryExit = true))
    }

    @Test
    fun `leaving locks at once in disguise, otherwise after the delay`() {
        t.onStop(1_000, configChange = false)
        assertTrue(t.onStart(1_200, lockOnEveryExit = true))
        t.onStop(1_000, configChange = false)
        assertFalse(t.onStart(31_000, lockOnEveryExit = false))
        t.onStop(1_000, configChange = false)
        assertTrue(t.onStart(31_001, lockOnEveryExit = false))
    }

    @Test
    fun `a long gap locks even if it began as a rotation, and so does a clock running backwards`() {
        t.onStop(1_000, configChange = true)
        assertTrue(t.onStart(40_000, lockOnEveryExit = false))
        t.onStop(5_000, configChange = true)
        assertTrue(t.onStart(4_000, lockOnEveryExit = false))
    }

    @Test
    fun `an exit that already ended is not counted again`() {
        assertFalse(t.onStart(100, lockOnEveryExit = true))
        t.onStop(1_000, configChange = false)
        t.onStart(2_000, lockOnEveryExit = false)
        assertFalse(t.onStart(90_000, lockOnEveryExit = true))
    }
}
