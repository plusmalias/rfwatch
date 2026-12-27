package com.rfwatch.app.data

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the user's saved history: every schema version must be reachable without losing rows. */
class MigrationsTest {

    private data class Column(val type: String, val notNull: Boolean, val default: String?)

    private val latest: JsonObject = File("schemas/com.rfwatch.app.data.RfWatchDatabase")
        .listFiles { f -> f.extension == "json" }.orEmpty()
        .maxByOrNull { it.nameWithoutExtension.toInt() }
        ?.let { Json.parseToJsonElement(it.readText()).jsonObject.getValue("database").jsonObject }
        ?: error("No exported Room schema found")

    @Test fun everyVersionHasAnUpgradeStepToTheNext() {
        val version = latest.getValue("version").jsonPrimitive.content.toInt()
        assertEquals(
            "Schema version changed without a Migration in ALL_MIGRATIONS",
            (1 until version).map { it to it + 1 },
            RfWatchDatabase.ALL_MIGRATIONS.map { it.startVersion to it.endVersion },
        )
    }

    @Test fun upgradingFromVersion1KeepsRowsAndMatchesTheCurrentSchema() {
        val entities = latest.getValue("entities").jsonArray.map { it.jsonObject }
        connect().use { old ->
            connect().use { fresh ->
                for (e in entities) {
                    val table = e.getValue("tableName").jsonPrimitive.content
                    val sql = e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                    fresh.exec(sql)
                    // Only `devices` has changed since version 1. A later migration touching another
                    // table needs that table's original definition here too.
                    if (table != "devices") old.exec(sql)
                }
                old.exec(DEVICES_V1)
                old.exec(
                    "INSERT INTO devices VALUES " +
                        "('dev-1','BLE','Tag','02:00:00:00:00:01',1000,2000,-60,'UNKNOWN',NULL,'UNKNOWN',0,1,0)",
                )
                old.exec("INSERT INTO alerts VALUES (1,'TEST',1500,'dev-1','kept',NULL,0.5,0)")

                val db = old.asSupportDatabase()
                RfWatchDatabase.ALL_MIGRATIONS.forEach { it.migrate(db) }

                for (e in entities) {
                    val table = e.getValue("tableName").jsonPrimitive.content
                    assertEquals("Columns of $table", fresh.columns(table), old.columns(table))
                }
                old.createStatement().use { st ->
                    st.executeQuery("SELECT displayName, firstSeenMs, isOwnDevice, seenCount FROM devices").use { r ->
                        assertTrue(r.next())
                        assertEquals("Tag", r.getString(1))
                        assertEquals(1000L, r.getLong(2))
                        assertEquals(1, r.getInt(3))
                        assertEquals(0, r.getInt(4))
                    }
                    st.executeQuery("SELECT message FROM alerts").use { r ->
                        assertTrue(r.next())
                        assertEquals("kept", r.getString(1))
                    }
                }
            }
        }
    }

    private fun connect(): Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }

    private fun Connection.columns(table: String): Map<String, Column> = createStatement().use { st ->
        st.executeQuery("PRAGMA table_info(`$table`)").use { r ->
            buildMap {
                while (r.next()) {
                    put(r.getString("name"), Column(r.getString("type"), r.getInt("notnull") == 1, r.getString("dflt_value")))
                }
            }
        }
    }

    /** Migrations only call execSQL(String); anything else should fail loudly. */
    private fun Connection.asSupportDatabase(): SupportSQLiteDatabase = Proxy.newProxyInstance(
        SupportSQLiteDatabase::class.java.classLoader,
        arrayOf(SupportSQLiteDatabase::class.java),
    ) { _, method, args ->
        check(method.name == "execSQL" && args.size == 1) { "Unsupported call: ${method.name}" }
        exec(args[0] as String)
        null
    } as SupportSQLiteDatabase

    private companion object {
        /** `devices` as first shipped (schema version 1). */
        const val DEVICES_V1 =
            "CREATE TABLE devices (id TEXT NOT NULL, band TEXT NOT NULL, displayName TEXT, lastMac TEXT, " +
                "firstSeenMs INTEGER NOT NULL, lastSeenMs INTEGER NOT NULL, lastRssi INTEGER NOT NULL, " +
                "classification TEXT NOT NULL, trackerType TEXT, mobility TEXT NOT NULL, " +
                "isAllowlisted INTEGER NOT NULL, isOwnDevice INTEGER NOT NULL, " +
                "ownDeviceConfirmed INTEGER NOT NULL, PRIMARY KEY(id))"
    }
}
