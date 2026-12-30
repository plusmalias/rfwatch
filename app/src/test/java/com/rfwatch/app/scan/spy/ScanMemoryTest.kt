package com.rfwatch.app.scan.spy

import com.rfwatch.app.data.crypto.KeyMissingException
import com.rfwatch.app.data.crypto.MalformedBlobException
import com.rfwatch.core.cs.spy.*
import java.io.File
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real files and real AES-GCM; only the place the key lives is faked. */
class ScanMemoryTest {
    @get:Rule val folder = TemporaryFolder()

    private class FakeSeal : Seal {
        var key: ByteArray? = null
        var down = false
        var sealFails = false
        var stuck = false
        private fun cipher(mode: Int, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
        override fun seal(plain: ByteArray): ByteArray {
            if (down || sealFails) throw ProviderException("down")
            if (key == null) key = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            return iv + cipher(Cipher.ENCRYPT_MODE, iv).doFinal(plain)
        }
        override fun open(sealed: ByteArray): ByteArray {
            if (down) throw ProviderException("down")
            if (sealed.size <= 12) throw MalformedBlobException()
            if (key == null) throw KeyMissingException()
            return cipher(Cipher.DECRYPT_MODE, sealed.copyOf(12)).doFinal(sealed, 12, sealed.size - 12)
        }
        override fun forget() { if (stuck) Thread.sleep(60_000); key = null }
        override fun isTransient(e: Throwable) = false
    }

    private val day = 24 * 3600_000L
    private val t0 = 1_760_000_000_000L
    private val seal = FakeSeal()
    private val switch = object : RememberSwitch { override var on = true }
    private var unlocked = true
    private val stillInstalled = HashSet<String>()
    private val path by lazy { File(folder.root, "memory") }

    /** A new one each time stands for the app having been closed in between. */
    private fun memory() = ScanMemory(SealedFile({ path }, seal, sleep = {}), switch, { unlocked }, { it in stillInstalled }, 1, "b1")

    private fun app(pkg: String, cert: String = "AA11", vararg on: Power) = AppProfile(
        packageName = pkg, label = pkg, certSha256 = listOf(cert), install = InstallInfo(InstallSource.PLAY, null, t0, t0),
        requested = setOf("x"), powers = Power.entries.associateWith { if (it in on) PowerState.ON else PowerState.OFF },
    )
    private fun ScanMemory.scan(vararg apps: AppProfile, at: Long = t0) = runBlocking { compareAndSave(apps.toList(), emptyList(), at) }
    private fun Reading<ChangeReport>.report() = (this as Reading.Read).value
    private fun Reading<*>.failure() = this as Reading.NotRead
    private fun report(a: AppProfile, level: VerdictLevel = VerdictLevel.LOOK) = AppReport(a, AppIdentity(), emptyList(), SpyVerdict(level, 0, "", emptyList()))

    @Test fun firstScanThenChangesAcrossARestartOfTheApp() {
        assertNull(memory().lastScanMs())
        assertEquals(ChangeReport(null, emptyList()), memory().scan(app("a.a")).report())
        assertEquals(t0, memory().lastScanMs())
        val r = memory().scan(app("a.a", on = arrayOf(Power.ACCESSIBILITY)), app("a.b"), at = t0 + day).report()
        assertEquals(t0, r.sinceMs)
        assertEquals(listOf(ChangeType.POWER_ON, ChangeType.INSTALLED), r.changes.map { it.type })
        assertEquals(t0 + day, memory().lastScanMs())
    }

    @Test fun scanningAgainDoesNotLoseTheChangesJustFound() {
        memory().scan(app("a.a"))
        val found = memory().scan(app("a.a"), app("a.b"), at = t0 + day).report().changes
        assertEquals(emptyList<AppChange>(), memory().scan(app("a.a"), app("a.b"), at = t0 + day + 1).report().changes)
        assertEquals(Reading.Read(found), memory().recentChanges())
    }

