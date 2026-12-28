package com.rfwatch.app.data

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app's own queries on its own schema: same answers as before, without reading a whole month of rows. */
class ObservationQueriesTest {

    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { c ->
        val entities = Json.parseToJsonElement(File("schemas/com.rfwatch.app.data.RfWatchDatabase/5.json").readText())
            .jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        for (e in entities) {
            val table = e.getValue("tableName").jsonPrimitive.content
            val create = listOf(e.getValue("createSql")) + e["indices"]?.jsonArray.orEmpty().map { it.jsonObject.getValue("createSql") }
            create.forEach { sql -> c.createStatement().use { it.execute(sql.jsonPrimitive.content.replace("\${TABLE_NAME}", table)) } }
        }
    }

    @After fun close() = db.close()

    private fun add(device: String, t: Long, rssi: Int = -60, fix: Boolean = true, lat: Double = 1.0, lon: Double = 2.0) = db.prepareStatement(
        "INSERT INTO observations (deviceId, band, rssi, timestampMs, lat, lon) VALUES (?, 'BLE', ?, ?, ?, ?)",
    ).use {
        it.setString(1, device); it.setInt(2, rssi); it.setLong(3, t)
        it.setObject(4, if (fix) lat else null); it.setObject(5, if (fix) lon else null)
        it.executeUpdate()
    }

    private fun bind(sql: String, vararg args: Pair<String, Any>): String = args.fold(sql) { s, (k, v) ->
        s.replace(Regex(":$k\\b"), if (v is String) "'$v'" else v.toString())
    }

    private fun rows(sql: String, column: String): List<String> = db.createStatement().use { st ->
        st.executeQuery(sql).use { r -> buildList { while (r.next()) add(r.getString(column)) } }
    }

    private fun plan(sql: String) = rows("EXPLAIN QUERY PLAN $sql", "detail").joinToString("; ")

    @Test fun recentSightingsAreTheNewestOnesNewestFirst() {
        for (i in 1L..200L) { add("a", i * 2_000, fix = i % 3 != 0L); add("b", i * 2_000 + 1) }
        val old = "SELECT * FROM observations WHERE deviceId = :id AND lat IS NOT NULL AND lon IS NOT NULL ORDER BY timestampMs DESC, rowId DESC LIMIT :limit"
        val args = arrayOf("id" to "a", "limit" to 50)
        assertEquals(rows(bind(old, *args), "rowId"), rows(bind(ObservationSql.RECENT_GEO, *args), "rowId"))
        assertEquals((200L downTo 151L).map { "${it * 2_000}" }, rows(bind(ObservationSql.RECENT, *args), "timestampMs"))
    }

    @Test fun rowsDatedByAClockThatRanAheadDoNotHideWhatIsHeardNow() {
        for (i in 1L..20L) add("a", 9_000_000_000 + i)
        for (i in 1L..20L) add("a", 1_000 + i)
        assertEquals((1_020L downTo 1_011L).map { "$it" }, rows(bind(ObservationSql.RECENT, "id" to "a", "limit" to 10), "timestampMs"))
    }

    @Test fun firstSignalIsTheFirstRecorded() {
        add("b", 1, rssi = -30); add("a", 2, rssi = -41); add("a", 3, rssi = -80)
        assertEquals(listOf("-41"), rows(bind(ObservationSql.FIRST_RSSI, "id" to "a"), "rssi"))
    }

    @Test fun pagingOneDeviceReturnsEveryRowOnce() {
        for (i in 1L..23L) { add("a", i); add("b", i) }
        val got = ArrayList<String>()
        var last = 0L
        while (true) {
            val page = rows(bind(ObservationSql.DEVICE_PAGE, "id" to "a", "afterRowId" to last, "limit" to 5), "rowId")
            got += page
            if (page.size < 5) break
            last = page.last().toLong()
        }
        assertEquals(rows("SELECT rowId FROM observations WHERE deviceId = 'a' ORDER BY rowId", "rowId"), got)
    }

    @Test fun purgingInChunksRemovesExactlyWhatIsTooOld() {
        for (i in 1L..23L) add("a", i)
        val sql = bind(ObservationSql.PURGE, "cutoff" to 18, "limit" to 5)
        val removed = generateSequence { db.createStatement().use { it.executeUpdate(sql) } }.takeWhile { it > 0 }.toList()
        assertEquals(listOf(5, 5, 5, 2), removed)
        assertEquals((18L..23L).map { "$it" }, rows("SELECT timestampMs FROM observations ORDER BY timestampMs", "timestampMs"))
    }

