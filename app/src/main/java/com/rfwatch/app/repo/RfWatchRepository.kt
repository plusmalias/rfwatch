package com.rfwatch.app.repo

import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.ObservationEntity
import com.rfwatch.app.data.RfWatchDatabase
import com.rfwatch.app.scan.BleScanner
import com.rfwatch.app.scan.CellScanner
import com.rfwatch.app.scan.LocationFixHolder
import com.rfwatch.app.scan.MagFieldScanner
import com.rfwatch.app.scan.RttRanger
import com.rfwatch.app.scan.WifiScanner
import com.rfwatch.core.cs.GnssAssessment
import com.rfwatch.core.cs.GnssIntegrityMonitor
import com.rfwatch.core.cs.MagReading
import com.rfwatch.core.cs.RfEnvSnapshot
import com.rfwatch.core.cs.RfEnvironmentScorer
import com.rfwatch.core.cs.WifiApSample
import com.rfwatch.core.cs.WifiPostureAnalyzer
import com.rfwatch.core.cs.WifiPostureSummary
import com.rfwatch.core.cs.cell.CellAssessment
import com.rfwatch.core.cs.cell.CellHandover
import com.rfwatch.core.cs.cell.CellAlertGate
import com.rfwatch.core.cs.cell.CellHistoryEntry
import com.rfwatch.core.cs.cell.StingrayDetector
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import com.rfwatch.app.sensors.HeadingProvider
import com.rfwatch.app.sensors.LocationProvider
import com.rfwatch.app.ui.screens.isLiveNow
import com.rfwatch.core.alerts.AlertType
import com.rfwatch.core.cs.TrackerMatch
import com.rfwatch.core.cs.TrackerParser
import com.rfwatch.core.cs.TrackerAlertGate
import com.rfwatch.core.cs.TrackerType
import com.rfwatch.core.cs.FollowerExclusion
import com.rfwatch.core.cs.FollowerScore
import com.rfwatch.core.cs.FollowerScorer
import com.rfwatch.core.cs.Sighting
import com.rfwatch.core.cs.UserPoint
import com.rfwatch.core.df.DriveByEstimator
import com.rfwatch.core.df.EmitterEstimate
import com.rfwatch.core.df.EstimateStatus
import com.rfwatch.core.df.SweepFit
import com.rfwatch.core.df.SweepResult
import com.rfwatch.core.geo.angularDiffDeg
import com.rfwatch.core.geo.haversineM
import com.rfwatch.core.model.Band
import com.rfwatch.core.model.GpsFix
import com.rfwatch.core.model.Heading
import com.rfwatch.core.model.HeadingSource
import com.rfwatch.core.model.RadioObservation
import com.rfwatch.core.model.SensorAccuracy
import com.rfwatch.core.rules.DeviceFacts
import com.rfwatch.core.rules.RuleEngine
import com.rfwatch.core.rules.Threat
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** Live progress of a running sweep: how many usable samples the target has produced. */
data class SweepLive(val samples: Int, val stepSamples: Int, val lastRssi: Int?, val headingAvailable: Boolean)

/** One raw RSSI reading from the hunt target (every advert, unthrottled). */
data class HuntSample(val rssi: Int, val timestampMs: Long)

/** Live scanner health for the Radar header: BLE results/min and distinct devices over the last 10 s, last Wi-Fi scan. */
data class ScanHealth(val blePerMin: Int = 0, val bleDevices: Int = 0, val lastWifiScanMs: Long = 0, val updatedMs: Long = 0)

/** User-controlled scan capture; observations are tagged only while this session is active. */
data class ScanSessionStatus(
    val id: Long? = null,
    val startedAtMs: Long? = null,
    val observationCount: Int = 0,
) {
    val isActive: Boolean get() = id != null
}

/** A live contact shown on the radar. Bearing/estimate are null until a DF method runs. */
data class LiveContact(
    val id: String,
    val band: Band,
    val label: String,
    val classification: String,
    val trackerType: TrackerType? = null,
    val lastRssi: Int = -100,
    val estimate: EmitterEstimate? = null,
    val lastSeenMs: Long = 0,
    val brand: String? = null,
    val category: String? = null,
    val kind: com.rfwatch.core.id.DeviceKind = com.rfwatch.core.id.DeviceKind.UNKNOWN,
    /** Model decoded from the payload ("AirPods Pro (2nd gen)"), when known. */
    val model: String? = null,
    /** BLE physical layer ("LE 1M", "LE 2M", "LE Coded", "LE Ext") or Wi-Fi band. */
    val phy: String = "LE 1M",
    /** Calibrated 1 m TX power (dBm) from iBeacon / AltBeacon / Eddystone / AD 0x0A, when present. */
    val txPower1m: Int? = null,
    /** Raw BLE advertising bytes (uppercase hex) for on-demand Advert Inspector. */
    val rawAdvHex: String? = null,
    /** Live merged Drone Remote ID telemetry (ASTM F3411, French Drone ID, or DJI DroneID). */
    val remoteId: com.rfwatch.core.id.RemoteIdInfo? = null,
    /** Short evidence/telemetry summary for Radar Selected Target Card. */
    val detail: String = "",
)

/** A drone heard via Remote ID / DJI DroneID, with everything it has broadcast so far. */
data class DroneTrack(
    val id: String,
    val info: com.rfwatch.core.id.RemoteIdInfo,
    val rssi: Int,
    val lastSeenMs: Long,
    val source: String,
)

/** Home-watch state for Settings and the Radar banner. */
data class HomeStatus(
    val isSet: Boolean = false,
    val visitsLearned: Int = 0,
    val inside: Boolean = false,
    val newDevices: List<String> = emptyList(),
    /** False until the saved Home has been read: before that, "no Home" isn't known. */
    val loaded: Boolean = false,
    /** Earliest time alerts can start, or 0 when Home was never heard yet. */
    val alertsFromMs: Long = 0L,
    /** When the phone last had a location, or 0. [inside] is only as fresh as this. */
    val lastFixMs: Long = 0L,
) {
    val mature: Boolean get() = visitsLearned >= com.rfwatch.core.cs.Baseline.MIN_SESSIONS

    /** Whether Home watch has learned enough to alert at [nowMs]. */
    fun ready(nowMs: Long): Boolean = mature && alertsFromMs > 0L && nowMs >= alertsFromMs
}

/** A device Home watch pays attention to, with how many learned visits it was heard on. [notKnown]: the person said they don't know it. */
data class HomeSeen(val device: DeviceEntity, val visitsHeard: Int, val heardThisVisit: Boolean, val notKnown: Boolean = false)

/**
 * One GPS point where a device was heard, for the per-device locate chart. Hearings at the same
 * phone fix (standing still repeats one fix for many hearings) are merged: [rssi] is the strongest,
 * [count] how many hearings the point holds.
 */
data class DeviceSighting(val lat: Double, val lon: Double, val rssi: Int, val timestampMs: Long, val accuracyM: Double, val count: Int = 1)

/** Everything the locate chart needs for one device. */
data class LocateData(
    val sightings: List<DeviceSighting>,
    /** Stored hearings behind [sightings] (≥ sightings.size). */
    val hearings: Int = sightings.sumOf { it.count },
    val centroid: com.rfwatch.core.df.CentroidEstimate?,
    val driveBy: EmitterEstimate?,
)

/**
 * Central integration hub. Consumes the live BLE / Wi-Fi / location / heading streams,
 * persists observations, classifies each device with the unit-tested :core parsers and
 * rule engine, keeps the live radar contact set, and raises alerts. Direction-finding
 * (sweep, drive-by) and follower/room-sweep analyses are driven on demand by the UI and all
 * delegate their maths to :core.
 */
/** One point per distinct phone fix (~1 m grid): strongest RSSI, latest time, best accuracy, hearing count. */
internal fun mergeSightings(rows: List<ObservationEntity>): List<DeviceSighting> =
    rows.filter { it.lat != null && it.lon != null }
        .groupBy { Math.round(it.lat!! * 1e5) to Math.round(it.lon!! * 1e5) }
        .values.map { g ->
            val best = g.maxBy { it.rssi }
            DeviceSighting(
                best.lat!!, best.lon!!, best.rssi, g.maxOf { it.timestampMs },
                g.minOf { it.gpsAccuracyM ?: 20.0 }, g.size,
            )
        }

/** Whether a lower-case category names ambulance / EMS gear. */
internal fun isAmbulanceCategory(category: String): Boolean = "ambulance" in category || EMS_WORD in category
private val EMS_WORD = Regex("\\bems\\b") // not "Systems"

/**
 * Devices whose first signal can change the hints for [target]: only those that appeared around the time it
 * appeared or went quiet, because every other link fails on time alone. Each one costs a database query.
 */
internal fun firstSignalsNeeded(target: com.rfwatch.core.cs.DeviceSummary, all: List<com.rfwatch.core.cs.DeviceSummary>): List<String> {
    val hints = com.rfwatch.core.cs.SameDeviceHints
    val reach = hints.MAX_ROTATION_GAP_MS + hints.OVERLAP_MS
    val near = all.filter {
        kotlin.math.abs(it.firstSeenMs - target.firstSeenMs) <= reach || kotlin.math.abs(it.firstSeenMs - target.lastSeenMs) <= reach
    }
    return hints.rotationCandidates(target, near)
}

/** True when a Home set at [lat], [lon] is still [old], so the devices learned there remain valid. */
internal fun sameHome(old: com.rfwatch.app.data.GeofenceEntity?, lat: Double, lon: Double): Boolean =
    old != null && haversineM(old.lat, old.lon, lat, lon) <= old.radiusM

/** What the log may say about earlier visits: a Bluetooth address that wasn't heard before can be an old device's new one. */
internal fun homeHeardBefore(visitsHeard: Int, visits: Int, bluetooth: Boolean): String = when {
    visitsHeard > 0 -> "Heard on $visitsHeard of $visits earlier home visits."
    bluetooth -> "Not heard under this address on $visits earlier home visits. Tags and phones change address, so it may not be new."
    else -> "Not heard on $visits earlier home visits."
}

/** The Home watch line for the alert and the log. [visitsHeard] is null for a device not learned, and 0 once the person said they don't know it. */
internal fun homeAlertDetail(what: String, hits: Int, minutes: Long, rssi: Int, visitsHeard: Int?, visits: Int, bluetooth: Boolean): String =
    if (visitsHeard == 0) "$what — heard at home $hits× over $minutes min ($rssi dBm). You said you don't know this device, so it isn't treated as normal."
    else "$what — new at home, heard $hits× over $minutes min ($rssi dBm). " + homeHeardBefore(visitsHeard ?: 0, visits, bluetooth)

