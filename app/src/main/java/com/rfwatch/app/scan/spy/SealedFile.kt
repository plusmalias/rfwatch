package com.rfwatch.app.scan.spy

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.rfwatch.app.data.crypto.KeyFailure
import com.rfwatch.app.data.crypto.KeyMissingException
import com.rfwatch.app.data.crypto.MalformedBlobException
import com.rfwatch.app.data.crypto.PassphraseVault
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts and decrypts with one key; the real one lives in the Android Keystore. */
internal interface Seal {
    /** Creates the key if there isn't one. */
    fun seal(plain: ByteArray): ByteArray

    /** Never creates or replaces a key: throws [KeyMissingException] instead. */
    fun open(sealed: ByteArray): ByteArray

    /** Destroys the key, so nothing sealed with it can ever be opened. */
    fun forget()

    fun isTransient(e: Throwable): Boolean
}

/** One small encrypted file, replaced as a whole or not at all. */
internal class SealedFile(path: () -> File, private val seal: Seal, private val sleep: (Long) -> Unit = Thread::sleep) {
    // Not touched until needed: private storage isn't there before the first unlock after a restart.
    private val file by lazy(path)
    private val half get() = File(file.path + ".tmp")

    sealed interface Opened {
        object Nothing : Opened
        class Text(val text: String) : Opened

        /** It can never be opened again. */
        object Lost : Opened

        /** The Keystore or the storage isn't answering. Worth trying again later. */
        object Unavailable : Opened
    }

    fun read(): Opened {
        val bytes = try {
            if (!file.exists()) return Opened.Nothing
            file.readBytes()
        } catch (_: IOException) {
            return Opened.Unavailable
        }
        // A restarting Keystore can answer "no such key", so only the same verdict every time counts as lost.
        var lost = true
        for (attempt in 0..RETRY_DELAYS_MS.size) {
            if (attempt > 0) sleep(RETRY_DELAYS_MS[attempt - 1])
            try {
                return Opened.Text(seal.open(bytes).decodeToString())
            } catch (e: Exception) {
                if (PassphraseVault.classify(e, seal::isTransient) != KeyFailure.LOST) lost = false
            }
        }
        return if (lost) Opened.Lost else Opened.Unavailable
    }

    /** Throws if it could not be saved; what was there before is then still there. */
    fun write(text: String) {
        val sealed = seal.seal(text.encodeToByteArray())
        val tmp = half
        try {
            FileOutputStream(tmp).use { it.write(sealed); it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** True when nothing readable is left: the files are gone, or at least the key to them is. */
    fun delete(): Boolean {
        val filesGone = attempt { listOf(half, file).onEach { it.delete() }.none { it.exists() } }
        return forgetKey() || filesGone
    }

    /** A security chip that hangs must not hold up the rest of "delete everything". The files are already gone by then. */
    private fun forgetKey(): Boolean {
        val gone = AtomicBoolean()
        Thread { if (attempt { seal.forget(); true }) gone.set(true) }.apply { isDaemon = true; start(); join(FORGET_WAIT_MS) }
        return gone.get()
    }

    private inline fun attempt(block: () -> Boolean) = try { block() } catch (_: Exception) { false }

    private companion object {
        val RETRY_DELAYS_MS = longArrayOf(100, 300, 600)
        const val FORGET_WAIT_MS = 2_000L
    }
}

/** AES-GCM with a key of its own that never leaves the Keystore. Sealed bytes are the 12-byte IV, then the ciphertext. */
internal class KeystoreSeal(private val alias: String) : Seal {

    private fun store() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    // getKey, not getEntry: getEntry first asks containsAlias, which reports a Keystore error as "no such key".
    private fun existingKey(): SecretKey? = store().getKey(alias, null) as? SecretKey

    private fun createKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
        init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
    }.generateKey()

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        if (sealed.size <= IV_LEN) throw MalformedBlobException()
        val key = existingKey() ?: throw KeyMissingException()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV_LEN))
        return cipher.doFinal(sealed, IV_LEN, sealed.size - IV_LEN)
    }

    override fun forget() = store().deleteEntry(alias)

    override fun isTransient(e: Throwable): Boolean =
        Build.VERSION.SDK_INT >= 33 && e is android.security.KeyStoreException && e.isTransientFailure

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LEN = 12
    }
}
