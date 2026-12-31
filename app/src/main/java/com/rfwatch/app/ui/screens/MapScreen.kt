package com.rfwatch.app.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.MotionEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.ui.DeviceDest
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.RfWatchViewModel
import com.rfwatch.app.ui.categoryTier
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsolePanelRaised
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.detect.Category
import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.MapAgg
import com.rfwatch.core.map.MapCluster
import com.rfwatch.core.map.MapItem
import com.rfwatch.core.map.Place
import com.rfwatch.core.map.PlaceKind
import com.rfwatch.core.map.PlaceMethod
import com.rfwatch.core.map.Reading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val GlassBg = Color(0xD80A1219)
private val SheetBg = Color(0xF20B131B)

private const val PREF_OFFLINE_TILES = "map_offline_tiles"

private enum class MapPeriod(val label: String, val ms: Long?) {
    WALK("Walk (2h)", 2 * 60 * 60_000L),
    TODAY("Today", 24 * 60 * 60_000L),
    WEEK("7 days", 7 * 24 * 60 * 60_000L),
    ALL("All", null),
}

private enum class MapMode(val label: String) {
    FLAGGED("Flagged"),
    LIVE("Live"),
    ALL("All"),
    TRACK("Track"),
}

private val mapTimeFmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
private fun fmtTs(sec: Double): String = mapTimeFmt.format(Date((sec * 1000.0).toLong()))

/** How exact a place is, in words only: a capture's colour always means its category. */
private fun placeBadgeOf(p: Place): String = when (p.method) {
    PlaceMethod.EXACT_GPS -> "EXACT GPS"
    PlaceMethod.TRILATERATED -> "TRILATERATED ±${p.radiusM.toInt()}m"
    PlaceMethod.ALONG_WALK -> "ALONG WALK ±${p.radiusM.toInt()}m"
    PlaceMethod.SINGLE_AREA -> "NEAR ±${p.radiusM.toInt()}m"
}

private fun placeLine(p: Place): String = when (p.method) {
    PlaceMethod.EXACT_GPS -> "Exact GPS coordinates broadcast by the device"
    PlaceMethod.TRILATERATED -> buildString {
        append("2D trilaterated from ${p.spotCount} spatial spots across ${p.spreadM.toInt()} m")
        if (p.pathLossN > 0.0) append(" (n=${"%.1f".format(p.pathLossN)} · fit ±${"%.1f".format(p.fitErrorDb)} dB)")
        else append(" (fit ±${"%.1f".format(p.fitErrorDb)} dB)")
    }
    PlaceMethod.ALONG_WALK -> "Closest approach along a ${p.spreadM.toInt()} m walk (${p.spotCount} spots)"
    PlaceMethod.SINGLE_AREA -> "Only heard near one spot (${p.spotCount.coerceAtLeast(1)} fix)"
}

