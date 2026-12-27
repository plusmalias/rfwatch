package com.rfwatch.app.data.crypto

import javax.crypto.AEADBadTagException

/** Key-wrapping operations; the real ones live in the Android Keystore. */
internal interface WrappingKeys {
    /** Wraps [data] with the key called [alias], creating that key if it does not exist. */
    fun wrap(alias: String, data: ByteArray): String

    /** Unwraps [blob]. Must never create or replace a key: throws [KeyMissingException] instead. */
    fun unwrap(alias: String, blob: String): ByteArray

    /** True when the platform says [e] is worth retrying later. */
    fun isTransient(e: Throwable): Boolean
}

/** Durable key/value storage for the wrapped passphrase. */
internal interface VaultPrefs {
    fun get(key: String): String?
    fun keys(): Set<String>

    /** Writes synchronously (null removes); false when the values did not reach storage. */
    fun commit(changes: Map<String, String?>): Boolean
}

internal class KeyMissingException : Exception("Wrapping key not found")
internal class MalformedBlobException(cause: Throwable? = null) : Exception("Stored passphrase is malformed", cause)

internal enum class KeyFailure { LOST, UNAVAILABLE }

internal sealed interface Unlock {
    /** [replaced] = the old passphrase could not be recovered, so any existing database file is unreadable. */
    class Ready(val passphrase: ByteArray, val replaced: Boolean) : Unlock

    /** The Keystore is not answering. Nothing stored was changed; try again on the next start. */
    object Unavailable : Unlock
}

/**
 * Decides which passphrase opens the history database. The wrapped passphrase is the only way to
 * read the user's saved history, so it is never overwritten: when it has to be replaced, the old
 * blob is archived in the same write and the new one uses a new Keystore alias, leaving the old
 * wrapping key alone too.
 */
internal class PassphraseVault(
    private val keys: WrappingKeys,
    private val prefs: VaultPrefs,
    private val newPassphrase: () -> ByteArray,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    fun unlock(databaseExists: Boolean): Unlock {
        val blob = prefs.get(PREF_WRAPPED) ?: return create(oldBlob = null, databaseExists)
        val alias = prefs.get(PREF_ALIAS) ?: DEFAULT_ALIAS
        // A restarting Keystore can answer "no such key", so only a unanimous verdict counts as lost.
        var lost = true
        for (attempt in 0..RETRY_DELAYS_MS.size) {
            if (attempt > 0) sleep(RETRY_DELAYS_MS[attempt - 1])
            try {
                val passphrase = keys.unwrap(alias, blob)
                if (prefs.get(PREF_FAILED_STARTS) != null) prefs.commit(mapOf(PREF_FAILED_STARTS to null))
                return Unlock.Ready(passphrase, replaced = false)
            } catch (e: Exception) {
                if (classify(e, keys::isTransient) != KeyFailure.LOST) lost = false
            }
        }
        if (!lost && !recordFailedStart()) return Unlock.Unavailable
        return create(blob, databaseExists)
    }

    /** Forgets archived passphrases (used when the user wipes all data). */
    fun forgetArchived() {
        val old = prefs.keys().filter { it.startsWith(ARCHIVE_PREFIX) }
        if (old.isNotEmpty()) prefs.commit(old.associateWith { null })
    }

    private fun create(oldBlob: String?, databaseExists: Boolean): Unlock {
        val stamp = now()
        val oldAlias = prefs.get(PREF_ALIAS) ?: DEFAULT_ALIAS
        val alias = if (oldBlob == null) oldAlias else "$DEFAULT_ALIAS.$stamp"
        val passphrase = newPassphrase()
        val wrapped = try {
            keys.wrap(alias, passphrase)
        } catch (e: Exception) {
            return Unlock.Unavailable
        }
        val changes = mutableMapOf<String, String?>(
            PREF_WRAPPED to wrapped, PREF_ALIAS to alias, PREF_FAILED_STARTS to null,
        )
        if (oldBlob != null) changes["$ARCHIVE_PREFIX$stamp"] = "$oldAlias $oldBlob"
        // A database encrypted with a passphrase that was never saved is lost at the next start.
        if (!prefs.commit(changes)) return Unlock.Unavailable
        return Unlock.Ready(passphrase, replaced = databaseExists)
    }

    /** Counts this start as failed; true once failures have persisted long enough to stop waiting. */
    private fun recordFailedStart(): Boolean {
        val stamp = now()
        val parts = prefs.get(PREF_FAILED_STARTS)?.split(' ')
        val count = (parts?.getOrNull(0)?.toIntOrNull() ?: 0) + 1
        val first = parts?.getOrNull(1)?.toLongOrNull() ?: stamp
        prefs.commit(mapOf(PREF_FAILED_STARTS to "$count $first"))
        return failurePersisted(count, first, stamp)
    }

    companion object {
        const val DEFAULT_ALIAS = "rfwatch_db_key"
        const val PREF_WRAPPED = "db_pass_wrapped"
        const val PREF_ALIAS = "db_pass_alias"
        const val PREF_FAILED_STARTS = "db_pass_failed_starts"
        const val ARCHIVE_PREFIX = "db_pass_archived."
        private val RETRY_DELAYS_MS = longArrayOf(100, 300, 600, 1_500, 3_000) // about 5 s; a BroadcastReceiver may be waiting
        const val GIVE_UP_STARTS = 5
        const val GIVE_UP_AFTER_MS = 24 * 60 * 60_000L

        /** LOST only on proof that this blob can never be opened; anything else may recover. */
        fun classify(e: Throwable, isTransient: (Throwable) -> Boolean): KeyFailure {
            val chain = generateSequence(e) { it.cause }.take(10).toList()
            return when {
                chain.any(isTransient) -> KeyFailure.UNAVAILABLE
                chain.any { it is KeyMissingException || it is MalformedBlobException || it is AEADBadTagException } -> KeyFailure.LOST
                else -> KeyFailure.UNAVAILABLE
            }
        }

        fun failurePersisted(failedStarts: Int, firstFailureMs: Long, nowMs: Long): Boolean =
            failedStarts >= GIVE_UP_STARTS && nowMs - firstFailureMs >= GIVE_UP_AFTER_MS
    }
}
