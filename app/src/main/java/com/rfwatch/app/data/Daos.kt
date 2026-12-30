package com.rfwatch.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** How many of the newest rows the event log lists and copies. */
internal const val LOG_ALERTS = 200
internal const val LOG_EVENTS = 500

@Dao
interface DeviceDao {
    @Upsert suspend fun upsert(device: DeviceEntity)
    @Upsert suspend fun upsertAll(devices: List<DeviceEntity>)
    @Query("SELECT * FROM devices") suspend fun all(): List<DeviceEntity>
    /** By id, one page at a time: pass the last id seen ("" to start). The order must not change while scanning goes on. */
    @Query("SELECT * FROM devices WHERE id > :afterId ORDER BY id LIMIT :limit") suspend fun pageAfter(afterId: String, limit: Int): List<DeviceEntity>
    @Query("SELECT * FROM devices ORDER BY lastSeenMs DESC LIMIT :limit") suspend fun lastHeard(limit: Int): List<DeviceEntity>
    // Keep rows in discovery order: lastSeenMs changes on every scan and makes a live list jump under taps.
    @Query("SELECT * FROM devices ORDER BY firstSeenMs DESC, id ASC") fun observeAll(): Flow<List<DeviceEntity>>
    @Query("SELECT * FROM devices WHERE id = :id") suspend fun byId(id: String): DeviceEntity?
    @Query("SELECT * FROM devices WHERE observedLat IS NOT NULL AND observedLon IS NOT NULL ORDER BY lastSeenMs DESC LIMIT :limit")
    suspend fun recentMapped(limit: Int): List<DeviceEntity>
    @Query("UPDATE devices SET isAllowlisted = :allow WHERE id = :id") suspend fun setAllowlisted(id: String, allow: Boolean)
    @Query("UPDATE devices SET isOwnDevice = :own, ownDeviceConfirmed = :confirmed WHERE id = :id")
    suspend fun setOwnDevice(id: String, own: Boolean, confirmed: Boolean)
    @Query("SELECT id FROM devices WHERE isAllowlisted = 1") suspend fun allowlistedIds(): List<String>
    @Query("SELECT id FROM devices WHERE isOwnDevice = 1") suspend fun ownDeviceIds(): List<String>
}

/**
 * Queries whose plan matters once a device has a month of sightings; ObservationQueriesTest checks the plans.
 * "Newest" means recorded last (rowId): SQLite can walk those straight off the deviceId index, while
 * ordering by time makes it read and sort every sighting of the device first.
 */
internal object ObservationSql {
    private const val HAS_FIX = "lat IS NOT NULL AND lon IS NOT NULL"
    const val RECENT = "SELECT * FROM (SELECT * FROM observations WHERE deviceId = :id ORDER BY rowId DESC LIMIT :limit) ORDER BY timestampMs DESC, rowId DESC"
    const val RECENT_GEO = "SELECT * FROM (SELECT * FROM observations WHERE deviceId = :id AND $HAS_FIX ORDER BY rowId DESC LIMIT :limit) " +
        "ORDER BY timestampMs DESC, rowId DESC"
    const val FIRST_RSSI = "SELECT rssi FROM observations WHERE deviceId = :id ORDER BY rowId LIMIT 1"
    const val DEVICE_PAGE = "SELECT * FROM observations WHERE deviceId = :id AND rowId > :afterRowId ORDER BY rowId LIMIT :limit"
    const val PURGE = "DELETE FROM observations WHERE rowId IN (SELECT rowId FROM observations WHERE timestampMs < :cutoff LIMIT :limit)"
    /** The + keeps SQLite from grouping by walking the deviceId index over the whole table instead of just the time window. */
    const val FOLLOWER_CANDIDATES = "SELECT deviceId, COUNT(*) AS hits, MIN(timestampMs) AS firstMs, MAX(timestampMs) AS lastMs FROM observations " +
        "WHERE $HAS_FIX AND timestampMs BETWEEN :since AND :until GROUP BY +deviceId " +
        "HAVING hits >= :minHits AND (lastMs - firstMs) >= :minSpanMs " +
        // Two places 500 m apart, which the scorer needs, always differ by more than this. Without it, devices left at home fill the limit.
        "AND (MAX(lat) - MIN(lat) > 0.003 OR MAX(lon) - MIN(lon) > 0.003) ORDER BY lastMs DESC, hits DESC LIMIT :limit"
}

