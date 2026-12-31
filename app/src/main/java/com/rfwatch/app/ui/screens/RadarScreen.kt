package com.rfwatch.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.ui.DeviceDest
import com.rfwatch.app.ui.DeviceFilter
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.StatusFilter
import com.rfwatch.app.ui.TimeWindow
import com.rfwatch.app.ui.categoryTier
import com.rfwatch.app.ui.friendlyName
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.detect.Category
import com.rfwatch.core.df.EstimateStatus
import com.rfwatch.core.df.RadarTracker
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.id.RemoteIdInfo
import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.MapAgg
import com.rfwatch.core.map.PlaceMethod
import com.rfwatch.core.model.Band
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin

private val RadarRingsM = listOf(1.0, 4.0, 15.0, 50.0, 120.0)
private val RadarRangesM = listOf(10.0, 25.0, 50.0, 100.0, 250.0)
private const val RADAR_MIN_M = 0.3
private val RadarClosedByDefault = setOf(Category.UNNAMED, Category.HIDDEN_NETS)
private const val SWARM_MIN_M = 0.5
private const val SWARM_MAX_M = 100.0
private const val LAW_BANNER_KEEP_MS = 10 * 60_000L

private fun radarRadiusOf(m: Double, maxM: Double): Float =
    (ln(m.coerceIn(RADAR_MIN_M, maxM) / RADAR_MIN_M) / ln(maxM / RADAR_MIN_M)).toFloat()

private fun swarmX(m: Double): Float =
    (log10(m.coerceIn(SWARM_MIN_M, SWARM_MAX_M) / SWARM_MIN_M) / log10(SWARM_MAX_M / SWARM_MIN_M)).toFloat()

private enum class DistQuality(val badge: String) {
    EXACT("GPS"),
    CALIBRATED("CAL"),
    ESTIMATE("EST"),
}

private enum class BearingSource {
    EXACT_GPS,
    TRILATERATED,
    COMPASS_SHADOW,
}

private data class HuntRadarTarget(
    val id: String,
    val label: String,
    val category: Category,
    val tier: DeviceTier,
    val rssi: Int,
    val distM: Double,
    val distQuality: DistQuality,
    val bearingDeg: Double?,
    val bearingSource: BearingSource?,
    val spreadDb: Int?,
    val phy: String,
    val vendor: String?,
    val detail: String,
    val isWifi: Boolean,
    val txPower1m: Int?,
    val rawAdvHex: String?,
    val remoteId: RemoteIdInfo?,
    val isMine: Boolean,
    val contact: LiveContact,
    val stored: DeviceEntity?,
) {
    val color: Color get() = categoryColor(category)
    val alert: Boolean get() = tier == DeviceTier.ALERT
    val flagged: Boolean get() = tier != DeviceTier.HINT
}

/** Room kept around the radar's ring for its compass letters or sector names. */
private val RADAR_MARGIN = 24.dp
/** In [RadarLayout.SCROLL] the list's rows come after the header and the radar, starting at the filter bar. */
private const val SCROLL_RESULTS_AT = 2

