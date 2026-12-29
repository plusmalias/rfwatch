package com.rfwatch.app.data

import com.rfwatch.app.repo.CheckKinds
import java.io.File
import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs the DAO's own SQL, so a busy log can't make an old check look as if it was never done. */
class LatestChecksTest {
    private val sql: String = run {
        val dao = File("src/main/java/com/rfwatch/app/data/Daos.kt").readText()
        val annotation = dao.substringBefore("fun latestOfEach").substringAfterLast("@Query(")
        Regex("\"([^\"]*)\"").findAll(annotation).joinToString("") { it.groupValues[1] }
    }

    @Test fun findsTheNewestOfEachKindUnderThousandsOfOtherEvents() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { it.execute("CREATE TABLE events (rowId INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, timestampMs INTEGER NOT NULL)") }
            db.prepareStatement("INSERT INTO events(kind, timestampMs) VALUES (?, ?)").use { p ->
                fun add(kind: String, at: Long) { p.setString(1, kind); p.setLong(2, at); p.executeUpdate() }
                add(CheckKinds.CAR, 200); add(CheckKinds.CAR, 100) // written later, but an older check
                add(CheckKinds.ROOM, 50); add(CheckKinds.ROOM, 50)
                repeat(3_000) { add("FOLLOWER", 1_000L + it) }
            }
            val query = sql.replace(":kinds", CheckKinds.ALL.joinToString(",") { "'$it'" })
            val rows = buildMap {
                db.createStatement().use { s -> s.executeQuery(query).use { r -> while (r.next()) put(r.getString("kind"), r.getLong("rowId") to r.getLong("timestampMs")) } }
            }
            assertEquals(mapOf(CheckKinds.CAR to (1L to 200L), CheckKinds.ROOM to (4L to 50L)), rows)
        }
    }
}
