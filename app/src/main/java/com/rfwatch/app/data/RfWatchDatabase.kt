package com.rfwatch.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.rfwatch.app.data.crypto.KeystoreKeyManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        DeviceEntity::class,
        ObservationEntity::class,
        AlertEntity::class,
        EventEntity::class,
        GeofenceEntity::class,
        BaselineEntity::class,
        SessionEntity::class,
    ],
    version = 5,
    exportSchema = false,
)
abstract class RfWatchDatabase : RoomDatabase() {
    abstract fun deviceDao(): DeviceDao
    abstract fun observationDao(): ObservationDao
    abstract fun alertDao(): AlertDao
    abstract fun eventDao(): EventDao
    abstract fun geofenceDao(): GeofenceDao
    abstract fun baselineDao(): BaselineDao
    abstract fun sessionDao(): SessionDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE devices ADD COLUMN brand TEXT")
                db.execSQL("ALTER TABLE devices ADD COLUMN category TEXT")
                db.execSQL("ALTER TABLE devices ADD COLUMN observedLat REAL")
                db.execSQL("ALTER TABLE devices ADD COLUMN observedLon REAL")
                db.execSQL("ALTER TABLE devices ADD COLUMN observedAccuracyM REAL")
                db.execSQL("ALTER TABLE devices ADD COLUMN observedAtMs INTEGER")
            }
        }
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE devices ADD COLUMN radioDetails TEXT")
            }
        }
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE devices ADD COLUMN kind TEXT")
                db.execSQL("ALTER TABLE devices ADD COLUMN model TEXT")
                db.execSQL("ALTER TABLE devices ADD COLUMN seenCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE devices ADD COLUMN rssiMin INTEGER")
                db.execSQL("ALTER TABLE devices ADD COLUMN rssiMax INTEGER")
                db.execSQL("ALTER TABLE devices ADD COLUMN wifiSecurity TEXT")
                db.execSQL("ALTER TABLE devices ADD COLUMN wifiBand TEXT")
            }
        }
        /** v5: user-given device names (inside the encrypted DB, wiped with all data). */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE devices ADD COLUMN nickname TEXT")
            }
        }
        private const val DB_NAME = "rfwatch.db"

        @Volatile private var nativeLoaded = false

        /** sqlcipher-android does not load its JNI library itself; it must happen before first open. */
        private fun loadSqlCipher() {
            if (nativeLoaded) return
            synchronized(this) {
                if (!nativeLoaded) {
                    System.loadLibrary("sqlcipher")
                    nativeLoaded = true
                }
            }
        }

        /**
         * Opens the encrypted database. The passphrase comes from the Android Keystore via
         * [KeystoreKeyManager]; SQLCipher (net.zetetic:sqlcipher-android) encrypts the whole file
         * at rest.
         *
         * Compatibility with databases created by the legacy net.zetetic:android-database-sqlcipher
         * 4.5.x `SupportFactory(byte[])`: both libraries hand the byte array unchanged to
         * `sqlite3_key(db, bytes, len)`, i.e. the 32 random bytes are a *passphrase* run through
         * SQLCipher 4's default PBKDF2-HMAC-SHA512 KDF (not an `x'…'` raw key), and both use the
         * SQLCipher 4 default page size / KDF iterations / HMAC settings, so existing files open
         * unchanged and no `cipher_compatibility` or `PRAGMA key` hook is needed.
         *
         * Unlike the old factory we must NOT zero the passphrase after opening: the new
         * [SupportOpenHelperFactory] keeps the array and re-keys every pooled connection (WAL
         * readers) with it, so clearing it would break later connections.
         */
        fun create(context: Context): RfWatchDatabase {
            loadSqlCipher()
            val passphrase = KeystoreKeyManager(context).obtainPassphrase()
            if (passphrase.freshlyCreated) {
                // Any existing file was encrypted under a passphrase that no longer exists (first
                // run, or Keystore key lost); it can never be opened, so remove it instead of
                // crashing on "file is not a database" at every launch.
                context.deleteDatabase(DB_NAME)
            }
            val factory = SupportOpenHelperFactory(passphrase.bytes)
            return Room.databaseBuilder(context, RfWatchDatabase::class.java, DB_NAME)
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .fallbackToDestructiveMigration()
                .build()
        }
    }
}
