package com.rfwatch.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.rfwatch.app.data.crypto.KeystoreKeyManager
import com.rfwatch.app.data.crypto.Unlock
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Opens the encrypted history, fetching the passphrase on first use (off the main thread).
 *
 * SQLCipher reports a wrong key as [SQLiteNotADatabaseException] and leaves the file alone, so
 * without help every start would fail the same way. Instead:
 *  - key permanently lost, or the file unreadable with the current key: the file is set aside
 *    ([HistoryFiles]) and a new history starts;
 *  - Keystore not answering: this run uses an in-memory database so scanning and alerts still work,
 *    and the saved history is untouched for the next start.
 * Either way the event log says so.
 */
internal class HistoryOpenHelper(
    private val config: SupportSQLiteOpenHelper.Configuration,
) : SupportSQLiteOpenHelper {

    private val dbFile: File = config.context.getDatabasePath(config.name)
    private var writeAheadLogging = false
    @Volatile private var delegate: SupportSQLiteOpenHelper? = null

    override val databaseName: String? get() = config.name
    override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase
    override val writableDatabase: SupportSQLiteDatabase
        get() = delegate?.writableDatabase ?: openFirst()

    override fun setWriteAheadLoggingEnabled(enabled: Boolean) = synchronized(this) {
        writeAheadLogging = enabled
        if (!temporary.value) delegate?.setWriteAheadLoggingEnabled(enabled)
    }

    override fun close() = synchronized(this) { delegate?.close() ?: Unit }

    @Synchronized
    private fun openFirst(): SupportSQLiteDatabase {
        delegate?.let { return it.writableDatabase }
        if (!HistoryFiles.undoHalfMove(dbFile)) return openTemporary()
        val unlocked = KeystoreKeyManager(config.context).unlock(dbFile.exists())
        if (unlocked !is Unlock.Ready) return openTemporary()
        if (unlocked.replaced) return openAfterSettingAside(unlocked.passphrase)
        // One retry before moving anything, in case the first read failed for a passing reason.
        repeat(2) {
            try {
                return openEncrypted(unlocked.passphrase)
            } catch (e: SQLiteNotADatabaseException) {
                Log.w(TAG, "Saved history does not open with the current key")
            } catch (e: SQLiteDatabaseCorruptException) {
                Log.w(TAG, "Saved history is damaged")
            }
        }
        return openAfterSettingAside(unlocked.passphrase)
    }

    private fun openAfterSettingAside(passphrase: ByteArray): SupportSQLiteDatabase {
        val stamp = HistoryFiles.freeStamp(dbFile, System.currentTimeMillis())
        // Saved before the move, so the user is still told if the new database cannot be created this time.
        if (!noticeDue()) prefs.edit().putLong(NOTICE_DUE, stamp).commit()
        if (!HistoryFiles.setAside(dbFile, stamp)) return openTemporary()
        return openEncrypted(passphrase)
    }

    private val prefs by lazy { config.context.getSharedPreferences("rfwatch_history", Context.MODE_PRIVATE) }

    /** The stamp counts only if its file is there: the move may have failed, or been wiped since. */
    private fun noticeDue(): Boolean = prefs.contains(NOTICE_DUE) && HistoryFiles.wasSetAside(dbFile, prefs.getLong(NOTICE_DUE, 0L))

    private fun noteSetAside(db: SupportSQLiteDatabase) {
        if (!prefs.contains(NOTICE_DUE)) return
        val told = !noticeDue() || db.note(
            "HISTORY_SET_ASIDE",
            "Earlier history could not be opened, so a new one was started. " +
                "The old encrypted file is still on this phone. Check your home, mine and trusted marks.",
        )
        if (told) prefs.edit().remove(NOTICE_DUE).apply()
    }

    private fun openEncrypted(passphrase: ByteArray): SupportSQLiteDatabase {
        System.loadLibrary("sqlcipher")
        val helper = SupportOpenHelperFactory(passphrase, null, writeAheadLogging).create(config)
        val db = try {
            helper.setWriteAheadLoggingEnabled(writeAheadLogging)
            helper.writableDatabase
        } catch (e: Throwable) {
            runCatching { helper.close() }
            throw e
        }
        noteSetAside(db)
        delegate = helper
        return db
    }

    private fun openTemporary(): SupportSQLiteDatabase {
        Log.w(TAG, "Saved history is locked; using a temporary database for this run")
        temporary.value = true
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(config.context).name(null).callback(config.callback).build(),
        )
        val db = helper.writableDatabase
        db.note(
            "HISTORY_LOCKED",
            "This phone's secure key storage did not answer, so saved history, your home and your mine / trusted marks are not shown. They have not been deleted. " +
                "Anything recorded now is lost when the app closes, so export what you need. Restart the phone to try again.",
        )
        delegate = helper
        return db
    }

    private fun SupportSQLiteDatabase.note(kind: String, detail: String): Boolean = runCatching {
        execSQL("INSERT INTO events (kind, timestampMs, detail) VALUES (?, ?, ?)", arrayOf<Any>(kind, System.currentTimeMillis(), detail))
    }.isSuccess

    companion object {
        private const val TAG = "RFWatchDb"
        private const val NOTICE_DUE = "set_aside_notice_due"

        /** True while this process runs on the in-memory database, so the file on disk is not open. */
        private val temporary = MutableStateFlow(false)
        val locked: StateFlow<Boolean> = temporary.asStateFlow()

        /** Removes history the open database does not contain: set-aside files and, if locked, the main file. */
        fun deleteUnopened(context: Context, name: String) {
            HistoryFiles.deleteUnopened(context.getDatabasePath(name), mainIsOpen = !temporary.value)
            KeystoreKeyManager(context).forgetArchived()
        }
    }
}
