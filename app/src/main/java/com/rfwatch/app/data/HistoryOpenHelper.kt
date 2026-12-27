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
        if (!temporary) delegate?.setWriteAheadLoggingEnabled(enabled)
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
        if (!HistoryFiles.setAside(dbFile, HistoryFiles.freeStamp(dbFile, System.currentTimeMillis()))) return openTemporary()
        return openEncrypted(passphrase).also {
            it.note(
                "HISTORY_SET_ASIDE",
                "Earlier history could not be opened, so a new one was started. " +
                    "The old encrypted file is still on this phone. Check your home, mine and trusted marks.",
            )
        }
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
        delegate = helper
        return db
    }

    private fun openTemporary(): SupportSQLiteDatabase {
        Log.w(TAG, "Saved history is locked; using a temporary database for this run")
        temporary = true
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

    private fun SupportSQLiteDatabase.note(kind: String, detail: String) {
        runCatching {
            execSQL("INSERT INTO events (kind, timestampMs, detail) VALUES (?, ?, ?)", arrayOf<Any>(kind, System.currentTimeMillis(), detail))
        }
    }

    companion object {
        private const val TAG = "RFWatchDb"

        /** True while this process runs on the in-memory database, so the file on disk is not open. */
        @Volatile private var temporary = false

        /** Removes history the open database does not contain: set-aside files and, if locked, the main file. */
        fun deleteUnopened(context: Context, name: String) {
            HistoryFiles.deleteUnopened(context.getDatabasePath(name), mainIsOpen = !temporary)
            KeystoreKeyManager(context).forgetArchived()
        }
    }
}