/** Dark midnight tactical tile filter matching Hunt's MapScreen. */
private fun darkTileColorFilter(): ColorMatrixColorFilter {
    val inv = ColorMatrix(
        floatArrayOf(
            -0.88f, 0f, 0f, 0f, 232f,
            0f, -0.86f, 0f, 0f, 238f,
            0f, 0f, -0.80f, 0f, 248f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    val tint = ColorMatrix(
        floatArrayOf(
            0.84f, 0f, 0f, 0f, -12f,
            0f, 0.94f, 0f, 0f, -4f,
            0f, 0f, 1.08f, 0f, 8f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    inv.postConcat(tint)
    return ColorMatrixColorFilter(inv)
}

/**
 * Earth-locked tactical clustering overlay matching Hunt:
 * - Everyday devices cluster deterministically per discrete integer zoom tier (0 m pan jitter).
 * - Threats ALWAYS render unclustered on top with bright high-contrast halos.
 * - Tapping any cluster or overlapping pins immediately opens the scrollable capture picker.
 */
private class TacticalClusterOverlay(
    private val items: List<MapItem>,
    private val density: Float,
    /** When the finger went down for the last tap that was answered here. Kept by the screen: answering a tap replaces this overlay. */
    private val answeredTap: LongArray,
    private val onTapItem: (MapItem) -> Unit,
    private val onTapCluster: (List<MapItem>) -> Unit,
    private val onMiss: () -> Unit,
) : Overlay() {
    private val alerts = items.filter { categoryTier(it.category) == DeviceTier.ALERT }
    private val everyday = items.filter { categoryTier(it.category) != DeviceTier.ALERT }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textSize = 11.5f * density
    }
    private val clusterBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEA0B1219.toInt()
        style = Paint.Style.FILL
    }
    private val reachPx = 26f * density

    private class CachedCluster(val lat: Double, val lon: Double, val ringCol: Int, val members: List<MapItem>)
    private class CachedTier(val singles: List<MapItem>, val clusters: List<CachedCluster>)
    private val tierCache = HashMap<Int, CachedTier>()
    private var activeTier: Int? = null

    @Volatile private var hasDrawn = false
    @Volatile private var lastClusters: List<MapCluster.ScreenCluster> = emptyList()
    @Volatile private var lastSingles: List<MapCluster.ScreenPoint> = emptyList()
    @Volatile private var lastThreats: List<MapCluster.ScreenPoint> = emptyList()

    private fun clusterRadiusPx(n: Int): Float = when {
        n >= 100 -> 14.5f * density
        n >= 20 -> 13.0f * density
        else -> 11.5f * density
    }

    private fun tierFor(zoom: Double): CachedTier {
        val tier = MapCluster.resolveZoomTier(zoom, activeTier)
        activeTier = tier
        return tierCache.getOrPut(tier) {
            val res = MapCluster.clusterAtTier(everyday, tier, density.toDouble())
            val cachedClusters = res.clusters.map { cl ->
                val dominant = cl.members.groupingBy { it.category }.eachCount().maxByOrNull { it.value }?.key
                CachedCluster(cl.lat, cl.lon, categoryColor(dominant ?: Category.ROUTERS).toArgb(), cl.members)
            }
            CachedTier(res.singles, cachedClusters)
        }
    }

    override fun draw(canvas: android.graphics.Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val pj = mapView.projection
        val bb = mapView.boundingBox
        val pad = 0.005
        val p = android.graphics.Point()
        val tmp = GeoPoint(0.0, 0.0)

        val tier = tierFor(mapView.zoomLevelDouble)
        val drawnSingles = ArrayList<MapCluster.ScreenPoint>(tier.singles.size)
        for (m in tier.singles) {
            val lat = m.drawLat; val lon = m.drawLon
            if (lat < bb.latSouth - pad || lat > bb.latNorth + pad || lon < bb.lonWest - pad || lon > bb.lonEast + pad) continue
            tmp.latitude = lat; tmp.longitude = lon
            pj.toPixels(tmp, p)
            val fx = p.x.toFloat(); val fy = p.y.toFloat()
            drawnSingles += MapCluster.ScreenPoint(fx, fy, m)
            val col = categoryColor(m.category).toArgb()
            val sure = m.place.kind != PlaceKind.NEAR
            val r = (if (sure) 5.8f else 4.5f) * density
            fillPaint.color = col
            fillPaint.alpha = if (sure) 235 else 165
            canvas.drawCircle(fx, fy, r, fillPaint)
            strokePaint.color = 0xDD060A0E.toInt()
            strokePaint.strokeWidth = 1.6f * density
            canvas.drawCircle(fx, fy, r, strokePaint)
        }

        val textOffset = (textPaint.descent() + textPaint.ascent()) * 0.5f
        val drawnClusters = ArrayList<MapCluster.ScreenCluster>(tier.clusters.size)
        for (cl in tier.clusters) {
            if (cl.lat < bb.latSouth - pad || cl.lat > bb.latNorth + pad || cl.lon < bb.lonWest - pad || cl.lon > bb.lonEast + pad) continue
            tmp.latitude = cl.lat; tmp.longitude = cl.lon
            pj.toPixels(tmp, p)
            val cx = p.x.toFloat(); val cy = p.y.toFloat()
            val n = cl.members.size
            val r = clusterRadiusPx(n)
            drawnClusters += MapCluster.ScreenCluster(cx, cy, r, cl.members)
            canvas.drawCircle(cx, cy, r, clusterBgPaint)
            strokePaint.color = cl.ringCol
            strokePaint.strokeWidth = 2.0f * density
            canvas.drawCircle(cx, cy, r, strokePaint)
            canvas.drawText(if (n > 999) "999+" else n.toString(), cx, cy - textOffset, textPaint)
        }

        val drawnThreats = ArrayList<MapCluster.ScreenPoint>(alerts.size)
        for (m in alerts) {
            val lat = m.drawLat; val lon = m.drawLon
            if (lat < bb.latSouth - pad || lat > bb.latNorth + pad || lon < bb.lonWest - pad || lon > bb.lonEast + pad) continue
            tmp.latitude = lat; tmp.longitude = lon
            pj.toPixels(tmp, p)
            val fx = p.x.toFloat(); val fy = p.y.toFloat()
            drawnThreats += MapCluster.ScreenPoint(fx, fy, m)
            val col = categoryColor(m.category).toArgb()
            val r = 7.8f * density
            fillPaint.color = col
            fillPaint.alpha = 58
            canvas.drawCircle(fx, fy, r * 1.75f, fillPaint)
            fillPaint.alpha = 255
            canvas.drawCircle(fx, fy, r, fillPaint)
            strokePaint.color = android.graphics.Color.WHITE
            strokePaint.strokeWidth = 1.8f * density
            canvas.drawCircle(fx, fy, r, strokePaint)
        }

        lastClusters = drawnClusters
        lastSingles = drawnSingles
        lastThreats = drawnThreats
        hasDrawn = true
    }

    override fun onSingleTapUp(e: MotionEvent, mapView: MapView): Boolean {
        if (!hasDrawn) {
            answeredTap[0] = e.downTime // just replaced, so what is under the finger isn't known: not a tap on empty map
            return false
        }
        val hits = MapCluster.resolveTap(e.x, e.y, reachPx, lastThreats, lastSingles, lastClusters)
        if (hits.isEmpty()) return false
        answeredTap[0] = e.downTime
        if (hits.size == 1) onTapItem(hits[0]) else onTapCluster(hits)
        return true
    }

    /** The same tap again, once it can't be a double tap. By then this is often another overlay than the one that answered it. */
    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        if (e.downTime == answeredTap[0]) return true
        onMiss()
        return false
    }
}

/** Draws the user GPS location dot + accuracy halo (drawn BELOW capture pins so pins at the user stay tappable). */
private class UserLocationOverlay(
    private val userLat: Double?,
    private val userLon: Double?,
    private val userAccM: Double?,
    private val density: Float,
) : Overlay() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun draw(canvas: android.graphics.Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || userLat == null || userLon == null) return
        val pj = mapView.projection
        val pt = android.graphics.Point()
        pj.toPixels(GeoPoint(userLat, userLon), pt)
        val mPerPx = pj.metersToEquatorPixels(1f)
        val accPx = ((userAccM ?: 12.0).toFloat() * mPerPx).coerceIn(10f * density, 90f * density)
        fill.color = RadarCyan.toArgb()
        fill.alpha = 36
        canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), accPx, fill)
        stroke.color = RadarCyan.toArgb()
        stroke.alpha = 110
        stroke.strokeWidth = 1.2f * density
        canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), accPx, stroke)
        fill.color = RadarCyan.toArgb()
        fill.alpha = 255
        canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 6.5f * density, fill)
        stroke.color = android.graphics.Color.WHITE
        stroke.strokeWidth = 2.0f * density
        canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 6.5f * density, stroke)
    }
}

