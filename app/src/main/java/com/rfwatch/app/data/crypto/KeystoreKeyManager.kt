package com.rfwatch.app.data.crypto

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Supplies the SQLCipher database passphrase, protected by the Android Keystore.
 *
 * A 32-byte random passphrase is generated once and stored only in encrypted form: it is
 * wrapped with an AES-GCM key that lives inside the Keystore (hardware-backed where the
 * device supports it) and never leaves it. The wrapped blob sits in SharedPreferences; the
 * raw passphrase exists only transiently in memory when the database is opened. What happens
 * when the Keystore fails is decided by [PassphraseVault].
 */
internal class KeystoreKeyManager(context: Context) {

    private val prefs = context.getSharedPreferences("rfwatch_secure", Context.MODE_PRIVATE)

    private val vault = PassphraseVault(
        keys = AndroidWrappingKeys,
        prefs = object : VaultPrefs {
            override fun get(key: String): String? = prefs.getString(key, null)
            override fun keys(): Set<String> = prefs.all.keys.toSet()

            @SuppressLint("ApplySharedPref") // must be on disk before a database depends on it
            override fun commit(changes: Map<String, String?>): Boolean =
                prefs.edit().apply { changes.forEach { (k, v) -> putString(k, v) } }.commit()
        },
        newPassphrase = { ByteArray(32).also { SecureRandom().nextBytes(it) } },
    )

    fun unlock(databaseExists: Boolean): Unlock = vault.unlock(databaseExists)

    fun forgetArchived() = vault.forgetArchived()

    private object AndroidWrappingKeys : WrappingKeys {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LEN = 12

        // getKey, not getEntry: getEntry first asks containsAlias, which reports a Keystore error as "no such key".
        private fun existingKey(alias: String): SecretKey? =
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.getKey(alias, null) as? SecretKey

        private fun createKey(alias: String): SecretKey {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            gen.init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return gen.generateKey()
        }

        override fun wrap(alias: String, data: ByteArray): String {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, existingKey(alias) ?: createKey(alias))
            return Base64.encodeToString(cipher.iv + cipher.doFinal(data), Base64.NO_WRAP)
        }

        override fun unwrap(alias: String, blob: String): ByteArray {
            val bytes = try {
                Base64.decode(blob, Base64.NO_WRAP)
            } catch (e: IllegalArgumentException) {
                throw MalformedBlobException(e)
            }
            if (bytes.size <= GCM_IV_LEN) throw MalformedBlobException()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val key = existingKey(alias) ?: throw KeyMissingException()
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, GCM_IV_LEN))
            return cipher.doFinal(bytes, GCM_IV_LEN, bytes.size - GCM_IV_LEN)
        }

        override fun isTransient(e: Throwable): Boolean =
            Build.VERSION.SDK_INT >= 33 && e is android.security.KeyStoreException && e.isTransientFailure
    }
}
