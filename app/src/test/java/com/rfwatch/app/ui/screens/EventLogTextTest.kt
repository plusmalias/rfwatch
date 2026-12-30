package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.LOG_EVENTS
import com.rfwatch.app.ui.HistoryProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLogTextTest {
    @Test fun aCopyMadeWhileHistoryFailsSaysSo() {
        for (p in HistoryProblem.entries) {
            val json = logJson(emptyList(), emptyList(), 0L, listOf(p))
            assertTrue(json, "Entries may be missing here: ${p.title}." in json)
            assertFalse(json, "All alerts and events" in json)
        }
        val cut = logCopyNote(0, LOG_EVENTS, listOf(HistoryProblem.UNSAVED))
        assertTrue(cut, "Only the newest" in cut && "Entries may be missing" in cut)
    }

    @Test fun anEmptyLogIsCalledEmptyOnlyOnceItWasRead() {
        assertNull(emptyLogText(read = true, problems = emptyList()))
        assertNull(emptyLogText(read = true, problems = listOf(HistoryProblem.UNSAVED)))
        assertEquals("Reading the saved log…", emptyLogText(read = false, problems = emptyList()))
        for (p in listOf(HistoryProblem.UNREADABLE, HistoryProblem.LOCKED)) for (read in listOf(true, false)) {
            assertTrue("couldn't be read" in emptyLogText(read, listOf(p))!!)
        }
    }
}