/** Draws the selected item's hearing spots, triangulation rays, and crosshair reticle. */
private class TacticalHighlightOverlay(
    private val selected: MapItem?,
    private val density: Float,
) : Overlay() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }

    override fun draw(canvas: android.graphics.Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val sel = selected ?: return
        val pj = mapView.projection
        val pt = android.graphics.Point()
        val estPt = android.graphics.Point()

        val p = sel.place
        val col = categoryColor(sel.category).toArgb()
        pj.toPixels(GeoPoint(p.lat, p.lon), estPt)
        val readings = sel.readings
        if (readings.size >= 2) {
            val lo = readings.minOf { it.rssi }
            val span = (readings.maxOf { it.rssi } - lo).coerceAtLeast(1)
            rayPaint.color = (col and 0x00FFFFFF) or 0x70000000
            for (r in readings) {
                pj.toPixels(GeoPoint(r.lat, r.lon), pt)
                canvas.drawLine(pt.x.toFloat(), pt.y.toFloat(), estPt.x.toFloat(), estPt.y.toFloat(), rayPaint)
                val frac = ((r.rssi - lo).toFloat() / span).coerceIn(0f, 1f)
                val spotCol = android.graphics.Color.rgb(
                    (60 + 195 * frac).toInt(),
                    (180 - 90 * frac).toInt(),
                    (255 - 200 * frac).toInt(),
                )
                fill.color = spotCol
                fill.alpha = 220
                canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 4.2f * density, fill)
                stroke.color = 0xCC060A0E.toInt()
                stroke.strokeWidth = 1.2f * density
                canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 4.2f * density, stroke)
            }
        }
        // Reticle around selected pin
        stroke.color = android.graphics.Color.WHITE
        stroke.strokeWidth = 2.2f * density
        canvas.drawCircle(estPt.x.toFloat(), estPt.y.toFloat(), 13f * density, stroke)
        stroke.color = col
        stroke.strokeWidth = 1.6f * density
        canvas.drawCircle(estPt.x.toFloat(), estPt.y.toFloat(), 17f * density, stroke)
    }
}

