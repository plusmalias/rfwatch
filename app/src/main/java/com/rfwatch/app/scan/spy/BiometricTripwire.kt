package com.rfwatch.app.scan.spy

import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.biometric.BiometricManager
import com.rfwatch.core.cs.spy.BiometricBefore
import com.rfwatch.core.cs.spy.BiometricState
import com.rfwatch.core.cs.spy.HealthMemory
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.TripwireKey
import com.rfwatch.core.cs.spy.WhyNot
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Notices a fingerprint or face being added. Android destroys a key bound to them when a new one is enrolled, so we make
 * one and see later if it still works. The key guards nothing, and using it this far never asks for a fingerprint.
 *
 * A second, plain key is made beside it. Some updates and repairs empty the phone's key store, and then both are gone.
 * Taking the screen lock off, which also removes every fingerprint, only destroys the first.
 */
internal class BiometricTripwire(private val biometrics: BiometricManager, private val prefs: SharedPreferences) {

    /** [save] keeps notes in [prefs], unless the owner has everything deleted while this runs. */
    fun check(nowMs: Long, save: (SharedPreferences.Editor.() -> Unit) -> Unit): Reading<BiometricState> = synchronized(LOCK) {
        val enrolled = when (biometrics.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> false
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE)
            else -> return Reading.NotRead(WhyNot.FAILED, "biometric status")
        }
        val before = prefs.getString(BEFORE, null)?.let { s -> BiometricBefore.entries.firstOrNull { it.name == s } }
        val key = if (before == BiometricBefore.KEY_MADE) probe() else TripwireKey.MISSING
        val result = HealthMemory.biometrics(before, enrolled, key)

        // The date goes down first, so the change is reported whatever happens to the new key.
        if (result == Reading.Read(BiometricState.CHANGED)) save { putLong(CHANGED_AT, nowMs) }
        val ready = read {
            when {
                key == TripwireKey.WORKS -> if (plainKeyIsGone()) makePlainKey()
                enrolled -> { makeKey(); makePlainKey() }
                else -> deleteKeys()
            }
        }
        if (ready is Reading.Read) {
            if (key != TripwireKey.WORKS) save { putString(BEFORE, (if (enrolled) BiometricBefore.KEY_MADE else BiometricBefore.NONE_SET_UP).name) }
        }
        // Comparing with a destroyed key again would report this change for ever. A lost one may only be out of reach for now.
        else if (key == TripwireKey.DESTROYED || key == TripwireKey.MISSING) save { remove(BEFORE) }
        val changedAt = prefs.getLong(CHANGED_AT, -1).takeIf { it >= 0 }
        when {
            HealthMemory.stillShown(changedAt, nowMs) -> Reading.Read(BiometricState.CHANGED)
            ready is Reading.NotRead && key != TripwireKey.WORKS -> ready
            else -> result
        }
    }

    /** Takes no lock, because a hanging security chip can hold it and this is called from a button. */
    fun thatWasMe() = prefs.edit().remove(CHANGED_AT).apply()

    fun deleteKeys(): Unit = synchronized(LOCK) { keyStore().run { deleteEntry(PLAIN_ALIAS); deleteEntry(ALIAS) } }

    private fun probe(): TripwireKey {
        val state = try {
            val key = keyStore().getKey(ALIAS, null) as? SecretKey
            if (key != null) {
                Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE, key)
                return TripwireKey.WORKS
            }
            TripwireKey.MISSING
        } catch (e: UserNotAuthenticatedException) {
            return TripwireKey.WORKS // asks for a finger, so the key is still good
        } catch (e: Exception) {
            // Some versions wrap it in an "unrecoverable key" error.
            if (generateSequence<Throwable>(e) { it.cause }.take(8).any { it is KeyPermanentlyInvalidatedException }) TripwireKey.DESTROYED
            // Without it, the stored key itself is broken for good. Anything else is a passing fault, so keep the key.
            else if (e is UnrecoverableKeyException) return TripwireKey.LOST
            else throw e
        }
        return if (plainKeyIsGone()) TripwireKey.LOST else state
    }

    private fun plainKeyIsGone(): Boolean = try {
        keyStore().getKey(PLAIN_ALIAS, null) == null
    } catch (_: UnrecoverableKeyException) {
        true
    }

    private fun makePlainKey() {
        val spec = KeyGenParameterSpec.Builder(PLAIN_ALIAS, KeyProperties.PURPOSE_ENCRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec.build()) }.generateKey()
    }

    private fun makeKey() {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        // Biometrics only: a key that a PIN can also unlock outlives a new fingerprint.
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec.build()) }.generateKey()
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "rfwatch_health_tripwire"
        const val PLAIN_ALIAS = "rfwatch_health_plain"
        const val BEFORE = "biometric_before"
        const val CHANGED_AT = "biometric_changed_at"
        val LOCK = Any()
    }
}
