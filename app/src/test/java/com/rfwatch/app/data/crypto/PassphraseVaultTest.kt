package com.rfwatch.app.data.crypto

import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wrapped passphrase is the only way back into the saved history; it must survive every failure. */
class PassphraseVaultTest {

    private class Transient : Exception()

    private class FakeKeys : WrappingKeys {
        val aliases = HashSet<String>()
        val failures = ArrayDeque<Exception>()
        var alwaysFail: Exception? = null
        var wrapFails = false
        override fun wrap(alias: String, data: ByteArray): String {
            if (wrapFails) throw ProviderException("down")
            aliases += alias
            return "$alias/" + data.joinToString(",")
        }
        override fun unwrap(alias: String, blob: String): ByteArray {
            (alwaysFail ?: failures.removeFirstOrNull())?.let { throw it }
            if (alias !in aliases) throw KeyMissingException()
            if (!blob.startsWith("$alias/")) throw AEADBadTagException()
            return blob.substringAfter('/').split(',').map { it.toByte() }.toByteArray()
        }
        override fun isTransient(e: Throwable) = e is Transient
    }

    private class FakePrefs : VaultPrefs {
        val map = HashMap<String, String>()
        var commitWorks = true
        override fun get(key: String) = map[key]
        override fun keys(): Set<String> = map.keys.toSet()
        override fun commit(changes: Map<String, String?>): Boolean {
            if (!commitWorks) return false
            changes.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            return true
        }
    }

    private val keys = FakeKeys()
    private val prefs = FakePrefs()
    private var clock = 1_000L
    private var next: Byte = 1
    private val slept = ArrayList<Long>()
    private fun vault() = PassphraseVault(keys, prefs, { byteArrayOf(next++) }, { clock }, { slept += it })
    private fun Unlock.ready() = this as Unlock.Ready
    private fun blob() = prefs.map[PassphraseVault.PREF_WRAPPED]

    @Test fun firstRunCreatesAndLaterRunsReuseTheSamePassphrase() {
        val first = vault().unlock(databaseExists = false).ready()
        assertFalse(first.replaced)
        assertArrayEquals(first.passphrase, vault().unlock(true).ready().passphrase)
    }

    @Test fun blobStoredByEarlierVersionsWithoutAnAliasStillOpens() {
        prefs.map[PassphraseVault.PREF_WRAPPED] = keys.wrap("rfwatch_db_key", byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), vault().unlock(true).ready().passphrase)
    }

    @Test fun briefKeystoreFailureIsRetried() {
        val first = vault().unlock(false).ready()
        keys.failures += listOf(ProviderException("busy"), KeyMissingException())
        val again = vault().unlock(true).ready()
        assertArrayEquals(first.passphrase, again.passphrase)
        assertFalse(again.replaced)
        assertEquals(2, slept.size)
    }

    @Test fun lastingKeystoreFailureChangesNothingAndRecoversLater() {
        val first = vault().unlock(false).ready()
        val saved = blob()
        keys.alwaysFail = ProviderException("down")
        assertEquals(Unlock.Unavailable, vault().unlock(true))
        assertEquals(saved, blob())
        keys.alwaysFail = null
        assertArrayEquals(first.passphrase, vault().unlock(true).ready().passphrase)
        assertEquals(null, prefs.map[PassphraseVault.PREF_FAILED_STARTS])
    }

    @Test fun oneMissingAnswerAfterKeystoreErrorsIsNotProofOfLoss() {
        vault().unlock(false)
        val saved = blob()
        keys.failures += ProviderException("restarting")
        repeat(20) { keys.failures += KeyMissingException() }
        assertEquals(Unlock.Unavailable, vault().unlock(true))
        assertEquals(saved, blob())
    }

    @Test fun lostKeyIsReplacedButTheOldBlobAndAliasAreKept() {
        vault().unlock(false)
        val old = blob()!!
        keys.alwaysFail = AEADBadTagException()
        val replaced = vault().unlock(true).ready()
        assertTrue(replaced.replaced)
        assertTrue("old blob archived", prefs.map.any { (k, v) -> k.startsWith(PassphraseVault.ARCHIVE_PREFIX) && v == "rfwatch_db_key $old" })
        assertTrue("old wrapping key untouched", "rfwatch_db_key" in keys.aliases)
        keys.alwaysFail = null
        assertArrayEquals(replaced.passphrase, vault().unlock(true).ready().passphrase)
    }

    @Test fun lostKeyWithNoWorkingKeystoreChangesNothing() {
        vault().unlock(false)
        val old = blob()
        keys.alwaysFail = KeyMissingException()
        keys.wrapFails = true
        assertEquals(Unlock.Unavailable, vault().unlock(true))
        assertEquals(old, blob())
    }

    @Test fun passphraseThatCouldNotBeSavedIsNeverUsed() {
        prefs.commitWorks = false
        assertEquals(Unlock.Unavailable, vault().unlock(false))
    }

    @Test fun databaseWithoutAnyStoredPassphraseIsReportedAsReplaced() {
        assertTrue(vault().unlock(databaseExists = true).ready().replaced)
    }

    @Test fun givesUpOnlyAfterRepeatedStartsOverADay() {
        vault().unlock(false)
        keys.alwaysFail = ProviderException("down")
        repeat(20) { assertEquals(Unlock.Unavailable, vault().unlock(true)) }
        clock += PassphraseVault.GIVE_UP_AFTER_MS
        assertTrue(vault().unlock(true).ready().replaced)
    }

    @Test fun transientFlagWinsOverAnythingElseInTheCauseChain() {
        val isTransient = { e: Throwable -> e is Transient }
        assertEquals(KeyFailure.UNAVAILABLE, PassphraseVault.classify(AEADBadTagException().apply { initCause(Transient()) }, isTransient))
        assertEquals(KeyFailure.LOST, PassphraseVault.classify(RuntimeException(AEADBadTagException()), isTransient))
        assertEquals(KeyFailure.UNAVAILABLE, PassphraseVault.classify(KeyStoreException("?"), isTransient))
    }

    @Test fun wipeForgetsArchivedPassphrasesOnly() {
        vault().unlock(false)
        keys.alwaysFail = KeyMissingException()
        vault().unlock(true)
        val current = blob()
        vault().forgetArchived()
        assertTrue(prefs.map.keys.none { it.startsWith(PassphraseVault.ARCHIVE_PREFIX) })
        assertEquals(current, blob())
    }
}