/**
 * Hunt-grade Tactical Map screen for RFWatch:
 *  - Dark-mode osmdroid basemap (strictly offline in the `offline` flavor; optional OSM tiles in `mapsOnline`).
 *  - Earth-locked deterministic clustering with zero pan jitter; threats always unclustered on top.
 *  - Full 2D Gauss-Newton RSSI trilateration + spatial PCA + uncertainty rings + colored hearing spots/rays.
 *  - Floating Top Glass HUD (Search + Period + Layers + Threats/Live/All/Track mode pills), Fit/Follow buttons,
 *    Cluster Picker, Inspector Card with Hunt/Inspect/Details/Mine actions, and collapsible Captures drawer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MapScreen(vm: RfWatchViewModel, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val userLocation by vm.userLocation.collectAsState()
    val contacts by vm.contacts.collectAsState()
    val devices by vm.devices.collectAsState()
    val walkTrack by vm.walkTrack.collectAsState()
    val nav by vm.deviceNav.collectAsState()

    val isOfflineFlavor = BuildConfig.FLAVOR == "offline" || BuildConfig.IS_PLAY_BUILD
    // Stored, not just remembered: tile requests reveal where you are, so opting out has to stick.
    val prefs = remember { ctx.getSharedPreferences("rfwatch_settings", Context.MODE_PRIVATE) }
    var offlineTiles by remember { mutableStateOf(isOfflineFlavor || prefs.getBoolean(PREF_OFFLINE_TILES, false)) }
    var period by rememberSaveable { mutableStateOf(MapPeriod.TODAY) }
    var mode by rememberSaveable { mutableStateOf(MapMode.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var showTrack by rememberSaveable { mutableStateOf(true) }
    var groupRotating by rememberSaveable { mutableStateOf(true) }
    var followUser by rememberSaveable { mutableStateOf(true) }
    var hiddenCats by remember { mutableStateOf(setOf(Category.UNNAMED, Category.HIDDEN_NETS)) }

    var rawItems by remember { mutableStateOf<List<MapItem>>(emptyList()) }
    var selectedItem by remember { mutableStateOf<MapItem?>(null) }
    /** "Captures here". Kept while a capture picked from it is open, so that closing the capture goes back to the list. */
    var clusterItems by remember { mutableStateOf<List<MapItem>?>(null) }
    /** Its groups opened or closed by hand. Kept as long as that list is; another cluster starts afresh. */
    val clusterGroups = remember(clusterItems) { mutableStateMapOf<String, Boolean>() }
    var layersOpen by remember { mutableStateOf(false) }
    var drawerExpanded by remember { mutableStateOf(false) }
    var inspectedId by remember { mutableStateOf<String?>(null) }
    var loadedPeriod by remember { mutableStateOf<MapPeriod?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    val mapRef = remember { arrayOfNulls<MapView>(1) }
    val centeredOnce = remember { booleanArrayOf(false) }
    val answeredTap = remember { longArrayOf(-1L) }
    val lastFollowed = remember { arrayOfNulls<GeoPoint>(1) }
    val storedById = remember(devices) { devices.associateBy { it.id } }

    // Reload captures every 6 s. A load always runs to its end: restarting it for each new device meant it never finished in busy places.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(period, lifecycle) {
        val loading = period
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val sinceMs = loading.ms?.let { System.currentTimeMillis() - it } ?: 0L
                val loaded = com.rfwatch.app.ui.historyOrNull { withContext(Dispatchers.Default) { vm.buildMapItems(sinceMs) } }
                unreadable = loaded == null
                if (loaded != null) { // otherwise the last captures stay up until a read works
                    rawItems = loaded
                    loadedPeriod = loading
                    refreshTick++
                }
                delay(6_000)
            }
        }
    }

    // Handle cross-screen "Show on Map" navigation (DeviceDest.MAP)
    LaunchedEffect(nav, rawItems, loadedPeriod) {
        val n = nav ?: return@LaunchedEffect
        if (n.dest != DeviceDest.MAP) return@LaunchedEffect
        if (loadedPeriod != period) return@LaunchedEffect // not loaded yet: "not found" would be wrong
        val hit = rawItems.firstOrNull { it.id == n.deviceId }
        if (hit != null) {
            selectedItem = hit
            clusterItems = null
            layersOpen = false
            followUser = false
            mapRef[0]?.controller?.animateTo(GeoPoint(hit.drawLat, hit.drawLon), 17.5, 450L)
            vm.consumeNav(n)
        } else if (period != MapPeriod.ALL) {
            period = MapPeriod.ALL
        } else {
            android.widget.Toast.makeText(ctx, "No mapped position for this device yet", android.widget.Toast.LENGTH_LONG).show()
            vm.consumeNav(n)
        }
    }

    val liveCutoffS = remember(refreshTick) { System.currentTimeMillis() / 1000.0 - 120.0 }
    val activeItems = remember(rawItems, storedById) {
        rawItems.filter { m ->
            val stored = storedById[m.id]
            stored?.isOwnDevice != true && stored?.isAllowlisted != true
        }
    }
    var pins by remember { mutableStateOf(MapPins()) }
    val currentItems by rememberUpdatedState(activeItems)
    val currentCutoffS by rememberUpdatedState(liveCutoffS)
    LaunchedEffect(query, hiddenCats, groupRotating) {
        snapshotFlow { currentItems to currentCutoffS }.conflate().collect { (items, cutoffS) ->
            pins = withContext(Dispatchers.Default) { mapPins(items, query, hiddenCats, groupRotating, cutoffS) }
        }
    }
    val displayItems = when (mode) {
        MapMode.FLAGGED -> pins.flagged
        MapMode.LIVE -> pins.live
        MapMode.ALL -> pins.all
        MapMode.TRACK -> emptyList()
    }
    // Keep the open card and its ring in step with the reload. Your own devices have no pin, so the pins alone don't tell.
    LaunchedEffect(pins, rawItems) {
        val sel = selectedItem ?: return@LaunchedEffect
        fun same(m: MapItem) = m.id == sel.id && m.layer == sel.layer
        selectedItem = displayItems.firstOrNull(::same) ?: rawItems.firstOrNull(::same) ?: sel
    }
    val countsByCat = remember(activeItems) { activeItems.groupingBy { it.category }.eachCount() }
    val allTotal = pins.all.size
    val flaggedTotal = pins.flagged.size
    val alertTotal = remember(pins) { pins.flagged.count { categoryTier(it.category) == DeviceTier.ALERT } }

    fun fitAll() {
        val mv = mapRef[0] ?: return
        val pts = ArrayList<GeoPoint>()
        displayItems.forEach { pts += GeoPoint(it.drawLat, it.drawLon) }
        if (showTrack) walkTrack.forEach { seg -> seg.forEach { pts += GeoPoint(it.lat, it.lon) } }
        userLocation?.let { pts += GeoPoint(it.lat, it.lon) }
        if (pts.isEmpty()) return
        followUser = false
        if (pts.size == 1) {
            mv.controller.animateTo(pts[0], 16.5, 400L)
        } else {
            val bb = BoundingBox.fromGeoPointsSafe(pts)
            mv.zoomToBoundingBox(bb.increaseByScale(1.25f), true, (48 * density).toInt())
        }
    }

    fun focusItem(m: MapItem) {
        selectedItem = m
        layersOpen = false
        drawerExpanded = false
        followUser = false
        mapRef[0]?.controller?.animateTo(GeoPoint(m.drawLat, m.drawLon), maxOf(mapRef[0]?.zoomLevelDouble ?: 16.5, 16.5), 400L)
    }

    Box(modifier.fillMaxSize().background(Color(0xFF060B10))) {
        // 1. Full-bleed dark osmdroid map
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                MapView(c).apply {
                    setTileSource(TileSourceFactory.MAPNIK)
                    setMultiTouchControls(true)
                    zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                    setUseDataConnection(!isOfflineFlavor && !offlineTiles)
                    isTilesScaledToDpi = true
                    minZoomLevel = 4.0
                    maxZoomLevel = 20.5
                    val showOnlineTiles = !isOfflineFlavor && !offlineTiles
                    overlayManager.tilesOverlay.setColorFilter(if (showOnlineTiles) darkTileColorFilter() else null)
                    overlayManager.tilesOverlay.loadingBackgroundColor = 0xFF070D14.toInt()
                    overlayManager.tilesOverlay.loadingLineColor = 0xFF152430.toInt()
                    setBackgroundColor(0xFF060B10.toInt())
                    controller.setZoom(16.0)
                    userLocation?.let {
                        controller.setCenter(GeoPoint(it.lat, it.lon))
                        centeredOnce[0] = true
                    }
                    setOnTouchListener { _, ev ->
                        if (ev.action == MotionEvent.ACTION_MOVE) followUser = false
                        false
                    }
                    mapRef[0] = this
                }
            },
            update = { mv ->
                val showOnlineTiles = !isOfflineFlavor && !offlineTiles
                mv.setUseDataConnection(showOnlineTiles)
                mv.overlayManager.tilesOverlay.setColorFilter(if (showOnlineTiles) darkTileColorFilter() else null)
                if (followUser && userLocation != null) {
                    val gp = GeoPoint(userLocation!!.lat, userLocation!!.lon)
                    if (!centeredOnce[0]) {
                        mv.controller.setCenter(gp)
                        centeredOnce[0] = true
                        lastFollowed[0] = gp
                    } else if (lastFollowed[0] == null || lastFollowed[0]!!.distanceToAsDouble(gp) >= 2.0) {
                        mv.controller.animateTo(gp)
                        lastFollowed[0] = gp
                    }
                } else if (!centeredOnce[0] && rawItems.isNotEmpty()) {
                    val first = rawItems.first()
                    mv.controller.setCenter(GeoPoint(first.drawLat, first.drawLon))
                    centeredOnce[0] = true
                }
                val newOverlays = ArrayList<Overlay>(4)

                // Walk track polylines
                if (showTrack || mode == MapMode.TRACK) {
                    for (seg in walkTrack) {
                        if (seg.size < 2) continue
                        val poly = Polyline(mv).apply {
                            outlinePaint.color = RadarCyan.copy(alpha = 0.72f).toArgb()
                            outlinePaint.strokeWidth = 3.2f * density
                            setPoints(seg.map { GeoPoint(it.lat, it.lon) })
                        }
                        newOverlays += poly
                    }
                }

                // Selected item uncertainty radius circle (no 400 m clamp; dashed ring when > 400 m)
                selectedItem?.let { sel ->
                    val rad = sel.place.radiusM
                    if (rad > 1.0 && sel.place.method != PlaceMethod.EXACT_GPS) {
                        val col = categoryColor(sel.category).toArgb()
                        val wide = rad > 400.0
                        val circle = Polygon(mv).apply {
                            points = Polygon.pointsAsCircle(GeoPoint(sel.place.lat, sel.place.lon), rad)
                            fillPaint.color = (col and 0x00FFFFFF) or (if (wide) 0x18000000 else 0x26000000)
                            outlinePaint.color = (col and 0x00FFFFFF) or 0xAA000000.toInt()
                            outlinePaint.strokeWidth = 1.8f * density
                            if (wide) {
                                outlinePaint.pathEffect = DashPathEffect(floatArrayOf(10f * density, 7f * density), 0f)
                            }
                        }
                        newOverlays += circle
                    }
                }

                // User GPS dot BELOW capture pins so clusters right at the user stay visible and tappable
                newOverlays += UserLocationOverlay(
                    userLat = userLocation?.lat,
                    userLon = userLocation?.lon,
                    userAccM = userLocation?.accuracyM,
                    density = density,
                )

                // Earth-locked tactical clustering overlay
                newOverlays += TacticalClusterOverlay(
                    items = displayItems,
                    density = density,
                    answeredTap = answeredTap,
                    onTapItem = { item ->
                        selectedItem = item
                        clusterItems = null
                        layersOpen = false
                    },
                    onTapCluster = { hits ->
                        clusterItems = hits
                        selectedItem = null
                        layersOpen = false
                    },
                    onMiss = {
                        if (selectedItem != null) selectedItem = null else clusterItems = null
                        layersOpen = false
                    },
                )

                // Selected hearing spots/rays/reticle on top
                newOverlays += TacticalHighlightOverlay(
                    selected = selectedItem,
                    density = density,
                )

                mv.overlays.clear()
                mv.overlays.addAll(newOverlays)
                mv.invalidate()
            },
        )

        DisposableEffect(Unit) {
            onDispose {
                mapRef[0]?.onDetach()
                mapRef[0] = null
            }
        }

        // 2. Floating Top Glass HUD (Search + Period + Layers + 4 Mode Pills)
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(GlassBg, RoundedCornerShape(14.dp))
                    .border(1.dp, ConsoleOutline.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Filled.Search, "Search", tint = ConsoleMuted, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f).padding(vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text("Search map captures…", color = ConsoleMuted, fontSize = 12.5.sp)
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = ConsoleText, fontSize = 12.5.sp),
                        cursorBrush = SolidColor(RadarCyan),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(
                        Icons.Filled.Close, "Clear", tint = ConsoleMuted,
                        modifier = Modifier.size(18.dp).clickable { query = "" },
                    )
                }
                MapPeriodPicker(period) { period = it }
                Box(
                    Modifier.size(36.dp)
                        .background(if (layersOpen) RadarCyan.copy(alpha = 0.18f) else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable {
                            layersOpen = !layersOpen
                            if (layersOpen) { selectedItem = null; clusterItems = null; drawerExpanded = false }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Layers, "Layers", tint = if (layersOpen) RadarCyan else ConsoleText, modifier = Modifier.size(19.dp))
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MapModePill(
                    label = if (flaggedTotal > 0) "Flagged ($flaggedTotal)" else "Flagged",
                    dotColor = if (alertTotal > 0) DangerRed else WarnAmber,
                    active = mode == MapMode.FLAGGED,
                    modifier = Modifier.weight(1.2f),
                ) { mode = MapMode.FLAGGED }
                MapModePill("Live", OkGreen, mode == MapMode.LIVE, Modifier.weight(0.9f)) { mode = MapMode.LIVE }
                MapModePill("All ($allTotal)", RadarCyan, mode == MapMode.ALL, Modifier.weight(1.1f)) { mode = MapMode.ALL }
                MapModePill("Track", SignalBlue, mode == MapMode.TRACK, Modifier.weight(0.9f)) { mode = MapMode.TRACK; showTrack = true }
            }
        }

        // Calm empty GPS notice when there is no location fix and no saved captures yet.
        val notLoaded = unreadable && loadedPeriod != period
        if (notLoaded || (userLocation == null && rawItems.isEmpty())) {
            Column(
                Modifier.align(Alignment.Center)
                    .padding(horizontal = 28.dp)
                    .background(SheetBg, RoundedCornerShape(16.dp))
                    .border(1.dp, ConsoleOutline, RoundedCornerShape(16.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Filled.MyLocation, contentDescription = null, tint = RadarCyan, modifier = Modifier.size(22.dp))
                Text(if (notLoaded) "Saved captures not loaded" else "Waiting for GPS fix", color = ConsoleText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (notLoaded) "They couldn't be read, so captures may be missing here. Trying again. Check that the phone has free storage."
                    else "Move near a window or outdoors so captures can be placed on the map.",
                    color = ConsoleMuted,
                    fontSize = 12.sp,
                )
            }
        }

        // 3. Floating Right Controls (Fit + Follow/Centre)
        Column(
            Modifier.align(Alignment.CenterEnd).padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MapCircleBtn(active = false, onClick = { fitAll() }) {
                Icon(Icons.Filled.ZoomOutMap, "Fit all", tint = ConsoleText, modifier = Modifier.size(19.dp))
            }
            MapCircleBtn(active = followUser, onClick = {
                followUser = true
                userLocation?.let { mapRef[0]?.controller?.animateTo(GeoPoint(it.lat, it.lon), 17.0, 400L) }
            }) {
                Icon(Icons.Filled.MyLocation, "Center on me", tint = if (followUser) RadarCyan else ConsoleText, modifier = Modifier.size(19.dp))
            }
        }

        // 4. Mutually Exclusive Bottom Overlays (Layers / Cluster Picker / Inspector / Captures Drawer)
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp)) {
            when {
                layersOpen -> MapLayersOverlay(
                    counts = countsByCat,
                    hidden = hiddenCats,
                    showTrack = showTrack,
                    groupRotating = groupRotating,
                    offlineTiles = offlineTiles,
                    isOfflineFlavor = isOfflineFlavor,
                    onToggleCat = { cat -> hiddenCats = if (cat in hiddenCats) hiddenCats - cat else hiddenCats + cat },
                    onToggleTrack = { showTrack = !showTrack },
                    onToggleGroup = { groupRotating = !groupRotating },
                    onToggleOffline = { 
                        if (!isOfflineFlavor) {
                            offlineTiles = !offlineTiles
                            prefs.edit().putBoolean(PREF_OFFLINE_TILES, offlineTiles).apply()
                        }
                    },
                    onClose = { layersOpen = false },
                )

                selectedItem != null -> {
                    val sel = selectedItem!!
                    val stored = storedById[sel.id]
                    val distStr = userLocation?.let { u ->
                        val (d, b) = MapAgg.distanceBearing(u.lat, u.lon, sel.place.lat, sel.place.lon)
                        MapAgg.formatDistanceBearing(d, b)
                    }
                    MapInspectorCard(
                        item = sel,
                        distFromYou = distStr,
                        isMine = stored?.isOwnDevice == true,
                        onHunt = { vm.openDevice(sel.id, DeviceDest.HUNT) },
                        onInspect = if (sel.layer == Layer.BLE) ({ inspectedId = sel.id }) else null,
                        onDetails = { vm.openDevice(sel.id, DeviceDest.DETAILS) },
                        onToggleMine = { vm.setDeviceFlags(sel.id, own = stored?.isOwnDevice != true) },
                        onCenter = { focusItem(sel) },
                        onCopy = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val coordFmt = if (sel.place.radiusM <= 50.0) "%.4f, %.4f" else "%.3f, %.3f"
                            val coords = coordFmt.format(Locale.US, sel.place.lat, sel.place.lon)
                            val clip = ClipData.newPlainText("RFWatch capture", "${sel.label} | ${sel.id} | $coords | ${sel.bestRssi} dBm")
                            // Keeps the device and place out of the system's clipboard preview.
                            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                            cm.setPrimaryClip(clip)
                        },
                        onClose = { selectedItem = null },
                    )
                }

                clusterItems != null -> MapClusterPickerCard(
                    items = remember(clusterItems, rawItems) { inStep(clusterItems.orEmpty(), rawItems.associateBy { it.id }) },
                    openGroups = clusterGroups,
                    onPick = { m -> selectedItem = m },
                    onClose = { clusterItems = null },
                )

                else -> MapCapturesDrawer(
                    items = displayItems,
                    expanded = drawerExpanded,
                    isOfflineFlavor = isOfflineFlavor,
                    offlineTiles = offlineTiles,
                    onToggle = { drawerExpanded = !drawerExpanded },
                    onSelect = { focusItem(it) },
                )
            }
        }
    }

    inspectedId?.let { id ->
        val stored = storedById[id]
        val live = contacts[id]
        val item = rawItems.firstOrNull { it.id == id }
        val rawHex = live?.rawAdvHex ?: stored?.radioDetails?.substringAfter("Raw advertisement hex: ", "")?.substringBefore(" ")?.takeIf { it.length >= 4 }
        HuntBleInspectorSheet(
            id = id,
            title = item?.label ?: stored?.displayName ?: id,
            category = item?.category ?: stored?.let { categoryOf(it) } ?: Category.NAMED,
            vendor = item?.vendor ?: stored?.brand,
            phy = live?.phy ?: "LE 1M",
            rssi = live?.lastRssi ?: item?.bestRssi ?: stored?.lastRssi ?: -90,
            txPower1m = live?.txPower1m,
            rawAdvHex = rawHex,
            detail = live?.detail ?: item?.detail.orEmpty(),
            cadenceText = vm.cadenceText(id),
            remoteId = live?.remoteId,
            isMine = stored?.isOwnDevice == true,
            onHunt = { vm.openDevice(id, DeviceDest.HUNT) },
            onDetails = { vm.openDevice(id, DeviceDest.DETAILS) },
            onToggleMine = { vm.setDeviceFlags(id, own = stored?.isOwnDevice != true) },
            onDismiss = { inspectedId = null },
        )
    }
}

