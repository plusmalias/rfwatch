package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.DataDay
import com.rfwatch.core.cs.spy.DataUse
import com.rfwatch.core.cs.spy.DataUseFile
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataUseLogTest {
    @get:Rule val folder = TemporaryFolder()
    private val parts by lazy { KeptParts(File(folder.root, "days")) }
    private fun log() = DataUseLog(parts.kept(::DataUseFile, DataUseFile::encode, DataUseFile::decode) { inMemory, saved -> saved.with(inMemory.days) })
    private fun line(day: Int, sent: Long = 5) = DataDay(LocalDate.of(2026, 1, 1).plusDays(day.toLong()), "a.secret", DataUse(sent, 0))
    private fun DataUseLog.add(vararg d: DataDay) = add(ticket, d.toList())
    private fun DataUseLog.sent() = (days("a.secret") as Reading.Read).value.map { it.use.sentBytes }

    @Test fun daysAreKeptAndUnreadableOnDisk() {
        log().add(line(0))
        log().add(line(1, 6))
        assertEquals(listOf(6L, 5L), log().sent())
        assertEquals(Reading.Read(emptyList<DataDay>()), log().days("other"))
        assertFalse("a.secret" in parts.path.readText(Charsets.ISO_8859_1))
        assertNull(log().notSaved())
    }

    @Test fun aFullStorageKeepsGoingInMemoryAndSaysSo() {
        val l = log()
        l.add(line(0))
        parts.full = true
        l.add(line(1, 6))
        assertEquals(listOf(6L, 5L), l.sent())
        assertEquals(KeptFile.NOT_SAVED, l.notSaved()!!.detail)
        assertEquals(listOf(5L), log().sent())
        parts.full = false
        l.add(line(2, 7))
        assertNull(l.notSaved())
        assertEquals(listOf(7L, 6L, 5L), log().sent())
    }

    @Test fun aWipeWhileReadingLeavesNothingBehind() {
        val l = log()
        l.add(line(0))
        val ticket = l.ticket
        assertTrue(l.wipe())
        l.add(ticket, listOf(line(1)))
        assertFalse(parts.path.exists())
        assertEquals(emptyList<Long>(), l.sent())
    }

    @Test fun nothingIsSavedWithRememberingOff() {
        parts.remember = false
        val l = log()
        l.add(line(0))
        assertFalse(parts.path.exists())
        assertEquals(WhyNot.NEEDS_PERMISSION, (log().days("a.secret") as Reading.NotRead).why)
        parts.remember = true
        l.add(line(1, 6))
        assertEquals("what came before stays unwritten", listOf(6L), log().sent())
    }

    @Test fun whatCameWhileTheFileWasClosedIsJoinedToIt() {
        log().add(line(0))
        parts.down = true
        val l = log()
        l.add(line(1, 6))
        assertEquals(listOf(6L), l.sent())
        assertEquals(WhyNot.FAILED, (l.days("other") as Reading.NotRead).why)
        parts.down = false
        l.add(line(2, 7))
        assertEquals(listOf(7L, 6L, 5L), log().sent())
    }
}
