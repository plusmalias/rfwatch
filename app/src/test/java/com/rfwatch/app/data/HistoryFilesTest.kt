package com.rfwatch.app.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun db() = File(tmp.root, "rfwatch.db").apply { writeText("main") }

    @Test fun setsAsideTheDatabaseWithItsWalAndKeepsTheContents() {
        val db = db()
        File(tmp.root, "rfwatch.db-wal").writeText("wal")
        assertTrue(HistoryFiles.setAside(db, 5))
        assertEquals("main", File(tmp.root, "rfwatch.db.unreadable-5").readText())
        assertEquals("wal", File(tmp.root, "rfwatch.db.unreadable-5-wal").readText())
        assertFalse(db.exists())
        assertFalse(File(tmp.root, "rfwatch.db-wal").exists())
    }

    @Test fun wipeRemovesSetAsideCopiesButLeavesTheOpenDatabaseToRoom() {
        File(tmp.root, "rfwatch.db-wal").writeText("wal")
        HistoryFiles.setAside(db(), 5)
        val db = db()
        File(tmp.root, "rfwatch.db-wal").writeText("wal")
        HistoryFiles.deleteUnopened(db, mainIsOpen = true)
        assertEquals(setOf("rfwatch.db", "rfwatch.db-wal"), tmp.root.list()!!.toSet())
    }

    @Test fun wipeAlsoRemovesALockedDatabaseWithItsSideFiles() {
        val db = db()
        listOf("-wal", "-shm", "-journal").forEach { File(db.path + it).writeText("x") }
        HistoryFiles.deleteUnopened(db, mainIsOpen = false)
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test fun neverOverwritesAnEarlierSetAsideFile() {
        HistoryFiles.setAside(db(), 5)
        val second = db().apply { writeText("second") }
        assertEquals(6, HistoryFiles.freeStamp(second, 5))
        assertTrue(HistoryFiles.setAside(second, 6))
        assertEquals("main", File(tmp.root, "rfwatch.db.unreadable-5").readText())
        assertEquals("second", File(tmp.root, "rfwatch.db.unreadable-6").readText())
    }

    @Test fun failedMovePutsEverythingBack() {
        val db = db()
        val wal = File(tmp.root, "rfwatch.db-wal").apply { writeText("wal") }
        // A non-empty directory in the way makes the -shm rename fail after -wal has moved.
        File(tmp.root, "rfwatch.db-shm").writeText("shm")
        File(tmp.root, "rfwatch.db.unreadable-5-shm/x").apply { parentFile!!.mkdirs(); writeText("x") }
        assertFalse(HistoryFiles.setAside(db, 5))
        assertEquals("main", db.readText())
        assertEquals("wal", wal.readText())
    }

    @Test fun aMoveCutShortByACrashIsUndone() {
        val db = db()
        // Killed after the -wal had moved and before the main file did.
        File(tmp.root, "rfwatch.db.unreadable-5-wal").writeText("newest rows")
        assertFalse(HistoryFiles.wasSetAside(db, 5))
        assertTrue(HistoryFiles.undoHalfMove(db))
        assertEquals(setOf("rfwatch.db", "rfwatch.db-wal"), tmp.root.list()!!.toSet())
        assertEquals("newest rows", File(tmp.root, "rfwatch.db-wal").readText())
    }

    @Test fun aFinishedMoveIsLeftAlone() {
        File(tmp.root, "rfwatch.db-wal").writeText("wal")
        assertTrue(HistoryFiles.setAside(db(), 5))
        assertTrue(HistoryFiles.wasSetAside(File(tmp.root, "rfwatch.db"), 5))
        val fresh = db()
        assertTrue(HistoryFiles.undoHalfMove(fresh))
        assertEquals("wal", File(tmp.root, "rfwatch.db.unreadable-5-wal").readText())
        assertFalse(File(tmp.root, "rfwatch.db-wal").exists())
    }

    @Test fun aSideFileThatCannotGoBackIsReportedAndKept() {
        val db = db()
        File(tmp.root, "rfwatch.db-wal").writeText("other")
        File(tmp.root, "rfwatch.db.unreadable-5-wal").writeText("newest rows")
        assertFalse(HistoryFiles.undoHalfMove(db))
        assertEquals("other", File(tmp.root, "rfwatch.db-wal").readText())
        assertEquals("newest rows", File(tmp.root, "rfwatch.db.unreadable-5-wal").readText())
    }
}
