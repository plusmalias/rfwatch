package com.rfwatch.app.repo

import com.rfwatch.core.cs.BatteryHint
import com.rfwatch.core.cs.TrackerMatch
import com.rfwatch.core.cs.TrackerState
import com.rfwatch.core.cs.TrackerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TrackerVirtualIdsTest {
    private val ids = TrackerVirtualIds()
    private val match = TrackerMatch(TrackerType.APPLE_FIND_MY, TrackerState.SEPARATED, BatteryHint.FULL, null, 0.95, "x")

    @Test fun addressesTheLinkerSeparatesGetTheirOwnIdsBack() {
        ids.assign(listOf(setOf("own"), setOf("planted")))
        val planted = ids.numberOf("planted")
        ids.assign(listOf(setOf("own", "planted")))
        assertEquals(ids.numberOf("own"), ids.numberOf("planted"))
        ids.assign(listOf(setOf("own"), setOf("planted")))
        assertEquals(1L, ids.numberOf("own"))
        assertEquals("no new id per split, so alert cooldowns hold", planted, ids.numberOf("planted"))
    }

    @Test fun addressesFirstHeardTogetherCanStillBeSplit() {
        ids.assign(listOf(setOf("own", "planted")))
        ids.assign(listOf(setOf("planted"), setOf("own")))
        assertNotEquals(ids.numberOf("own"), ids.numberOf("planted"))
    }

    @Test fun rotatedTrackerKeepsItsIdAfterTheOldAddressLeavesTheWindow() {
        ids.assign(listOf(setOf("a")))
        ids.assign(listOf(setOf("a", "b")))
        ids.assign(listOf(setOf("b")))
        assertEquals(1L, ids.numberOf("b"))
    }

    @Test fun lowestNumberWinsNotTextOrder() {
        (1..10).forEach { n -> ids.assign((1..n).map { setOf("t$it") }) }
        ids.assign((1..8).map { setOf("t$it") } + listOf(setOf("t9", "t10")))
        assertEquals(9L, ids.numberOf("t10"))
    }

    @Test fun repeatedAdvertsOfOneAddressShareOneId() {
        val first = ids.resolve("m1", -60, 0, match)
        for (i in 1..200) assertEquals(first, ids.resolve("m1", -60, i * 5_000L, match))
        assertEquals(first, ids.idFor("m1"))
    }
}
