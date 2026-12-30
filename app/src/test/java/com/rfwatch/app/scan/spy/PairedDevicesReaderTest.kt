package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.PairedFile
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SeenPaired
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairedDevicesReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val parts by lazy { KeptParts(File(folder.root, "paired")) }
    private val car = SeenPaired("00:00:5E:00:53:01", "My car", 0x420)
    private val buds = SeenPaired("00:00:5E:00:53:02", "Buds", 0x418)
    private var clock = 1_760_000_000_000L

    private val phone = object : PairedPhone {
        var why: WhyNot? = null
        var list: List<SeenPaired>? = emptyList()
        var during: () -> Unit = {}
        override fun problem() = why
        override fun bonded(): List<SeenPaired>? { during(); return list }
    }
    private fun reader() = PairedDevicesReader(phone, parts.kept(PairedDevicesReader::newFile, PairedFile::encode, PairedFile::decode) { _, saved -> saved }) { clock }
    private fun PairedDevicesReader.list(): List<PairedDevice> = (runBlocking { read() } as Reading.Read).value
    private fun PairedDevicesReader.why() = (runBlocking { read() } as Reading.NotRead).why
    private fun PairedDevicesReader.new() = list().filter { it.isNew }.map { it.name }

    @Test fun aScanDoesNotUseUpWhatIsNewBeforeThePageIsOpened() {
        phone.list = listOf(car)
        assertEquals(emptyList<String>(), reader().new())
        phone.list = listOf(car, buds)
        assertEquals(listOf("Buds"), reader().new())
        val page = reader()
        assertEquals(listOf("Buds"), page.new())
        page.setMine(page.list().first { it.isNew }.id, true)
        assertEquals(emptyList<String>(), reader().new())
        assertEquals(listOf("Buds"), reader().list().filter { it.mine }.map { it.name })
        assertEquals(Reading.Read(clock), reader().compared())
    }

    @Test fun bluetoothOffIsNeverAnEmptyList() {
        phone.list = listOf(car)
        reader().list()
        phone.why = WhyNot.BLUETOOTH_OFF
        phone.list = emptyList()
        assertEquals(WhyNot.BLUETOOTH_OFF, reader().why())
        phone.why = null
        phone.during = { phone.why = WhyNot.BLUETOOTH_OFF }
        assertEquals("switched off while reading", WhyNot.BLUETOOTH_OFF, reader().why())
        phone.during = {}; phone.why = null; phone.list = listOf(car)
        assertEquals("and the car isn't new because of it", emptyList<String>(), reader().new())
    }

    @Test fun noPermissionOrNoAnswerIsNotNone() {
        phone.why = WhyNot.NEEDS_PERMISSION
        assertEquals(WhyNot.NEEDS_PERMISSION, reader().why())
        phone.why = null
        phone.list = null
        assertEquals(WhyNot.FAILED, reader().why())
        phone.during = { throw SecurityException() }
        assertEquals(WhyNot.NEEDS_PERMISSION, reader().why())
        phone.during = { throw NoSuchMethodError() }
        assertEquals(WhyNot.FAILED, reader().why())
        assertFalse(parts.path.exists())
    }

    @Test fun aFullStorageStillShowsTheListAndSaysItIsNotKept() {
        phone.list = listOf(car)
        val r = reader()
        r.list()
        parts.full = true
        phone.list = listOf(car, buds)
        assertEquals(listOf("Buds"), r.new())
        r.setMine(r.list().first { it.isNew }.id, true)
        assertEquals("goes on in memory", emptyList<String>(), r.new())
        assertEquals(KeptFile.NOT_SAVED, (r.compared() as Reading.NotRead).detail)
        assertEquals("what was there before still is", listOf("Buds"), reader().new())
        parts.full = false
        r.setMine(r.list().first { it.name == "My car" }.id, true)
        assertTrue(r.compared() is Reading.Read)
        assertEquals(2, reader().list().count { it.mine })
    }

    @Test fun aWipeDuringACheckLeavesNothingBehind() {
        phone.list = listOf(car)
        val r = reader()
        phone.during = { phone.during = {}; assertTrue(r.wipe()) }
        assertEquals(WhyNot.FAILED, r.why())
        assertFalse(parts.path.exists())
        r.list()
        val before = r.list().single().id
        r.wipe()
        assertFalse(parts.path.exists())
        assertFalse("another salt, so the ids don't link up", before == r.list().single().id)
    }

    @Test fun withRememberingOffNothingIsSaved() {
        parts.remember = false
        phone.list = listOf(car)
        val r = reader()
        assertEquals(1, r.list().size)
        assertFalse(parts.path.exists())
        assertEquals(WhyNot.NEEDS_PERMISSION, (r.compared() as Reading.NotRead).why)
        parts.remember = true
        phone.list = listOf(car, buds)
        assertEquals("a new start", emptyList<String>(), r.new())
    }

    @Test fun aFileThatCannotBeOpenedNowIsNotReplaced() {
        phone.list = listOf(car)
        reader().list()
        parts.down = true
        phone.list = listOf(car, buds)
        val r = reader()
        assertEquals("nothing to compare with", emptyList<String>(), r.new())
        assertTrue("and it says so", r.compared() is Reading.NotRead)
        parts.down = false
        assertEquals(listOf("Buds"), r.new())
    }

    @Test fun aDamagedFileIsSaidToBeLost() {
        phone.list = listOf(car)
        reader().list()
        parts.path.writeBytes(byteArrayOf(1, 2, 3))
        val r = reader()
        assertEquals(1, r.list().size)
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, (r.compared() as Reading.NotRead).why)
    }
}