    @Test fun comparingOnlyChangesNothingThatIsSaved() {
        fun ScanMemory.only(vararg apps: AppProfile) = runBlocking { compareOnly(apps.toList(), t0 + day) }
        assertEquals(WhyNot.FIRST_SCAN, memory().only(app("a.a")).failure().why)
        assertFalse(path.exists())
        memory().scan(app("a.a"))
        val saved = path.readBytes()
        val m = memory()
        assertNull(m.nothingToCompare())
        val seen = m.only(app("a.a"), app("a.b")).report()
        assertEquals(listOf(ChangeType.INSTALLED), seen.changes.map { it.type })
        assertEquals(WhyNot.FAILED, m.only().failure().why)
        assertTrue(saved.contentEquals(path.readBytes()))
        assertEquals("the next real scan still finds it", seen, m.scan(app("a.a"), app("a.b"), at = t0 + day).report())
        m.remember = false
        assertEquals(WhyNot.NEEDS_PERMISSION, m.only(app("a.a")).failure().why)
        unlocked = false
        assertEquals(WhyNot.PHONE_LOCKED, m.only(app("a.a")).failure().why)
    }

    @Test fun nothingReadableIsOnDisk() {
        memory().scan(app("com.example.secret"))
        assertFalse("com.example.secret" in path.readText(Charsets.ISO_8859_1))
        assertEquals("no half-written file left behind", listOf("memory"), folder.root.list()!!.toList())
    }

    @Test fun anAppMissingFromTheListButStillInstalledIsNotRemoved() {
        memory().scan(app("a.a"), app("a.b"))
        stillInstalled += "a.b"
        assertEquals(emptyList<AppChange>(), memory().scan(app("a.a")).report().changes)
        stillInstalled -= "a.b"
        assertEquals(ChangeType.REMOVED, memory().scan(app("a.a")).report().changes.single().type)
    }

    @Test fun aDamagedFileStartsAgainAndSaysSo() {
        val damage = listOf<() -> Unit>(
            { path.writeBytes(ByteArray(0)) },
            { path.writeBytes(path.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }) },
            { path.writeBytes(path.readBytes().let { it.copyOf(it.size / 2) }) },
            { seal.key = null },
            { path.writeBytes(seal.seal("not json".toByteArray())) },
        )
        for ((i, harm) in damage.withIndex()) {
            memory().wipe()
            memory().scan(app("a.a"))
            harm()
            val r = memory().scan(app("a.a"), app("a.b"), at = t0 + day).failure()
            assertEquals("$i", WhyNot.FORMAT_NOT_RECOGNISED, r.why)
            assertEquals("$i", "${ScanFile.DAMAGED} ${ScanMemory.NEW_START}", r.detail)
            assertEquals("$i: it really is the new starting point", emptyList<AppChange>(), memory().scan(app("a.a"), app("a.b"), at = t0 + 2 * day).report().changes)
        }
    }

    @Test fun aFileFromANewerVersionStartsAgainAndSaysSo() {
        memory().scan(app("a.a"))
        path.writeBytes(seal.seal("""{"version":99}""".toByteArray()))
        assertEquals("${ScanFile.FROM_NEWER} ${ScanMemory.NEW_START}", memory().scan(app("a.a")).failure().detail)
    }

    @Test fun aKeystoreThatIsOnlyDownForNowLosesNothing() {
        memory().scan(app("a.a"))
        seal.down = true
        assertEquals(WhyNot.FAILED, memory().scan(app("a.a"), app("a.b"), at = t0 + day).failure().why)
        assertNull(memory().lastScanMs())
        seal.down = false
        assertEquals("a.b", memory().scan(app("a.a"), app("a.b"), at = t0 + 2 * day).report().changes.single().packageName)
    }

    @Test fun aScanThatCannotBeSavedIsNotCalledAStartingPoint() {
        seal.sealFails = true
        assertEquals(Reading.NotRead(WhyNot.FAILED, ScanMemory.NOT_SAVED), memory().scan(app("a.a")))
        seal.sealFails = false
        memory().scan(app("a.a"))
        seal.sealFails = true
        val m = memory()
        assertEquals("what was found is still told", 1, m.scan(app("a.a"), app("a.b")).report().changes.size)
        assertEquals("and told again next time", 1, m.scan(app("a.a"), app("a.b")).report().changes.size)
    }