/**
 * Calm Tactical Radar HUD for RFWatch. The radar takes one half and the Flagged / Named / All bar with its list the
 * other, so both stay in view ([radarLayout]):
 *  - Scan-health console sourced from the same live targets as the scope (no status contradiction).
 *  - High-contrast dark phosphor scope with pulsing markers reserved strictly for ALERT tier.
 *  - Compass phones: Heading-Up / North-Up bearings with 30°-arc turn-coverage bezel.
 *    While the direction is lost it stays empty and says how to get it back.
 *  - No-compass phones: 8-sector layout with anti-collision spreading.
 *  - Bluetooth & Wi-Fi category picker + one-tap BLE Advert / Drone Telemetry / GATT / Ring Inspector.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RadarScreen(
    vm: RfWatchViewModel,
    modifier: Modifier = Modifier,
    /** The radar alone fills the screen. [problem] is then the only word about what stops the scanning. */
    full: Boolean = false,
    problem: String? = null,
    onFull: (Boolean) -> Unit = {},
) {
    val headingState by vm.heading.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val devices by vm.devices.collectAsState()
    val law by vm.lawEncounter.collectAsState()
    val positions by vm.positions.collectAsState()
    val drones by vm.drones.collectAsState()
    val followers by vm.followers.collectAsState()
    val userLocation by vm.userLocation.collectAsState()
    val health by vm.scanHealth.collectAsState()
    val bleState by vm.bleScanState.collectAsState()
    val session by vm.scanSession.collectAsState()
    val nav by vm.deviceNav.collectAsState()

    var filter by rememberSaveable { mutableIntStateOf(1) } // 0 Threats, 1 Named, 2 All
    var catFilterName by rememberSaveable { mutableStateOf<String?>(null) }
    val catFilter = catFilterName?.let { n -> Category.entries.firstOrNull { it.name == n } }
    var includeWifi by rememberSaveable { mutableStateOf(true) }
    var northUp by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    var chartContactId by remember { mutableStateOf<String?>(null) }
    var inspectedId by remember { mutableStateOf<String?>(null) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var sessionDialog by remember { mutableStateOf(false) }
    var confirmClearSession by remember { mutableStateOf(false) }
    var zoom by rememberSaveable { mutableStateOf<Double?>(null) } // null = Auto
    val openCats = remember { mutableStateMapOf<String, Boolean>() }

    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2_000); nowMs = System.currentTimeMillis() } }

    val trendTracker = remember { TrendTracker() }
    val radarListState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    var resultsAt by remember { mutableIntStateOf(0) } // where the list's own rows start
    var cardAt by remember { mutableIntStateOf(1) } // where the selected device's card goes
    var returnTo by remember { mutableStateOf<Pair<Int, Int>?>(null) } // where the list was when a row's card was opened

    LaunchedEffect(nav) {
        val n = nav ?: return@LaunchedEffect
        if (n.dest != DeviceDest.LOCATE) return@LaunchedEffect
        selected = n.deviceId
        chartContactId = n.deviceId
        onFull(false) // its card is in the list
        vm.consumeNav(n)
    }

    val storedById = remember(devices) { devices.associateBy { it.id } }
    val liveNow = remember(contacts, nowMs) {
        val cutoffRef = maxOf(nowMs, System.currentTimeMillis() - 1_000L)
        contacts.values.filter { it.isLiveNow(cutoffRef) }
    }
    // On a timer, not on the device count: positions change as you walk even when the count doesn't.
    val currentLive by rememberUpdatedState(liveNow)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                com.rfwatch.app.ui.historyOrNull { vm.refreshPositions(currentLive.map { it.id }) }
                kotlinx.coroutines.delay(5_000)
            }
        }
    }
    remember(contacts, nowMs) { trendTracker.update(liveNow, nowMs) }

    val heading = headingState.deg
    val allTargets = remember(liveNow, storedById, positions, drones, userLocation, includeWifi, nowMs) {
        buildList {
            for (c in liveNow) {
                val isWifi = c.band == Band.WIFI
                if (isWifi && !includeWifi) continue
                val stored = storedById[c.id]
                if (stored?.isOwnDevice == true || stored?.isAllowlisted == true) continue
                val cat = categoryOf(c, stored)
                val tier = radarTier(c, stored)
                val kindNow = if (c.kind != DeviceKind.UNKNOWN) c.kind else stored?.effectiveKind() ?: DeviceKind.UNKNOWN
                val label = friendlyName(stored?.nickname, c.label.takeIf { it != c.id }, c.brand ?: stored?.brand, kindNow, c.id, c.model ?: stored?.model)
                val rid = c.remoteId ?: drones[c.id]?.info

                var distM = RadarTracker.distanceM(c.lastRssi, c.txPower1m ?: -59)
                var distQ = if (c.txPower1m != null) DistQuality.CALIBRATED else DistQuality.ESTIMATE
                var bearingDeg: Double? = null
                var bearingSrc: BearingSource? = null
                var spreadDb: Int? = null

                // Priority 1: Exact Remote ID broadcast coordinates
                val ridLat = rid?.lat; val ridLon = rid?.lon
                if (userLocation != null && ridLat != null && ridLon != null) {
                    val (dm, brg) = MapAgg.distanceBearing(userLocation!!.lat, userLocation!!.lon, ridLat, ridLon)
                    distM = dm.coerceIn(RADAR_MIN_M, 500.0)
                    distQ = DistQuality.EXACT
                    bearingDeg = brg
                    bearingSrc = BearingSource.EXACT_GPS
                }
                // Priority 2: Compass body-shadow bearing from RadarTracker
                if (bearingDeg == null) {
                    vm.radarTracker.bearing(c.id, nowMs)?.let { b ->
                        bearingDeg = b.deg
                        bearingSrc = BearingSource.COMPASS_SHADOW
                        spreadDb = b.spreadDb
                    }
                }
                // Priority 3: GPS-trilaterated bearing from LocateTracker or RFWatch DriveBy/Centroid
                if (bearingDeg == null && userLocation != null) {
                    val locView = vm.locateTracker.view(c.id, layer = if (isWifi) Layer.WIFI else Layer.BLE)
                    val place = locView?.place
                    if (place != null && place.lat != 0.0 && place.lon != 0.0 && place.method == PlaceMethod.TRILATERATED) {
                        val (dm, brg) = MapAgg.distanceBearing(userLocation!!.lat, userLocation!!.lon, place.lat, place.lon)
                        distM = dm.coerceIn(RADAR_MIN_M, 250.0)
                        bearingDeg = brg
                        bearingSrc = BearingSource.TRILATERATED
                    } else if (c.estimate?.status == EstimateStatus.LOCATED && c.estimate.bearingFromUserDeg != null) {
                        bearingDeg = c.estimate.bearingFromUserDeg
                        c.estimate.distanceFromUserM?.let { distM = it.coerceIn(RADAR_MIN_M, 250.0) }
                        bearingSrc = BearingSource.TRILATERATED
                    } else {
                        val pos = positions[c.id]
                        if (pos?.directional == true) {
                            val (dm, brg) = MapAgg.distanceBearing(userLocation!!.lat, userLocation!!.lon, pos.lat, pos.lon)
                            distM = dm.coerceIn(RADAR_MIN_M, 250.0)
                            bearingDeg = brg
                            bearingSrc = BearingSource.TRILATERATED
                        }
                    }
                }

                val rawHex = c.rawAdvHex ?: stored?.radioDetails?.substringAfter("Raw advertisement hex: ", "")?.substringBefore(" ")?.takeIf { it.length >= 4 }
                add(
                    HuntRadarTarget(
                        id = c.id,
                        label = label,
                        category = cat,
                        tier = tier,
                        rssi = c.lastRssi,
                        distM = distM,
                        distQuality = distQ,
                        bearingDeg = bearingDeg,
                        bearingSource = bearingSrc,
                        spreadDb = spreadDb,
                        phy = c.phy,
                        vendor = c.brand ?: stored?.brand,
                        detail = rid?.summary()?.takeIf { it.isNotBlank() } ?: c.detail,
                        isWifi = isWifi,
                        txPower1m = c.txPower1m,
                        rawAdvHex = rawHex,
                        remoteId = rid,
                        isMine = stored?.isOwnDevice == true,
                        contact = c,
                        stored = stored,
                    ),
                )
            }
        }
    }

    val countsByCat = remember(allTargets) { allTargets.groupingBy { it.category }.eachCount() }
    val alertTotal = remember(allTargets) { allTargets.count { it.tier == DeviceTier.ALERT } }
    val checkTotal = remember(allTargets) { allTargets.count { it.tier == DeviceTier.CHECK } }
    val flaggedTotal = alertTotal + checkTotal
    // "BLE only" hides these from the scope, but the header must not say nothing is flagged.
    val hiddenWifiTiers = remember(liveNow, storedById, includeWifi) {
        if (includeWifi) emptyList() else liveNow.filter { it.band == Band.WIFI }.map { radarTier(it, storedById[it.id]) }
    }
    val flaggedMode = filter == 0 && catFilter == null

    val visible = remember(allTargets, filter, catFilter) {
        allTargets.filter { t ->
            when {
                catFilter != null -> t.category == catFilter
                filter == 0 -> t.flagged
                filter == 1 -> t.category != Category.UNNAMED && t.category != Category.HIDDEN_NETS
                else -> true
            }
        }.sortedWith(compareByDescending<HuntRadarTarget> { it.tier.ordinal }.thenBy { it.distM })
    }

    val view = radarView(vm.hasCompass, heading)
    val advice = compassAdvice(vm.hasCompass, headingState)
    val sectorAngles = remember(visible, view, flaggedMode) {
        if (view != RadarView.SECTORS) emptyMap()
        else {
            val out = HashMap<String, Double>(visible.size)
            val bySector = visible.groupBy { RadarTracker.sectorCenterDeg(it.category, threatsOnly = flaggedMode) }
            for ((center, group) in bySector) {
                out.putAll(RadarTracker.spreadSectorAngles(center, group.map { it.id }))
            }
            out
        }
    }

    fun screenAngleDeg(t: HuntRadarTarget): Double? = when (view) {
        RadarView.DIRECTION -> t.bearingDeg?.let { brg -> if (northUp) brg else brg - heading!! }
        RadarView.NO_DIRECTION -> null
        RadarView.SECTORS -> sectorAngles[t.id]
    }

    val placed = remember(visible, heading, northUp, sectorAngles) {
        visible.mapNotNull { t -> screenAngleDeg(t)?.let { a -> t to a } }
    }
    val pendingCompass = remember(visible, heading, placed) {
        if (view == RadarView.SECTORS) emptyList()
        else {
            val placedIds = placed.mapTo(HashSet()) { it.first.id }
            visible.filter { it.id !in placedIds }
        }
    }
    val autoRange = remember(placed) {
        RadarRangesM.firstOrNull { r -> placed.all { (t, _) -> t.distM <= r } } ?: RadarRangesM.last()
    }
    val rangeM = zoom ?: autoRange
    val coverageMask = remember(headingState.deg, nowMs) {
        if (view == RadarView.DIRECTION) vm.radarTracker.turnCoverageMask(nowMs) else 0
    }
    val coveredBins = Integer.bitCount(coverageMask)

    fun toResults() { scrollScope.launch { radarListState.scrollToItem(resultsAt) } }
    // A device picked anywhere shows its card at the top of the list, so go there; the tap would look dead otherwise.
    // Closing the card goes back to the row it was opened from.
    LaunchedEffect(selected, chartContactId) {
        if (selected != null || chartContactId != null) toResults()
        else returnTo?.let { (row, offset) -> returnTo = null; radarListState.requestScrollToItem(row, offset) }
    }
    val selTarget = visible.firstOrNull { it.id == selected }
    val chartContact = chartContactId?.let { id -> contacts[id] ?: devices.firstOrNull { it.id == id }?.let { vm.contactFor(id) } }
    fun closeCard() { selected = null; chartContactId = null }
    fun pickRow(id: String) {
        // The row of the open card closes it, and the list stays where it is.
        if (id == selected) { returnTo = null; closeCard(); return }
        returnTo = placeWithoutCards(
            radarListState.firstVisibleItemIndex, radarListState.firstVisibleItemScrollOffset, cardAt, listOfNotNull(selTarget, chartContact).size,
        )
        selected = id
    }

    val liveFilter = DeviceFilter(window = TimeWindow.LIVE, status = setOf(StatusFilter.THREATS))
    val located = allTargets.count { positions[it.id]?.directional == true || it.contact.estimate?.status == EstimateStatus.LOCATED }
    val console: @Composable (Boolean) -> Unit = { compact -> RadarConsole(
        compact = compact,
        alerts = alertTotal,
        checks = checkTotal,
        nearby = allTargets.size,
        located = located,
        followers = followers.size,
        hiddenAlerts = hiddenWifiTiers.count { it == DeviceTier.ALERT },
        hiddenChecks = hiddenWifiTiers.count { it == DeviceTier.CHECK },
        lawActive = law?.active == true,
        health = health, bleState = bleState, gpsAccuracyM = userLocation?.accuracyM, nowMs = maxOf(nowMs, health.updatedMs),
        session = session, onRec = { sessionDialog = true },
        onFlagged = { vm.openDevicesWith(liveFilter) },
    ) }
    var consoleOpen by rememberSaveable { mutableStateOf(false) }

    val filterBar: @Composable () -> Unit = {
        val flaggedTab = if (flaggedTotal > 0) "Flagged ($flaggedTotal)" else "Flagged"
        HuntSeg(listOf(flaggedTab, "Named", "All"), filter) {
            filter = it
            catFilterName = null
            returnTo = null
            selected = null
            toResults()
        }
    }
    val northToggle: @Composable () -> Unit = {
        Row(
            Modifier.defaultMinSize(minHeight = 36.dp)
                .background(ConsolePanel, RoundedCornerShape(10.dp))
                .border(1.dp, ConsoleOutline, RoundedCornerShape(10.dp))
                .clickable { northUp = !northUp }
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (northUp) "N-UP" else "HDG",
                color = OkGreen, fontSize = 11.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold,
            )
        }
    }
    val density = LocalDensity.current
    var radarHeight by remember { mutableStateOf(Float.MAX_VALUE) } // dp
    val adviceOnRadar = full || adviceFits(radarHeight, density.fontScale)
    val scopePane: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            RadarScope(
                visible, placed, rangeM, flaggedMode, view, advice.takeIf { adviceOnRadar }, northUp, heading, coverageMask, selected,
                onSelect = { selected = it }, full = full, onFull = onFull,
                modifier = Modifier.fillMaxWidth().weight(1f).onSizeChanged { radarHeight = it.height / density.density },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                RadarRangeChip(if (zoom == null) "Auto ${rangeM.toInt()}m" else "Auto", zoom == null, Modifier.weight(1.45f)) { zoom = null }
                for (r in RadarRangesM) RadarRangeChip("${r.toInt()}m", zoom == r, Modifier.weight(1f)) { zoom = r }
                if (full && view != RadarView.SECTORS) northToggle()
            }
        }
    }
    // Police notice and "Travelling with you". Always part of the first item of what they are in: as an item of their
    // own they would be added above the rows on screen, out of view.
    val warnings: @Composable () -> Unit = {
        if (advice != null && !adviceOnRadar) CompassAdvice(advice, Modifier.fillMaxWidth())
        law?.let { encounter ->
            if (encounter.active || nowMs - encounter.lastSeenMs < LAW_BANNER_KEEP_MS) LawBanner(encounter)
        }
        if (followers.isNotEmpty()) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = WarnAmber.copy(alpha = 0.10f)),
                border = BorderStroke(1.dp, WarnAmber.copy(alpha = 0.6f)),
            ) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("TRAVELLING WITH YOU (${followers.size})", fontSize = 11.5.sp, color = WarnAmber, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    followers.values.sortedByDescending { it.score }.forEach { f ->
                        val c = contacts[f.deviceId]
                        Text(
                            "• ${c?.label ?: f.deviceId} — ${f.distinctLocations} places, ${"%.1f".format(f.maxSeparationM / 1000)} km apart",
                            fontSize = 11.5.sp, color = ConsoleText,
                            modifier = Modifier.clickable { selected = f.deviceId; chartContactId = f.deviceId },
                        )
                    }
                }
            }
        }
    }
    val controls: @Composable () -> Unit = {
        // 2. Category Picker pill + BLE+Wi-Fi toggle + Compass mode chip
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val catCol = catFilter?.let { categoryColor(it) } ?: RadarCyan
            Row(
                Modifier.weight(1f).defaultMinSize(minHeight = 36.dp)
                    .background(if (catFilter != null) catCol.copy(alpha = 0.16f) else ConsolePanel, RoundedCornerShape(10.dp))
                    .border(1.dp, if (catFilter != null) catCol else ConsoleOutline, RoundedCornerShape(10.dp))
                    .clickable { pickerOpen = true }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (catFilter != null) {
                    Icon(categoryIcon(catFilter), contentDescription = null, tint = catCol, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "${catFilter.short} (${countsByCat[catFilter] ?: 0})",
                        color = ConsoleText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Icon(
                        Icons.Filled.Close, "Clear category", tint = catCol,
                        modifier = Modifier.size(16.dp).clickable { catFilterName = null; returnTo = null; selected = null },
                    )
                } else {
                    Icon(Icons.Filled.FilterList, "Category filter", tint = RadarCyan, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Category (${AllHuntCategories.size})",
                        color = ConsoleText, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text("▾", color = RadarCyan, fontSize = 12.sp)
                }
            }

            Row(
                Modifier.defaultMinSize(minHeight = 36.dp)
                    .background(if (includeWifi) RadarCyan.copy(alpha = 0.14f) else ConsolePanel, RoundedCornerShape(10.dp))
                    .border(1.dp, if (includeWifi) RadarCyan else ConsoleOutline, RoundedCornerShape(10.dp))
                    .clickable { includeWifi = !includeWifi }
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (includeWifi) "BLE+Wi-Fi" else "BLE only",
                    color = if (includeWifi) RadarCyan else ConsoleMuted,
                    fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                )
            }

            if (view != RadarView.SECTORS) northToggle()
        }
    }
    val results: LazyListScope.() -> Unit = {
        // 5. Focused Selected Target Card
        if (selTarget != null) {
            item(key = "selected-card") {
                HuntCard(accent = selTarget.color) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(34.dp).background(selTarget.color.copy(alpha = 0.16f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(categoryIcon(selTarget.category), contentDescription = null, tint = selTarget.color, modifier = Modifier.size(19.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(selTarget.label, color = ConsoleText, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                            Text(
                                listOfNotNull(selTarget.category.title, selTarget.vendor, selTarget.phy.ifEmpty { null }).joinToString(" · "),
                                color = ConsoleMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("${selTarget.rssi} dBm", color = selTarget.color, fontFamily = HuntMono, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "${fmtBar(selTarget.distM)} ${selTarget.distQuality.badge}",
                                color = if (selTarget.distQuality == DistQuality.EXACT) OkGreen else ConsoleMuted,
                                fontFamily = HuntMono, fontSize = 10.5.sp,
                            )
                        }
                        IconButton(onClick = { closeCard() }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Filled.Close, "Close", tint = ConsoleMuted, modifier = Modifier.size(18.dp))
                        }
                    }

                    // Without a direction now, one worked out by turning round earlier isn't shown as if it still held.
                    val bearingNow = selTarget.bearingDeg.takeUnless { view == RadarView.NO_DIRECTION && selTarget.bearingSource == BearingSource.COMPASS_SHADOW }
                    val bearingLine = bearingNow?.let { brg ->
                        val cue = heading?.let { " · ${RadarTracker.turnCue(brg, it)}" } ?: ""
                        val src = when (selTarget.bearingSource) {
                            BearingSource.EXACT_GPS -> "Exact GPS"
                            BearingSource.TRILATERATED -> "Map fix"
                            BearingSource.COMPASS_SHADOW -> "Shadow Δ${selTarget.spreadDb ?: 0} dB"
                            else -> ""
                        }
                        "Bearing %03d° %s%s (%s)".format(brg.toInt(), compassOf(brg), cue, src)
                    }
                    if (bearingLine != null) {
                        Text(bearingLine, color = RadarCyan, fontSize = 11.5.sp, fontFamily = HuntMono, modifier = Modifier.padding(top = 4.dp))
                    }
                    if (selTarget.detail.isNotBlank()) {
                        Text(selTarget.detail, color = ConsoleMuted, fontSize = 11.5.sp, maxLines = 2, modifier = Modifier.padding(top = 3.dp))
                    }

                    val spark = remember(contacts, selTarget.id) { trendTracker.history(selTarget.id) }
                    if (spark.size >= 2) RadarSparkline(spark, selTarget.color)

                    FlowRow(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        HuntPillButton("Hunt", RadarCyan, Icons.Filled.GpsFixed) { vm.openDevice(selTarget.id, DeviceDest.HUNT) }
                        if (!selTarget.isWifi) {
                            HuntPillButton("Inspect", RadarCyan, Icons.Filled.Search) { inspectedId = selTarget.id }
                        }
                        HuntPillButton(if (chartContactId == selTarget.id) "Hide chart" else "Signal chart", ConsoleMuted) {
                            chartContactId = if (chartContactId == selTarget.id) null else selTarget.id
                        }
                        HuntPillButton("Map", SignalBlue) { vm.openDevice(selTarget.id, DeviceDest.MAP) }
                        HuntPillButton("Details", ConsoleMuted) { vm.openDevice(selTarget.id, DeviceDest.DETAILS) }
                        HuntPillButton(
                            if (selTarget.isMine) "Mine" else "Mark mine",
                            if (selTarget.isMine) OkGreen else ConsoleMuted,
                            if (selTarget.isMine) Icons.Filled.Star else Icons.Filled.StarBorder,
                        ) {
                            vm.setDeviceFlags(selTarget.id, own = !selTarget.isMine)
                        }
                    }
                }
            }
        }

        chartContact?.let { c ->
            item(key = "locate-${c.id}") { DeviceLocateChart(vm, c, userLocation) { chartContactId = null } }
        }
        if (view == RadarView.DIRECTION && placed.isEmpty() && visible.isNotEmpty()) {
            item(key = "turn-hint") {
                Text(
                    "Turn slowly in a circle ($coveredBins/12 arcs swept) to lock compass bearings on ${visible.size} live devices.",
                    color = RadarCyan, fontSize = 11.5.sp, modifier = Modifier.padding(horizontal = 2.dp),
                )
            }
        }
        // Every device the bar above selects, by category (alerts first, closest first), then the distance strip.
        if (visible.isNotEmpty()) {
            val groupedTargets = RadarTracker.groupByCategory(visible, { it.category }, { it.distM }, { it.rssi })
            item(key = "prox-hdr") {
                HuntSectionTitle(nearbyHeading(visible.size, allTargets.size, groupedTargets.size, pendingCompass.size), Modifier.padding(top = 4.dp))
            }
            for ((cat, targets) in groupedTargets) {
                val isOpen = openCats[cat.name] ?: (flaggedMode || catFilter == cat || cat !in RadarClosedByDefault)
                val catCol = categoryColor(cat)
                item(key = "rcat-hdr-${cat.name}") {
                    val catIsAlert = categoryTier(cat) == DeviceTier.ALERT
                    Row(
                        Modifier.fillMaxWidth()
                            .defaultMinSize(minHeight = 38.dp)
                            .background(if (catIsAlert) catCol.copy(alpha = 0.08f) else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable { openCats[cat.name] = !isOpen }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (isOpen) "▾" else "▸", color = ConsoleMuted, fontSize = 13.sp, modifier = Modifier.width(16.dp))
                        Box(Modifier.size(8.dp).background(catCol, CircleShape))
                        Spacer(Modifier.width(7.dp))
                        Icon(categoryIcon(cat), contentDescription = null, tint = catCol, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            cat.title.uppercase(),
                            color = if (catIsAlert) catCol else ConsoleText,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(fmtBar(targets.first().distM), color = ConsoleMuted, fontSize = 10.5.sp, fontFamily = HuntMono)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${targets.size}",
                            color = if (catIsAlert) catCol else RadarCyan,
                            fontSize = 11.5.sp,
                            fontFamily = HuntMono,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (isOpen) {
                    items(targets, key = { "bar-" + it.id }) { t ->
                        TargetProximityRow(t, t.id == selected) { pickRow(t.id) }
                    }
                }
            }
            item(key = "swarm") {
                DistanceSwarm(visible, selected) { if (it != selected) pickRow(it) }
            }
        } else {
            item(key = "empty") {
                val scanGap = bleScanGap(bleState, health.updatedMs, health.blePerMin, maxOf(nowMs, health.updatedMs))
                Text(
                    when {
                        allTargets.isEmpty() && scanGap != null -> "$scanGap."
                        catFilter != null -> "No ${catFilter.title.lowercase()} heard right now."
                        filter == 0 -> "No flagged transmitters detected."
                        else -> "Scanning nearby Bluetooth & Wi-Fi radios…"
                    },
                    color = ConsoleMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        item(key = "inventory-link") {
            TextButton(onClick = { vm.openDevicesWith(DeviceFilter()) }, modifier = Modifier.fillMaxWidth()) {
                Text("All ${devices.size} saved devices → Devices", fontSize = 12.5.sp, color = RadarCyan)
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }

    if (full) {
        BackHandler { onFull(false) }
        Column(modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            fullScreenNote(problem, law?.active == true, followers.size)?.let {
                Text(it, color = WarnAmber, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            }
            scopePane(Modifier.fillMaxWidth().weight(1f))
        }
    } else BoxWithConstraints(modifier.fillMaxSize()) {
        val layout = radarLayout(maxWidth.value, maxHeight.value)
        SideEffect {
            resultsAt = if (layout == RadarLayout.SCROLL) SCROLL_RESULTS_AT else 0
            cardAt = if (layout == RadarLayout.SCROLL) SCROLL_RESULTS_AT + 2 else 1
        }
        // The panel isn't drawn in SCROLL, where Back would seem to do nothing.
        BackHandler(enabled = consoleOpen && layout != RadarLayout.SCROLL) { consoleOpen = false }
        val list: @Composable (Modifier) -> Unit = { m ->
            LazyColumn(m, state = radarListState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "controls") { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { warnings(); controls() } }
                results()
            }
        }
        val strip: @Composable () -> Unit = { Box(Modifier.clickable { consoleOpen = true }) { console(true) } }
        when (layout) {
            RadarLayout.SPLIT -> Column(
                Modifier.fillMaxSize().padding(horizontal = 12.dp).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                strip()
                scopePane(Modifier.fillMaxWidth().weight(1f))
                Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    filterBar()
                    list(Modifier.fillMaxWidth().weight(1f))
                }
            }
            RadarLayout.SIDE_BY_SIDE -> Row(
                Modifier.fillMaxSize().padding(horizontal = 12.dp).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                scopePane(Modifier.weight(1f).fillMaxHeight().padding(bottom = 6.dp))
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    strip()
                    filterBar()
                    list(Modifier.fillMaxWidth().weight(1f))
                }
            }
            RadarLayout.SCROLL -> LazyColumn(
                Modifier.fillMaxSize(), state = radarListState, verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                item(key = "radar-header") { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { console(false); warnings() } }
                item(key = "scope") { scopePane(Modifier.fillMaxWidth().height(minOf(maxWidth.value, 380f).dp)) }
                item(key = "seg") { filterBar() }
                item(key = "controls") { controls() }
                results()
            }
        }
        // The full header lies over the radar while open, so the two halves don't move.
        if (consoleOpen && layout != RadarLayout.SCROLL) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clickable { consoleOpen = false }) { console(false) }
        }
    }

    if (pickerOpen) {
        HuntCategoryPickerSheet(
            counts = countsByCat,
            selected = catFilter,
            flaggedOnly = filter == 0 && catFilter == null,
            totalAll = allTargets.size,
            totalFlagged = flaggedTotal,
            onSelectAll = { catFilterName = null; filter = 2; returnTo = null; selected = null; pickerOpen = false; toResults() },
            onSelectFlagged = { catFilterName = null; filter = 0; returnTo = null; selected = null; pickerOpen = false; toResults() },
            onSelectCategory = { cat -> catFilterName = cat.name; returnTo = null; selected = null; pickerOpen = false; toResults() },
            onDismiss = { pickerOpen = false },
        )
    }

    inspectedId?.let { id ->
        val t = allTargets.firstOrNull { it.id == id }
        if (t != null) {
            HuntBleInspectorSheet(
                id = t.id,
                title = t.label,
                category = t.category,
                vendor = t.vendor,
                phy = t.phy,
                rssi = t.rssi,
                txPower1m = t.txPower1m,
                rawAdvHex = t.rawAdvHex,
                detail = t.detail,
                cadenceText = vm.cadenceText(t.id),
                remoteId = t.remoteId,
                isMine = t.isMine,
                onHunt = { vm.openDevice(t.id, DeviceDest.HUNT) },
                onDetails = { vm.openDevice(t.id, DeviceDest.DETAILS) },
                onToggleMine = { vm.setDeviceFlags(t.id, own = !t.isMine) },
                onDismiss = { inspectedId = null },
            )
        }
    }

    if (sessionDialog) {
        SessionDialog(
            status = session, onStart = vm::startScanSession, onSave = { vm.saveScanSession() },
            onClear = { confirmClearSession = true }, onDismiss = { sessionDialog = false },
        )
    }
    if (confirmClearSession) {
        AlertDialog(
            onDismissRequest = { confirmClearSession = false },
            title = { Text("Clear this scan session?") },
            text = { Text("This deletes observations tagged to the current session. Your device inventory and observations from other sessions stay saved.") },
            confirmButton = { TextButton(onClick = { vm.clearScanSession(); confirmClearSession = false }) { Text("Clear session") } },
            dismissButton = { TextButton(onClick = { confirmClearSession = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CompassAdvice(advice: String, modifier: Modifier, scroll: Boolean = false) {
    Column(
        modifier
            .background(Color(0xF0050B0F), RoundedCornerShape(12.dp))
            .border(1.dp, WarnAmber.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("The compass can't tell the direction", color = WarnAmber, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
        Text(advice, color = ConsoleText, fontSize = 12.5.sp)
    }
}

internal const val RADAR_FULL = "Full screen radar"
internal const val RADAR_NORMAL = "Back to radar and list"

/** The round radar itself, centred in whatever space it gets. */
@Composable
private fun RadarScope(
    visible: List<HuntRadarTarget>,
    placed: List<Pair<HuntRadarTarget, Double>>,
    rangeM: Double,
    flaggedMode: Boolean,
    view: RadarView,
    advice: String?,
    northUp: Boolean,
    heading: Double?,
    coverageMask: Int,
    selected: String?,
    onSelect: (String?) -> Unit,
    full: Boolean,
    onFull: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val coveredBins = Integer.bitCount(coverageMask)
    val anim = rememberInfiniteTransition(label = "rfwatch-radar")
    val sweep by anim.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )
    val pulse by anim.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )

    val scopeShape = RoundedCornerShape(16.dp)
    val alertsInView = visible.count { it.alert }
    val checksInView = visible.count { it.tier == DeviceTier.CHECK }
    val scopeBorder = when {
        alertsInView > 0 -> DangerRed.copy(alpha = 0.50f)
        checksInView > 0 -> WarnAmber.copy(alpha = 0.35f)
        else -> Color(0xFF16323C)
    }
    val sectorDefs = if (flaggedMode) RadarTracker.THREAT_SECTORS else RadarTracker.ALL_SECTORS
    val hotSectors = remember(visible, flaggedMode) {
        visible.filter { it.alert }.mapTo(HashSet()) { RadarTracker.sectorCenterDeg(it.category, threatsOnly = flaggedMode) }
    }
    val autoTaggedIds = remember(placed, selected) {
        placed.filter { (t, _) -> t.alert && t.id != selected }
            .sortedBy { (t, _) -> t.distM }
            .take(2)
            .mapTo(HashSet()) { it.first.id }
    }

    Box(
        modifier
            .background(Color(0xFF050B0F), scopeShape)
            .border(1.dp, scopeBorder, scopeShape),
    ) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(placed, rangeM) {
                detectTapGestures { tap ->
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val r = radarRadius(size.width.toFloat(), size.height.toFloat(), RADAR_MARGIN.toPx())
                    val hit = placed.minByOrNull { (t, deg) ->
                        val a = Math.toRadians(deg - 90.0)
                        val rr = r * radarRadiusOf(t.distM, rangeM)
                        hypot(c.x + rr * cos(a).toFloat() - tap.x, c.y + rr * sin(a).toFloat() - tap.y)
                    }
                    onSelect(hit?.let { (t, deg) ->
                        val a = Math.toRadians(deg - 90.0)
                        val rr = r * radarRadiusOf(t.distM, rangeM)
                        if (hypot(c.x + rr * cos(a).toFloat() - tap.x, c.y + rr * sin(a).toFloat() - tap.y) < 30.dp.toPx()) t.id else null
                    })
                }
            },
        ) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = radarRadius(size.width.toFloat(), size.height.toFloat(), RADAR_MARGIN.toPx())

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0A2026), Color(0xFF061217), Color(0xFF040A0E)),
                    center = c,
                    radius = r * 1.06f,
                ),
                radius = r,
                center = c,
            )

            val sweepArcStart = sweep - 90f - 42f
            val sweepSteps = 7
            for (k in 0 until sweepSteps) {
                val frac = (k + 1).toFloat() / sweepSteps
                val segSweep = 42f / sweepSteps
                drawArc(
                    color = OkGreen.copy(alpha = 0.015f + 0.09f * frac * frac),
                    startAngle = sweepArcStart + k * segSweep,
                    sweepAngle = segSweep + 0.4f,
                    useCenter = true,
                    topLeft = Offset(c.x - r, c.y - r),
                    size = Size(r * 2f, r * 2f),
                )
            }
            val leadRad = Math.toRadians(sweep - 90.0)
            drawLine(
                color = OkGreen.copy(alpha = 0.48f),
                start = c,
                end = Offset(c.x + r * cos(leadRad).toFloat(), c.y + r * sin(leadRad).toFloat()),
                strokeWidth = 2.2f,
                cap = StrokeCap.Round,
            )

            val gridCol = Color(0xFF173840)
            val ringPaint = android.graphics.Paint().apply {
                color = Color(0xFF5D8591).toArgb()
                textSize = 9.5.sp.toPx()
                isAntiAlias = true
                typeface = android.graphics.Typeface.MONOSPACE
            }
            for (m in RadarRingsM.filter { it < rangeM }) {
                val rr = r * radarRadiusOf(m, rangeM)
                drawCircle(gridCol, rr, c, style = Stroke(1.2f))
                val ang = Math.toRadians(210.0 - 90.0)
                drawContext.canvas.nativeCanvas.drawText(
                    "${m.toInt()}m",
                    c.x + rr * cos(ang).toFloat() + 3f,
                    c.y + rr * sin(ang).toFloat() + 3f,
                    ringPaint,
                )
            }
            drawCircle(Color(0xFF214E59), r, c, style = Stroke(1.8f))

            if (view == RadarView.DIRECTION) {
                val refRot = if (northUp) 0.0 else -heading!!
                for (bin in 0 until 12) {
                    if ((coverageMask and (1 shl bin)) != 0) {
                        val startDeg = (bin * 30.0 + refRot - 90.0).toFloat()
                        drawArc(
                            color = RadarCyan.copy(alpha = 0.65f),
                            startAngle = startDeg,
                            sweepAngle = 28f,
                            useCenter = false,
                            topLeft = Offset(c.x - r - 4f, c.y - r - 4f),
                            size = Size((r + 4f) * 2f, (r + 4f) * 2f),
                            style = Stroke(3.5f, cap = StrokeCap.Round),
                        )
                    }
                }
                for (deg in 0 until 360 step 30) {
                    val rad = Math.toRadians(deg + refRot - 90.0)
                    val major = deg % 90 == 0
                    val inner = if (major) 0f else r * 0.94f
                    drawLine(
                        if (major) gridCol else Color(0xFF1E444D),
                        Offset(c.x + inner * cos(rad).toFloat(), c.y + inner * sin(rad).toFloat()),
                        Offset(c.x + r * cos(rad).toFloat(), c.y + r * sin(rad).toFloat()),
                        if (major) 1.2f else 1.5f,
                    )
                }
                val cardPaint = android.graphics.Paint().apply {
                    textSize = 10.sp.toPx(); isAntiAlias = true; isFakeBoldText = true
                    textAlign = android.graphics.Paint.Align.CENTER
                }
                for ((deg, lbl) in listOf(0.0 to "N", 90.0 to "E", 180.0 to "S", 270.0 to "W")) {
                    val rad = Math.toRadians(deg + refRot - 90.0)
                    val pt = Offset(c.x + (r + 13.dp.toPx()) * cos(rad).toFloat(), c.y + (r + 13.dp.toPx()) * sin(rad).toFloat())
                    if (lbl == "N") {
                        drawCircle(DangerRed, 9.dp.toPx(), pt)
                        cardPaint.color = android.graphics.Color.WHITE
                    } else {
                        cardPaint.color = Color(0xFF7CA5B2).toArgb()
                    }
                    drawContext.canvas.nativeCanvas.drawText(lbl, pt.x, pt.y + 3.5.dp.toPx(), cardPaint)
                }
            } else if (view == RadarView.SECTORS) {
                for (i in 0 until 8) {
                    val divRad = Math.toRadians(i * 45.0 + 22.5 - 90.0)
                    drawLine(Color(0xFF143139), c, Offset(c.x + r * cos(divRad).toFloat(), c.y + r * sin(divRad).toFloat()), 1.2f)
                }
                for (hotCenter in hotSectors) {
                    drawArc(
                        color = DangerRed.copy(alpha = 0.55f),
                        startAngle = (hotCenter - 22.5 - 90.0).toFloat(),
                        sweepAngle = 45f,
                        useCenter = false,
                        topLeft = Offset(c.x - r - 2f, c.y - r - 2f),
                        size = Size((r + 2f) * 2f, (r + 2f) * 2f),
                        style = Stroke(3f),
                    )
                }
                val secPaint = android.graphics.Paint().apply {
                    textSize = 9.sp.toPx(); isAntiAlias = true; isFakeBoldText = true
                    textAlign = android.graphics.Paint.Align.CENTER
                }
                for ((deg, text) in sectorDefs) {
                    val isHot = deg in hotSectors
                    secPaint.color = if (isHot) DangerRed.toArgb() else Color(0xFF7CA5B2).toArgb()
                    val rad = Math.toRadians(deg - 90.0)
                    val labelR = r + 13.dp.toPx()
                    val lx = (c.x + labelR * cos(rad).toFloat()).coerceIn(34.dp.toPx(), size.width - 34.dp.toPx())
                    val ly = (c.y + labelR * sin(rad).toFloat() + 3.dp.toPx()).coerceIn(14.dp.toPx(), size.height - 6.dp.toPx())
                    drawContext.canvas.nativeCanvas.drawText(text, lx, ly, secPaint)
                }
            }

            drawCircle(RadarCyan.copy(alpha = 0.25f), 11f, c)
            drawCircle(Color.White, 5.5f, c)

            placed.firstOrNull { (t, _) -> t.id == selected }?.let { (t, deg) ->
                val rad = Math.toRadians(deg - 90.0)
                val rr = r * radarRadiusOf(t.distM, rangeM)
                val pt = Offset(c.x + rr * cos(rad).toFloat(), c.y + rr * sin(rad).toFloat())
                drawLine(t.color.copy(alpha = 0.55f), c, pt, 1.8f)
            }

            val dimEveryday = alertsInView > 0 && selected == null
            for ((t, deg) in placed) {
                if (t.alert) continue
                val rad = Math.toRadians(deg - 90.0)
                val rr = r * radarRadiusOf(t.distM, rangeM)
                val pt = Offset(c.x + rr * cos(rad).toFloat(), c.y + rr * sin(rad).toFloat())
                val sel = t.id == selected
                val alpha = if (sel) 1f else if (dimEveryday) 0.45f else 0.90f
                if (t.tier == DeviceTier.CHECK) {
                    val sz = if (sel) 9.5f else 7f
                    val diamond = Path().apply {
                        moveTo(pt.x, pt.y - sz); lineTo(pt.x + sz, pt.y); lineTo(pt.x, pt.y + sz); lineTo(pt.x - sz, pt.y); close()
                    }
                    drawPath(diamond, WarnAmber.copy(alpha = alpha))
                    drawPath(diamond, Color.White.copy(alpha = 0.7f * alpha), style = Stroke(1.2f))
                } else {
                    drawCircle(t.color.copy(alpha = 0.20f * alpha), if (sel) 18f else 11f, pt)
                    drawCircle(t.color.copy(alpha = alpha), if (sel) 8.5f else 5.5f, pt)
                }
                if (sel) drawTargetReticle(pt, t.color)
            }

            for ((t, deg) in placed) {
                if (!t.alert) continue
                val rad = Math.toRadians(deg - 90.0)
                val rr = r * radarRadiusOf(t.distM, rangeM)
                val pt = Offset(c.x + rr * cos(rad).toFloat(), c.y + rr * sin(rad).toFloat())
                val sel = t.id == selected
                val ringR = (10f + pulse * 18f)
                drawCircle(t.color.copy(alpha = (1f - pulse) * 0.55f), ringR, pt, style = Stroke(2f))
                val sz = if (sel) 11f else 8.5f
                val diamond = Path().apply {
                    moveTo(pt.x, pt.y - sz); lineTo(pt.x + sz, pt.y); lineTo(pt.x, pt.y + sz); lineTo(pt.x - sz, pt.y); close()
                }
                drawPath(diamond, t.color)
                drawPath(diamond, Color.White.copy(alpha = 0.92f), style = Stroke(1.8f))
                if (sel) drawTargetReticle(pt, Color.White)
            }

            for ((t, deg) in placed) {
                if (t.id !in autoTaggedIds) continue
                val rad = Math.toRadians(deg - 90.0)
                val rr = r * radarRadiusOf(t.distM, rangeM)
                val pt = Offset(c.x + rr * cos(rad).toFloat(), c.y + rr * sin(rad).toFloat())
                drawFloatingTag(pt, "${t.label.take(18)} · ${fmtM(t.distM)}", t.color, compact = true)
            }

            placed.firstOrNull { (t, _) -> t.id == selected }?.let { (t, deg) ->
                val rad = Math.toRadians(deg - 90.0)
                val rr = r * radarRadiusOf(t.distM, rangeM)
                val pt = Offset(c.x + rr * cos(rad).toFloat(), c.y + rr * sin(rad).toFloat())
                val text = "${if (t.label.length > 22) t.label.take(21) + "…" else t.label} · ${fmtM(t.distM)}"
                drawFloatingTag(pt, text, t.color, compact = false)
            }
        }

        if (advice != null) {
            // Over the empty rings, so nothing moves when it comes and goes. It scrolls where it doesn't fit.
            CompassAdvice(advice, Modifier.align(Alignment.Center).padding(horizontal = 20.dp, vertical = 44.dp), scroll = true)
        }
        Text(
            when {
                view == RadarView.NO_DIRECTION -> "NO DIRECTION"
                view == RadarView.DIRECTION -> "${if (northUp) "N-UP" else "HDG"} %03d° %s".format(heading!!.toInt(), compassOf(heading))
                flaggedMode -> "FLAGGED SECTORS"
                else -> "8-SECTOR SCOPE"
            },
            color = Color(0xFF7CA5B2), fontSize = 9.5.sp, fontFamily = HuntMono, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
        )
        Text(
            when {
                alertsInView > 0 -> "$alertsInView ALERT${if (alertsInView == 1) "" else "S"}"
                checksInView > 0 -> "$checksInView CHECK"
                else -> "${visible.size} LIVE"
            },
            color = when {
                alertsInView > 0 -> DangerRed
                checksInView > 0 -> WarnAmber
                else -> RadarCyan
            },
            fontSize = 9.5.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 44.dp),
        )
        IconButton(onClick = { onFull(!full) }, modifier = Modifier.align(Alignment.TopEnd).size(44.dp)) {
            Icon(
                if (full) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                if (full) RADAR_NORMAL else RADAR_FULL, tint = RadarCyan, modifier = Modifier.size(24.dp),
            )
        }
        Text(
            "RNG ${rangeM.toInt()}m",
            color = Color(0xFF6B8E9B), fontSize = 9.5.sp, fontFamily = HuntMono,
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
        )
        Text(
            if (view == RadarView.DIRECTION) "ARC $coveredBins/12 · ${placed.size}/${visible.size}" else "${placed.size} PLOTTED",
            color = if (view == RadarView.DIRECTION && coveredBins >= 8) OkGreen else Color(0xFF6B8E9B),
            fontSize = 9.5.sp, fontFamily = HuntMono,
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
        )
    }
}

private fun DrawScope.drawTargetReticle(pt: Offset, col: Color) {
    val rr = 15f
    drawCircle(col, rr, pt, style = Stroke(2f))
    drawLine(col, Offset(pt.x - rr - 5f, pt.y), Offset(pt.x - rr + 3f, pt.y), 2f)
    drawLine(col, Offset(pt.x + rr - 3f, pt.y), Offset(pt.x + rr + 5f, pt.y), 2f)
    drawLine(col, Offset(pt.x, pt.y - rr - 5f), Offset(pt.x, pt.y - rr + 3f), 2f)
    drawLine(col, Offset(pt.x, pt.y + rr - 3f), Offset(pt.x, pt.y + rr + 5f), 2f)
}

private fun DrawScope.drawFloatingTag(pt: Offset, text: String, accent: Color, compact: Boolean) {
    val tp = android.graphics.Paint().apply {
        color = android.graphics.Color.WHITE
        textSize = (if (compact) 10.sp else 11.5.sp).toPx()
        isAntiAlias = true
        isFakeBoldText = true
    }
    val pad = (if (compact) 5.dp else 7.dp).toPx()
    val h = (if (compact) 19.dp else 23.dp).toPx()
    val w = tp.measureText(text) + pad * 2f
    val x = (pt.x - w / 2f).coerceIn(4f, maxOf(4f, size.width - w - 4f))
    val offsetY = (if (compact) 14.dp else 18.dp).toPx()
    val y = (pt.y - h - offsetY).let { if (it < 22.dp.toPx()) pt.y + offsetY else it }
    val corner = CornerRadius(6.dp.toPx())
    drawRoundRect(Color(0xEB071016), Offset(x, y), Size(w, h), corner)
    drawRoundRect(accent.copy(alpha = if (compact) 0.78f else 1f), Offset(x, y), Size(w, h), corner, style = Stroke(if (compact) 1.4f else 1.8f))
    drawContext.canvas.nativeCanvas.drawText(text, x + pad, y + h / 2f - (tp.ascent() + tp.descent()) / 2f, tp)
}

@Composable
private fun RadarRangeChip(text: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier.height(34.dp)
            .background(if (on) RadarCyan.copy(alpha = 0.16f) else ConsolePanel, shape)
            .border(1.dp, if (on) RadarCyan else ConsoleOutline, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (on) RadarCyan else ConsoleMuted,
            fontSize = 11.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, softWrap = false,
        )
    }
}

@Composable
private fun DistanceSwarm(items: List<HuntRadarTarget>, selected: String?, onSelect: (String) -> Unit) {
    val dotPx = with(androidx.compose.ui.platform.LocalDensity.current) { 9.dp.toPx() }
    val spots = remember { arrayOf<List<Pair<HuntRadarTarget, Offset>>>(emptyList()) }
    Box(
        Modifier.fillMaxWidth()
            .background(Color(0xFF061015), RoundedCornerShape(12.dp))
            .border(1.dp, Color(0xFF15303A), RoundedCornerShape(12.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(84.dp).pointerInput(items) {
                detectTapGestures { t ->
                    spots[0].minByOrNull { (_, o) -> hypot(o.x - t.x, o.y - t.y) }
                        ?.takeIf { (_, o) -> hypot(o.x - t.x, o.y - t.y) < dotPx * 2.8f }
                        ?.let { onSelect(it.first.id) }
                }
            },
        ) {
            val axisY = size.height - 17.sp.toPx()
            val left = 8f; val usable = size.width - 16f
            val grid = Color(0xFF173840)
            drawLine(grid, Offset(left, axisY), Offset(left + usable, axisY), 1.4f)
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true; textSize = 9.5.sp.toPx(); color = Color(0xFF6B8E9B).toArgb()
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.MONOSPACE
            }
            for (m in listOf(1.0, 3.0, 10.0, 30.0, 100.0)) {
                val x = left + swarmX(m) * usable
                drawLine(grid, Offset(x, 6f), Offset(x, axisY + 4f), 0.9f)
                paint.textAlign = if (m == 100.0) android.graphics.Paint.Align.RIGHT else android.graphics.Paint.Align.CENTER
                drawContext.canvas.nativeCanvas.drawText("${m.toInt()}m", x, size.height - 2f, paint)
            }
            val columns = HashMap<Int, Int>()
            val sortedForStack = items.sortedBy { it.tier.ordinal }
            val raw = sortedForStack.map { d ->
                val col = ((left + swarmX(d.distM) * usable) / dotPx).toInt()
                val stack = columns[col] ?: 0; columns[col] = stack + 1
                Triple(d, col, stack)
            }
            val step = minOf(dotPx, (axisY - 6f) / (columns.values.maxOrNull() ?: 1).coerceAtLeast(1))
            val placed = raw.map { (d, col, stack) ->
                d to Offset(col * dotPx + dotPx / 2f, axisY - 6f - step / 2f - stack * step)
            }
            spots[0] = placed
            for ((d, o) in placed) {
                if (d.flagged) {
                    val sz = step * 0.56f
                    val dia = Path().apply {
                        moveTo(o.x, o.y - sz); lineTo(o.x + sz, o.y); lineTo(o.x, o.y + sz); lineTo(o.x - sz, o.y); close()
                    }
                    drawPath(dia, d.color)
                    drawPath(dia, Color.White.copy(alpha = if (d.alert) 0.85f else 0.6f), style = Stroke(1.3f))
                } else {
                    drawCircle(d.color, step * 0.42f, o)
                }
                if (d.id == selected) drawCircle(Color.White, step * 0.78f, o, style = Stroke(2.2f))
            }
        }
    }
}

@Composable
private fun TargetProximityRow(t: HuntRadarTarget, selected: Boolean, onClick: () -> Unit) {
    val bg = when {
        selected -> t.color.copy(alpha = 0.16f)
        t.alert -> t.color.copy(alpha = 0.08f)
        else -> ConsolePanel
    }
    Row(
        Modifier.fillMaxWidth()
            .background(bg, RoundedCornerShape(10.dp))
            .border(1.dp, if (selected) t.color else if (t.alert) t.color.copy(alpha = 0.45f) else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.width(3.dp).height(26.dp).background(t.color, RoundedCornerShape(2.dp)))
        Icon(categoryIcon(t.category), contentDescription = null, tint = t.color, modifier = Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t.label,
                color = if (selected) RadarCyan else ConsoleText,
                fontSize = 12.sp,
                fontWeight = if (t.flagged || selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Canvas(Modifier.weight(1f).height(5.dp)) {
                    drawRoundRect(Color(0xFF102832), cornerRadius = CornerRadius(3f))
                    val w = size.width * (1f - swarmX(t.distM)).coerceIn(0.06f, 1f)
                    drawRoundRect(t.color, size = size.copy(width = w), cornerRadius = CornerRadius(3f))
                }
                if (t.phy.isNotEmpty() && t.phy != "LE 1M") {
                    Text(t.phy, color = ConsoleMuted, fontSize = 9.5.sp, fontFamily = HuntMono, maxLines = 1)
                }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(fmtBar(t.distM), color = if (t.alert) t.color else ConsoleText, fontSize = 11.5.sp, fontFamily = HuntMono, fontWeight = FontWeight.SemiBold)
            Text("${t.rssi} dBm", color = ConsoleMuted, fontSize = 10.sp, fontFamily = HuntMono)
        }
    }
}

@Composable
private fun RadarSparkline(levels: List<Int>, color: Color) {
    Canvas(Modifier.fillMaxWidth().height(24.dp).padding(top = 4.dp)) {
        val lo = levels.min() - 2; val hi = maxOf(levels.max() + 2, lo + 10)
        val path = Path()
        levels.forEachIndexed { i, v ->
            val x = size.width * i / (levels.size - 1)
            val y = size.height * (1f - (v - lo).toFloat() / (hi - lo))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(2.2f))
    }
}

@Composable
private fun LawBanner(encounter: com.rfwatch.core.alerts.LawEncounter) {
    val now = System.currentTimeMillis()
    val color = if (encounter.active) DangerRed else WarnAmber
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.12f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                if (encounter.active) "POSSIBLE POLICE EQUIPMENT NEARBY"
                else "POLICE EQUIPMENT LAST HEARD ${((now - encounter.lastSeenMs) / 60_000).coerceAtLeast(0)} MIN AGO",
                fontSize = 11.5.sp, color = color, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold,
            )
            encounter.signatures.take(6).forEach {
                Text(
                    "• ${it.label} — ${it.lastRssi} dBm (max ${it.maxRssi}) · ${((now - it.lastSeenMs) / 1000).coerceAtLeast(0)} s ago",
                    fontSize = 11.5.sp, color = ConsoleText,
                )
            }
            Text("Vendor radio signatures only — not proof that police are present.", fontSize = 10.sp, color = ConsoleMuted)
        }
    }
}

private fun fmtBar(m: Double): String = if (m < 10) "~%.1f m".format(m) else "~${m.toInt()} m"
private fun fmtM(m: Double): String = if (m < 1) "<1 m" else if (m < 10) "%.1f m".format(m) else "${(m / 5).toInt() * 5} m"
private val Compass = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
private fun compassOf(d: Double): String = Compass[(((d % 360) + 360) % 360 / 45 + 0.5).toInt() % 8]