    @Test fun followerCandidatesAreCountedInTheWindowOnly() {
        for (i in 0L..9L) { add("old", i * 100_000, lat = 1.0 + i * 0.001); add("a", 5_000_000 + i * 100_000, lat = 1.0 + i * 0.001); if (i < 5) add("brief", 5_000_000 + i) }
        val sql = bind(ObservationSql.FOLLOWER_CANDIDATES, "since" to 5_000_000, "until" to 9_000_000, "minHits" to 3, "minSpanMs" to 600_000, "limit" to 40)
        assertEquals(listOf("a"), rows(sql, "deviceId"))
        assertEquals(listOf("10"), rows(sql, "hits"))
    }

    /** 60 devices left at home, heard far more often, used to fill the 40 places. */
    @Test fun devicesHeardInOnePlaceDoNotCrowdOutTheOneThatMoved() {
        for (d in 0 until 60) for (i in 0L..30L) add("home$d", i * 100_000)
        for (i in 0L..9L) { add("north", i * 100_000, lat = 1.0 + i * 0.0005); add("east", i * 100_000, lon = 2.0 + i * 0.0005) }
        val sql = bind(ObservationSql.FOLLOWER_CANDIDATES, "since" to 0, "until" to 9_000_000, "minHits" to 3, "minSpanMs" to 600_000, "limit" to 40)
        assertEquals(setOf("north", "east"), rows(sql, "deviceId").toSet())
    }

    /** The filter may drop only devices the scorer could never flag: at the equator a degree is longest. */
    @Test fun placesFarEnoughApartForTheScorerAlwaysPassTheMovementFilter() {
        val corner = com.rfwatch.core.geo.haversineM(0.0, 0.0, 0.003, 0.003)
        assertTrue("$corner", corner < com.rfwatch.core.cs.FollowerScorer.MIN_SEPARATION_M)
    }

    @Test fun noQueryReadsMoreThanItNeeds() {
        val follower = plan(bind(ObservationSql.FOLLOWER_CANDIDATES, "since" to 5, "until" to 9, "minHits" to 3, "minSpanMs" to 6, "limit" to 40))
        assertTrue(follower, "SEARCH observations USING INDEX index_observations_timestampMs" in follower)
        for (sql in listOf(ObservationSql.FIRST_RSSI, ObservationSql.DEVICE_PAGE)) {
            val p = plan(bind(sql, "id" to "a", "afterRowId" to 7, "limit" to 5))
            assertTrue(p, "USING INDEX index_observations_deviceId" in p)
            assertFalse(p, "TEMP B-TREE" in p)
        }
        // Only the outer query, which sees at most `limit` rows, may sort.
        for (sql in listOf(ObservationSql.RECENT, ObservationSql.RECENT_GEO)) {
            val inner = plan(bind(sql, "id" to "a", "limit" to 5).substringAfter("(").substringBefore(") ORDER"))
            assertFalse(inner, "TEMP B-TREE" in inner)
        }
    }

    /** One stray fix gives every home device a wide spread; the device still being heard comes first. */
    @Test fun devicesStillHeardComeBeforeOnesLeftBehind() {
        for (d in 0 until 60) for (i in 0L..30L) add("home$d", i * 100_000, lat = if (i == 5L) 1.004 else 1.0)
        for (i in 0L..9L) add("tag", 4_000_000 + i * 100_000, lat = 1.0 + i * 0.001)
        val sql = bind(ObservationSql.FOLLOWER_CANDIDATES, "since" to 0, "until" to 9_000_000, "minHits" to 3, "minSpanMs" to 600_000, "limit" to 40)
        assertEquals("tag", rows(sql, "deviceId").first())
    }

    /** The user's own track ends now, so a time the clock set while it ran fast must not count either. */
    @Test fun followerCandidatesIgnoreTimesThatLieAhead() {
        for (i in 0L..9L) { add("now", i * 100_000, lat = 1.0 + i * 0.001); add("ahead", 5_000_000 + i * 100_000, lat = 1.0 + i * 0.001) }
        add("now", 8_000_000)
        val sql = bind(ObservationSql.FOLLOWER_CANDIDATES, "since" to 0, "until" to 1_000_000, "minHits" to 3, "minSpanMs" to 600_000, "limit" to 40)
        assertEquals(listOf("now"), rows(sql, "deviceId"))
        assertEquals(listOf("900000"), rows(sql, "lastMs"))
    }
}