@Composable
private fun MapPeriodPicker(period: MapPeriod, onPick: (MapPeriod) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.defaultMinSize(minHeight = 36.dp).clickable { open = true }.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(period.label, color = RadarCyan, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            Text(" ▾", color = RadarCyan, fontSize = 11.sp)
        }
        DropdownMenu(open, { open = false }, Modifier.background(ConsolePanelRaised)) {
            for (p in MapPeriod.entries) DropdownMenuItem(
                text = { Text(p.label, color = if (p == period) RadarCyan else ConsoleText, fontSize = 13.5.sp) },
                onClick = { open = false; onPick(p) },
            )
        }
    }
}

@Composable
private fun MapModePill(label: String, dotColor: Color, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier.height(33.dp)
            .background(if (active) dotColor.copy(alpha = 0.22f) else GlassBg, shape)
            .border(if (active) 1.5.dp else 1.dp, if (active) dotColor else ConsoleOutline.copy(alpha = 0.7f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(7.dp).background(if (active) dotColor else dotColor.copy(alpha = 0.35f), CircleShape))
        Spacer(Modifier.width(5.dp))
        Text(
            label,
            color = if (active) ConsoleText else ConsoleMuted,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MapCircleBtn(active: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(42.dp)
            .background(GlassBg, CircleShape)
            .border(1.dp, if (active) RadarCyan else ConsoleOutline, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MapClusterPickerCard(items: List<MapItem>, openGroups: MutableMap<String, Boolean>, onPick: (MapItem) -> Unit, onClose: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val groups = remember(items) { mapGroups(items) }
    val alertCount = remember(items) { items.count { categoryTier(it.category) == DeviceTier.ALERT } }
    val checkCount = remember(items) { items.count { categoryTier(it.category) == DeviceTier.CHECK } }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 340.dp)
            .background(SheetBg, shape)
            .border(1.5.dp, RadarCyan.copy(alpha = 0.55f), shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${items.size} captures here", color = ConsoleText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                if (alertCount > 0) {
                    Text("$alertCount alert${if (alertCount == 1) "" else "s"} · tap any to inspect", color = DangerRed, fontSize = 11.sp)
                } else if (checkCount > 0) {
                    Text("$checkCount to check · tap any to inspect", color = WarnAmber, fontSize = 11.sp)
                }
            }
            Box(Modifier.size(34.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "Close", tint = ConsoleMuted, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for ((cat, list) in groups) {
                val open = mapGroupOpen(cat, only = groups.size == 1, openGroups)
                stickyHeader(key = "group-${cat.name}") {
                    val flagged = if (categoryTier(cat) == DeviceTier.HINT) 0 else list.size
                    GroupHeader(cat, list.size, flagged, open, { openGroups[cat.name] = !open })
                }
                if (open) items(list, key = { MapAgg.key(it.layer, it.id) }) { m ->
                    val col = categoryColor(cat)
                    val badge = placeBadgeOf(m.place)
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(m) }.padding(vertical = 7.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(9.dp).background(col, CircleShape))
                        Spacer(Modifier.width(7.dp))
                        Icon(categoryIcon(cat), contentDescription = null, tint = col, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(7.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.label, color = ConsoleText, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${m.bestRssi} dBm · $badge", color = mapRowColor(m).copy(alpha = 0.85f), fontSize = 10.5.sp, maxLines = 1)
                        }
                        Text("›", color = ConsoleMuted, fontSize = 18.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MapInspectorCard(
    item: MapItem,
    distFromYou: String?,
    isMine: Boolean,
    onHunt: () -> Unit,
    onInspect: (() -> Unit)?,
    onDetails: () -> Unit,
    onToggleMine: () -> Unit,
    onCenter: () -> Unit,
    onCopy: () -> Unit,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val accent = mapRowColor(item)
    val badge = placeBadgeOf(item.place)
    Column(
        Modifier.fillMaxWidth()
            .background(SheetBg, shape)
            .border(1.5.dp, accent.copy(alpha = 0.7f), shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(32.dp).background(accent.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(categoryIcon(item.category), contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(item.label, color = ConsoleText, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(badge, color = accent, fontSize = 10.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold)
                    if (distFromYou != null) Text("· $distFromYou", color = accent, fontSize = 10.5.sp, fontFamily = HuntMono)
                }
            }
            Box(Modifier.size(32.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "Close", tint = ConsoleMuted, modifier = Modifier.size(18.dp))
            }
        }
        Text(placeLine(item.place), color = ConsoleText.copy(alpha = 0.9f), fontSize = 11.5.sp)
        if (item.place.radiusM > 400.0 && item.place.method != PlaceMethod.EXACT_GPS) {
            Text("Wide uncertainty (±${item.place.radiusM.toInt()} m) — dashed ring shows approximate area.", color = WarnAmber, fontSize = 10.5.sp)
        }
        if (item.place.guidance.isNotBlank()) {
            Text("Tip: ${item.place.guidance}", color = WarnAmber, fontSize = 11.sp)
        }
        Text(
            listOfNotNull(
                item.category.title,
                item.vendor,
                "${item.bestRssi} dBm · seen ${item.n}×",
                "${fmtTs(item.firstT)} – ${fmtTs(item.lastT)}",
            ).joinToString(" · "),
            color = ConsoleMuted, fontSize = 11.sp,
        )
        FlowRow(
            Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HuntPillButton("Hunt", RadarCyan, Icons.Filled.GpsFixed, onHunt)
            if (onInspect != null) HuntPillButton("Inspect", RadarCyan, Icons.Filled.Search, onInspect)
            HuntPillButton("Details", SignalBlue, onClick = onDetails)
            HuntPillButton(
                if (isMine) "Mine" else "Mark mine",
                if (isMine) OkGreen else ConsoleMuted,
                if (isMine) Icons.Filled.Star else Icons.Filled.StarBorder,
                onToggleMine,
            )
            HuntPillButton("Centre", ConsoleMuted, onClick = onCenter)
            HuntPillButton("Copy", ConsoleMuted, onClick = onCopy)
        }
    }
}

@Composable
private fun MapLayersOverlay(
    counts: Map<Category, Int>,
    hidden: Set<Category>,
    showTrack: Boolean,
    groupRotating: Boolean,
    offlineTiles: Boolean,
    isOfflineFlavor: Boolean,
    onToggleCat: (Category) -> Unit,
    onToggleTrack: () -> Unit,
    onToggleGroup: () -> Unit,
    onToggleOffline: () -> Unit,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val activeCats = remember(counts) { AllHuntCategories.filter { (counts[it] ?: 0) > 0 && categoryTier(it) != DeviceTier.ALERT } }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 390.dp)
            .background(SheetBg, shape)
            .border(1.5.dp, RadarCyan.copy(alpha = 0.5f), shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Map Layers", color = ConsoleText, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(Modifier.size(32.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "Close", tint = ConsoleMuted, modifier = Modifier.size(18.dp))
            }
        }
        LayerToggleRow("Walk track polyline", showTrack, onToggleTrack)
        LayerToggleRow("Group rotating everyday BLE clutter", groupRotating, onToggleGroup)
        if (!isOfflineFlavor) LayerToggleRow("Offline tiles only (no OSM fetch)", offlineTiles, onToggleOffline)
        if (activeCats.isNotEmpty()) {
            HuntSectionTitle("Everyday & hint categories (alerts always shown)")
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(activeCats, key = { it.name }) { cat ->
                    val on = cat !in hidden
                    val col = categoryColor(cat)
                    Row(
                        Modifier.fillMaxWidth().clickable { onToggleCat(cat) }.padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).background(if (on) col else col.copy(alpha = 0.25f), CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Icon(categoryIcon(cat), contentDescription = null, tint = if (on) col else col.copy(alpha = 0.4f), modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(cat.title, color = if (on) ConsoleText else ConsoleMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text("${counts[cat] ?: 0}", color = if (on) col else ConsoleMuted, fontSize = 11.5.sp, fontFamily = HuntMono)
                        Spacer(Modifier.width(8.dp))
                        Text(if (on) "ON" else "OFF", color = if (on) OkGreen else ConsoleMuted, fontSize = 10.5.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun LayerToggleRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = ConsoleText, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(checkedTrackColor = RadarCyan),
        )
    }
}

@Composable
private fun MapCapturesDrawer(
    items: List<MapItem>,
    expanded: Boolean,
    isOfflineFlavor: Boolean,
    offlineTiles: Boolean,
    onToggle: () -> Unit,
    onSelect: (MapItem) -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val grouped = remember(items) { mapGroups(items) }
    Column(
        Modifier.fillMaxWidth()
            .background(SheetBg, shape)
            .border(1.dp, ConsoleOutline.copy(alpha = 0.85f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${items.size} mapped captures · ${grouped.size} categories",
                    color = ConsoleText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (isOfflineFlavor) "Offline grid (no internet in this build)" else if (offlineTiles) "Offline tiles only — no map downloads" else "Tap any pin or expand to browse by category",
                    color = ConsoleMuted, fontSize = 10.5.sp,
                )
            }
            Text(if (expanded) "▾" else "▴", color = RadarCyan, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((cat, list) in grouped) {
                    item(key = "mcat-${cat.name}") {
                        val isAlert = categoryTier(cat) == DeviceTier.ALERT
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(categoryColor(cat), CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Icon(categoryIcon(cat), contentDescription = null, tint = categoryColor(cat), modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "${cat.title.uppercase()} (${list.size})",
                                color = if (isAlert) categoryColor(cat) else ConsoleMuted,
                                fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                            )
                        }
                    }
                    items(list.take(25), key = { "mrow-" + MapAgg.key(it.layer, it.id) }) { m ->
                        val badge = placeBadgeOf(m.place)
                        val addrCount = MapAgg.groupedAddressCount(m)
                        val addrText = if (addrCount > 1) " · $addrCount MACs" else ""
                        Row(
                            Modifier.fillMaxWidth()
                                .background(ConsolePanel, RoundedCornerShape(8.dp))
                                .clickable { onSelect(m) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(m.label, color = ConsoleText, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("$badge$addrText · seen ${m.n}×", color = mapRowColor(m).copy(alpha = 0.85f), fontSize = 10.sp)
                            }
                            Text("${m.bestRssi} dBm", color = ConsoleMuted, fontSize = 11.sp, fontFamily = HuntMono)
                        }
                    }
                }
            }
        }
    }
}
