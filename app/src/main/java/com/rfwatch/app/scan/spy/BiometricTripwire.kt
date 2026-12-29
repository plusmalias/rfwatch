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
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Notices a fingerprint or face being added. Android destroys a key bound to them when a new one is enrolled, so we make
 * one and see later if it still works. The key guards nothing, and using it this far never asks for a fingerprint.
 */
internal class BiometricTripwire(private val biometrics: BiometricManager, private val prefs: SharedPreferences) {

    fun check(nowMs: Long): Reading<BiometricState> = synchronized(LOCK) {
        val enrolled = when (biometrics.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> false
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE)
            else -> return Reading.NotRead(WhyNot.FAILED, "biometric status")
        }
        val before = prefs.getString(BEFORE, null)?.let { s -> BiometricBefore.entries.firstOrNull { it.name == s } }
        val key = if (before == BiometricBefore.KEY_MADE) probe() else TripwireKey.MISSING
        val result = HealthMemory.biometrics(before, enrolled, key)

        // The date goes down first: if making the new key fails, the change is still reported next time.
        if (result == Reading.Read(BiometricState.CHANGED)) prefs.edit().putLong(CHANGED_AT, nowMs).commit()
        if (key != TripwireKey.WORKS) {
            if (enrolled) makeKey() else keyStore().deleteEntry(ALIAS)
            prefs.edit().putString(BEFORE, (if (enrolled) BiometricBefore.KEY_MADE else BiometricBefore.NONE_SET_UP).name).commit()
        }
        val changedAt = prefs.getLong(CHANGED_AT, -1).takeIf { it >= 0 }
        if (HealthMemory.stillShown(changedAt, nowMs)) Reading.Read(BiometricState.CHANGED) else result
    }

    fun thatWasMe() = synchronized(LOCK) { prefs.edit().remove(CHANGED_AT).apply() }

    fun forget() = synchronized(LOCK) {
        read { keyStore().deleteEntry(ALIAS) }
        prefs.edit().remove(BEFORE).remove(CHANGED_AT).apply()
    }

    private fun probe(): TripwireKey {
        try {
            val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: return TripwireKey.MISSING
            Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE, key)
            return TripwireKey.WORKS
        } catch (e: UserNotAuthenticatedException) {
            return TripwireKey.WORKS // asks for a finger, so the key is still good
        } catch (e: Exception) {
            // Some versions wrap it in an "unrecoverable key" error. Anything else is a fault, not a new finger.
            if (generateSequence<Throwable>(e) { it.cause }.take(8).any { it is KeyPermanentlyInvalidatedException }) return TripwireKey.DESTROYED
            throw e
        }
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
        const val BEFORE = "biometric_before"
        const val CHANGED_AT = "biometric_changed_at"
        val LOCK = Any()
    }
}
