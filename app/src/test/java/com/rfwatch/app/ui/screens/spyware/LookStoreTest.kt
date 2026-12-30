package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.app.data.crypto.KeyMissingException
import com.rfwatch.app.data.crypto.MalformedBlobException
import com.rfwatch.app.scan.spy.Seal
import com.rfwatch.app.scan.spy.SealedFile
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The dates on which someone looked by hand. */
class LookStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private class FakeSeal : Seal {
        var key: ByteArray? = null
        var down = false
        var sealFails = false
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
        override fun forget() { key = null }
        override fun isTransient(e: Throwable) = false
    }

    private val seal = FakeSeal()
    private var remember = true
    private var unlocked = true
    private var now = 1_000L
    private val file by lazy { File(folder.root, "looked") }
    private fun store() = LookStore(SealedFile({ file }, seal), { remember }, { unlocked }, { now })
    private fun LookStore.dates() = looked().valueOrNull()

    @Test fun `a date is kept, and the file can't be read without the key`() {
        assertEquals(emptyMap(), store().dates())
        val s = store()
        assertTrue(s.markLooked("accounts", s.ticket))
        now = 2_000
        assertTrue(s.markLooked("chats", s.ticket))
        assertEquals(mapOf("accounts" to 1_000L, "chats" to 2_000L), store().dates())
        assertFalse("accounts" in file.readBytes().toString(Charsets.ISO_8859_1))
    }

    @Test fun `with remembering off nothing is written, and that isn't called never looked`() {
        remember = false
        val s = store()
        assertEquals(WhyNot.NEEDS_PERMISSION, assertIs<Reading.NotRead>(s.looked()).why)
        assertFalse(s.markLooked("chats", s.ticket))
        assertEquals(mapOf("chats" to 1_000L), s.dates())
        assertFalse(file.exists())
    }

    @Test fun `trouble with the file is said, not shown as nothing`() {
        store().let { it.markLooked("chats", it.ticket) }
        seal.down = true
        assertIs<Reading.NotRead>(store().looked())
        seal.down = false
        assertEquals(setOf("chats"), store().dates()!!.keys)
        file.writeBytes(ByteArray(40))
        assertIs<Reading.NotRead>(store().looked())
        unlocked = false
        assertEquals(WhyNot.PHONE_LOCKED, assertIs<Reading.NotRead>(store().looked()).why)
    }

    @Test fun `after a wipe nothing is left, and work begun before it can't write back`() {
        val s = store()
        s.markLooked("chats", s.ticket)
        val before = s.ticket
        assertTrue(s.wipe())
        assertFalse(s.markLooked("chats", before))
        assertFalse(file.exists())
        assertEquals(emptyMap(), s.dates())
        assertTrue(s.markLooked("system", s.ticket))
        assertEquals(setOf("system"), store().dates()!!.keys)
    }

    @Test fun `a file from another version isn't read as empty`() {
        assertEquals(null, LookStore.decode("v2\n1\ta"))
        assertEquals(null, LookStore.decode("v1\nx\ta"))
        assertEquals(mapOf("gap:A b" to 5L), LookStore.decode(LookStore.encode(mapOf("gap:A b" to 5L))))
    }
}
