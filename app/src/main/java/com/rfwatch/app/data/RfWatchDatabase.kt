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
    exportSchema = true,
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

        /** Every schema step, oldest first. Bumping [Database.version] requires adding one here. */
        internal val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

        /**
         * Opens the encrypted database. The passphrase comes from the Android Keystore via
         * [KeystoreKeyManager]; SQLCipher's [SupportOpenHelperFactory] encrypts the whole file at rest.
         *
         * There is deliberately no destructive fallback: a missing migration must fail to open and
         * leave the file untouched, never erase the user's saved history.
         */
        fun create(context: Context): RfWatchDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = KeystoreKeyManager(context).getOrCreatePassphrase()
            val factory = SupportOpenHelperFactory(passphrase, null, /* clearPassphrase = */ true)
            return Room.databaseBuilder(context, RfWatchDatabase::class.java, "rfwatch.db")
                .openHelperFactory(factory)
                .addMigrations(*ALL_MIGRATIONS)
                .build()
        }
    }
}