class RfWatchRepository(
    private val database: RfWatchDatabase,
    private val alertManager: AlertManager,
    private val ruleEngine: RuleEngine,
    private val bleScanner: BleScanner,
    private val wifiScanner: WifiScanner,
    private val rttRanger: RttRanger,
    private val cellScanner: CellScanner,
    private val headingProvider: HeadingProvider,
    private val locationProvider: LocationProvider,
    /** Receives the widget / tile status summary (see [publishStatus]). */
    private val onStatus: (com.rfwatch.app.widget.StatusSummary) -> Unit = {},
    /** User's retention window in days (Settings); read each time the purge runs. */
    private val retentionDays: () -> Int = { com.rfwatch.core.data.RetentionPolicy.DEFAULT_RETENTION_DAYS },
    /** "Wipe all data": deletes what lives outside the open database (set-aside history, shared reports). */
    private val deleteOtherFiles: suspend () -> Unit = {},
    /** Storage for [PurgeClock]; saving null forgets it. */
    private val loadPurgeClock: () -> String? = { null },
    private val savePurgeClock: (String?) -> Unit = {},
    private val magFieldScanner: MagFieldScanner = MagFieldScanner(locationProvider.appContext),
) {
    // All scan ingestion runs on one background thread: the caches below are plain maps
    // touched only from this dispatcher, and the main thread never parses adverts.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val ingestDispatcher = Dispatchers.Default.limitedParallelism(1)
    @Volatile private var monitorJob: Job? = null

    // Write-behind device cache: adverts arrive several times a second per device, so rows are
    // updated in memory and flushed in one transaction every FLUSH_INTERVAL_MS.
    private val deviceCache = HashMap<String, DeviceEntity>()
    private var deviceCacheLoaded = false
    private val pendingWrites = PendingWrites()
    private val lastObservationMs = HashMap<String, Long>()
    private var activeSessionId: Long? = null
    // Radar contacts are rebuilt here and published at most every CONTACT_PUBLISH_INTERVAL_MS.
    private val liveContacts = HashMap<String, LiveContact>()
    private var contactsDirty = false

    private val writeMutex = Mutex()
    private val wipeGate = WipeGate()
    private val _wipes = MutableStateFlow(0)
    /** Goes up by one at every wipe, once the files are gone, so a screen can drop what it holds too. */
    val wipes: StateFlow<Int> = _wipes.asStateFlow()
    private suspend fun <T> kotlinx.coroutines.flow.Flow<T>.collectGated(block: suspend (T) -> Unit) =
        collect { skipStorageErrors { wipeGate.run { block(it) } } }

    private val lawTracker = com.rfwatch.core.alerts.LawEncounterTracker()
    private val _lawEncounter = MutableStateFlow<com.rfwatch.core.alerts.LawEncounter?>(null)
    /** Current / most recent possible law-enforcement encounter, for the live banner. */
    val lawEncounter: StateFlow<com.rfwatch.core.alerts.LawEncounter?> = _lawEncounter.asStateFlow()

    private var stingray = StingrayDetector()
    private val trackerAlertGate = TrackerAlertGate()
    private val trackerIds = TrackerVirtualIds()
    private val ownLearnerSessions = ArrayList<com.rfwatch.core.cs.SessionPresence>()
    private var currentLearnerSessionStartMs = 0L
    private val currentLearnerSessionDevices = HashSet<String>()
    private val _ownDeviceCandidates = MutableStateFlow<List<com.rfwatch.core.cs.OwnDeviceCandidate>>(emptyList())
    /** Devices frequently present across rolling sessions, offered for confirmation (never auto-trusted). */
    val ownDeviceCandidates: StateFlow<List<com.rfwatch.core.cs.OwnDeviceCandidate>> = _ownDeviceCandidates.asStateFlow()
    private val fixHolder = LocationFixHolder()

    /** Hunt-ported live engines: compass shadow radar, GPS hearing locator, BLE cadence/flood & kit correlator, walk track. */
    @Volatile var radarTracker = com.rfwatch.core.df.RadarTracker()
        private set
    @Volatile var locateTracker = com.rfwatch.core.df.LocateTracker()
        private set
    val cadenceAnalyzer = com.rfwatch.core.detect.BleCadenceAnalyzer()
    private val kitCorrelator = com.rfwatch.core.detect.SurveillanceKitCorrelator()
    private var walkTrackBuilder = com.rfwatch.core.map.TrackBuilder()
    private val _walkTrack = MutableStateFlow<List<List<com.rfwatch.core.map.GeoLocation>>>(emptyList())
    val walkTrack: StateFlow<List<List<com.rfwatch.core.map.GeoLocation>>> = _walkTrack.asStateFlow()
    private val liveRemoteIds = java.util.concurrent.ConcurrentHashMap<String, com.rfwatch.core.id.RemoteIdInfo>()
    private val lastKitAlertMs = HashMap<String, Long>()

    fun cadenceText(addr: String): String? = cadenceAnalyzer.cadenceText(addr, System.currentTimeMillis())

    /** Builds Hunt-grade [com.rfwatch.core.map.MapItem] captures (with 2D trilateration + spatial PCA) from Room history. */
    suspend fun buildMapItems(sinceMs: Long): List<com.rfwatch.core.map.MapItem> {
        val (devices, contacts) = withContext(ingestDispatcher) {
            flushPending(); ensureDeviceCache()
            deviceCache.values.toList() to HashMap(liveContacts)
        }
        val obs = database.observationDao().geoSince(sinceMs, 8_000)
        val byDev = obs.groupBy { it.deviceId }
        val out = ArrayList<com.rfwatch.core.map.MapItem>(devices.size)
        for (d in devices) {
            if (d.lastSeenMs < sinceMs) continue
            val devObs = byDev[d.id].orEmpty()
            val live = contacts[d.id]
            val rid = live?.remoteId ?: liveRemoteIds[d.id]
            val hasExactRid = rid?.lat != null && rid.lon != null
            if (devObs.isEmpty() && d.observedLat == null && !hasExactRid) continue
            val layer = if (d.band == Band.WIFI.name) com.rfwatch.core.map.Layer.WIFI else com.rfwatch.core.map.Layer.BLE
            val label = d.nickname?.takeIf { it.isNotBlank() }
                ?: d.displayName?.takeIf { it.isNotBlank() && it != d.id }
                ?: d.model?.let { m -> d.brand?.takeIf { !m.contains(it, ignoreCase = true) }?.let { "$it $m" } ?: m }
                ?: d.brand?.let { "$it device" }
                ?: if (layer == com.rfwatch.core.map.Layer.WIFI) "(hidden network)" else "Unknown Bluetooth device"
            val kind = mapKindOf(d, live)
            val group = if (layer == com.rfwatch.core.map.Layer.BLE) mapBleGroupOf(d, kind) else ""
            val advStr = buildList {
                live?.txPower1m?.let { add("tx:$it") }
                d.wifiSecurity?.takeIf { it.isNotBlank() }?.let { add(it) }
                d.wifiBand?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (live?.phy?.isNotEmpty() == true && live.phy != "LE 1M") add(live.phy)
            }.joinToString(" · ")
            val detail = live?.detail?.takeIf { it.isNotBlank() }
                ?: d.category?.takeIf { it.isNotBlank() }
                ?: ""
            var item: com.rfwatch.core.map.MapItem? = null
            // Feed oldest-to-newest observations through Hunt's MapAgg.merge for 2D Gauss-Newton trilateration!
            for (o in devObs.asReversed()) {
                val lat = o.lat ?: continue; val lon = o.lon ?: continue
                item = com.rfwatch.core.map.MapAgg.merge(
                    item, layer, d.id, label, kind, d.brand, detail,
                    o.rssi, lat, lon, o.timestampMs / 1000.0,
                    accM = o.gpsAccuracyM ?: 15.0,
                    group = group,
                    adv = advStr,
                    exactLat = rid?.lat ?: 0.0, exactLon = rid?.lon ?: 0.0,
                )
            }
            if (item == null) {
                val lat = rid?.lat ?: d.observedLat ?: continue
                val lon = rid?.lon ?: d.observedLon ?: continue
                item = com.rfwatch.core.map.MapAgg.merge(
                    null, layer, d.id, label, kind, d.brand, detail,
                    d.lastRssi, lat, lon, d.lastSeenMs / 1000.0,
                    accM = d.observedAccuracyM ?: 15.0,
                    group = group,
                    adv = advStr,
                    exactLat = rid?.lat ?: 0.0, exactLon = rid?.lon ?: 0.0,
                )
            }
            out += item
        }
        return out
    }

    private fun mapKindOf(d: DeviceEntity, live: LiveContact?): String {
        if (live?.remoteId != null || d.kind == com.rfwatch.core.id.DeviceKind.DRONE.name) {
            return if (d.band == Band.WIFI.name) "drone_wifi" else "remote_id"
        }
        val cat = d.category.orEmpty().lowercase()
        val k = runCatching { com.rfwatch.core.id.DeviceKind.valueOf(d.kind ?: "") }.getOrDefault(com.rfwatch.core.id.DeviceKind.UNKNOWN)
        return when {
            d.classification == "TRACKER" && "owner nearby" !in cat -> "tracker"
            k == com.rfwatch.core.id.DeviceKind.LAW_ENFORCEMENT || "axon" in cat || "taser" in cat || "law-enforcement" in cat -> "police"
            k == com.rfwatch.core.id.DeviceKind.MILITARY -> "military"
            k == com.rfwatch.core.id.DeviceKind.SURVEILLANCE_HUB -> "surveillance_hub"
            "fire & rescue" in cat || "fire_rescue" in cat -> "fire_rescue"
            isAmbulanceCategory(cat) -> "ambulance"
            k == com.rfwatch.core.id.DeviceKind.EMERGENCY -> "public_safety"
            k == com.rfwatch.core.id.DeviceKind.ATTACK_TOOL -> "hacking"
            "licence-plate" in cat || "alpr" in cat -> "alpr"
            "camera glasses" in cat -> "camera_glasses"
            k == com.rfwatch.core.id.DeviceKind.CAMERA_IOT -> "camera"
            k == com.rfwatch.core.id.DeviceKind.FLEET -> "fleet"
            k == com.rfwatch.core.id.DeviceKind.TRACKER && "owner nearby" !in cat -> "tracker"
            else -> if (d.band == Band.WIFI.name) "ap" else "other"
        }
    }

    private fun mapBleGroupOf(d: DeviceEntity, mapKind: String): String {
        val k = runCatching { com.rfwatch.core.id.DeviceKind.valueOf(d.kind ?: "") }.getOrDefault(com.rfwatch.core.id.DeviceKind.UNKNOWN)
        return when (mapKind) {
            "remote_id", "drone_ble" -> com.rfwatch.core.detect.Category.DRONES.title
            "police" -> com.rfwatch.core.detect.Category.POLICE.title
            "fire_rescue" -> com.rfwatch.core.detect.Category.FIRE_RESCUE.title
            "ambulance" -> com.rfwatch.core.detect.Category.AMBULANCE.title
            "military" -> com.rfwatch.core.detect.Category.MILITARY.title
            "surveillance_hub" -> com.rfwatch.core.detect.Category.SURVEILLANCE_HUB.title
            "public_safety" -> com.rfwatch.core.detect.Category.EMERGENCY.title
            "hacking" -> com.rfwatch.core.detect.Category.HACKING.title
            "alpr" -> com.rfwatch.core.detect.Category.PLATE_READERS.title
            "camera_glasses" -> com.rfwatch.core.detect.Category.GLASSES.title
            "camera" -> com.rfwatch.core.detect.Category.CAMERAS.title
            "fleet" -> com.rfwatch.core.detect.Category.FLEET.title
            "tracker" -> com.rfwatch.core.detect.Category.TRACKERS.title
            else -> when (k) {
                com.rfwatch.core.id.DeviceKind.PHONE -> com.rfwatch.core.detect.Category.PHONES.title
                com.rfwatch.core.id.DeviceKind.COMPUTER -> com.rfwatch.core.detect.Category.COMPUTERS.title
                com.rfwatch.core.id.DeviceKind.AUDIO -> com.rfwatch.core.detect.Category.AUDIO.title
                com.rfwatch.core.id.DeviceKind.WEARABLE -> com.rfwatch.core.detect.Category.WEARABLES.title
                com.rfwatch.core.id.DeviceKind.HEALTH -> com.rfwatch.core.detect.Category.MEDICAL.title
                com.rfwatch.core.id.DeviceKind.TV_MEDIA -> com.rfwatch.core.detect.Category.TV.title
                com.rfwatch.core.id.DeviceKind.SMART_HOME -> com.rfwatch.core.detect.Category.SMART_HOME.title
                com.rfwatch.core.id.DeviceKind.LOCK -> com.rfwatch.core.detect.Category.LOCKS.title
                com.rfwatch.core.id.DeviceKind.VEHICLE -> com.rfwatch.core.detect.Category.VEHICLES.title
                com.rfwatch.core.id.DeviceKind.MARINE -> com.rfwatch.core.detect.Category.MARINE.title
                com.rfwatch.core.id.DeviceKind.AGRICULTURE -> com.rfwatch.core.detect.Category.AGRICULTURE.title
                com.rfwatch.core.id.DeviceKind.ENVIRONMENT -> com.rfwatch.core.detect.Category.ENVIRONMENT.title
                com.rfwatch.core.id.DeviceKind.INFRASTRUCTURE -> com.rfwatch.core.detect.Category.INFRASTRUCTURE.title
                com.rfwatch.core.id.DeviceKind.ENERGY -> com.rfwatch.core.detect.Category.ENERGY.title
                com.rfwatch.core.id.DeviceKind.TOOL -> com.rfwatch.core.detect.Category.TOOLS.title
                com.rfwatch.core.id.DeviceKind.RETAIL_POS -> com.rfwatch.core.detect.Category.RETAIL.title
                com.rfwatch.core.id.DeviceKind.INPUT -> com.rfwatch.core.detect.Category.INPUT.title
                com.rfwatch.core.id.DeviceKind.BEACON -> com.rfwatch.core.detect.Category.BEACONS.title
                com.rfwatch.core.id.DeviceKind.HOTSPOT -> com.rfwatch.core.detect.Category.HOTSPOTS.title
                com.rfwatch.core.id.DeviceKind.NETWORK -> com.rfwatch.core.detect.Category.ROUTERS.title
                else -> if (!d.displayName.isNullOrBlank() || !d.model.isNullOrBlank()) com.rfwatch.core.detect.Category.NAMED.title
                else com.rfwatch.core.detect.Category.UNNAMED.title
            }
        }
    }

    private val _heading = MutableStateFlow(NO_HEADING_YET)
    val heading: StateFlow<Heading> = _heading.asStateFlow()

    private val _userLocation = MutableStateFlow<GpsFix?>(null)
    val userLocation: StateFlow<GpsFix?> = _userLocation.asStateFlow()

    private val _contacts = MutableStateFlow<Map<String, LiveContact>>(emptyMap())
    val contacts: StateFlow<Map<String, LiveContact>> = _contacts.asStateFlow()

    private val _sweep = MutableStateFlow<SweepResult?>(null)
    val sweep: StateFlow<SweepResult?> = _sweep.asStateFlow()

    // Live room-sweep candidates, keyed by radio address and finding reason.
    private val roomMap = HashMap<String, com.rfwatch.core.cs.SweepFinding>()
    private val roomLastSeenMs = HashMap<String, Long>()
    private var roomDirty = false
    /** Last parse per BLE address, reused while the advert payload is byte-identical. */
    private class BleParse(
        val key: String,
        val match: TrackerMatch?,
        val fingerprint: com.rfwatch.core.id.Fingerprint,
        val huntBle: com.rfwatch.core.id.Makers.BleId?,
        val txPower1m: Int?,
    )
    private val bleParseCache = HashMap<String, BleParse>()
    private val _room = MutableStateFlow<List<com.rfwatch.core.cs.SweepFinding>>(emptyList())
    val roomFindings: StateFlow<List<com.rfwatch.core.cs.SweepFinding>> = _room.asStateFlow()

    /** The guided room sweep. Kept here so its result is still there after opening Hunt or turning the phone. */
    val roomSweep = RoomSweepSession(this, com.rfwatch.app.repo.locationIsOn(locationProvider.appContext))

    private val _cell = MutableStateFlow<CellAssessment?>(null)
    val cellAssessment: StateFlow<CellAssessment?> = _cell.asStateFlow()

    private val _cellHistory = MutableStateFlow<List<CellHistoryEntry>>(emptyList())
    val cellHistory: StateFlow<List<CellHistoryEntry>> = _cellHistory.asStateFlow()

    private val _cellHandovers = MutableStateFlow<List<CellHandover>>(emptyList())
    val cellHandovers: StateFlow<List<CellHandover>> = _cellHandovers.asStateFlow()
    private var lastServingEntry: CellHistoryEntry? = null

    @Volatile private var gnssMonitor = GnssIntegrityMonitor()
    private val _gnssIntegrity = MutableStateFlow<GnssAssessment?>(null)
    val gnssIntegrity: StateFlow<GnssAssessment?> = _gnssIntegrity.asStateFlow()

    private var rfEnvScorer = newRfEnvScorer()
    private fun newRfEnvScorer() = RfEnvironmentScorer(learningSamples = 12, historySize = 60)
    private val _rfEnv = MutableStateFlow<RfEnvSnapshot?>(null)
    val rfEnv: StateFlow<RfEnvSnapshot?> = _rfEnv.asStateFlow()
    @Volatile private var latestWifiApCount = 0
    /** Boot clock; 0 until a scan gave something. */
    @Volatile private var latestWifiScanMs = 0L
    private var lastRfEnvMs = 0L
    private var stillAt: GpsFix? = null
    private var stillSinceMs = 0L
    private val grownNetworks = HashMap<String, Long>()
    private val mobileSignal = com.rfwatch.app.scan.MobileSignal()

    private val _wifiPosture = MutableStateFlow<WifiPostureSummary?>(null)
    val wifiPosture: StateFlow<WifiPostureSummary?> = _wifiPosture.asStateFlow()

    val magReading: StateFlow<MagReading?> = magFieldScanner.reading
    val hasMagnetometer: Boolean get() = magFieldScanner.hasSensor
    fun startMagSweep() = magFieldScanner.start()
    fun stopMagSweep() = magFieldScanner.stop()
    fun resetMagBaseline() = magFieldScanner.resetBaseline()

    /** Whether the phone has stayed within [STILL_RADIUS_M] for [STILL_FOR_MS]. No position means no. */
    private fun isStill(elapsedMs: Long): Boolean {
        val here = fixHolder.current?.takeIf { it.accuracyM <= CELL_PLACE_MAX_ACC_M }
        val from = stillAt
        if (here == null || from == null || (here.speedMps ?: 0.0) > 1.0 ||
            com.rfwatch.core.geo.haversineM(from.lat, from.lon, here.lat, here.lon) > STILL_RADIUS_M
        ) {
            stillAt = here
            stillSinceMs = elapsedMs
        }
        return stillAt != null && elapsedMs - stillSinceMs >= STILL_FOR_MS
    }

    /** Called after Wi-Fi scans and tower readings; counts at most every [RF_ENV_INTERVAL_MS], so learning takes 2 minutes. */
    @Synchronized
    private fun updateRfEnv(nowMs: Long) {
        val elapsedMs = android.os.SystemClock.elapsedRealtime()
        if (lastRfEnvMs != 0L && elapsedMs - lastRfEnvMs < RF_ENV_INTERVAL_MS) return
        lastRfEnvMs = elapsedMs
        val canScan = locationProvider.isLocationOn()
        val bleOn = canScan && bleScanner.state.value == com.rfwatch.app.scan.BleScanState.SCANNING
        val wifiFresh = canScan && latestWifiScanMs != 0L && elapsedMs - latestWifiScanMs <= RF_ENV_WIFI_MAX_AGE_MS
        val mobile = mobileSignal.read(elapsedMs)
        _rfEnv.value = rfEnvScorer.update(
            bleCount = if (bleOn) liveContacts.values.count { it.band == Band.BLE && nowMs - it.lastSeenMs <= RF_ENV_BLE_WINDOW_MS } else null,
            wifiCount = if (wifiFresh) latestWifiApCount else null,
            cellSignalDbm = mobile.dbm,
            nowMs = nowMs,
            still = isStill(elapsedMs),
            cellMeasured = mobile.measured,
        )
    }

    @Volatile private var sweepTargetId: String? = null
    // Guided sweeps (no compass) supply the heading: degrees clockwise from the start direction.
    @Volatile private var guidedHeadingDeg: Double? = null
    private val sweepLock = Any()
    private val sweepHeadings = ArrayList<Double>()
    private val sweepRssi = ArrayList<Double>()
    private var sweepStepSamples = 0
    private val _sweepLive = MutableStateFlow<SweepLive?>(null)
    val sweepLive: StateFlow<SweepLive?> = _sweepLive.asStateFlow()

    @Volatile private var huntTargetId: String? = null
    // Debug-only hunt diagnostics (logcat RFWatchHunt).
    @Volatile private var lastHuntSampleMs = 0L
    @Volatile private var huntHits = 0
    @Volatile private var bleCallbacks = 0
    private val bleAddrsWindow = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val _scanHealth = MutableStateFlow(ScanHealth())
    val scanHealth: StateFlow<ScanHealth> = _scanHealth.asStateFlow()
    private val healthBleCount = java.util.concurrent.atomic.AtomicInteger()
    private val healthBleAddrs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val _hunt = MutableStateFlow<HuntSample?>(null)
    val hunt: StateFlow<HuntSample?> = _hunt.asStateFlow()

    private val _scanSession = MutableStateFlow(ScanSessionStatus())
    val scanSession: StateFlow<ScanSessionStatus> = _scanSession.asStateFlow()

    /** Hunt (hot/cold) mode: stream every RSSI reading from [deviceId]; null stops. */
    fun setHuntTarget(deviceId: String?) {
        huntTargetId = deviceId
        lastHuntSampleMs = 0L
        _hunt.value = null
    }


    /** Whether this phone can give a compass heading (needed for the continuous sweep). */
    val hasCompass: Boolean get() = headingProvider.hasCompass

    /**
     * Device inventory in discovery order (firstSeenMs DESC, id ASC), served from the in-memory
     * write-behind cache and republished after each flush. The cache is the only writer of the
     * devices table, so this matches the database without re-reading (and decrypting) the whole
     * table every few seconds. Seeded on first collection even when monitoring is stopped.
     */
    private val _devices = MutableStateFlow<List<DeviceEntity>?>(null)
    val deviceFlow: kotlinx.coroutines.flow.Flow<List<DeviceEntity>> = kotlinx.coroutines.flow.flow {
        if (_devices.value == null) withContext(ingestDispatcher) { ensureDeviceCache(); publishDevices() }
        emitAll(_devices.filterNotNull())
    }

    /** Snapshot the cache for the UI. Call on [ingestDispatcher] only (the cache is a plain map). */
    private fun publishDevices() {
        _devices.value = deviceCache.values.sortedWith(DISCOVERY_ORDER)
    }
    val alertFlow get() = database.alertDao().recent()
    val eventFlow get() = database.eventDao().recent()
    /** Newest saved result of each Protect check. */
    val latestChecks get() = database.eventDao().latestOfEach(CheckKinds.ALL)
    /** Newest saved fake Wi-Fi finding, or an empty list. */
    val latestFakeWifi get() = database.eventDao().latestOfEach(listOf("EVIL_TWIN"))

    suspend fun recentObservations(deviceId: String, limit: Int = 60) =
        database.observationDao().recentForDevice(deviceId, limit.coerceIn(1, 60))

    // Each session operation suspends in the database; without this a double tap starts two sessions.
    private val sessionMutex = Mutex()

    private suspend fun <T> withSession(block: suspend () -> T): T =
        withContext(ingestDispatcher) { sessionMutex.withLock { block() } }

    /** Start a named-by-time capture. Repeated taps return the existing active session. */
    suspend fun startScanSession(): Long = withSession {
        loadActiveSession()
        activeSessionId?.let { return@withSession it }
        val now = System.currentTimeMillis()
        val id = database.sessionDao().start(com.rfwatch.app.data.SessionEntity(startMs = now))
        activeSessionId = id
        _scanSession.value = ScanSessionStatus(id = id, startedAtMs = now, observationCount = 0)
        id
    }

    /** Finish and preserve the tagged observations as a completed session. */
    suspend fun saveScanSession(): Boolean = withSession {
        loadActiveSession()
        val id = activeSessionId ?: return@withSession false
        flushPending()
        val endedAt = System.currentTimeMillis()
        database.withTransaction {
            database.sessionDao().finish(id, endedAt)
            database.eventDao().insert(
                com.rfwatch.app.data.EventEntity(
                    kind = "SESSION_SAVED", timestampMs = endedAt,
                    detail = "Scan session saved · ${_scanSession.value.observationCount} observations",
                )
            )
        }
        activeSessionId = null
        _scanSession.value = ScanSessionStatus()
        true
    }

    /** Discard only the current session's tagged observations; global device inventory remains. */
    suspend fun clearScanSession(): Boolean = withSession {
        loadActiveSession()
        val id = activeSessionId ?: return@withSession false
        flushPending()
        database.withTransaction {
            database.observationDao().deleteForSession(id)
            database.sessionDao().delete(id)
        }
        activeSessionId = null
        _scanSession.value = ScanSessionStatus()
        true
    }

    /** Analyze co-movement on demand; no notification is raised from a tracker signature alone. */
    suspend fun analyzeFollower(deviceId: String): FollowerScore = analyzeFollower(deviceId, null)

    /** [knownTrack]: the user's own track when the caller already has it; else it is read for the device's history. */
    private suspend fun analyzeFollower(deviceId: String, knownTrack: List<UserPoint>?): FollowerScore = withContext(ingestDispatcher) {
        ensureDeviceCache()
        flushOrRetryLater() // with storage full, judge by what is stored rather than not at all
        val device = deviceCache[deviceId] ?: database.deviceDao().byId(deviceId)
        val observations = database.observationDao().recentGeoForDevice(deviceId, FOLLOWER_DEVICE_HISTORY_LIMIT)
            .asReversed()
            .filter { it.lat != null && it.lon != null && (it.gpsAccuracyM ?: 100.0) <= MAX_FIX_ACCURACY_M }
        val sightings = observations.map {
            Sighting(it.lat!!, it.lon!!, it.timestampMs, it.rssi)
        }
        val timeStart = sightings.firstOrNull()?.timestampMs ?: 0L
        val timeEnd = sightings.lastOrNull()?.timestampMs ?: 0L
        val rawTrack = if (sightings.isEmpty()) emptyList()
            else knownTrack?.filter { it.timestampMs in timeStart..timeEnd } ?: com.rfwatch.app.alerts.followerTrackSpan(timeStart, timeEnd, System.currentTimeMillis(), FOLLOWER_TRACK_MAX_MS)
                .let { userTrack(it.first, it.last) }
        val reducedTrack = FollowerScorer.reduceUserTrack(rawTrack)
        val exclusion = when {
            device?.isAllowlisted == true -> FollowerExclusion.ALLOWLISTED
            device?.isOwnDevice == true -> FollowerExclusion.OWN_DEVICE
            device?.mobility == "STATIONARY" -> FollowerExclusion.STATIONARY_INFRASTRUCTURE
            else -> FollowerExclusion.NONE
        }
        FollowerScorer.score(deviceId, sightings, reducedTrack, exclusion)
    }

    private suspend fun userTrack(from: Long, to: Long): List<UserPoint> =
        database.observationDao().userTrack(from, to, MAX_FIX_ACCURACY_M).map { UserPoint(it.lat, it.lon, it.timestampMs) }

    // ---- Home watch: learn the devices normally around home, flag concerning newcomers ----
    private var homeFence: com.rfwatch.app.data.GeofenceEntity? = null
    private var homeBaseline = HashMap<String, Int>()
    private var homeVisits = 0
    private var firstHomeVisitMs = 0L
    private var insideHome = false
    private var visitStartMs = 0L
    private val visitDevices = HashMap<String, Pair<Long, Int>>() // id -> (first heard ms, hits)
    private val homeStableWifiVisits = HashMap<String, MutableSet<Int>>()
    private val lastHomeAlertMs = HashMap<String, Long>()
    private val _home = MutableStateFlow(HomeStatus())
    val homeStatus: StateFlow<HomeStatus> = _home.asStateFlow()

    private var lastHomeFixMs = 0L

    /** Reads the saved Home when monitoring hasn't done it yet, so the screens can show it with scanning stopped. */
    suspend fun ensureHomeLoaded() {
        withContext(ingestDispatcher) { wipeGate.run { if (!_home.value.loaded) { ensureDeviceCache(); loadHome() } } }
    }

    /** Trackers, GPS units, cameras and the like that Home watch has heard at home, except the user's own. */
    suspend fun homeSeen(): List<HomeSeen> = withContext(ingestDispatcher) {
        ensureDeviceCache()
        val now = if (insideHome) visitDevices.filterValues { it.second >= HOME_BASELINE_MIN_HITS }.keys else emptySet()
        (homeBaseline.keys + now).mapNotNull { id ->
            val d = deviceCache[id]?.takeIf { homeConcerning(it) && !it.isOwnDevice && !it.isAllowlisted } ?: return@mapNotNull null
            HomeSeen(d, homeBaseline[id] ?: 0, id in now, notKnown = homeBaseline[id] == 0)
        }
    }

    /** Stops treating [ids] as normal at home, for good: they can alert until marked mine or trusted. False if Home is gone or being wiped. */
    suspend fun forgetAtHome(ids: Collection<String>): Boolean = withContext(ingestDispatcher + NonCancellable) {
        if (homeFence == null) return@withContext false
        val marked = com.rfwatch.core.cs.HomeRule.dontKnow(ids, homeBaseline)
        wipeGate.run {
            database.withTransaction { marked.forEach { (id, n) -> database.baselineDao().upsert(com.rfwatch.app.data.BaselineEntity(HOME_ID, id, n)) } }
            homeBaseline.putAll(marked)
            ids.forEach { id -> lastHomeAlertMs.remove(id); trackerIds.idFor(id)?.let { lastHomeAlertMs.remove(it) } }
            true
        } ?: false
    }

    private fun homeConcerning(d: DeviceEntity): Boolean =
        d.trackerType != null || runCatching { com.rfwatch.core.id.DeviceKind.valueOf(d.kind ?: "") }.getOrNull() in HOME_CONCERNING_KINDS

    private suspend fun loadHome() {
        val fence = database.geofenceDao().all().firstOrNull { it.id == HOME_ID }
        val rows = database.baselineDao().forGeofence(HOME_ID)
        homeFence = fence // after both reads: a fence without its visits would start learning from zero
        homeVisits = rows.firstOrNull { it.deviceId == VISITS_KEY }?.sessionsPresent ?: 0
        homeBaseline = HashMap(rows.filter { it.deviceId != VISITS_KEY }.associate { it.deviceId to it.sessionsPresent })
        val earliestBaselineDeviceMs = homeBaseline.keys.mapNotNull { deviceCache[it]?.firstSeenMs }.minOrNull()
        firstHomeVisitMs = listOfNotNull(firstHomeVisitMs.takeIf { it > 0L }, earliestBaselineDeviceMs).minOrNull() ?: 0L
        publishHome()
    }

    private fun publishHome(newDevice: String? = null) {
        _home.value = HomeStatus(
            isSet = homeFence != null, visitsLearned = homeVisits, inside = insideHome,
            newDevices = (if (newDevice != null) listOf(newDevice) else emptyList()) + _home.value.newDevices.take(9),
            loaded = true, lastFixMs = lastHomeFixMs,
            alertsFromMs = if (firstHomeVisitMs > 0L) firstHomeVisitMs + com.rfwatch.core.cs.HomeRule.MIN_LEARNING_MS else 0L,
        )
    }

    /** Set Home at the current GPS fix. Returns false without a usable fix. */
    suspend fun setHomeHere(): Boolean = withContext(ingestDispatcher) {
        val fix = fixHolder.current ?: return@withContext false
        if (fix.accuracyM > MAX_FIX_ACCURACY_M) return@withContext false
        val fence = com.rfwatch.app.data.GeofenceEntity(HOME_ID, "Home", fix.lat, fix.lon, HOME_RADIUS_M)
        val old = homeFence ?: database.geofenceDao().all().firstOrNull { it.id == HOME_ID }
        val keepBaseline = sameHome(old, fix.lat, fix.lon)
        database.withTransaction {
            // Devices learned at another address are not "normal" here, and its visit count would
            // make this home look learned already.
            if (!keepBaseline) database.baselineDao().deleteForGeofence(HOME_ID)
            database.geofenceDao().upsert(fence)
        }
        if (!keepBaseline) { homeBaseline.clear(); homeVisits = 0; lastHomeAlertMs.clear(); _home.value = HomeStatus() }
        val now = System.currentTimeMillis()
        // Setting the same home again keeps what was learned, so it must not stop alerts for another day either.
        if (!keepBaseline || firstHomeVisitMs == 0L) firstHomeVisitMs = now
        if (!keepBaseline || !insideHome) { visitStartMs = now; visitDevices.clear(); homeStableWifiVisits.clear() }
        homeFence = fence; insideHome = true; lastHomeFixMs = now
        publishHome()
        true
    }

    suspend fun clearHome() = withContext(ingestDispatcher) {
        database.withTransaction {
            database.geofenceDao().delete(HOME_ID)
            database.baselineDao().deleteForGeofence(HOME_ID)
        }
        homeFence = null; homeBaseline.clear(); homeVisits = 0; firstHomeVisitMs = 0L
        insideHome = false; visitDevices.clear(); homeStableWifiVisits.clear(); lastHomeAlertMs.clear()
        _home.value = HomeStatus(loaded = true)
    }

    private suspend fun onHomeFix(fix: GpsFix) {
        val fence = homeFence ?: return
        val inside = haversineM(fix.lat, fix.lon, fence.lat, fence.lon) <= fence.radiusM + fix.accuracyM.coerceAtMost(50.0)
        val now = System.currentTimeMillis()
        if (inside && !insideHome) {
            visitStartMs = now
            if (firstHomeVisitMs == 0L) firstHomeVisitMs = now
            visitDevices.clear()
        }
        try {
            if ((!inside && insideHome) || (inside && now - visitStartMs >= HOME_VISIT_ROLL_MS)) closeHomeVisit(now)
        } finally {
            // Also when the visit cannot be saved: tracker alerts stay off for as long as this says "home".
            if (inside && visitStartMs == 0L) visitStartMs = now
            if (inside && firstHomeVisitMs == 0L) firstHomeVisitMs = now
            lastHomeFixMs = now
            if (inside != insideHome || now - _home.value.lastFixMs !in 0..60_000L) { insideHome = inside; publishHome() }
        }
    }

    /** A home visit of ≥ [HOME_MIN_VISIT_MS] becomes one baseline session. */
    private suspend fun closeHomeVisit(now: Long) {
        try {
            if (now - visitStartMs >= HOME_MIN_VISIT_MS) {
                val visits = homeVisits + 1
                val seen = com.rfwatch.core.cs.HomeRule.learn(visitDevices.filterValues { it.second >= HOME_BASELINE_MIN_HITS }.keys, homeBaseline)
                // All or nothing: a visit counted without its devices would make them look new at home.
                database.withTransaction {
                    (seen + (VISITS_KEY to visits)).forEach { (id, n) -> database.baselineDao().upsert(com.rfwatch.app.data.BaselineEntity(HOME_ID, id, n)) }
                }
                homeVisits = visits
                homeBaseline.putAll(seen)
                publishHome()
            }
        } finally {
            // Also when it could not be saved: closing the same visit again at every location fix would
            // count it over and over, and devices heard after leaving would be learned as home ones.
            visitStartMs = now
            visitDevices.clear()
        }
    }

    private suspend fun onHomeDevice(id: String, device: DeviceEntity, rssi: Int, ts: Long, cooldownKey: String = id) {
        if (!insideHome || homeFence == null) return
        if (firstHomeVisitMs == 0L) firstHomeVisitMs = ts
        val (first, hits) = visitDevices[id] ?: (ts to 0)
        visitDevices[id] = first to hits + 1
        val learned = homeBaseline[id]
        val visitsHeard = learned ?: 0
        val decision = com.rfwatch.core.cs.HomeRule.decide(
            com.rfwatch.core.cs.HomeHearing(
                concerning = homeConcerning(device),
                stableWifi = device.band == Band.WIFI.name &&
                    id.substringBefore(':').toIntOrNull(16)?.let { !com.rfwatch.core.id.VendorDb.isLocallyAdministered(it) } == true,
                mineOrTrusted = device.isOwnDevice || device.isAllowlisted,
                hitsThisVisit = hits + 1, spanThisVisitMs = ts - first, rssi = rssi,
                visitsHeard = visitsHeard, visits = homeVisits, learningMs = ts - firstHomeVisitMs,
            ),
        )
        if (decision == com.rfwatch.core.cs.HomeRule.Decision.QUIET) return
        if (decision == com.rfwatch.core.cs.HomeRule.Decision.ALERT_IF_SEEN_BEFORE) {
            val seenVisits = homeStableWifiVisits.getOrPut(id) { HashSet() }
            seenVisits.add(homeVisits)
            if (maxOf(seenVisits.size, visitsHeard + 1) < HOME_STABLE_WIFI_MIN_VISITS) return
        }
        if (!cooledDown(ts, lastHomeAlertMs[cooldownKey], HOME_ALERT_COOLDOWN_MS)) return
        lastHomeAlertMs[cooldownKey] = ts
        val what = listOfNotNull(device.displayName, device.brand, device.model ?: device.category).distinct().joinToString(" · ").ifBlank { id }
        val detail = homeAlertDetail(what, hits + 1, (ts - first) / 60_000, rssi, learned, homeVisits, bluetooth = device.band == Band.BLE.name)
        alertManager.raise(AlertType.NEW_AT_HOME, titleFor(AlertType.NEW_AT_HOME), detail, null, 0.0, deviceId = id)
        saveRecord { database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = AlertType.NEW_AT_HOME.name, timestampMs = ts, deviceId = id, message = detail)) }
        saveRecord { database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "NEW_AT_HOME", timestampMs = ts, deviceId = id, detail = detail, lat = homeFence?.lat, lon = homeFence?.lon)) }
        publishHome(what)
    }

    private fun recordOwnLearnerSighting(id: String, ts: Long) {
        if (currentLearnerSessionStartMs == 0L) currentLearnerSessionStartMs = ts
        currentLearnerSessionDevices.add(id)
        rollOwnLearnerSession(ts)
    }

    private fun rollOwnLearnerSession(nowMs: Long) {
        if (currentLearnerSessionStartMs == 0L || nowMs - currentLearnerSessionStartMs < OWN_SESSION_ROLL_MS) return
        if (currentLearnerSessionDevices.isNotEmpty()) {
            ownLearnerSessions.add(com.rfwatch.core.cs.SessionPresence(currentLearnerSessionStartMs, currentLearnerSessionDevices.toSet()))
            val cutoff = nowMs - com.rfwatch.core.cs.OwnDeviceLearner.WINDOW_DAYS * 24 * 60 * 60_000L
            ownLearnerSessions.removeAll { it.startMs < cutoff }
            _ownDeviceCandidates.value = com.rfwatch.core.cs.OwnDeviceLearner.learn(ownLearnerSessions, nowMs)
                .filter { cand -> deviceCache[cand.deviceId]?.let { !it.isOwnDevice && !it.isAllowlisted } != false }
        }
        currentLearnerSessionStartMs = nowMs
        currentLearnerSessionDevices.clear()
    }

    private val _followers = MutableStateFlow<Map<String, FollowerScore>>(emptyMap())
    /** Devices currently judged to be travelling with the user (background check). */
    val followers: StateFlow<Map<String, FollowerScore>> = _followers.asStateFlow()
    private val lastFollowerAlertMs = HashMap<String, Long>()

    /**
     * Background follower check (AirGuard-style): only when the user has actually travelled,
     * score devices heard at several GPS-tagged places over the window with [FollowerScorer]
     * and alert on new followers. Own / trusted / stationary devices are excluded by the scorer.
     */
    private suspend fun checkFollowers(nowMs: Long) {
        val since = nowMs - FOLLOWER_WINDOW_MS
        val track = userTrack(since, nowMs)
        val reduced = FollowerScorer.reduceUserTrack(track)
        val travelled = reduced.zipWithNext().sumOf { (a, b) -> haversineM(a.lat, a.lon, b.lat, b.lon) }
        if (travelled < FollowerScorer.MIN_USER_TRAVEL_M) { _followers.value = emptyMap(); return }
        val candidates = database.observationDao().followerCandidates(since, nowMs, FOLLOWER_MIN_HITS, FollowerScorer.MIN_SPAN_MS, FOLLOWER_CANDIDATE_LIMIT)
        val found = HashMap<String, FollowerScore>()
        for (row in candidates) {
            val score = analyzeFollower(row.deviceId, track)
            if (!score.isFollower) continue
            found[row.deviceId] = score // the screen lists all; alerts and the log leave out passers-by
            val device = deviceCache[row.deviceId]
            val law = device?.kind == com.rfwatch.core.id.DeviceKind.LAW_ENFORCEMENT.name
            val known = law || device?.trackerType != null || device?.classification == "TRACKER"
            if (!com.rfwatch.app.alerts.followerHeardLongEnough(device?.band ?: "", row.deviceId, known, row.lastMs - row.firstMs)) continue
            if (!com.rfwatch.app.alerts.followerAlertDue(nowMs, lastFollowerAlertMs[row.deviceId], row.lastMs, FOLLOWER_ALERT_COOLDOWN_MS)) continue
            lastFollowerAlertMs[row.deviceId] = nowMs
            val type = com.rfwatch.app.alerts.followerAlertType(law, alertManager.lawAlertsEnabled())
            // With police alerts off, name such a device by its address only: its name and type may say police.
            val what = if (law && type == AlertType.POSSIBLE_FOLLOWER) "Device ${row.deviceId}"
                else listOfNotNull(device?.displayName, device?.brand, device?.model ?: device?.category).distinct().joinToString(" · ").ifBlank { row.deviceId }
            val detail = "$what — heard at ${score.distinctLocations} places ${"%.1f".format(score.maxSeparationM / 1000)} km apart over " +
                "${score.spanMs / 60_000} min while you travelled ${"%.1f".format(score.userTravelM / 1000)} km. If it's yours, mark it Mine."
            alertManager.raise(type, titleFor(type), detail, null, score.score, speak = alertManager.lawSpeakEnabled(), deviceId = row.deviceId)
            saveRecord { database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = type.name, timestampMs = nowMs, deviceId = row.deviceId, message = detail, confidence = score.score)) }
            val last = score.timeline.lastOrNull()
            saveRecord { database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "FOLLOWER", timestampMs = nowMs, deviceId = row.deviceId, detail = detail, lat = last?.lat, lon = last?.lon)) }
        }
        _followers.value = found
    }

    private val _drones = MutableStateFlow<Map<String, DroneTrack>>(emptyMap())
    /** Drones heard recently (Remote ID position / pilot position when broadcast). */
    val drones: StateFlow<Map<String, DroneTrack>> = _drones.asStateFlow()
    private val droneCooldown = LoudAwareCooldown(DRONE_ALERT_COOLDOWN_MS)

    /**
     * [loud] = Remote ID / DroneID broadcasts (a drone in the air): heads-up alert as before.
     * Signature-only hits (maker OUI, default SSID, ground station) are listed and logged
     * quietly — the same OUIs/company IDs also cover cameras, gimbals, car kits and chargers.
     */
    private suspend fun onDrone(id: String, info: com.rfwatch.core.id.RemoteIdInfo, rssi: Int, ts: Long, source: String, loud: Boolean = true) {
        val key = info.serial ?: id
        val merged = (_drones.value[key]?.info?.merge(info)) ?: info
        _drones.value = (_drones.value + (key to DroneTrack(key, merged, rssi, ts, source)))
            .filterValues { ts - it.lastSeenMs < DRONE_TTL_MS }
        if (!droneCooldown.allow(key, ts, loud)) return
        val me = fixHolder.current
        fun distTo(lat: Double?, lon: Double?) = if (me == null || lat == null || lon == null) null
            else com.rfwatch.core.geo.haversineM(me.lat, me.lon, lat, lon)
        val droneDist = distTo(merged.lat, merged.lon)
        val pilotDist = distTo(merged.operatorLat, merged.operatorLon)
        val opLat = merged.operatorLat
        val opLon = merged.operatorLon
        val pilotDir = if (me != null && opLat != null && opLon != null) {
            val e = com.rfwatch.core.geo.LocalFrame(me.lat, me.lon).toEnu(opLat, opLon)
            listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((com.rfwatch.core.geo.bearingDeg(e.east, e.north) / 45.0 + 0.5).toInt()) % 8]
        } else null
        val detail = listOfNotNull(
            merged.serial?.let { "ID $it" } ?: "no Remote ID ($source)",
            droneDist?.let { "drone ~${it.toInt()} m away" },
            merged.heightAglM?.let { "${it.toInt()} m up" } ?: merged.altitudeM?.let { "alt ${it.toInt()} m" },
            pilotDist?.let { "pilot ~${it.toInt()} m ${pilotDir ?: ""}".trim() },
            "$rssi dBm",
        ).joinToString(" · ")
        if (loud) alertManager.raise(AlertType.DRONE_NEARBY, titleFor(AlertType.DRONE_NEARBY), detail, null, 0.0)
        saveRecord {
            database.alertDao().insert(
                com.rfwatch.app.data.AlertEntity(type = AlertType.DRONE_NEARBY.name, timestampMs = ts, deviceId = id, message = detail),
            )
        }
        saveRecord {
            database.eventDao().insert(
                com.rfwatch.app.data.EventEntity(kind = "DRONE", timestampMs = ts, deviceId = id, detail = detail, lat = merged.lat ?: me?.lat, lon = merged.lon ?: me?.lon),
            )
        }
    }

    private val _positions = MutableStateFlow<Map<String, com.rfwatch.core.df.CentroidEstimate>>(emptyMap())
    /** RSSI-weighted position estimates for devices on the Radar (refreshed while it is visible). */
    val positions: StateFlow<Map<String, com.rfwatch.core.df.CentroidEstimate>> = _positions.asStateFlow()

    /** Recompute RSSI-centroid positions for [ids] from their recent GPS-tagged observations. */
    suspend fun refreshPositions(ids: Collection<String>) {
        val next = HashMap<String, com.rfwatch.core.df.CentroidEstimate>()
        for (id in ids.take(POSITION_DEVICE_LIMIT)) {
            val obs = database.observationDao().recentGeoForDevice(id, POSITION_SAMPLE_LIMIT).map { it.toRadioObservation() }
            com.rfwatch.core.df.RssiCentroidLocator.estimate(obs)?.let { next[id] = it }
        }
        _positions.value = next
    }

    /** Logs a finished skimmer check (all results, verbose) and alerts on HIGH findings. */
    suspend fun logSkimmerCheck(results: List<com.rfwatch.core.cs.SkimmerAssessment>, devicesSeen: Int) {
        wipeGate.run {
            val now = System.currentTimeMillis()
            val fix = fixHolder.current
            val high = results.filter { it.level == com.rfwatch.core.cs.SkimmerLevel.HIGH }
            val summary = "Skimmer check: $devicesSeen Bluetooth devices, ${high.size} high, " +
                "${results.count { it.level == com.rfwatch.core.cs.SkimmerLevel.MEDIUM }} medium. " +
                results.filter { it.level != com.rfwatch.core.cs.SkimmerLevel.LOW }.joinToString(" | ") {
                    "${it.level} ${it.score}/100 ${it.address} \"${it.name ?: "(no name)"}\": ${it.reasons.joinToString("; ")}"
                }
            fun detailOf(a: com.rfwatch.core.cs.SkimmerAssessment) =
                "${a.address} \"${a.name ?: "(no name)"}\" scored ${a.score}/100 — ${a.reasons.joinToString("; ")}"
            // Alerts first: a full phone must not cost the user the warning. The caller reports a failed save.
            high.forEach { a ->
                alertManager.raise(AlertType.SKIMMER_SUSPECTED, titleFor(AlertType.SKIMMER_SUSPECTED), detailOf(a), null, a.score / 100.0)
            }
            database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "SKIMMER_CHECK", timestampMs = now, detail = summary, lat = fix?.lat, lon = fix?.lon))
            high.forEach { a ->
                database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = AlertType.SKIMMER_SUSPECTED.name, timestampMs = now, deviceId = a.address, message = detailOf(a)))
            }
        }
    }

    /**
     * Records a spyware check in the event log. No notification, sound or on-screen alert: spyware that reads
     * notifications would see it was found, and the person is already looking at the result.
     */
    suspend fun logSpywareScan(report: com.rfwatch.core.cs.spy.ScanReport) {
        val line = com.rfwatch.core.cs.spy.SpywareLog.line(report)
        wipeGate.run {
            database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "STALKERWARE_SCAN", timestampMs = report.atMs, detail = line))
            if (report.known.isNotEmpty()) {
                database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = AlertType.STALKERWARE.name, timestampMs = report.atMs, deviceId = null, message = line))
            }
        }
    }

    /** Saves a finished check ([kind] from [CheckKinds]) with where it was run. Only for checks that really ran. */
    suspend fun logCheck(kind: String, detail: String) {
        require(kind in CheckKinds.ALL) { kind }
        wipeGate.run {
            val fix = fixHolder.current
            database.eventDao().insert(
                com.rfwatch.app.data.EventEntity(kind = kind, timestampMs = System.currentTimeMillis(), detail = detail, lat = fix?.lat, lon = fix?.lon),
            )
        }
    }

    /** Logs an ultrasonic check's result (with location) to the event log. */
    suspend fun logUltrasonicCheck(r: com.rfwatch.core.cs.UltrasonicResult) =
        logCheck(CheckKinds.ULTRASONIC, "Ultrasonic check: " + r.summary())

    /** Evidence report share intent (all alerts, or one device's full history). */
    suspend fun evidenceIntent(context: android.content.Context, deviceId: String?): android.content.Intent {
        withContext(ingestDispatcher) { flushPending() }
        return com.rfwatch.app.export.EvidenceExporter.export(context, database, deviceId)
    }

    /** Sightings + both position estimates for one device's locate chart. */
    suspend fun locateData(deviceId: String): LocateData {
        val rows = database.observationDao().recentGeoForDevice(deviceId, LOCATE_SAMPLE_LIMIT)
        val obs = rows.map { it.toRadioObservation() }
        return LocateData(
            sightings = mergeSightings(rows),
            centroid = com.rfwatch.core.df.RssiCentroidLocator.estimate(obs),
            driveBy = _contacts.value[deviceId]?.estimate,
        )
    }

    private fun DeviceEntity.summary() = com.rfwatch.core.cs.DeviceSummary(
        id = id, band = band, mac = lastMac ?: id, name = displayName, brand = brand, model = model, kind = kind,
        firstSeenMs = firstSeenMs, lastSeenMs = lastSeenMs, lastRssi = lastRssi,
    )

    /** "Probably the same device as …" hints for one device (display only — nothing is merged). */
    suspend fun sameDeviceHints(id: String): List<Pair<com.rfwatch.core.cs.SameDeviceHint, DeviceEntity>> {
        val devices = withContext(ingestDispatcher) { flushPending(); ensureDeviceCache(); deviceCache.values.toList() }
        return withContext(Dispatchers.Default) {
            val byId = devices.associateBy { it.id }
            val target = byId[id]?.summary() ?: return@withContext emptyList()
            val all = devices.map { it.summary() }
            val firsts = firstSignalsNeeded(target, all).associateWith { database.observationDao().firstRssi(it) }
            com.rfwatch.core.cs.SameDeviceHints.forDevice(target, all) { firsts[it] }
                .mapNotNull { h -> byId[h.otherId]?.let { h to it } }
        }
    }

    @Volatile private var sameDeviceCountLogged = false

    /** Debug: how many same-device hint pairs the whole inventory produces (sanity check vs rotations measured). */
    private suspend fun sameDeviceHintCounts(devices: List<DeviceEntity>): String {
        val all = devices.map { it.summary() }
        val firstCache = HashMap<String, Int?>()
        var probably = 0; var possibly = 0; var ble = 0; var wifi = 0
        for (t in all) {
            com.rfwatch.core.cs.SameDeviceHints.rotationCandidates(t, all).forEach { if (it !in firstCache) firstCache[it] = database.observationDao().firstRssi(it) }
            com.rfwatch.core.cs.SameDeviceHints.forDevice(t, all) { firstCache[it] }.filter { it.otherId > t.id }.forEach {
                if (it.strength == com.rfwatch.core.cs.HintStrength.PROBABLY) probably++ else possibly++
                if (t.band == "BLE") ble++ else wifi++
            }
        }
        return "SAME-DEVICE hints: ${probably + possibly} pairs ($probably probably, $possibly possibly; BLE $ble, Wi-Fi $wifi) over ${all.size} devices"
    }

    /** Debug diagnostic (logcat tag RFWatchDup): where Map/Locate duplicates come from. Counts only. */
    suspend fun logDuplicateReport() {
        val devices = withContext(ingestDispatcher) { flushPending(); ensureDeviceCache(); deviceCache.values.toList() }
        val sample = devices.sortedByDescending { it.seenCount }.take(5)
        val locate = sample.associateWith { database.observationDao().recentGeoForDevice(it.id, LOCATE_SAMPLE_LIMIT) }
        withContext(kotlinx.coroutines.Dispatchers.Default) {
            DuplicateReport.analyze(devices, locate).lines().forEach { android.util.Log.i("RFWatchDup", it) }
            // Whole-inventory pass (thousands × thousands): once per process, off the main thread.
            if (!sameDeviceCountLogged) {
                sameDeviceCountLogged = true
                android.util.Log.i("RFWatchDup", sameDeviceHintCounts(devices))
            }
        }
    }

    /**
     * Debug diagnostic (logcat tag RFWatchId): BLE devices that still have no specific identity,
     * grouped by payload signature (company IDs + 16-bit services + first payload bytes), each with
     * a sample of the stored raw advert re-run through today's fingerprinter. Drives decoder work.
     */
    @Volatile private var idReportLogged = false

    suspend fun logIdReport() {
        if (idReportLogged) return
        idReportLogged = true
        val devices = withContext(ingestDispatcher) { flushPending(); ensureDeviceCache(); deviceCache.values.toList() }
        withContext(kotlinx.coroutines.Dispatchers.Default) {
            val ble = devices.filter { it.band == Band.BLE.name }
            val weak = ble.filter { it.displayName.isNullOrBlank() && it.nickname.isNullOrBlank() }
            data class Row(val sig: String, val d: DeviceEntity, val hex: String?, val fp: com.rfwatch.core.id.Fingerprint?)
            val rows = weak.map { d ->
                val hex = d.radioDetails?.substringAfter("Raw advertisement hex: ", "")?.substringBefore(" ")?.takeIf { it.isNotEmpty() }
                val adv = hex?.let { runCatching { com.rfwatch.core.cs.AdvParser.fromRawAdvBytes(com.rfwatch.core.cs.AdvParser.hex(it), d.id, d.lastRssi, d.lastSeenMs) }.getOrNull() }
                val fp = adv?.let { com.rfwatch.core.id.BleFingerprinter.fingerprint(it, null) }
                val sig = if (adv == null) "nohex" else buildString {
                    append(adv.manufacturerData.keys.sorted().joinToString(",") { c -> "%04X:%s".format(c, com.rfwatch.core.math.Hex.upper(adv.manufacturerData.getValue(c).take(2).toByteArray())) })
                    append("|").append(adv.serviceUuids16.sorted().joinToString(",") { "%04X".format(it) })
                    adv.appearance?.let { append("|app=%04X".format(it)) }
                }
                Row(sig, d, hex, fp)
            }
            android.util.Log.i("RFWatchId", "BLE total=${ble.size} nameless=${weak.size} model=${ble.count { it.model != null }} " +
                "kinds=${ble.groupingBy { it.kind }.eachCount().entries.sortedByDescending { it.value }.joinToString { "${it.key}=${it.value}" }}")
            val dayAgo = System.currentTimeMillis() - 86_400_000L
            devices.filter { it.lastSeenMs >= dayAgo }.mapNotNull { d ->
                val k = d.kind?.let { runCatching { com.rfwatch.core.id.DeviceKind.valueOf(it) }.getOrNull() } ?: com.rfwatch.core.id.DeviceKind.UNKNOWN
                if (com.rfwatch.app.ui.isThreat(d, k) || k == com.rfwatch.core.id.DeviceKind.DRONE) "${d.classification}|$k|${d.trackerType}|${d.model ?: d.category}" else null
            }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(20)
                .forEach { android.util.Log.i("RFWatchId", "24h threat/drone n=${it.value} ${it.key}") }
            // Drone-named / drone-kind devices: every stored hearing (debug investigation aid).
            devices.filter { d -> d.displayName?.contains("drone", true) == true || d.kind == com.rfwatch.core.id.DeviceKind.DRONE.name }.forEach { d ->
                val obs = database.observationDao().forDevice(d.id)
                android.util.Log.i("RFWatchDrone", "DEV ${d.id} name=${d.displayName} band=${d.band} first=${d.firstSeenMs} last=${d.lastSeenMs} obs=${obs.size} wifi=${d.wifiBand}/${d.wifiSecurity}")
                obs.forEach { o -> android.util.Log.i("RFWatchDrone", "OBS ${d.id} t=${o.timestampMs} rssi=${o.rssi} lat=${o.lat} lon=${o.lon} acc=${o.gpsAccuracyM}") }
            }
            android.util.Log.i("RFWatchId", "nameless now: unknownKind=${rows.count { it.fp?.kind == com.rfwatch.core.id.DeviceKind.UNKNOWN }} withModel=${rows.count { it.fp?.model != null }}")
            rows.groupBy { it.sig }.entries.sortedByDescending { it.value.size }.take(80).forEach { (sig, group) ->
                val r = group.first()
                android.util.Log.i("RFWatchId", "n=${group.size} sig=$sig kind=${r.fp?.kind} model=${r.fp?.model} brand=${r.fp?.brand} ev=${r.fp?.evidence} hex=${r.hex?.take(124)}")
            }
        }
    }

    /** Debug diagnostic (logcat tag RFWatchRadar): which gate keeps each Radar device off the plot. */
    @Volatile private var radarReportLogged = false

    suspend fun logRadarReport(ids: List<String>) {
        if (radarReportLogged || ids.isEmpty()) return
        radarReportLogged = true
        withContext(ingestDispatcher) { flushPending(); ensureDeviceCache() }
        val since = System.currentTimeMillis() - 12 * 60 * 60_000L
        val good = 20.0
        val rows = ids.mapIndexed { i, id ->
            val dev = deviceCache[id]
            val window = database.observationDao().recentGeoForDevice(id, POSITION_SAMPLE_LIMIT).map { it.toRadioObservation() }
            val day = database.observationDao().geoForDeviceSince(id, since).map { it.toRadioObservation() }
            val label = dev?.nickname ?: dev?.displayName ?: listOfNotNull(dev?.brand, dev?.kind).joinToString(" ").ifBlank { id.takeLast(5) }
            RadarReport.row(label, dev?.band ?: "?", i >= POSITION_DEVICE_LIMIT, window, day, good)
        }
        RadarReport.lines(rows, database.observationDao().geoAccuraciesSince(since), good).forEach { android.util.Log.i("RFWatchRadar", it) }
    }

    /** Refresh a bounded set of live motion/location fits while the online map is visible. */
    suspend fun refreshMapEstimates() {
        val candidates = database.deviceDao().recentMapped(MAP_ESTIMATE_DEVICE_LIMIT)
        for (device in candidates) {
            val observations = database.observationDao()
                .recentGeoForDevice(device.id, MAP_ESTIMATE_SAMPLE_LIMIT)
                .map { it.toRadioObservation() }
            if (observations.count { it.fix != null } < com.rfwatch.core.df.DriveByEstimator.MIN_SAMPLES) continue
            val previous = _contacts.value[device.id] ?: continue
            val estimate = DriveByEstimator.estimate(
                observations, fixHolder.current, System.currentTimeMillis(), previous.estimate,
            )
            _contacts.update { current ->
                val contact = current[device.id] ?: return@update current
                current + (device.id to contact.copy(estimate = estimate))
            }
        }
    }

    /**
     * Starts the scan collectors on [scope]. Repeated calls (every service start request)
     * are ignored while the previous collectors are still running; once that scope is
     * cancelled a later call starts afresh.
     */
    fun startMonitoring(scope: CoroutineScope) {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch(ingestDispatcher) { runMonitoring(this) }
    }

    private suspend fun runMonitoring(scope: CoroutineScope) {
        // First: it must also report a start that is held up below.
        _scanProblem.value = null
        val problemHold = com.rfwatch.app.monitor.ProblemHold()
        scope.launch {
            while (isActive) {
                val problem = com.rfwatch.app.monitor.monitorProblem(locationProvider.isLocationOn(), bleScanner.mayScan(), bleScanner.state.value)
                _scanProblem.value = problemHold.update(problem, android.os.SystemClock.elapsedRealtime())
                publishStatus()
                delay(SCAN_PROBLEM_CHECK_MS)
            }
        }
        // Without the saved "mine" and "trusted" marks scanning would raise false alarms, so it waits for them.
        retryStorage(STORAGE_RETRY_MS) { ensureDeviceCache() }
        // Seed the evil-twin detector only with Wi-Fi networks that have known security. Most recently
        // heard last: over its size limit the detector forgets the names it was given first.
        deviceCache.values.filter {
            it.band == Band.WIFI.name &&
                !it.displayName.isNullOrBlank() &&
                !it.wifiSecurity.isNullOrBlank() &&
                it.wifiSecurity != "Unknown"
        }.sortedBy { it.lastSeenMs }.also { known ->
            // What was reported as a fake must not come back as one of the network's own access points, so scanning
            // waits for the alerts as well.
            var reported: Map<String?, List<String>> = emptyMap()
            retryStorage(STORAGE_RETRY_MS) {
                reported = database.alertDao().ofType(AlertType.EVIL_TWIN.name).groupBy({ it.deviceId }, { it.message })
            }
            evilTwin.seed(
                known.map {
                    com.rfwatch.core.cs.StoredAp(
                        it.displayName!!, it.id, it.wifiSecurity!!, it.firstSeenMs, it.observedLat, it.observedLon, it.wifiBand,
                        marked = it.isOwnDevice || it.isAllowlisted, alerts = reported[it.id].orEmpty(),
                    )
                },
                System.currentTimeMillis(),
            )
        }
        // Taken before this run adds rows stamped with a clock that may be wrong.
        newestAtStartMs = deviceCache.values.maxOfOrNull { it.lastSeenMs } ?: 0L
        // Not worth holding up scanning for, but one failed read must not leave Home watch off for the whole run.
        if (runCatching { loadHome() }.isFailure) scope.launch {
            do delay(STORAGE_RETRY_MS) while (runCatching { wipeGate.run { loadHome() } }.isFailure)
        }
        retryStorage(STORAGE_RETRY_MS) { sessionMutex.withLock { loadActiveSession() } }
        scope.launch {
            try {
                while (isActive) {
                    delay(FLUSH_INTERVAL_MS)
                    flushOrRetryLater()
                }
            } finally {
                withContext(NonCancellable) { flushOrRetryLater() }
            }
        }
        scope.launch {
            while (isActive) {
                delay(CONTACT_PUBLISH_INTERVAL_MS)
                pruneLiveCaches(System.currentTimeMillis())
                publishContacts()
                publishRoom(System.currentTimeMillis())
            }
        }
        scope.launch {
            delay(RETENTION_FIRST_RUN_MS)
            while (isActive) {
                runCatching { wipeGate.run { purgeExpired() } }
                delay(RETENTION_INTERVAL_MS)
            }
        }
        scope.launch {
            while (isActive) {
                delay(FOLLOWER_CHECK_INTERVAL_MS)
                val nowMs = System.currentTimeMillis()
                rollOwnLearnerSession(nowMs)
                runCatching { wipeGate.run { checkFollowers(nowMs) } }
            }
        }
        scope.launch {
            while (isActive) {
                delay(LAW_TICK_MS)
                skipStorageErrors { wipeGate.run { handleLawAction(lawTracker.tick(System.currentTimeMillis())) } }
            }
        }
        scope.launch {
            locationProvider.fixes(
                onGnssStatus = { snap ->
                    gnssMonitor.updateStatus(snap)
                    _gnssIntegrity.value = gnssMonitor.snapshot(snap.timestampMs)
                },
                onRawFix = { sample ->
                    _gnssIntegrity.value = gnssMonitor.updateFix(sample)
                },
            ).collectGated { fix ->
                fixHolder.update(fix)
                _userLocation.value = fix
                headingProvider.updateFix(fix)
                if (walkTrackBuilder.add(com.rfwatch.core.map.GeoLocation(fix.lat, fix.lon, fix.accuracyM), fix.timestampMs, gps = fix.provider != "network")) {
                    _walkTrack.value = walkTrackBuilder.segments()
                }
                runCatching { onHomeFix(fix) }
            }
        }
        scope.launch {
            try {
                headingProvider.headings().collect { h ->
                    _heading.value = h
                    h.deg?.let { deg -> radarTracker.observeHeading(deg, System.currentTimeMillis()) }
                }
            } finally {
                _heading.value = NO_HEADING_YET // monitoring stopped: the last direction is no longer live
            }
        }
        scope.launch {
            scope.launch {
                while (true) {
                    kotlinx.coroutines.delay(10_000)
                    _scanHealth.value = _scanHealth.value.copy(
                        blePerMin = healthBleCount.getAndSet(0) * 6, bleDevices = healthBleAddrs.size, updatedMs = System.currentTimeMillis(),
                    )
                    healthBleAddrs.clear()
                }
            }
            if (com.rfwatch.app.BuildConfig.DEBUG) scope.launch {
                while (true) {
                    kotlinx.coroutines.delay(10_000)
                    val t = huntTargetId
                    android.util.Log.i("RFWatchHunt", "10s: ble callbacks=$bleCallbacks addrs=${bleAddrsWindow.size} targetHits=$huntHits target=$t state=${bleScanner.state.value} stallRestarts=${bleScanner.stallRestarts.value}")
                    bleCallbacks = 0; huntHits = 0; bleAddrsWindow.clear()
                }
            }
            bleScanner.scan().collectGated { sighting ->
                val adv = sighting.advertisement
                healthBleCount.incrementAndGet(); healthBleAddrs.add(adv.address)
                if (com.rfwatch.app.BuildConfig.DEBUG) { bleCallbacks++; bleAddrsWindow.add(adv.address) }
                _heading.value.deg?.let { deg -> radarTracker.observe(adv.address, adv.rssi, deg, adv.timestampMs) }
                val pubAddr = com.rfwatch.core.id.Vendors.maybePublic(adv.address)
                // Feed raw unthrottled BLE adverts into Hunt's cadence/flood/Axon-burst analyzer.
                runCatching {
                    val cadenceFindings = cadenceAnalyzer.observe(adv.address, adv.timestampMs, adv.rssi, adv, sighting.deviceName ?: adv.localName, pubAddr)
                    for (cf in cadenceFindings) {
                        when (cf.kind) {
                            "ble_spam" -> onCadenceBleSpam(cf.key, cf.title, cf.detail, adv.timestampMs)
                            "police_ble" -> if (deviceCache[adv.address]?.let { it.isOwnDevice || it.isAllowlisted } != true) {
                                onLawHit(adv.address, cf.title, Threat.PRIORITY, adv.rssi, adv.timestampMs, "axon")
                                observeKitFinding(cf, adv.timestampMs)
                            }
                        }
                    }
                }
                // Most adverts repeat byte-for-byte; reuse the parse/fingerprint/details from the
                // last identical advert of this address and only rebuild when the payload changes.
                val parseKey = "${sighting.rawAdvertisingHex}|${sighting.deviceName}|${sighting.connectable}|${sighting.legacyAdvertisement}"
                val cachedParse = bleParseCache[adv.address]?.takeIf { it.key == parseKey }
                val match = if (cachedParse != null) cachedParse.match else TrackerParser.parse(adv)
                val facts = DeviceFacts(
                    mac = adv.address,
                    ssid = null,
                    name = sighting.deviceName,
                    companyIds = adv.manufacturerData.keys,
                    serviceUuids = adv.serviceUuids16,
                    rssi = adv.rssi,
                )
                var mergedRid: com.rfwatch.core.id.RemoteIdInfo? = liveRemoteIds[adv.address]
                adv.serviceData16[com.rfwatch.core.id.RemoteIdParser.BLE_SERVICE_UUID]
                    ?.let { com.rfwatch.core.id.RemoteIdParser.parseBleServiceData(it) }
                    ?.let { parsed ->
                        mergedRid = mergedRid?.merge(parsed) ?: parsed
                        liveRemoteIds[adv.address] = mergedRid!!
                        onDrone(adv.address, mergedRid!!, adv.rssi, adv.timestampMs, "Bluetooth Remote ID")
                    }
                if (cachedParse != null) {
                    // Unchanged payload: previous radioDetails stay on the row (null = keep).
                    onDevice(
                        adv.address, Band.BLE, sighting.deviceName ?: cachedParse.fingerprint.name,
                        adv.rssi, adv.timestampMs, facts, match, null, cachedParse.fingerprint,
                        huntBle = cachedParse.huntBle, phy = sighting.phy, txPower1m = cachedParse.txPower1m,
                        rawAdvHex = sighting.rawAdvertisingHex, remoteId = mergedRid,
                    )
                    return@collectGated
                }
                val addressType = com.rfwatch.core.id.AdvDecoder.classifyAddress(adv.address)
                val manufacturerData = adv.manufacturerData.toSortedMap().map { (companyId, bytes) ->
                    "0x${companyId.toString(16).uppercase().padStart(4, '0')}=${com.rfwatch.core.math.Hex.upper(bytes)}"
                }
                val fingerprint = com.rfwatch.core.id.BleFingerprinter.fingerprint(adv, sighting.deviceName)
                val huntBle = runCatching { com.rfwatch.core.id.Makers.ble(adv, adv.address, sighting.deviceName ?: fingerprint.name, pubAddr) }.getOrNull()
                val txPower1m = com.rfwatch.core.id.AdvDecoder.calibratedTxPower1m(adv)
                bleParseCache[adv.address] = BleParse(parseKey, match, fingerprint, huntBle, txPower1m)
                val radioDetails = buildList {
                    add("BLE address ${adv.address}")
                    add(addressType)
                    add("Advertised name ${sighting.deviceName ?: "none"}")
                    huntBle?.takeIf { it.detail.isNotBlank() }?.let { add("Database match: ${it.label} (${it.detail})") }
                    add("Identification evidence: ${fingerprint.evidence}")
                    txPower1m?.let { add("Calibrated TX @ 1 m: $it dBm") }
                    add("Manufacturer data ${manufacturerData.ifEmpty { listOf("none") }.joinToString(", ")}")
                    add("16-bit service IDs ${adv.serviceUuids16.sorted().joinToString(", ") { "0x${it.toString(16).uppercase().padStart(4, '0')}" }.ifEmpty { "none" }}")
                    add("All service UUIDs ${sighting.serviceUuids.joinToString(", ").ifEmpty { "none" }}")
                    add("Service-data UUIDs ${sighting.serviceDataUuids.joinToString(", ").ifEmpty { "none" }}")
                    add("${if (sighting.connectable) "Connectable" else "Not connectable"} · ${sighting.phy} · ${if (sighting.legacyAdvertisement) "legacy" else "extended"} · ${sighting.payloadLength} bytes")
                    add("Raw advertisement hex: ${sighting.rawAdvertisingHex}")
                }.joinToString(" · ")
                onDevice(
                    adv.address, Band.BLE, sighting.deviceName ?: fingerprint.name, adv.rssi, adv.timestampMs,
                    facts, match, radioDetails, fingerprint,
                    huntBle = huntBle, phy = sighting.phy, txPower1m = txPower1m,
                    rawAdvHex = sighting.rawAdvertisingHex, remoteId = mergedRid,
                )
            }
        }
        scope.launch {
            wifiScanner.scans().collectGated { list ->
                val nowMs = System.currentTimeMillis()
                val apSamples = list.map { s ->
                    WifiApSample(
                        bssid = s.bssid,
                        ssid = s.facts.ssid,
                        capabilities = s.capabilities,
                        freqMhz = s.frequencyMhz,
                        rssiDbm = s.facts.rssi,
                    )
                }
                // An empty list usually means Android refused the scan, so it is not taken for "no Wi-Fi here".
                if (list.isNotEmpty()) {
                    latestWifiApCount = list.size
                    latestWifiScanMs = android.os.SystemClock.elapsedRealtime()
                    val here = fixHolder.current?.takeIf { it.accuracyM <= CELL_PLACE_MAX_ACC_M }
                    val twins = evilTwin.observeScan(
                        list.map { s ->
                            com.rfwatch.core.cs.ScannedAp(
                                s.facts.ssid, s.bssid, com.rfwatch.core.id.WifiFingerprinter.security(s.capabilities).label,
                                com.rfwatch.core.id.WifiFingerprinter.band(s.frequencyMhz),
                            )
                        },
                        nowMs, here?.lat, here?.lon,
                    )
                    twins.newButOrdinary.forEach { grownNetworks[it] = nowMs }
                    grownNetworks.values.removeAll { nowMs - it !in 0..GROWN_NETWORK_KEEP_MS }
                    _wifiPosture.value = WifiPostureAnalyzer.analyze(apSamples, nowMs).copy(grownNetworks = grownNetworks.keys.sorted())
                    // A lost password first, so that it is the one that sounds.
                    twins.alerts.sortedByDescending { it.securityDropped }.forEach { d ->
                        onEvilTwin(d, d.suspect.bssid, list.firstOrNull { it.bssid.equals(d.suspect.bssid, ignoreCase = true) }?.facts?.rssi ?: 0, nowMs)
                    }
                    _scanHealth.value = _scanHealth.value.copy(lastWifiScanMs = nowMs)
                    val anchor = HashMap<String, Int>()
                    list.forEach { s ->
                        if (s.facts.rssi >= -82 && s.bssid.isNotEmpty()) anchor[s.bssid] = s.facts.rssi
                    }
                    locationProvider.updateWifiAnchor(anchor, nowMs)
                }
                updateRfEnv(nowMs)
                list.forEach { s ->
                    _heading.value.deg?.let { deg -> radarTracker.observe(s.bssid, s.facts.rssi, deg, s.timestampMs) }
                    s.pwnagotchi?.let { onAttackTool(s.bssid, "Pwnagotchi \"$it\" (beacon element 222)", "Wi-Fi beacon announces a Pwnagotchi peer", s.facts.rssi, s.timestampMs) }
                    val mergedRid = s.remoteId?.let { parsed ->
                        val next = liveRemoteIds[s.bssid]?.merge(parsed) ?: parsed
                        liveRemoteIds[s.bssid] = next
                        next
                    } ?: liveRemoteIds[s.bssid]
                    when {
                        mergedRid != null -> onDrone(s.bssid, mergedRid, s.facts.rssi, s.timestampMs, "${mergedRid.protocol} (Wi-Fi)")
                        s.djiDroneId -> onDrone(s.bssid, com.rfwatch.core.id.RemoteIdInfo(description = s.facts.ssid), s.facts.rssi, s.timestampMs, "DJI DroneID beacon")
                    }
                    val huntWifi = runCatching { com.rfwatch.core.id.Makers.wifi(s.facts.ssid.orEmpty(), s.bssid) }.getOrNull()
                    val fingerprint = if (mergedRid != null || s.djiDroneId)
                        com.rfwatch.core.id.Fingerprint(
                            com.rfwatch.core.id.DeviceKind.DRONE,
                            mergedRid?.djiProductType ?: ("Drone" + (mergedRid?.serial?.let { " · $it" } ?: "")),
                            mergedRid?.summary()?.ifBlank { "drone beacon vendor element (Remote ID / DJI DroneID)" }
                                ?: "drone beacon vendor element (Remote ID / DJI DroneID)",
                        )
                    else com.rfwatch.core.id.WifiFingerprinter.fingerprint(s.facts.ssid, s.bssid, s.ies)
                    val wifiBandStr = com.rfwatch.core.id.WifiFingerprinter.band(s.frequencyMhz)
                    onDevice(
                        // Hidden SSID: a WPS device name ("Porch Cam") is the best name the beacon offers.
                        s.bssid, Band.WIFI, s.facts.ssid ?: fingerprint.name, s.facts.rssi, s.timestampMs, s.facts, null,
                        radioDetails = "${s.radioDetails}${huntWifi?.let { " · Database match: ${it.label} (${it.evidence})" } ?: ""} · Identification evidence: ${fingerprint.evidence}",
                        fingerprint = fingerprint,
                        wifiSecurity = com.rfwatch.core.id.WifiFingerprinter.security(s.capabilities).label,
                        wifiBand = wifiBandStr,
                        huntWifi = huntWifi,
                        phy = wifiBandStr ?: "Wi-Fi",
                        remoteId = mergedRid,
                    )
                }
            }
        }
        // Cellular / IMSI-catcher monitoring: periodic snapshot of serving + neighbour cells.
        scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val cells = runCatching { cellScanner.scanFresh() }.getOrDefault(emptyList())
                // The same measurement handed out again is not a second one: it must not confirm an alert.
                val measuredMs = cells.maxOfOrNull { it.timestampMs }
                if (measuredMs != null && kotlin.math.abs(measuredMs - lastCellMeasuredMs) > CELL_SAME_READING_MS) {
                    lastCellMeasuredMs = measuredMs
                    val here = fixHolder.current?.takeIf { it.accuracyM <= CELL_PLACE_MAX_ACC_M }
                    val assessment = stingray.analyze(cells, now, here?.lat, here?.lon, cellScanner.inCall())
                    _cell.value = assessment
                    val serving = assessment.serving ?: cells.firstOrNull { it.isServing }
                    mobileSignal.update(
                        serving?.signalDbm?.takeIf { serving.hasValidSignal() }, connected = serving != null, android.os.SystemClock.elapsedRealtime(),
                    )
                    if (serving != null) {
                        if (serving.hasValidSignal()) {
                            val entry = CellHistoryEntry(
                                radio = serving.radio,
                                cellId = serving.cellId,
                                areaCode = serving.areaCode,
                                pci = serving.pci,
                                channel = serving.channel,
                                signalDbm = serving.signalDbm,
                                timestampMs = now,
                            )
                            _cellHistory.value = (_cellHistory.value + entry).takeLast(CELL_HISTORY_CAP)
                            val prev = lastServingEntry
                            val bothValidId = prev != null && prev.cellId != null && prev.areaCode != null &&
                                entry.cellId != null && entry.areaCode != null
                            if (bothValidId && (prev!!.cellId != entry.cellId || prev.areaCode != entry.areaCode || prev.radio != entry.radio)) {
                                val handover = CellHandover(from = prev, to = entry, timestampMs = now)
                                _cellHandovers.value = (listOf(handover) + _cellHandovers.value).take(CELL_HANDOVER_CAP)
                            }
                            if (entry.cellId != null && entry.areaCode != null) {
                                lastServingEntry = entry
                            }
                        }
                    }
                    updateRfEnv(now)
                    skipStorageErrors { wipeGate.run { maybeCellAlert(assessment, now) } }
                }
                delay(CELL_SCAN_INTERVAL_MS)
            }
        }
    }

    private var cellAlertGate = CellAlertGate()
    private var lastCellMeasuredMs = 0L

    private suspend fun maybeCellAlert(a: CellAssessment, nowMs: Long) {
        if (!cellAlertGate.onAssessment(a, nowMs)) return
        alertManager.raise(AlertType.IMSI_CATCHER, titleFor(AlertType.IMSI_CATCHER), a.suspectSummary,
            relativeBearingDeg = null, confidence = a.score)
        saveRecord {
            database.alertDao().insert(
                com.rfwatch.app.data.AlertEntity(
                    type = AlertType.IMSI_CATCHER.name, timestampMs = nowMs, deviceId = null,
                    message = a.findings.joinToString("; ") { it.detail }, confidence = a.score,
                )
            )
        }
        val fix = fixHolder.current
        saveRecord {
            database.eventDao().insert(
                com.rfwatch.app.data.EventEntity(
                    kind = "IMSI_CATCHER", timestampMs = nowMs,
                    detail = "${a.suspectSummary} — ${a.findings.joinToString("; ") { it.detail }}",
                    lat = fix?.lat, lon = fix?.lon,
                )
            )
        }
    }

    private suspend fun onDevice(
        id: String, band: Band, name: String?, rssi: Int, ts: Long,
        facts: DeviceFacts, match: TrackerMatch?, radioDetails: String? = null,
        fingerprint: com.rfwatch.core.id.Fingerprint? = null,
        wifiSecurity: String? = null, wifiBand: String? = null,
        huntBle: com.rfwatch.core.id.Makers.BleId? = null,
        huntWifi: com.rfwatch.core.id.Makers.WifiId? = null,
        phy: String = if (band == Band.WIFI) wifiBand ?: "Wi-Fi" else "LE 1M",
        txPower1m: Int? = null,
        rawAdvHex: String? = null,
        remoteId: com.rfwatch.core.id.RemoteIdInfo? = null,
    ) {
        val hits = ruleEngine.evaluate(facts)
        val identity = DeviceIdentityClassifier.classify(band, facts, match, hits, fingerprint, huntBle, huntWifi)
        val topThreat = hits.maxByOrNull { it.threat.ordinal }?.threat ?: Threat.INFO
        val huntAlertKind = huntBle?.takeIf { it.grade == com.rfwatch.core.detect.FingerprintDb.Grade.ALERT || it.kind == "tracker" }?.kind
            ?: huntWifi?.takeIf { it.grade == com.rfwatch.core.detect.FingerprintDb.Grade.ALERT }?.kind
        val huntNotice = huntBle?.grade == com.rfwatch.core.detect.FingerprintDb.Grade.NOTICE ||
            huntWifi?.grade == com.rfwatch.core.detect.FingerprintDb.Grade.NOTICE
        val classification = when {
            match != null || huntAlertKind == "tracker" -> "TRACKER"
            topThreat == Threat.PRIORITY || huntAlertKind in setOf("police", "gunshot", "military", "surveillance_hub", "alpr", "camera_glasses", "drone_ble", "drone_wifi") -> "PRIORITY"
            topThreat == Threat.NOTABLE || huntAlertKind in setOf("fire_rescue", "ambulance", "public_safety", "emergency_vehicle", "camera") || huntNotice -> "NOTABLE"
            else -> "UNKNOWN"
        }

        val fix = fixHolder.current?.takeIf {
            val age = System.currentTimeMillis() - it.timestampMs
            age in 0..MAX_FIX_AGE_MS && it.accuracyM <= MAX_FIX_ACCURACY_M
        }
        if (fix != null) {
            locateTracker.observe(id, rssi, fix.lat, fix.lon, fix.accuracyM, ts)
        }
        val previous = deviceCache[id]
        // One stored observation per device per OBSERVATION_MIN_INTERVAL_MS keeps drive-by and
        // follower history dense enough (≈30 m apart at 60 km/h) without a row per advert.
        val recordObservation = cooledDown(ts, lastObservationMs[id], OBSERVATION_MIN_INTERVAL_MS)
        val updated = DeviceEntity(
                // BLE names usually arrive only in the scan response; adverts without one must not
                // blank the name already learned (Wi-Fi keeps the live SSID: hidden means hidden).
                id = id, band = band.name,
                displayName = if (band == Band.BLE) name?.takeIf { it.isNotBlank() } ?: previous?.displayName else name,
                lastMac = id,
                firstSeenMs = previous?.firstSeenMs ?: ts, lastSeenMs = ts, lastRssi = rssi,
                classification = classification, trackerType = match?.type?.name,
                isAllowlisted = previous?.isAllowlisted ?: false,
                isOwnDevice = previous?.isOwnDevice ?: false,
                ownDeviceConfirmed = previous?.ownDeviceConfirmed ?: false,
                brand = identity.brand ?: previous?.brand,
                category = identity.category,
                observedLat = fix?.lat ?: previous?.observedLat,
                observedLon = fix?.lon ?: previous?.observedLon,
                observedAccuracyM = fix?.accuracyM ?: previous?.observedAccuracyM,
                observedAtMs = fix?.timestampMs ?: previous?.observedAtMs,
                radioDetails = radioDetails ?: previous?.radioDetails,
                kind = identity.kind.name,
                model = identity.model ?: previous?.model,
                seenCount = (previous?.seenCount ?: 0) + if (recordObservation) 1 else 0,
                rssiMin = minOf(previous?.rssiMin ?: rssi, rssi),
                rssiMax = maxOf(previous?.rssiMax ?: rssi, rssi),
                wifiSecurity = wifiSecurity ?: previous?.wifiSecurity,
                wifiBand = wifiBand ?: previous?.wifiBand,
                nickname = previous?.nickname,
            )
        deviceCache[id] = updated
        pendingWrites.put(updated)
        val trackerVirtualId = match?.let { trackerIds.resolve(id, rssi, ts, it) }
        recordOwnLearnerSighting(id, ts)
        onHomeDevice(id, updated, rssi, ts, cooldownKey = trackerVirtualId ?: id)
        if (recordObservation) {
            lastObservationMs[id] = ts
            pendingWrites.add(ObservationEntity(
                deviceId = id, band = band.name, rssi = rssi, timestampMs = ts,
                lat = fix?.lat, lon = fix?.lon, gpsAccuracyM = fix?.accuracyM,
                headingDeg = _heading.value.deg, sessionId = activeSessionId,
            ))
            if (activeSessionId != null) {
                _scanSession.value = _scanSession.value.copy(observationCount = _scanSession.value.observationCount + 1)
            }
        }

        // Passive radio candidates on BLE and Wi-Fi. A nameless BLE beacon alone is too common
        // to treat as a hidden-camera finding, so BLE contributes only explicit camera/IoT rules.
        val findings = com.rfwatch.core.cs.RoomSweep.analyze(facts, hits)
            .filter { band == Band.WIFI || it.reason == com.rfwatch.core.cs.SweepReason.CAMERA_IOT_SIGNATURE }
        findings.forEach {
            val findingKey = it.key + ":" + it.reason.name
            roomMap[findingKey] = com.rfwatch.core.cs.RoomSweep.merge(roomMap[findingKey], it.copy(seenMs = ts))
            roomLastSeenMs[findingKey] = ts
        }
        if (findings.isNotEmpty()) roomDirty = true

        if (huntTargetId == id) {
            if (com.rfwatch.app.BuildConfig.DEBUG) {
                huntHits++
                val gap = ts - lastHuntSampleMs
                if (lastHuntSampleMs > 0 && gap > 3_000) android.util.Log.i("RFWatchHunt", "GAP ${gap / 1000.0}s target=$id band=$band rssi=$rssi")
                lastHuntSampleMs = ts
            }
            _hunt.value = HuntSample(rssi, ts)
        }

        // Live sweep capture (every advert, not throttled like stored observations).
        if (sweepTargetId == id) {
            val h = guidedHeadingDeg ?: _heading.value.deg
            synchronized(sweepLock) {
                if (h != null) {
                    sweepHeadings.add(h); sweepRssi.add(rssi.toDouble()); sweepStepSamples++
                }
                _sweepLive.value = SweepLive(sweepHeadings.size, sweepStepSamples, rssi, h != null)
            }
        }

        // Radar contact (published by the throttled publisher).
        val prevContact = liveContacts[id]
        // Same rule as the stored row: a nameless BLE advert keeps the name already heard.
        val liveLabel = name?.takeIf { it.isNotBlank() } ?: prevContact?.label?.takeIf { band == Band.BLE } ?: id
        val liveDetail = remoteId?.summary()?.takeIf { it.isNotBlank() }
            ?: huntBle?.detail?.takeIf { it.isNotBlank() }
            ?: huntWifi?.evidence?.takeIf { it.isNotBlank() }
            ?: fingerprint?.evidence?.takeIf { it != "no identifying payload" && !it.startsWith("advert carries only flags") }
            ?: prevContact?.detail.orEmpty()
        liveContacts[id] = (prevContact ?: LiveContact(id, band, liveLabel, classification)).copy(
            label = liveLabel, classification = classification,
            trackerType = match?.type, lastRssi = rssi, lastSeenMs = ts,
            brand = identity.brand ?: prevContact?.brand,
            category = identity.category,
            kind = identity.kind,
            model = identity.model ?: prevContact?.model,
            phy = phy.ifEmpty { prevContact?.phy ?: "LE 1M" },
            txPower1m = txPower1m ?: prevContact?.txPower1m,
            rawAdvHex = rawAdvHex?.takeIf { it.length >= (prevContact?.rawAdvHex?.length ?: 0) } ?: prevContact?.rawAdvHex,
            remoteId = remoteId ?: prevContact?.remoteId,
            detail = liveDetail,
        )
        contactsDirty = true

        // Feed Hunt's 3,359-rule FingerprintDb ALERT matches into LawEncounterTracker & SurveillanceKitCorrelator.
        // Guard per-advert so FingerprintDb + RuleEngine matching the same device don't double-fire.
        var lawHitHandled = false
        var droneHitHandled = false
        if (!updated.isOwnDevice && !updated.isAllowlisted && huntAlertKind != null) {
            val hLabel = huntBle?.label ?: huntWifi?.label ?: liveLabel
            when (huntAlertKind) {
                "police", "gunshot" -> {
                    val ruleId = if (hLabel.contains("axon", true) || hLabel.contains("taser", true)) "axon" else "hunt_police"
                    onLawHit(id, hLabel, Threat.PRIORITY, rssi, ts, ruleId)
                    lawHitHandled = true
                    observeKitFinding(
                        com.rfwatch.core.detect.Finding(
                            "ble-$huntAlertKind-$id",
                            if (huntAlertKind == "gunshot") "gunshot_sensor" else "police_ble",
                            hLabel, liveDetail, com.rfwatch.core.detect.Tier.LOUD, 0.85, 2440.0, rssi.toDouble(), ts / 1000.0, deviceId = id,
                        ),
                        ts,
                    )
                }
                "alpr", "surveillance_hub", "emergency_vehicle", "public_safety" -> {
                    val fKind = when (huntAlertKind) {
                        "alpr" -> "alpr_camera"
                        "surveillance_hub" -> "surveillance_hub"
                        "emergency_vehicle" -> "emergency_vehicle"
                        else -> "safety_ble"
                    }
                    observeKitFinding(
                        com.rfwatch.core.detect.Finding(
                            "ble-$huntAlertKind-$id", fKind, hLabel, liveDetail,
                            com.rfwatch.core.detect.Tier.NOTIFY, 0.78, 2440.0, rssi.toDouble(), ts / 1000.0, deviceId = id,
                        ),
                        ts,
                    )
                }
                "drone_ble", "drone_wifi" -> {
                    onDrone(id, remoteId ?: com.rfwatch.core.id.RemoteIdInfo(description = listOfNotNull(hLabel, name).joinToString(" · ")),
                        rssi, ts, "${if (band == Band.WIFI) "Wi-Fi" else "Bluetooth"} DB signature: $hLabel", loud = false)
                    droneHitHandled = true
                }
            }
        }

        hits.firstOrNull { it.category == com.rfwatch.core.rules.RuleCategory.ATTACK_TOOLS }
            ?.let { hit -> onAttackTool(id, hit.label, "${hit.matchedOn} (rule ${hit.ruleId})", rssi, ts) }

        // Drone / controller signature (maker OUI, default SSID, DJI SIG company): joins the
        // Remote ID drones in the Drones list and event log. Own / trusted gear is skipped.
        if (!droneHitHandled) {
            hits.firstOrNull { it.category == com.rfwatch.core.rules.RuleCategory.DRONE }
                ?.takeIf { !updated.isOwnDevice && !updated.isAllowlisted }
                ?.let { hit ->
                    onDrone(id, com.rfwatch.core.id.RemoteIdInfo(description = listOfNotNull(hit.label, name).joinToString(" · ")),
                        rssi, ts, "${if (band == Band.WIFI) "Wi-Fi" else "Bluetooth"} signature: ${hit.matchedOn}", loud = false)
                }
        }

        // Possible ambulance / fire equipment: gentle alert, once per device per cooldown.
        com.rfwatch.app.alerts.emergencyHit(hits, huntAlertKind, huntBle?.label ?: huntWifi?.label ?: liveLabel)
            ?.let { hit -> onEmergencyHit(id, hit, rssi, ts, updated) }

        // Possible law-enforcement equipment: grouped into encounters with a live notification.
        if (!lawHitHandled && !updated.isOwnDevice && !updated.isAllowlisted) {
            hits.filter { it.category == com.rfwatch.core.rules.RuleCategory.LAW_ENFORCEMENT }
                .maxByOrNull { it.threat.ordinal }
                ?.let { hit -> onLawHit(id, hit.label, hit.threat, rssi, ts, hit.ruleId) }
        }

        val trackerAlertConfirmed = match?.let {
            val gateKey = trackerVirtualId ?: id
            val separatedOrUtp = it.state == com.rfwatch.core.cs.TrackerState.SEPARATED && it.confidence >= TRACKER_MIN_ALERT_CONFIDENCE
            when {
                updated.isOwnDevice || updated.isAllowlisted -> {
                    trackerAlertGate.suppress(gateKey)
                    false
                }
                insideHome -> false
                !separatedOrUtp -> false
                else -> trackerAlertGate.shouldAlert(gateKey, ts, it.confidence)
            }
        } ?: false
        maybeAlert(
            id,
            type = com.rfwatch.app.alerts.deviceAlertType(
                hits, classification, rssi, trackerAlertConfirmed,
                ownAlertPath = lawHitHandled || droneHitHandled || hits.any { it.category in OWN_ALERT_CATEGORIES },
            ) ?: return,
            trackerKey = trackerVirtualId ?: id,
            ownOrTrusted = updated.isOwnDevice || updated.isAllowlisted,
        )
    }

    private val lastAlertMs = HashMap<String, Long>()

    private suspend fun maybeAlert(
        id: String,
        type: AlertType,
        trackerKey: String,
        ownOrTrusted: Boolean,
    ) {
        val now = System.currentTimeMillis()
        if (ownOrTrusted) return
        val relBearing = relativeBearingFor(id)
        val cooldownKey = if (type == AlertType.TRACKER_FOLLOWING) trackerKey else id
        val cooldown = if (type == AlertType.CAMERA_IOT_SIGNATURE) CAMERA_ALERT_COOLDOWN_MS else ALERT_DEBOUNCE_MS
        if (!cooledDown(now, lastAlertMs[cooldownKey], cooldown)) return
        val contact = _contacts.value[id] ?: liveContacts[id]
        val confidence = contact?.estimate?.confidence ?: 0.0
        alertManager.raise(type, titleFor(type), contact?.label, relBearing, confidence, speak = type != AlertType.TRACKER_FOLLOWING, deviceId = id)
        lastAlertMs[cooldownKey] = now
        saveRecord {
            database.alertDao().insert(
                com.rfwatch.app.data.AlertEntity(
                    type = type.name, timestampMs = now, deviceId = id,
                    message = if (type == AlertType.TRACKER_FOLLOWING) {
                        "Persistent item-tracker-like BLE signature; this does not establish that it is following you."
                    } else titleFor(type), bearingDeg = relBearing, confidence = confidence,
                )
            )
        }
    }

    private var evilTwin = com.rfwatch.core.cs.EvilTwinDetector()
    private val lastBleSpamAlertMs = HashMap<String, Long>()
    private val evilTwinGate = EvilTwinAlertGate()
    private val lastToolAlertMs = HashMap<String, Long>()

    private suspend fun onCadenceBleSpam(key: String, title: String, detail: String, ts: Long) {
        val cooldownKey = "ble_spam:$key"
        if (!cooledDown(ts, lastBleSpamAlertMs[cooldownKey], BLE_SPAM_COOLDOWN_MS)) return
        if (!cooledDown(ts, lastBleSpamAlertMs["__ble_spam__"], ALERT_DEBOUNCE_MS)) return
        lastBleSpamAlertMs[cooldownKey] = ts
        lastBleSpamAlertMs["__ble_spam__"] = ts
        alertManager.raise(AlertType.BLE_SPAM, titleFor(AlertType.BLE_SPAM), "$title — $detail", null, 0.0)
        saveRecord { database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = AlertType.BLE_SPAM.name, timestampMs = ts, deviceId = null, message = "$title — $detail")) }
        val fix = fixHolder.current
        saveRecord { database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "BLE_SPAM", timestampMs = ts, detail = "$title — $detail", lat = fix?.lat, lon = fix?.lon)) }
    }

    private suspend fun observeKitFinding(f: com.rfwatch.core.detect.Finding, ts: Long) {
        val kits = kitCorrelator.observe(f, ts / 1000.0)
        for (kit in kits) {
            if (!cooledDown(ts, lastKitAlertMs[kit.key], ALERT_DEBOUNCE_MS)) continue
            lastKitAlertMs[kit.key] = ts
            val isLawKit = kit.key in LAW_KIT_KEYS
            val alreadyAlertedByLawTracker = isLawKit && (
                f.kind == "police_ble" || f.kind == "gunshot_sensor" || _lawEncounter.value?.active == true
                )
            if (kit.tier == com.rfwatch.core.detect.Tier.LOUD && !alreadyAlertedByLawTracker) {
                if (!isLawKit || alertManager.lawAlertsEnabled()) {
                    alertManager.raise(
                        AlertType.LAW_ENFORCEMENT_SIGNATURE, kit.title, kit.detail, null, kit.confidence,
                        speak = !isLawKit || alertManager.lawSpeakEnabled(),
                    )
                }
            }
            saveRecord {
                database.alertDao().insert(
                    com.rfwatch.app.data.AlertEntity(
                        type = AlertType.LAW_ENFORCEMENT_SIGNATURE.name, timestampMs = ts, deviceId = null,
                        message = "${kit.title}: ${kit.detail}", confidence = kit.confidence,
                    )
                )
            }
            val fix = fixHolder.current
            saveRecord {
                database.eventDao().insert(
                    com.rfwatch.app.data.EventEntity(
                        kind = "SURVEILLANCE_KIT", timestampMs = ts, detail = "${kit.title}: ${kit.detail}",
                        lat = fix?.lat, lon = fix?.lon,
                    )
                )
            }
        }
    }

    private suspend fun onEvilTwin(d: com.rfwatch.core.cs.EvilTwinDetection, bssid: String, rssi: Int, ts: Long) {
        val noise = evilTwinGate.decide(d.ssid, d.securityDropped, ts)
        val detail = d.describe() + " Signal $rssi dBm."
        if (noise.loud) alertManager.raise(AlertType.EVIL_TWIN, titleFor(AlertType.EVIL_TWIN), detail, null, 0.0)
        saveRecord { database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = AlertType.EVIL_TWIN.name, timestampMs = ts, deviceId = bssid, message = detail)) }
        if (!noise.log) return // saved all the same: the next start must know that this address was reported
        val fix = fixHolder.current
        saveRecord { database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "EVIL_TWIN", timestampMs = ts, deviceId = bssid, detail = detail, lat = fix?.lat, lon = fix?.lon)) }
    }

    /** Hacking-tool sighting: once per device per [TOOL_ALERT_COOLDOWN_MS], with the matched evidence. */
    private suspend fun onAttackTool(id: String, label: String, evidence: String, rssi: Int, ts: Long) {
        if (!cooledDown(ts, lastToolAlertMs[id], TOOL_ALERT_COOLDOWN_MS)) return
        lastToolAlertMs[id] = ts
        val device = deviceCache[id]
        if (device?.isOwnDevice == true || device?.isAllowlisted == true) return
        val detail = "$label · $id · $rssi dBm (~${com.rfwatch.core.df.RssiCentroidLocator.rssiRangeM(rssi).toInt()} m) · matched on $evidence"
        alertManager.raise(AlertType.ATTACK_TOOL, titleFor(AlertType.ATTACK_TOOL), detail, null, 0.0, deviceId = id)
        saveRecord { database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = AlertType.ATTACK_TOOL.name, timestampMs = ts, deviceId = id, message = detail)) }
        val fix = fixHolder.current
        saveRecord { database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "ATTACK_TOOL", timestampMs = ts, deviceId = id, detail = detail, lat = fix?.lat, lon = fix?.lon)) }
    }

    @Volatile private var lastEmergencyHitMs = 0L
    private val lastEmergencyAlertMs = HashMap<String, Long>()

    private suspend fun onEmergencyHit(id: String, hit: com.rfwatch.core.rules.RuleHit, rssi: Int, ts: Long, device: DeviceEntity) {
        lastEmergencyHitMs = ts
        if (hit.threat == Threat.INFO || device.isOwnDevice || device.isAllowlisted) return
        if (!alertManager.emergencyAlertsEnabled()) return
        if (!cooledDown(ts, lastEmergencyAlertMs[id], EMERGENCY_ALERT_COOLDOWN_MS)) return
        lastEmergencyAlertMs[id] = ts
        val detail = "${hit.label} · ${device.displayName ?: id} · $rssi dBm (${hit.matchedOn})"
        alertManager.raise(AlertType.EMERGENCY_VEHICLE, titleFor(AlertType.EMERGENCY_VEHICLE), detail, null, 0.0, deviceId = id)
        saveRecord { database.alertDao().insert(com.rfwatch.app.data.AlertEntity(type = AlertType.EMERGENCY_VEHICLE.name, timestampMs = ts, deviceId = id, message = detail)) }
        val fix = fixHolder.current
        saveRecord { database.eventDao().insert(com.rfwatch.app.data.EventEntity(kind = "EMERGENCY", timestampMs = ts, deviceId = id, detail = detail, lat = fix?.lat, lon = fix?.lon)) }
    }

    /** Whether BLE scanning is actually running (Bluetooth off / failed are shown on Radar). */
    val bleScanState get() = bleScanner.state

    private val _scanProblem = MutableStateFlow<String?>(null)
    /** Why running monitoring can't hear trackers, for the notification, widget and tile. */
    val scanProblem: StateFlow<String?> = _scanProblem.asStateFlow()

    /** Builds the one-glance status for the home-screen widget and quick-settings tile. */
    fun publishStatus() {
        val now = System.currentTimeMillis()
        val running = com.rfwatch.app.monitor.MonitorService.running.value
        val law = _lawEncounter.value?.takeIf { it.active }
        val followers = _followers.value
        val drones = _drones.value.values.filter { now - it.lastSeenMs < 5 * 60_000L }
        val home = _home.value
        val problem = _scanProblem.value?.takeIf { running }
        val live = _contacts.value.values.filter { it.isLiveNow(now) } // contacts are kept long after they were last heard
        val headline = when {
            !running -> "Not monitoring"
            law != null -> "Possible public-safety equipment nearby"
            followers.isNotEmpty() -> "${followers.size} persistent nearby"
            drones.isNotEmpty() -> "Possible drone signal nearby"
            home.inside && home.newDevices.isNotEmpty() -> "Unknown device at home"
            problem != null -> problem
            else -> "Monitoring · ${live.size} signals"
        }
        val lines = buildList {
            problem?.let { add("• $it: trackers can't be heard") }
            law?.signatures?.take(2)?.forEach { add("• ${it.label.substringBefore(" (")} ${it.lastRssi} dBm") }
            if (followers.isNotEmpty()) add("• Travelling with you: ${followers.size}")
            if (drones.isNotEmpty()) add("• Drones: " + drones.joinToString { it.info.serial ?: "unidentified" })
            if (home.isSet) add("• Home watch: " + if (home.ready(System.currentTimeMillis())) "on" else if (home.mature) "learning, alerts start after a full day" else "learning ${home.visitsLearned}/${com.rfwatch.core.cs.Baseline.MIN_SESSIONS}")
            if (running && problem == null) add("• ${live.count { it.kind == com.rfwatch.core.id.DeviceKind.TRACKER }} trackers in range")
        }
        runCatching {
            onStatus(com.rfwatch.app.widget.StatusSummary(running, headline, lines, law != null || followers.isNotEmpty() || drones.isNotEmpty()))
        }
    }

    /** Ends (and logs) an encounter that went quiet while the phone slept, before this hit replaces it. */
    private suspend fun onLawHit(id: String, label: String, threat: Threat, rssi: Int, ts: Long, ruleId: String?) {
        handleLawAction(lawTracker.tick(System.currentTimeMillis()))
        handleLawAction(lawTracker.onHit(id, label, threat, rssi, ts), ruleId)
    }

    private suspend fun handleLawAction(action: com.rfwatch.core.alerts.LawAction, ruleId: String? = null) {
        if (action == com.rfwatch.core.alerts.LawAction.NONE) return
        val encounter = lawTracker.snapshot() ?: return
        _lawEncounter.value = encounter
        val now = System.currentTimeMillis()
        val fix = fixHolder.current
        when (action) {
            com.rfwatch.core.alerts.LawAction.ALERT, com.rfwatch.core.alerts.LawAction.STARTED_QUIETLY -> {
                alertManager.lawEncounter(encounter, loud = true, emergencyNearby = now - lastEmergencyHitMs < EMERGENCY_CONTEXT_MS)
                val strongest = encounter.strongest
                saveRecord {
                    database.alertDao().insert(
                        com.rfwatch.app.data.AlertEntity(
                            type = (if (ruleId == "axon" || ruleId == "taser") AlertType.AXON_SIGNATURE else AlertType.LAW_ENFORCEMENT_SIGNATURE).name,
                            timestampMs = now, deviceId = strongest?.deviceId,
                            message = "Possible law-enforcement equipment: " + encounter.signatures.joinToString { it.label },
                            confidence = 0.0,
                        )
                    )
                }
            }
            com.rfwatch.core.alerts.LawAction.UPDATE -> alertManager.lawEncounter(encounter, loud = false, emergencyNearby = now - lastEmergencyHitMs < EMERGENCY_CONTEXT_MS)
            com.rfwatch.core.alerts.LawAction.ENDED -> {
                alertManager.lawEncounterEnded(encounter)
                saveRecord {
                    database.eventDao().insert(
                        com.rfwatch.app.data.EventEntity(
                            kind = "LAW_ENCOUNTER", timestampMs = now, deviceId = encounter.strongest?.deviceId,
                            detail = "Possible law-enforcement equipment for ${(encounter.lastSeenMs - encounter.startedMs) / 1000} s: " +
                                encounter.signatures.joinToString { "${it.label} (max ${it.maxRssi} dBm)" },
                            lat = fix?.lat, lon = fix?.lon,
                        )
                    )
                }
            }
            com.rfwatch.core.alerts.LawAction.NONE -> Unit
        }
    }

    /** Bearing to the device relative to where the user is facing (0 = ahead), or null. */
    private fun relativeBearingFor(id: String): Double? {
        val absBearing = _contacts.value[id]?.estimate?.bearingFromUserDeg ?: return null
        val facing = _heading.value.deg ?: return null
        return ((absBearing - facing) % 360.0 + 360.0) % 360.0
    }

    private val cacheLoadMutex = Mutex()

    private suspend fun ensureDeviceCache() {
        if (deviceCacheLoaded) return
        cacheLoadMutex.withLock {
            if (deviceCacheLoaded) return
            // putIfAbsent: never let the stored row replace a fresher in-memory one.
            database.deviceDao().all().forEach { deviceCache.putIfAbsent(it.id, it) }
            // Stored adverts are re-read with today's decoders, so devices captured before a
            // decoder existed get their names/models too (written back by the next flush).
            var improved = 0
            deviceCache.values.toList().forEach { d ->
                reidentified(d)?.let { deviceCache[d.id] = it; pendingWrites.put(it); improved++ }
            }
            if (improved > 0) android.util.Log.i("RFWatchId", "re-identified $improved stored devices")
            deviceCacheLoaded = true
        }
    }

    /** [d] re-identified from its stored raw advert, or null when nothing improves. */
    private fun reidentified(d: DeviceEntity): DeviceEntity? {
        if (d.band != Band.BLE.name) return null
        val hex = d.radioDetails?.substringAfter("Raw advertisement hex: ", "")?.substringBefore(" ")?.takeIf { it.length >= 4 } ?: return null
        val adv = runCatching {
            com.rfwatch.core.cs.AdvParser.fromRawAdvBytes(com.rfwatch.core.cs.AdvParser.hex(hex), d.id, d.lastRssi, d.lastSeenMs)
        }.getOrNull() ?: return null
        val fp = runCatching { com.rfwatch.core.id.BleFingerprinter.fingerprint(adv, d.displayName) }.getOrNull() ?: return null
        val huntBle = runCatching {
            com.rfwatch.core.id.Makers.ble(adv, d.id, d.displayName ?: fp.name, com.rfwatch.core.id.Vendors.maybePublic(d.id))
        }.getOrNull()
        val unknown = com.rfwatch.core.id.DeviceKind.UNKNOWN
        val current = d.kind?.let { k -> runCatching { com.rfwatch.core.id.DeviceKind.valueOf(k) }.getOrNull() } ?: unknown
        var out = d
        if (out.displayName.isNullOrBlank() && fp.name != null) out = out.copy(displayName = fp.name)
        if (current == unknown && fp.kind != unknown) out = out.copy(
            kind = fp.kind.name,
            // Rule/tracker categories stay; only the generic placeholder is replaced.
            category = if (d.classification == "UNKNOWN" && (d.category == null || d.category == "Bluetooth device")) fp.kind.label else d.category,
        )
        if (huntBle != null && huntBle.grade == com.rfwatch.core.detect.FingerprintDb.Grade.ALERT && current == unknown) {
            val promotedKind = when (huntBle.kind) {
                "police", "gunshot" -> com.rfwatch.core.id.DeviceKind.LAW_ENFORCEMENT
                "military" -> com.rfwatch.core.id.DeviceKind.MILITARY
                "surveillance_hub" -> com.rfwatch.core.id.DeviceKind.SURVEILLANCE_HUB
                "fire_rescue", "ambulance", "public_safety", "emergency_vehicle" -> com.rfwatch.core.id.DeviceKind.EMERGENCY
                "drone_ble" -> com.rfwatch.core.id.DeviceKind.DRONE
                "camera", "camera_glasses", "alpr" -> com.rfwatch.core.id.DeviceKind.CAMERA_IOT
                "tracker" -> com.rfwatch.core.id.DeviceKind.TRACKER
                else -> null
            }
            if (promotedKind != null) {
                out = out.copy(kind = promotedKind.name, category = "${promotedKind.label} · ${huntBle.label}")
            }
        }
        val kindNow = if (current == unknown) fp.kind else current
        if (fp.model != null && fp.model != d.model && fp.kind == kindNow) out = out.copy(model = fp.model)
        if (out.brand == null && fp.brand != null) out = out.copy(brand = fp.brand)
        // Find My "owner nearby" rows stored before the label existed (AirPods cases etc.).
        if (d.category == "Bluetooth item tracker" &&
            com.rfwatch.core.cs.TrackerParser.parse(adv)?.state == com.rfwatch.core.cs.TrackerState.NEARBY
        ) out = out.copy(category = "Bluetooth item tracker (owner nearby)")
        return out.takeIf { it != d }
    }

    private suspend fun loadActiveSession() {
        if (activeSessionId != null) return
        val session = database.sessionDao().active() ?: run {
            _scanSession.value = ScanSessionStatus()
            return
        }
        // Read first: once the id is set, a retry after a failed read would skip showing the session.
        val count = database.observationDao().countForSession(session.id)
        activeSessionId = session.id
        _scanSession.value = ScanSessionStatus(id = session.id, startedAtMs = session.startMs, observationCount = count)
    }

    /** Writes cached device changes and buffered observations in one transaction. */
    private suspend fun flushPending() = writeMutex.withLock {
        val batch = pendingWrites.batch()
        if (batch.isEmpty) return@withLock
        try {
            // Stopping monitoring or leaving a screen mid-write must not roll the batch back.
            withContext(NonCancellable) {
                saveHealth.track {
                    database.withTransaction {
                        if (batch.devices.isNotEmpty()) database.deviceDao().upsertAll(batch.devices)
                        if (batch.observations.isNotEmpty()) database.observationDao().insertAll(batch.observations)
                    }
                }
            }
        } catch (e: Exception) {
            pendingWrites.failed()
            // The list shows what is heard now, saved or not.
            if (batch.devices.isNotEmpty() && deviceCacheLoaded) publishDevices()
            throw e
        }
        pendingWrites.written(batch)
        if (batch.devices.isNotEmpty() && deviceCacheLoaded) publishDevices()
    }

    private val saveHealth = SaveHealth()

    /** True while the latest save failed because of storage: what is heard now may be missing after a restart. */
    val historySaveFailing: StateFlow<Boolean> = saveHealth.failing

    /** Saves one alert or log row while scanning; a storage failure is noted, not thrown (see [skipStorageErrors]). */
    private suspend fun saveRecord(insert: suspend () -> Unit) = skipStorageErrors { saveHealth.track(insert) }

    /** [flushPending] for the background loop: a failed write is retried, not fatal to scanning. */
    private suspend fun flushOrRetryLater() {
        try {
            flushPending()
        } catch (e: android.database.SQLException) {
            android.util.Log.w("RFWatchDb", "Could not save recent sightings; will retry", e)
        }
    }

    private var newestAtStartMs = 0L

    /** Whether the phone clock can be trusted to decide what is too old (see [PurgeClock]). */
    private fun purgeClockTrusted(nowMs: Long): Boolean {
        val saved = PurgeClock.decode(loadPurgeClock())
        // First run with this check: go by the newest device already stored.
        val known = if (saved.trustedMs == 0L) saved.copy(trustedMs = newestAtStartMs) else saved
        val gpsMs = fixHolder.current?.takeIf { it.provider == com.rfwatch.app.scan.LocationFixHolder.GPS }?.timestampMs
        val decision = known.check(nowMs, gpsMs)
        savePurgeClock(decision.next.encode())
        return decision.purge
    }

    /**
     * Deletes observations, alerts and log events older than the user's retention window
     * (Settings). Devices — and with them the mine / trusted marks — are kept. Returns rows removed.
     * Skipped while the phone clock looks wrong.
     */
    suspend fun purgeExpired(nowMs: Long = System.currentTimeMillis()): Int = withContext(ingestDispatcher) {
        flushOrRetryLater() // on a full phone the write fails, and deleting is what makes room
        if (!purgeClockTrusted(nowMs)) return@withContext 0
        val days = retentionDays().coerceIn(1, 365)
        val cutoff = com.rfwatch.core.data.RetentionPolicy.cutoffMs(nowMs, days)
        var removed = 0
        // Stops between steps, never inside one: a step could delete its rows and still not be counted.
        suspend fun step(delete: suspend () -> Int): Int {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) { delete() }.also { removed += it }
        }
        try {
            step { database.alertDao().purgeOlderThan(cutoff) }
            step { database.eventDao().purgeOlderThan(cutoff) }
            while (step { database.observationDao().purgeOlderThan(cutoff, PURGE_CHUNK) } == PURGE_CHUNK) Unit
        } finally {
            // Also when stopped partway: what is already gone must be in the log. Failing to log must not hide why it stopped.
            if (removed > 0) withContext(NonCancellable) {
                runCatching {
                    database.eventDao().insert(
                        com.rfwatch.app.data.EventEntity(kind = "RETENTION_PURGE", timestampMs = nowMs,
                            detail = "Removed $removed records older than $days days (devices and your marks kept)"),
                    )
                }.onFailure { android.util.Log.w("RFWatchDb", "Could not log the removal of old records", it) }
            }
        }
        removed
    }

    /**
     * Sets the user's own-device / trusted (allowlist) flags. Goes through the device cache so
     * the next write-behind flush cannot overwrite the change with a stale row. False when the device is not known.
     */
    suspend fun setDeviceFlags(id: String, own: Boolean? = null, trusted: Boolean? = null): Boolean =
        withContext(ingestDispatcher + NonCancellable) {
            ensureDeviceCache()
            val current = deviceCache[id] ?: return@withContext false
            val updated = current.copy(
                isOwnDevice = own ?: current.isOwnDevice,
                ownDeviceConfirmed = own ?: current.ownDeviceConfirmed,
                isAllowlisted = trusted ?: current.isAllowlisted,
            )
            if (updated.isOwnDevice || updated.isAllowlisted) {
                trackerAlertGate.suppress(id)
                trackerIds.idFor(id)?.let { trackerAlertGate.suppress(it) }
                kitCorrelator.purgeDevice(id)
                _ownDeviceCandidates.value = _ownDeviceCandidates.value.filterNot { it.deviceId == id }
            }
            if (updated.band == Band.WIFI.name) evilTwin.setMarked(id, updated.isOwnDevice || updated.isAllowlisted)
            deviceCache[id] = updated
            pendingWrites.put(updated)
            flushPending()
            true
        }

    /** Names a device (blank clears). Goes through the cache like [setDeviceFlags]. */
    suspend fun setNickname(id: String, nickname: String?) {
        withContext(ingestDispatcher + NonCancellable) {
            ensureDeviceCache()
            val current = deviceCache[id] ?: return@withContext
            val updated = current.copy(nickname = nickname?.trim()?.take(40)?.takeIf { it.isNotEmpty() })
            deviceCache[id] = updated
            pendingWrites.put(updated)
            flushPending()
        }
    }

    /** Runs [block] unless a wipe is under way, and makes a wipe wait for it. False: it didn't run. */
    suspend fun unlessWiping(block: suspend () -> Unit): Boolean = wipeGate.run { block(); true } ?: false

    /** Deletes every stored record and the in-memory caches built from them. */
    suspend fun wipeAllData() {
        // Once started it must finish, even if the user leaves the screen.
        withContext(ingestDispatcher + NonCancellable) { wipeGate.wipe {
            // All three: a session or device-cache load in progress would bring wiped rows back.
            sessionMutex.withLock { cacheLoadMutex.withLock { writeMutex.withLock {
                deviceCache.clear(); pendingWrites.clear()
                lastObservationMs.clear(); liveContacts.clear(); contactsDirty = false
                activeSessionId = null
                _scanSession.value = ScanSessionStatus()
                roomMap.clear(); roomLastSeenMs.clear(); bleParseCache.clear()
                trackerAlertGate.reset()
                trackerIds.clear()
                ownLearnerSessions.clear(); currentLearnerSessionStartMs = 0L; currentLearnerSessionDevices.clear()
                _ownDeviceCandidates.value = emptyList()
                lawTracker.reset()
                homeFence = null; homeBaseline.clear(); homeVisits = 0; firstHomeVisitMs = 0L
                insideHome = false; visitDevices.clear(); homeStableWifiVisits.clear()
                lastHomeAlertMs.clear(); lastFollowerAlertMs.clear(); droneCooldown.clear()
                lastAlertMs.clear(); lastKitAlertMs.clear(); lastBleSpamAlertMs.clear(); evilTwinGate.reset()
                cellAlertGate = CellAlertGate(); lastCellMeasuredMs = 0L
                lastEmergencyAlertMs.clear(); lastEmergencyHitMs = 0L; lastToolAlertMs.clear()
                walkTrackBuilder = com.rfwatch.core.map.TrackBuilder()
                locateTracker = com.rfwatch.core.df.LocateTracker()
                radarTracker = com.rfwatch.core.df.RadarTracker()
                evilTwin = com.rfwatch.core.cs.EvilTwinDetector()
                stingray = StingrayDetector(); rfEnvScorer = newRfEnvScorer(); gnssMonitor = GnssIntegrityMonitor()
                liveRemoteIds.clear(); kitCorrelator.clear(); cadenceAnalyzer.clear()
                try {
                    saveHealth.track { database.clearAllTables() }
                } finally {
                    try { deleteOtherFiles() } finally { _wipes.update { it + 1 } }
                    newestAtStartMs = 0L; savePurgeClock(null)
                }
                _devices.value = emptyList()
            } } }
            _walkTrack.value = emptyList(); _positions.value = emptyMap(); _cell.value = null; _hunt.value = null
            synchronized(sweepLock) { sweepHeadings.clear(); sweepRssi.clear(); sweepStepSamples = 0; _sweepLive.value = null }
            _sweep.value = null
            _contacts.value = emptyMap()
            _room.value = emptyList(); roomSweep.forget()
            _lawEncounter.value = null
            _home.value = HomeStatus(loaded = true); _followers.value = emptyMap(); _drones.value = emptyMap()
            _cellHistory.value = emptyList(); _cellHandovers.value = emptyList(); lastServingEntry = null
            _wifiPosture.value = null; _rfEnv.value = null; _gnssIntegrity.value = null
            latestWifiApCount = 0; latestWifiScanMs = 0L; lastRfEnvMs = 0L; stillAt = null; grownNetworks.clear(); mobileSignal.clear()
            publishStatus() // the widget and tile still show the old summary
        } }
    }

    /** Drops room findings not heard for ROOM_FINDING_TTL_MS and publishes the rest (≤1/s, not per advert). */
    private fun publishRoom(nowMs: Long) {
        val it = roomLastSeenMs.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (nowMs - e.value > ROOM_FINDING_TTL_MS) { roomMap.remove(e.key); it.remove(); roomDirty = true }
        }
        if (!roomDirty) return
        roomDirty = false
        _room.value = roomMap.values.sortedByDescending { it.threat.ordinal }
    }

    private var lastPruneMs: Long? = null

    /** Keeps the live maps from growing for as long as monitoring runs. Stored devices are not touched. */
    private fun pruneLiveCaches(nowMs: Long) {
        if (!cooledDown(nowMs, lastPruneMs, LIVE_PRUNE_INTERVAL_MS)) return
        lastPruneMs = nowMs
        val keep = _followers.value.keys + setOfNotNull(huntTargetId, sweepTargetId)
        if (liveContacts.dropUnheard(nowMs, LIVE_KEEP_MS, keep) { it.lastSeenMs } > 0) contactsDirty = true
        lastObservationMs.dropUnheard(nowMs, LIVE_KEEP_MS) { it }
        bleParseCache.keys.retainAll(liveContacts.keys)
    }

    /** Publishes radar contacts, keeping any direction-finding estimate set from the UI side. */
    private fun publishContacts() {
        if (!contactsDirty) return
        contactsDirty = false
        val snapshot = HashMap(liveContacts)
        _contacts.update { current ->
            snapshot.mapValues { (id, contact) -> contact.copy(estimate = current[id]?.estimate) }
        }
    }

    // ---- Sweep (step 2) ----

    /**
     * Starts capturing RSSI from [deviceId]. With [guided] the caller drives the heading via
     * [setGuidedHeading] (step sweep for phones without a compass); otherwise the compass is used.
     */
    fun startSweep(deviceId: String, guided: Boolean = false) {
        synchronized(sweepLock) {
            sweepHeadings.clear(); sweepRssi.clear(); sweepStepSamples = 0
            guidedHeadingDeg = if (guided) 0.0 else null
            sweepTargetId = deviceId
            _sweepLive.value = SweepLive(0, 0, null, guided || _heading.value.deg != null)
        }
        _sweep.value = null
    }

    /** Guided sweep: the user now faces [deg] clockwise from where they started. */
    fun setGuidedHeading(deg: Double) {
        synchronized(sweepLock) {
            guidedHeadingDeg = deg
            sweepStepSamples = 0
        }
    }

    fun finishSweep(): SweepResult? {
        val result = synchronized(sweepLock) {
            sweepTargetId = null
            guidedHeadingDeg = null
            if (sweepHeadings.size >= MIN_SWEEP_SAMPLES) {
                SweepFit.fit(sweepHeadings.toDoubleArray(), sweepRssi.toDoubleArray())
            } else null
        }
        _sweep.value = result
        return result
    }

    // ---- Drive-by (step 3) ----

    suspend fun estimatePosition(deviceId: String): EmitterEstimate =
        wipeGate.run { locateFromHistory(deviceId) }
            ?: DriveByEstimator.estimate(emptyList(), fixHolder.current, System.currentTimeMillis(), null) // being wiped

    // Off the caller's (main) thread, and bounded: the fit compares every sighting with every other.
    private suspend fun locateFromHistory(deviceId: String): EmitterEstimate = withContext(Dispatchers.Default) {
        val obs = database.observationDao().recentGeoForDevice(deviceId, DRIVE_BY_SAMPLE_LIMIT).asReversed().map { it.toRadioObservation() }
        val estimate = DriveByEstimator.estimate(
            observations = obs,
            userFix = fixHolder.current,
            nowMs = System.currentTimeMillis(),
            previousEstimate = _contacts.value[deviceId]?.estimate,
        )
        _contacts.update { current ->
            val contact = current[deviceId] ?: return@update current
            current + (deviceId to contact.copy(estimate = estimate))
        }
        if (estimate.status == EstimateStatus.LOCATED) {
            database.eventDao().insert(
                com.rfwatch.app.data.EventEntity(
                    kind = "LOCATE", timestampMs = System.currentTimeMillis(), deviceId = deviceId,
                    detail = "Located ±${estimate.ellipse?.semiMajorM?.toInt()} m, conf ${"%.2f".format(estimate.confidence)}",
                    lat = estimate.lat, lon = estimate.lon,
                )
            )
        }
        estimate
    }

    private fun ObservationEntity.toRadioObservation() = RadioObservation(
        deviceId = deviceId,
        band = if (band == Band.WIFI.name) Band.WIFI else Band.BLE,
        rssi = rssi,
        timestampMs = timestampMs,
        headingDeg = headingDeg,
        fix = if (lat != null && lon != null) GpsFix(lat, lon, gpsAccuracyM ?: 20.0, timestampMs) else null,
        rttDistanceM = rttDistanceM,
        rttStdDevM = rttStdM,
    )

    private fun titleFor(type: AlertType) = when (type) {
        AlertType.TRACKER_FOLLOWING -> "Persistent item-tracker-like signal"
        AlertType.PRIORITY_NEARBY -> "Priority device nearby"
        AlertType.PRIORITY_APPROACHING -> "Priority device approaching"
        AlertType.NEW_AT_HOME -> "Unknown device detected at home"
        AlertType.SWEEP_HIT -> "Unrecognized stationary radio signature during sweep"
        AlertType.IMSI_CATCHER -> "Unusual phone tower. Worth checking"
        AlertType.AXON_SIGNATURE -> "Possible public-safety device signature nearby"
        AlertType.LAW_ENFORCEMENT_SIGNATURE -> "Possible public-safety radio signature nearby"
        AlertType.CAMERA_IOT_SIGNATURE -> "Possible camera / IoT radio signature nearby"
        AlertType.DRONE_NEARBY -> "Possible drone signal nearby"
        AlertType.POSSIBLE_FOLLOWER -> "Persistent nearby signal seen across multiple locations"
        AlertType.LAW_VEHICLE_FOLLOWING -> "Possible emergency/fleet equipment seen across multiple locations"
        AlertType.EMERGENCY_VEHICLE -> "Possible ambulance or fire equipment nearby"
        AlertType.ATTACK_TOOL -> "Known RF/development tool signature nearby"
        AlertType.BLE_SPAM -> "Unusual burst of Bluetooth advertising packets"
        AlertType.EVIL_TWIN -> "Possible duplicate Wi-Fi network with changed parameters"
        AlertType.SKIMMER_SUSPECTED -> "Possible card skimmer part nearby"
        AlertType.STALKERWARE -> "App with elevated background monitoring permissions found"
    }

    companion object {
        private val NO_HEADING_YET = Heading(null, HeadingSource.NONE, SensorAccuracy.NO_CONTACT)
        private const val ALERT_DEBOUNCE_MS = 60_000L
        private const val BLE_SPAM_COOLDOWN_MS = 5 * 60_000L
        private val OWN_ALERT_CATEGORIES = setOf(
            com.rfwatch.core.rules.RuleCategory.LAW_ENFORCEMENT, com.rfwatch.core.rules.RuleCategory.DRONE,
            com.rfwatch.core.rules.RuleCategory.ATTACK_TOOLS,
        )
        private const val EMERGENCY_ALERT_COOLDOWN_MS = 30 * 60_000L
        private const val TOOL_ALERT_COOLDOWN_MS = 60 * 60_000L
        private const val EMERGENCY_CONTEXT_MS = 3 * 60_000L
        private const val CAMERA_ALERT_COOLDOWN_MS = 6 * 60 * 60_000L
        private val LAW_KIT_KEYS = setOf("kit-vehicle", "kit-police-multi", "kit-surv-hub")
        private const val TRACKER_MIN_ALERT_CONFIDENCE = 0.8
        private const val OWN_SESSION_ROLL_MS = 60 * 60_000L
        const val MIN_SWEEP_SAMPLES = 6
        private const val STORAGE_RETRY_MS = 10_000L
        private const val FLUSH_INTERVAL_MS = 3_000L
        private const val RETENTION_FIRST_RUN_MS = 30_000L
        private const val RETENTION_INTERVAL_MS = 6 * 60 * 60_000L
        private val DISCOVERY_ORDER = compareByDescending<DeviceEntity> { it.firstSeenMs }.thenBy { it.id }
        private const val OBSERVATION_MIN_INTERVAL_MS = 2_000L
        private const val CONTACT_PUBLISH_INTERVAL_MS = 1_000L
        private const val LIVE_PRUNE_INTERVAL_MS = 60_000L
        /** Longer than any screen shows a contact as live, and as long as the follower check looks back. */
        private const val LIVE_KEEP_MS = 3 * 60 * 60_000L
        private const val SCAN_PROBLEM_CHECK_MS = 5_000L
        private const val LAW_TICK_MS = 5_000L
        private const val POSITION_DEVICE_LIMIT = 80
        private const val DRONE_TTL_MS = 5 * 60_000L
        private const val HOME_ID = "home"
        private const val VISITS_KEY = "__visits__"
        private const val HOME_RADIUS_M = 150.0
        private const val HOME_MIN_VISIT_MS = 20 * 60_000L
        private const val HOME_VISIT_ROLL_MS = 6 * 60 * 60_000L
        private const val HOME_BASELINE_MIN_HITS = 3
        private const val HOME_STABLE_WIFI_MIN_VISITS = 2
        private const val HOME_ALERT_COOLDOWN_MS = 24 * 60 * 60_000L
        private val HOME_CONCERNING_KINDS = setOf(
            com.rfwatch.core.id.DeviceKind.TRACKER, com.rfwatch.core.id.DeviceKind.FLEET,
            com.rfwatch.core.id.DeviceKind.CAMERA_IOT, com.rfwatch.core.id.DeviceKind.LAW_ENFORCEMENT,
            com.rfwatch.core.id.DeviceKind.DRONE, com.rfwatch.core.id.DeviceKind.HOTSPOT,
        )
        private const val FOLLOWER_CHECK_INTERVAL_MS = 2 * 60_000L
        /** A rarely heard device has weeks of history; reading the whole track for it would hold up scanning. */
        private const val FOLLOWER_TRACK_MAX_MS = 24 * 60 * 60_000L
        private const val FOLLOWER_WINDOW_MS = 3 * 60 * 60_000L
        private const val FOLLOWER_MIN_HITS = 3
        private const val FOLLOWER_CANDIDATE_LIMIT = 40
        private const val FOLLOWER_ALERT_COOLDOWN_MS = 30 * 60_000L
        private const val DRONE_ALERT_COOLDOWN_MS = 10 * 60_000L
        private const val POSITION_SAMPLE_LIMIT = 120
        private const val LOCATE_SAMPLE_LIMIT = 400
        /** Over an hour of a device heard all the time, so a stop does not push out the walk before it. */
        private const val DRIVE_BY_SAMPLE_LIMIT = 2_000
        private const val PURGE_CHUNK = 20_000
        private const val CELL_SCAN_INTERVAL_MS = 6_000L
        private const val CELL_HISTORY_CAP = 60
        private const val CELL_HANDOVER_CAP = 20
        private const val RF_ENV_BLE_WINDOW_MS = 30_000L
        private const val RF_ENV_INTERVAL_MS = 9_000L
        private const val RF_ENV_WIFI_MAX_AGE_MS = 90_000L
        private const val STILL_RADIUS_M = 60.0
        /** Longer than [LocationFixHolder] keeps a position after updates stop. */
        private const val STILL_FOR_MS = 3 * 60_000L
        private const val GROWN_NETWORK_KEEP_MS = 24 * 60 * 60_000L
        private const val CELL_SAME_READING_MS = 50L
        /** A rougher position can't tell whether 4G worked in this very place. */
        private const val CELL_PLACE_MAX_ACC_M = 200.0
        private const val MAX_FIX_AGE_MS = 120_000L
        private const val MAX_FIX_ACCURACY_M = 100.0
        private const val ROOM_FINDING_TTL_MS = 120_000L
        private const val MAP_ESTIMATE_DEVICE_LIMIT = 24
        private const val MAP_ESTIMATE_SAMPLE_LIMIT = 240
        private const val FOLLOWER_DEVICE_HISTORY_LIMIT = 500
    }
}
