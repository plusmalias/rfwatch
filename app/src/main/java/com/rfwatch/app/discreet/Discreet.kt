package com.rfwatch.app.discreet

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Discreet mode for people whose phone may be checked by the person they're worried about:
 * a disguised launcher entry ("Calculator"), a PIN entered through a working calculator, neutral
 * notification text, no spoken alerts, screenshots / Recents previews blocked, shake-to-hide.
 */
object Discreet {
    private const val PREFS = "rfwatch_settings"
    const val PREF_DISGUISE = "discreet_disguise"
    const val PREF_NEUTRAL_NOTIFICATIONS = "discreet_notifications"
    const val PREF_SHAKE_HIDE = "discreet_shake_hide"
    private const val PREF_PIN_HASH = "discreet_pin_hash"
    /** Legacy (v1) salt; only present until a v1 hash has been migrated to PBKDF2. */
    private const val PREF_PIN_SALT = "discreet_pin_salt"
    private const val PREF_PIN_FAILS = "discreet_pin_fails"
    private const val PREF_PIN_LOCK_UNTIL_WALL = "discreet_pin_lock_until_wall"
    private const val PREF_PIN_LOCK_UNTIL_ELAPSED = "discreet_pin_lock_until_elapsed"
    private const val PREF_PIN_LOCK_BOOT = "discreet_pin_lock_boot_count"
    const val PREF_APP_LOCK = "app_lock"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isDisguised(c: Context) = prefs(c).getBoolean(PREF_DISGUISE, false)
    fun neutralNotifications(c: Context) = prefs(c).getBoolean(PREF_NEUTRAL_NOTIFICATIONS, false) || isDisguised(c)
    fun shakeToHide(c: Context) = prefs(c).getBoolean(PREF_SHAKE_HIDE, false)
    fun hasPin(c: Context) = prefs(c).contains(PREF_PIN_HASH)
    fun biometricLock(c: Context) = prefs(c).getBoolean(PREF_APP_LOCK, false)
    /** Any *usable* lock configured → the app starts locked and relocks when backgrounded. */
    fun lockEnabled(c: Context) = hasPin(c) || (biometricLock(c) && canUseDeviceCredential(c))

    /** True when the phone has a screen lock (PIN / pattern / password) or biometric we can prompt for. */
    fun canUseDeviceCredential(c: Context): Boolean = androidx.biometric.BiometricManager.from(c).canAuthenticate(
        androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL,
    ) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS

    /**
     * Whether this build offers the launcher disguise at all. Controlled by the
     * `disguise_launcher_available` bool resource (res/values/discreet_config.xml) so a Play build
     * can drop the disguise without code changes if review objects; see docs/play/policy-declarations.md.
     */
    fun disguiseAvailable(c: Context): Boolean = c.resources.getBoolean(com.rfwatch.app.R.bool.disguise_launcher_available)

