package com.rfwatch.app.data.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Supplies the SQLCipher database passphrase, protected by the Android Keystore.
 *
 * A 32-byte random passphrase is generated once and stored only in encrypted form: it is
 * wrapped with an AES-256-GCM key that lives inside the Keystore (StrongBox where available,
 * otherwise TEE / software) and never leaves it. The wrapped blob (`IV ‖ ciphertext ‖ tag`,
 * Base64) sits in SharedPreferences, which are excluded from backup and device transfer; the raw
 * passphrase exists only in memory while the database is open.
 *
 * The wrapping key deliberately does NOT use `setUserAuthenticationRequired`: the monitor service
 * writes to the database in the background while the phone is locked, so the key must be usable
 * without the user present. App-level access control is the separate PIN / device-credential lock.
 *
 * Failure handling matters here because getting it wrong destroys evidence:
 *  - If the wrapped passphrase is *provably* unrecoverable (Keystore key gone, GCM tag mismatch,
 *    corrupt blob), the old database cannot be decrypted by anyone, so a new passphrase is created
 *    and [DbPassphrase.freshlyCreated] tells the caller to delete the unreadable database file.
 *  - Any other Keystore error (busy / transient provider errors seen on some OEM builds) is
 *    retried and then rethrown. We never silently replace the passphrase on a transient error,
 *    because that would permanently orphan a perfectly good database.
 */
class KeystoreKeyManager(context: Context) {

    /** [bytes] is the SQLCipher passphrase; [freshlyCreated] = no previous passphrase is usable. */
    class DbPassphrase(val bytes: ByteArray, val freshlyCreated: Boolean)

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun obtainPassphrase(): DbPassphrase {
        val stored = prefs.getString(PREF_WRAPPED, null) ?: return DbPassphrase(regenerate(), freshlyCreated = true)
        var lastError: Exception? = null
        repeat(MAX_ATTEMPTS) { attempt ->
            try {
                return DbPassphrase(unwrap(stored), freshlyCreated = false)
            } catch (e: UnrecoverablePassphraseException) {
                Log.w(TAG, "Database passphrase is unrecoverable; creating a new one", e)
                return DbPassphrase(regenerate(), freshlyCreated = true)
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Keystore unwrap failed (attempt ${attempt + 1}/$MAX_ATTEMPTS)", e)
                Thread.sleep(RETRY_DELAY_MS * (attempt + 1))
            }
        }
        throw IllegalStateException("Android Keystore unavailable; refusing to replace the database key", lastError)
    }

    private fun regenerate(): ByteArray {
        val passphrase = ByteArray(PASSPHRASE_LEN).also { SecureRandom().nextBytes(it) }
        // commit(), not apply(): the database is created with this passphrase immediately after,
        // so the wrapped copy must be on disk first or a crash would orphan the new database.
        check(prefs.edit().putString(PREF_WRAPPED, wrap(passphrase)).commit()) { "Could not persist wrapped database key" }
        return passphrase
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /** Existing wrapping key, or null if the alias is absent. */
    private fun existingKey(ks: KeyStore): SecretKey? = try {
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    } catch (e: UnrecoverableKeyException) {
        throw UnrecoverablePassphraseException("Keystore key unrecoverable", e)
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = keyStore()
        existingKey(ks)?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateKey(strongBox = true)
            } catch (e: StrongBoxUnavailableException) {
                // No StrongBox on this device; fall through to TEE.
            } catch (e: ProviderException) {
                // Some StrongBox implementations fail AES-256 generation; fall back to TEE.
                Log.w(TAG, "StrongBox key generation failed; using TEE", e)
                runCatching { ks.deleteEntry(KEY_ALIAS) }
            }
        }
        return generateKey(strongBox = false)
    }

    private fun generateKey(strongBox: Boolean): SecretKey {
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // Keystore picks a fresh random IV for every encryption (default, stated explicitly).
            .setRandomizedEncryptionRequired(true)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) builder.setIsStrongBoxBacked(true)
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(builder.build())
        return gen.generateKey()
    }

    private fun wrap(data: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        check(iv != null && iv.size == GCM_IV_LEN) { "Unexpected GCM IV length" }
        val ct = cipher.doFinal(data)
        val out = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(ct, 0, out, iv.size, ct.size)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun unwrap(blob: String): ByteArray {
        val bytes = try {
            Base64.decode(blob, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw UnrecoverablePassphraseException("Wrapped key is not valid Base64", e)
        }
        if (bytes.size != GCM_IV_LEN + PASSPHRASE_LEN + GCM_TAG_BITS / 8) {
            throw UnrecoverablePassphraseException("Wrapped key has wrong length ${bytes.size}")
        }
        val key = existingKey(keyStore())
            ?: throw UnrecoverablePassphraseException("Keystore key missing (cleared or restored to a new device)")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, bytes, 0, GCM_IV_LEN))
        return try {
            cipher.doFinal(bytes, GCM_IV_LEN, bytes.size - GCM_IV_LEN)
        } catch (e: AEADBadTagException) {
            throw UnrecoverablePassphraseException("Wrapped key failed authentication", e)
        }
    }

    private class UnrecoverablePassphraseException(msg: String, cause: Throwable? = null) : Exception(msg, cause)

    companion object {
        private const val TAG = "KeystoreKeyManager"
        private const val PREFS = "rfwatch_secure"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "rfwatch_db_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LEN = 12
        private const val GCM_TAG_BITS = 128
        private const val PASSPHRASE_LEN = 32
        private const val PREF_WRAPPED = "db_pass_wrapped"
        private const val MAX_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 150L
    }
}