    @Test fun beforeTheFirstUnlockNothingIsReadOrWritten() {
        memory().scan(app("a.a"))
        val before = path.readBytes()
        unlocked = false
        val m = memory()
        assertEquals(WhyNot.PHONE_LOCKED, m.scan(app("a.b")).failure().why)
        assertEquals(WhyNot.PHONE_LOCKED, m.recentChanges().failure().why)
        assertNull(m.lastScanMs())
        assertFalse(m.setTrusted("a.a", "AA11", true))
        assertTrue(before.contentEquals(path.readBytes()))
        unlocked = true
        assertEquals("the same one works once unlocked", t0, m.lastScanMs())
    }

    @Test fun anEmptyAppListIsNotSaved() {
        memory().scan(app("a.a"))
        assertEquals(WhyNot.FAILED, memory().scan().failure().why)
        assertEquals(emptyList<AppChange>(), memory().scan(app("a.a")).report().changes)
    }

    @Test fun switchingRememberOffDeletesAndKeepsNothingAfterwards() {
        val m = memory()
        m.scan(app("a.a")); m.setTrusted("a.a", "AA11", true)
        m.remember = false
        assertFalse(path.exists())
        assertNull("its key is gone too", seal.key)
        assertNull(m.lastScanMs())
        assertEquals(emptySet<String>(), m.trusted())
        assertEquals(Reading.NotRead(WhyNot.NEEDS_PERMISSION, ScanMemory.SWITCHED_OFF), m.scan(app("a.a")))
        assertFalse(m.setTrusted("a.a", "AA11", true))
        assertFalse(path.exists())
        m.remember = true
        assertEquals("starts afresh", null, m.scan(app("a.a")).report().sinceMs)
    }

    @Test fun wipeLeavesNothingAndKeepsTheOwnersChoice() {
        val m = memory()
        m.scan(app("a.a"))
        File(folder.root, "memory.tmp").writeText("cut short")
        assertTrue(m.wipe())
        assertEquals(0, folder.root.list()!!.size)
        assertNull(seal.key)
        assertNull(m.lastScanMs())
        assertTrue(m.remember)
        assertTrue("nothing there to wipe", memory().wipe())
        m.remember = false; m.wipe()
        assertFalse(m.remember)
    }

    @Test(timeout = 20_000) fun aStuckSecurityChipDoesNotHoldUpAWipe() {
        val m = memory()
        m.scan(app("a.a"))
        seal.stuck = true
        assertTrue("the file itself is gone", m.wipe())
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test fun aCancelledScanSavesNothing() = runBlocking {
        val m = memory()
        m.scan(app("a.a"))
        stillInstalled.clear()
        lateinit var job: kotlinx.coroutines.Job
        // Stopped while it checks which missing apps are really gone.
        val slow = ScanMemory(SealedFile({ path }, seal, sleep = {}), switch, { true }, { job.cancel(); false }, 1, "b1")
        val scan = async(start = CoroutineStart.LAZY) { slow.compareAndSave(listOf(app("a.b")), emptyList(), t0 + day) }
        job = scan
        assertTrue(runCatching { scan.await() }.exceptionOrNull() is CancellationException)
        assertEquals(t0, memory().lastScanMs())
    }

    @Test fun marksSurviveARestartAndDropWithTheCertificate() {
        memory().scan(app("a.a"), app("a.b"))
        assertTrue(memory().setTrusted("a.a", "aa11", true))
        assertEquals(setOf("a.a"), memory().trusted())
        assertEquals("shown again at once, before the scan is saved", emptySet<String>(), memory().trusted(listOf(report(app("a.a", "BB22")))))
        memory().scan(app("a.a", "BB22"), app("a.b"), at = t0 + day)
        assertEquals(emptySet<String>(), memory().trusted())
    }

    @Test fun marksNeverHideKnownSpyware() {
        val m = memory()
        m.setTrusted("a.a", "AA11", true); m.setTrusted("a.b", "AA11", true)
        assertEquals(setOf("a.b"), m.trusted(listOf(report(app("a.a"), VerdictLevel.KNOWN_SPYWARE), report(app("a.b")), report(app("a.c")))))
        assertTrue(m.setTrusted("a.b", "", false))
        assertEquals(setOf("a.a"), m.trusted())
        assertFalse("no certificate, nothing to tie it to", m.setTrusted("a.c", " ", true))
    }
}