    /**
     * Swap the launcher alias. Opt-in only: called from Settings when the user turns it on.
     * The new alias is enabled before the old one is disabled so there is never a moment with no
     * launcher entry. The launcher may take a few seconds to refresh its icon. Requests to turn the
     * disguise ON are ignored when [disguiseAvailable] is false; turning it off always works.
     */
    fun setDisguised(c: Context, on: Boolean) {
        val enable = on && disguiseAvailable(c)
        val pm = c.packageManager
        fun set(alias: String, enabled: Boolean) = pm.setComponentEnabledSetting(
            ComponentName(c.packageName, "com.rfwatch.app.$alias"),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        if (enable) {
            set(ALIAS_DISGUISED, true)
            set(ALIAS_DEFAULT, false)
        } else {
            set(ALIAS_DEFAULT, true)
            set(ALIAS_DISGUISED, false)
        }
        prefs(c).edit().putBoolean(PREF_DISGUISE, enable).apply()
    }

    /**
     * Re-assert the alias state from prefs (e.g. after an update that set disguise_launcher_available
     * to false, or a restore). Cheap; safe to call on every app start.
     */
    fun syncLauncherAlias(c: Context) {
        val want = prefs(c).getBoolean(PREF_DISGUISE, false)
        if (want && !disguiseAvailable(c)) setDisguised(c, false)
    }

    private const val ALIAS_DEFAULT = "LauncherDefault"
    private const val ALIAS_DISGUISED = "LauncherCalculator"

    // ---- PIN -------------------------------------------------------------------------------
    //
    // Stored as "pbkdf2-sha256$<iterations>$<salt hex>$<derived key hex>" under PREF_PIN_HASH.
    // Legacy v1 entries (64 hex chars of SHA-256 iterated 10k times over salt+pin, salt in
    // PREF_PIN_SALT) are verified once more and transparently upgraded on the next successful
    // unlock. A 4–12 digit PIN space is small, so the KDF only slows offline guessing of longer
    // PINs; the main online defence is the persisted attempt limit below.

    const val PIN_MIN_LEN = 4
    const val PIN_MAX_LEN = 12
    private const val PBKDF2_ALG = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_PREFIX = "pbkdf2-sha256"
    internal const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256
    private const val SALT_LEN = 16

    /** Failed attempts allowed before lockouts start; then 30 s, 60 s, 120 s … capped at 15 min. */
    private const val FREE_ATTEMPTS = 5
    private const val BASE_LOCKOUT_MS = 30_000L
    private const val MAX_LOCKOUT_MS = 15 * 60_000L
    private const val SEP = '$'

    /** True if [pin] has a shape the app accepts as a PIN (the calculator lets anything through). */
    fun isValidPinFormat(pin: String) = pin.length in PIN_MIN_LEN..PIN_MAX_LEN && pin.all { it in '0'..'9' }

    /** Sets (or, for null/blank, removes) the PIN. Returns false if [pin] isn't 4–12 digits. */
    fun setPin(c: Context, pin: String?): Boolean {
        val e = prefs(c).edit()
        if (pin.isNullOrBlank()) {
            e.remove(PREF_PIN_HASH).remove(PREF_PIN_SALT)
        } else {
            if (!isValidPinFormat(pin)) return false
            e.putString(PREF_PIN_HASH, pbkdf2Record(pin)).remove(PREF_PIN_SALT)
        }
        clearFailures(e)
        return e.commit()
    }

    /**
     * Milliseconds until another PIN attempt will be checked, or 0. While locked out, [verifyPin]
     * returns false without checking, so the calculator keeps behaving like a calculator.
     */
    fun pinLockoutRemainingMs(c: Context): Long {
        val p = prefs(c)
        val untilWall = p.getLong(PREF_PIN_LOCK_UNTIL_WALL, 0L)
        if (untilWall == 0L) return 0L
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = bootCount(c)
        val sameBoot = boot >= 0 && p.getInt(PREF_PIN_LOCK_BOOT, -1) == boot
        val remaining = if (sameBoot) {
            // Monotonic clock: changing the wall clock doesn't skip the lockout.
            p.getLong(PREF_PIN_LOCK_UNTIL_ELAPSED, 0L) - nowElapsed
        } else {
            // Rebooted since the lockout: fall back to wall time, but never accept a remaining
            // time longer than the lockout itself (clock wound backwards).
            val failsBeyondFree = (p.getInt(PREF_PIN_FAILS, 0) - FREE_ATTEMPTS).coerceAtLeast(1)
            (untilWall - nowWall).coerceAtMost(lockoutMs(failsBeyondFree))
        }
        return remaining.coerceAtLeast(0L)
    }

    /**
     * Checks [pin]. Only well-formed PINs (4–12 digits) count as attempts, so everyday calculator
     * use like "12=" never burns attempts. Constant-time comparison; failures persist across
     * restarts with exponential backoff.
     */
    fun verifyPin(c: Context, pin: String): Boolean {
        val p = prefs(c)
        val stored = p.getString(PREF_PIN_HASH, null) ?: return false
        if (!isValidPinFormat(pin)) return false
        if (pinLockoutRemainingMs(c) > 0L) return false

        val ok = if (stored.startsWith(PBKDF2_PREFIX + SEP)) {
            verifyPbkdf2(stored, pin)
        } else {
            val salt = p.getString(PREF_PIN_SALT, null)
            salt != null && MessageDigest.isEqual(legacyHash(salt, pin).toByteArray(), stored.toByteArray())
        }

        val e = p.edit()
        if (ok) {
            val needsUpgrade = !stored.startsWith(PBKDF2_PREFIX + SEP) ||
                stored.split(SEP).getOrNull(1)?.toIntOrNull() != PBKDF2_ITERATIONS
            if (needsUpgrade) e.putString(PREF_PIN_HASH, pbkdf2Record(pin)).remove(PREF_PIN_SALT)
            clearFailures(e)
            e.apply()
        } else {
            val fails = p.getInt(PREF_PIN_FAILS, 0) + 1
            e.putInt(PREF_PIN_FAILS, fails)
            if (fails >= FREE_ATTEMPTS) {
                val ms = lockoutMs(fails - FREE_ATTEMPTS + 1)
                e.putLong(PREF_PIN_LOCK_UNTIL_WALL, System.currentTimeMillis() + ms)
                    .putLong(PREF_PIN_LOCK_UNTIL_ELAPSED, SystemClock.elapsedRealtime() + ms)
                    .putInt(PREF_PIN_LOCK_BOOT, bootCount(c))
            }
            // Synchronous so killing the app right after a wrong guess doesn't undo the count.
            e.commit()
        }
        return ok
    }

    /** Settings.Global.BOOT_COUNT (API 24+), or -1 if unavailable. */
    private fun bootCount(c: Context): Int =
        runCatching { android.provider.Settings.Global.getInt(c.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)

    /** Lockout for the n-th (1-based) attempt beyond the free ones. */
    private fun lockoutMs(n: Int): Long {
        val shift = (n - 1).coerceIn(0, 20)
        return (BASE_LOCKOUT_MS shl shift).coerceAtMost(MAX_LOCKOUT_MS)
    }

    private fun clearFailures(e: android.content.SharedPreferences.Editor) {
        e.remove(PREF_PIN_FAILS).remove(PREF_PIN_LOCK_UNTIL_WALL)
            .remove(PREF_PIN_LOCK_UNTIL_ELAPSED).remove(PREF_PIN_LOCK_BOOT)
    }

    private fun pbkdf2Record(pin: String): String {
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val dk = pbkdf2(pin, salt, PBKDF2_ITERATIONS)
        return listOf(PBKDF2_PREFIX, PBKDF2_ITERATIONS.toString(), salt.toHex(), dk.toHex()).joinToString(SEP.toString())
    }

    private fun verifyPbkdf2(record: String, pin: String): Boolean {
        val parts = record.split(SEP)
        if (parts.size != 4) return false
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..10_000_000 } ?: return false
        val salt = parts[2].hexToBytesOrNull() ?: return false
        val expected = parts[3].hexToBytesOrNull() ?: return false
        return MessageDigest.isEqual(pbkdf2(pin, salt, iterations), expected)
    }

    private fun pbkdf2(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, PBKDF2_KEY_BITS)
        try {
            return SecretKeyFactory.getInstance(PBKDF2_ALG).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    /** v1 scheme, kept only to verify and migrate existing PINs. */
    private fun legacyHash(salt: String, pin: String): String {
        var d = (salt + pin).toByteArray()
        val md = MessageDigest.getInstance("SHA-256")
        repeat(10_000) { d = md.digest(d) }
        return d.toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytesOrNull(): ByteArray? {
        if (length % 2 != 0) return null
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = Character.digit(this[2 * i], 16)
            val lo = Character.digit(this[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
