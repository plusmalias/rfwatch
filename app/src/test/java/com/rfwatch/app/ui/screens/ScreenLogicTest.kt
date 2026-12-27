package com.rfwatch.app.ui.screens

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenLogicTest {
    @Test fun exportedTextIsValidJson() {
        val nasty = "back\\slash \"quoted\"\nnew line\ttab \u0001"
        assertEquals(nasty, Json.parseToJsonElement(jsonStr(nasty)).jsonPrimitive.content)
        assertEquals("null", jsonStr(null))
    }

    @Test fun huntListsAlertsBeforeChecksBeforeTheRest() {
        assertTrue(huntRank("ALERT", false) < huntRank("CHECK", false))
        assertTrue(huntRank("CHECK", false) < huntRank(null, true))
        assertTrue(huntRank(null, true) < huntRank(null, false))
    }

    @Test fun unreadableHistoryIsNotLoggedAsAnOrdinaryScan() {
        listOf("HISTORY_LOCKED", "HISTORY_SET_ASIDE").forEach {
            assertTrue("couldn't be opened" in eventTitle(it))
            assertEquals(LogFilter.CHECKS, eventCategory(it).first)
        }
    }
}