@Dao
interface ObservationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(obs: ObservationEntity): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(obs: List<ObservationEntity>)
    @Query("SELECT * FROM observations WHERE deviceId = :id ORDER BY timestampMs") suspend fun forDevice(id: String): List<ObservationEntity>
    @Query(ObservationSql.RECENT)
    suspend fun recentForDevice(id: String, limit: Int = 60): List<ObservationEntity>
    @Query(ObservationSql.RECENT_GEO)
    suspend fun recentGeoForDevice(id: String, limit: Int = 500): List<ObservationEntity>
    @Query(ObservationSql.FIRST_RSSI)
    suspend fun firstRssi(id: String): Int?
    @Query("SELECT * FROM observations WHERE deviceId = :id AND lat IS NOT NULL AND lon IS NOT NULL AND timestampMs >= :since ORDER BY timestampMs")
    suspend fun geoForDeviceSince(id: String, since: Long): List<ObservationEntity>
    @Query("SELECT gpsAccuracyM FROM observations WHERE lat IS NOT NULL AND gpsAccuracyM IS NOT NULL AND timestampMs >= :since")
    suspend fun geoAccuraciesSince(since: Long): List<Double>
    @Query("SELECT * FROM observations WHERE lat IS NOT NULL AND lon IS NOT NULL ORDER BY timestampMs DESC, rowId DESC LIMIT :limit")
    suspend fun recentGeoTrack(limit: Int): List<ObservationEntity>
    @Query("SELECT * FROM observations WHERE lat IS NOT NULL AND lon IS NOT NULL AND timestampMs >= :since ORDER BY timestampMs DESC, rowId DESC LIMIT :limit")
    suspend fun geoSince(since: Long, limit: Int = 8_000): List<ObservationEntity>
    /** All observations in storage order, one page at a time: pass the last rowId seen (0 to start). */
    @Query("SELECT * FROM observations WHERE rowId > :afterRowId ORDER BY rowId LIMIT :limit")
    suspend fun pageAfter(afterRowId: Long, limit: Int): List<ObservationEntity>
    /** As [pageAfter], for one device. */
    @Query(ObservationSql.DEVICE_PAGE)
    suspend fun pageForDevice(id: String, afterRowId: Long, limit: Int): List<ObservationEntity>
    @Query("SELECT COUNT(*) FROM observations WHERE sessionId = :sessionId")
    suspend fun countForSession(sessionId: Long): Int
    /** Deletes up to [limit] rows; repeat while it returns [limit]. One big delete would hold up every other write. */
    @Query(ObservationSql.PURGE) suspend fun purgeOlderThan(cutoff: Long, limit: Int): Int
    /** Devices with enough GPS-tagged hearings from [since] to [until], spread over at least [minSpanMs] — follower candidates. */
    @Query(ObservationSql.FOLLOWER_CANDIDATES)
    suspend fun followerCandidates(since: Long, until: Long, minHits: Int, minSpanMs: Long, limit: Int): List<FollowerCandidateRow>
    /** Where the user was: one averaged point a minute, so a busy place cannot push the start of the journey out. */
    @Query(
        "SELECT AVG(lat) AS lat, AVG(lon) AS lon, CAST(AVG(timestampMs) AS INTEGER) AS timestampMs FROM observations " +
            "WHERE lat IS NOT NULL AND lon IS NOT NULL AND IFNULL(gpsAccuracyM, 100) <= :maxAccuracyM " +
            "AND timestampMs BETWEEN :from AND :to GROUP BY timestampMs / 60000 ORDER BY 3"
    )
    suspend fun userTrack(from: Long, to: Long, maxAccuracyM: Double): List<UserTrackRow>
    @Query("DELETE FROM observations WHERE sessionId = :sessionId") suspend fun deleteForSession(sessionId: Long): Int
}

data class UserTrackRow(val lat: Double, val lon: Double, val timestampMs: Long)

