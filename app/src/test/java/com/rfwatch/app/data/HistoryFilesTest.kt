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
        assertEquals(2, HistoryFiles.setAsideCopies(db).size)
    }

    @Test fun neverOverwritesAnEarlierSetAsideFile() {
        HistoryFiles.setAside(db(), 5)
        val second = db().apply { writeText("second") }
        assertTrue(HistoryFiles.setAside(second, 5))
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
}