data class FollowerCandidateRow(val deviceId: String, val hits: Int, val firstMs: Long, val lastMs: Long)

@Dao
interface AlertDao {
    @Insert suspend fun insert(alert: AlertEntity): Long
    @Query("SELECT * FROM alerts ORDER BY timestampMs DESC LIMIT :limit") fun recent(limit: Int = LOG_ALERTS): Flow<List<AlertEntity>>
    /** All of one type, newest first. */
    @Query("SELECT * FROM alerts WHERE type = :type ORDER BY timestampMs DESC") suspend fun ofType(type: String): List<AlertEntity>
    @Query("UPDATE alerts SET acknowledged = 1 WHERE rowId = :id") suspend fun acknowledge(id: Long)
    /** Newest first, of one device or all, one page at a time: pass the last rowId seen (Long.MAX_VALUE to start). */
    @Query("SELECT * FROM alerts WHERE rowId < :beforeRowId AND (:deviceId IS NULL OR deviceId = :deviceId) ORDER BY rowId DESC LIMIT :limit")
    suspend fun pageBefore(beforeRowId: Long, deviceId: String?, limit: Int): List<AlertEntity>
    @Query("DELETE FROM alerts WHERE timestampMs < :cutoff") suspend fun purgeOlderThan(cutoff: Long): Int
}

@Dao
interface EventDao {
    @Insert suspend fun insert(event: EventEntity): Long
    @Query("SELECT * FROM events ORDER BY timestampMs DESC LIMIT :limit") fun recent(limit: Int = LOG_EVENTS): Flow<List<EventEntity>>
    /** As [AlertDao.pageBefore]. */
    @Query("SELECT * FROM events WHERE rowId < :beforeRowId AND (:deviceId IS NULL OR deviceId = :deviceId) ORDER BY rowId DESC LIMIT :limit")
    suspend fun pageBefore(beforeRowId: Long, deviceId: String?, limit: Int): List<EventEntity>
    /**
     * The newest event of each of [kinds], however many other events came after it. One saved while the phone's clock
     * was ahead is dated in the future; it counts only when there is no other, or it would hide every later check.
     */
    @Query(
        "SELECT * FROM events WHERE rowId IN (SELECT (SELECT i.rowId FROM events i WHERE i.kind = k.kind " +
            "ORDER BY i.timestampMs > CAST(strftime('%s','now') AS INTEGER) * 1000 + 120000, i.timestampMs DESC, i.rowId DESC LIMIT 1) FROM (SELECT DISTINCT kind FROM events WHERE kind IN (:kinds)) k)",
    )
    fun latestOfEach(kinds: List<String>): Flow<List<EventEntity>>
    @Query("DELETE FROM events WHERE timestampMs < :cutoff") suspend fun purgeOlderThan(cutoff: Long): Int
}

@Dao
interface GeofenceDao {
    @Upsert suspend fun upsert(fence: GeofenceEntity)
    @Query("SELECT * FROM geofences") fun observeAll(): Flow<List<GeofenceEntity>>
    @Query("SELECT * FROM geofences") suspend fun all(): List<GeofenceEntity>
    @Query("DELETE FROM geofences WHERE id = :id") suspend fun delete(id: String)
}

@Dao
interface BaselineDao {
    @Upsert suspend fun upsert(row: BaselineEntity)
    @Query("SELECT * FROM baselines WHERE geofenceId = :geofenceId") suspend fun forGeofence(geofenceId: String): List<BaselineEntity>
    @Query("DELETE FROM baselines WHERE geofenceId = :geofenceId") suspend fun deleteForGeofence(geofenceId: String)
}

@Dao
interface SessionDao {
    @Insert suspend fun start(session: SessionEntity): Long
    @Query("UPDATE sessions SET endMs = :endMs WHERE id = :id") suspend fun finish(id: Long, endMs: Long)
    @Query("SELECT * FROM sessions WHERE endMs IS NULL ORDER BY startMs DESC LIMIT 1") suspend fun active(): SessionEntity?
    @Query("DELETE FROM sessions WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM sessions ORDER BY startMs DESC LIMIT :limit") suspend fun recent(limit: Int): List<SessionEntity>
}
