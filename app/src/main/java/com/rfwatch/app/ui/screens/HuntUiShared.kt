package com.rfwatch.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Agriculture
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DeviceHub
import androidx.compose.material.icons.filled.DeviceUnknown
import androidx.compose.material.icons.filled.DirectionsBoat
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.LocalPolice
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.scan.GattInspector
import com.rfwatch.app.scan.TrackerRinger
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.categoryTier
import com.rfwatch.app.ui.deviceTier
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.ConsoleMuted
import com.rfwatch.app.ui.theme.ConsoleOutline
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.app.ui.theme.RadarCyan
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.app.ui.theme.WarnAmber
import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.AdvDecoder
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.id.RemoteIdInfo
import com.rfwatch.core.model.Band

internal val HuntMono = FontFamily.Monospace

private val HiddenPickerCategories = setOf(
    Category.VHF,
    Category.UHF_CB,
    Category.DIRECTED_ENERGY,
    Category.AIRCRAFT,
    Category.TOWERS,
)

/** Bluetooth & Wi-Fi categories shown in Radar/Map pickers (non-BLE/Wi-Fi entries hidden). */
internal val AllHuntCategories: List<Category> = Category.entries.filter {
    it != Category.OTHER && it !in HiddenPickerCategories
}

/** The one colour of a category, for its heading and for every capture in it, on Radar, Map, Find and Devices. */
internal fun categoryColor(c: Category): Color = when (c) {
    Category.DRONES, Category.DRONE_LINKS -> CatColors.DroneCoral
    Category.TRACKERS, Category.FOLLOWERS -> CatColors.Tracker
    Category.FLEET -> CatColors.FleetIndigo
    Category.CAMERAS -> CatColors.CameraSlate
    Category.GLASSES, Category.PLATE_READERS -> CatColors.CheckAmber
    Category.SURVEILLANCE_HUB -> CatColors.SurveillanceViolet
    Category.POLICE -> CatColors.AlertRed
    Category.FIRE_RESCUE -> CatColors.FireSlate
    Category.AMBULANCE -> CatColors.AmbulanceBlue
    Category.EMERGENCY -> CatColors.EmergencyBlue
    Category.MILITARY -> CatColors.MilitaryOlive
    Category.AIRCRAFT_WATCH -> CatColors.CheckAmber
    Category.VHF, Category.UHF_CB -> CatColors.RadioSlate
    Category.FAKE_CELLS, Category.JAMMING, Category.DIRECTED_ENERGY -> CatColors.AlertRed
    Category.NEW_CELLS, Category.UPLINKS -> CatColors.CheckAmber
    Category.HACKING -> CatColors.HackingCyan
    Category.PHONES -> CatColors.PhoneBlue
    Category.COMPUTERS -> CatColors.ComputerIndigo
    Category.AUDIO -> CatColors.AudioSlate
    Category.WEARABLES -> CatColors.WearableTeal
    Category.MEDICAL -> CatColors.MedicalSlate
    Category.TV -> CatColors.TvViolet
    Category.SMART_HOME -> CatColors.SmartHomeCyan
    Category.LOCKS -> CatColors.LockViolet
    Category.VEHICLES -> CatColors.FleetIndigo
    Category.MARINE -> CatColors.MarineBlue
    Category.AGRICULTURE -> CatColors.AgricultureSage
    Category.ENVIRONMENT -> CatColors.EnvironmentTeal
    Category.INFRASTRUCTURE -> CatColors.InfraSlate
    Category.ENERGY -> CatColors.EnergyGreen
    Category.TOOLS -> CatColors.ToolSand
    Category.RETAIL -> CatColors.RetailTeal
    Category.INPUT -> CatColors.InputSlate
    Category.BEACONS -> CatColors.SmartHomeCyan
    Category.NAMED -> CatColors.NamedSilver
    Category.ROUTERS, Category.HOTSPOTS -> CatColors.WifiSky
    Category.HIDDEN_NETS -> CatColors.HiddenNetBlue
    Category.TOWERS -> CatColors.TowerSlate
    Category.AIRCRAFT -> CatColors.WifiSky
    Category.UNNAMED, Category.OTHER -> CatColors.CalmSlate
}

/** Material vector icon for every [Category] across Radar, Map Layers, and Captures. */
internal fun categoryIcon(c: Category): ImageVector = when (c) {
    Category.DRONES -> Icons.Filled.Flight
    Category.DRONE_LINKS -> Icons.Filled.SettingsInputAntenna
    Category.TRACKERS -> Icons.Filled.Sell
    Category.FOLLOWERS -> Icons.Filled.DirectionsWalk
    Category.FLEET -> Icons.Filled.LocalShipping
    Category.CAMERAS -> Icons.Filled.Videocam
    Category.GLASSES -> Icons.Filled.Visibility
    Category.PLATE_READERS -> Icons.Filled.DirectionsCar
    Category.SURVEILLANCE_HUB -> Icons.Filled.DeviceHub
    Category.POLICE -> Icons.Filled.LocalPolice
    Category.FIRE_RESCUE -> Icons.Filled.LocalFireDepartment
    Category.AMBULANCE -> Icons.Filled.LocalHospital
    Category.EMERGENCY -> Icons.Filled.HealthAndSafety
    Category.MILITARY -> Icons.Filled.Security
    Category.AIRCRAFT_WATCH -> Icons.Filled.AirplanemodeActive
    Category.VHF -> Icons.Filled.Radio
    Category.UHF_CB -> Icons.Filled.Radio
    Category.FAKE_CELLS -> Icons.Filled.CellTower
    Category.NEW_CELLS -> Icons.Filled.SignalCellularAlt
    Category.UPLINKS -> Icons.Filled.Upload
    Category.JAMMING -> Icons.Filled.WifiOff
    Category.DIRECTED_ENERGY -> Icons.Filled.Bolt
    Category.HACKING -> Icons.Filled.Warning
    Category.PHONES -> Icons.Filled.PhoneAndroid
    Category.COMPUTERS -> Icons.Filled.Computer
    Category.AUDIO -> Icons.Filled.Headphones
    Category.WEARABLES -> Icons.Filled.Watch
    Category.MEDICAL -> Icons.Filled.MedicalServices
    Category.TV -> Icons.Filled.Tv
    Category.SMART_HOME -> Icons.Filled.Home
    Category.LOCKS -> Icons.Filled.Lock
    Category.VEHICLES -> Icons.Filled.DirectionsCar
    Category.MARINE -> Icons.Filled.DirectionsBoat
    Category.AGRICULTURE -> Icons.Filled.Agriculture
    Category.ENVIRONMENT -> Icons.Filled.WaterDrop
    Category.INFRASTRUCTURE -> Icons.Filled.Construction
    Category.ENERGY -> Icons.Filled.BatteryChargingFull
    Category.TOOLS -> Icons.Filled.Build
    Category.RETAIL -> Icons.Filled.CreditCard
    Category.INPUT -> Icons.Filled.Keyboard
    Category.BEACONS -> Icons.Filled.Campaign
    Category.NAMED -> Icons.Filled.Label
    Category.ROUTERS -> Icons.Filled.Router
    Category.HOTSPOTS -> Icons.Filled.WifiTethering
    Category.HIDDEN_NETS -> Icons.Filled.VisibilityOff
    Category.TOWERS -> Icons.Filled.CellTower
    Category.AIRCRAFT -> Icons.Filled.AirplanemodeActive
    Category.UNNAMED -> Icons.Filled.Bluetooth
    Category.OTHER -> Icons.Filled.DeviceUnknown
}

/** Radar's tier for a contact: the higher of its category's and its own. Mine / trusted devices are never flagged. */
internal fun radarTier(c: LiveContact, stored: DeviceEntity?): DeviceTier =
    if (stored?.isOwnDevice == true || stored?.isAllowlisted == true) DeviceTier.HINT
    else maxOf(categoryTier(categoryOf(c, stored)), deviceTier(c, stored))

/** Maps a live RFWatch contact (+ optional stored row) cleanly onto its [Category]. */
internal fun categoryOf(c: LiveContact, stored: DeviceEntity? = null): Category {
    if (c.remoteId != null) return Category.DRONES
    return categoryOf(
        kind = if (c.kind != DeviceKind.UNKNOWN) c.kind else stored?.effectiveKind() ?: DeviceKind.UNKNOWN,
        cat = (c.category ?: stored?.category).orEmpty().lowercase(),
        hasName = (stored?.nickname ?: stored?.displayName ?: c.label).let { it != c.id && it.isNotBlank() },
        hasModel = !c.model.isNullOrBlank() || !stored?.model.isNullOrBlank(),
        isTracker = c.trackerType != null,
        tier = deviceTier(c, stored),
        wifi = c.band == Band.WIFI,
    )
}

/** The same for a saved device that may not be in range now, so the Devices tab and the Radar list agree. */
internal fun categoryOf(d: DeviceEntity, kind: DeviceKind = d.effectiveKind()): Category = categoryOf(
    kind = kind,
    cat = d.category.orEmpty().lowercase(),
    hasName = (d.nickname ?: d.displayName).let { !it.isNullOrBlank() && it != d.id },
    hasModel = !d.model.isNullOrBlank(),
    isTracker = d.trackerType != null,
    tier = com.rfwatch.app.ui.deviceTier(d, kind),
    wifi = d.band == "WIFI",
)

private fun categoryOf(kind: DeviceKind, cat: String, hasName: Boolean, hasModel: Boolean, isTracker: Boolean, tier: DeviceTier, wifi: Boolean): Category {
    return when {
        kind == DeviceKind.DRONE -> Category.DRONES
        kind == DeviceKind.LAW_ENFORCEMENT || "axon" in cat || "taser" in cat || "law-enforcement" in cat -> Category.POLICE
        "fire & rescue" in cat -> Category.FIRE_RESCUE
        com.rfwatch.app.ui.isAmbulanceText(cat) -> Category.AMBULANCE
        kind == DeviceKind.EMERGENCY -> Category.EMERGENCY
        kind == DeviceKind.MILITARY -> Category.MILITARY
        kind == DeviceKind.SURVEILLANCE_HUB -> Category.SURVEILLANCE_HUB
        kind == DeviceKind.ATTACK_TOOL -> Category.HACKING
        "licence-plate" in cat || "alpr" in cat -> Category.PLATE_READERS
        "camera glasses" in cat -> Category.GLASSES
        kind == DeviceKind.CAMERA_IOT -> Category.CAMERAS
        kind == DeviceKind.FLEET -> Category.FLEET
        (kind == DeviceKind.TRACKER || isTracker) && "owner nearby" !in cat && tier == DeviceTier.ALERT -> Category.TRACKERS
        kind == DeviceKind.HOTSPOT -> Category.HOTSPOTS
        wifi -> when {
            kind == DeviceKind.VEHICLE -> Category.VEHICLES
            kind == DeviceKind.SMART_HOME -> Category.SMART_HOME
            kind == DeviceKind.TV_MEDIA -> Category.TV
            kind == DeviceKind.LOCK -> Category.LOCKS
            kind == DeviceKind.ENERGY -> Category.ENERGY
            kind == DeviceKind.MARINE -> Category.MARINE
            kind == DeviceKind.AGRICULTURE -> Category.AGRICULTURE
            kind == DeviceKind.ENVIRONMENT -> Category.ENVIRONMENT
            kind == DeviceKind.INFRASTRUCTURE -> Category.INFRASTRUCTURE
            kind == DeviceKind.RETAIL_POS -> Category.RETAIL
            kind == DeviceKind.TOOL -> Category.TOOLS
            !hasName -> Category.HIDDEN_NETS
            else -> Category.ROUTERS
        }
        else -> when (kind) {
            DeviceKind.PHONE -> Category.PHONES
            DeviceKind.COMPUTER -> Category.COMPUTERS
            DeviceKind.AUDIO -> Category.AUDIO
            DeviceKind.WEARABLE -> Category.WEARABLES
            DeviceKind.HEALTH -> Category.MEDICAL
            DeviceKind.TV_MEDIA -> Category.TV
            DeviceKind.SMART_HOME -> Category.SMART_HOME
            DeviceKind.LOCK -> Category.LOCKS
            DeviceKind.VEHICLE -> Category.VEHICLES
            DeviceKind.MARINE -> Category.MARINE
            DeviceKind.AGRICULTURE -> Category.AGRICULTURE
            DeviceKind.ENVIRONMENT -> Category.ENVIRONMENT
            DeviceKind.INFRASTRUCTURE -> Category.INFRASTRUCTURE
            DeviceKind.ENERGY -> Category.ENERGY
            DeviceKind.TOOL -> Category.TOOLS
            DeviceKind.RETAIL_POS -> Category.RETAIL
            DeviceKind.INPUT -> Category.INPUT
            DeviceKind.BEACON -> Category.BEACONS
            DeviceKind.TRACKER -> Category.BEACONS // owner-nearby Find My
            DeviceKind.NETWORK -> Category.ROUTERS
            else -> if (hasName || hasModel) Category.NAMED else Category.UNNAMED
        }
    }
}

@Composable
internal fun HuntSeg(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().border(1.dp, ConsoleOutline, RoundedCornerShape(10.dp))) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).defaultMinSize(minHeight = 40.dp)
                    .background(if (on) RadarCyan.copy(alpha = 0.14f) else ConsoleBackground, RoundedCornerShape(10.dp))
                    .clickable { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (on) RadarCyan else ConsoleMuted,
                    fontSize = 12.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
internal fun HuntSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        color = ConsoleMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
        modifier = modifier.padding(top = 4.dp, bottom = 2.dp),
    )
}

@Composable
internal fun HuntCard(
    modifier: Modifier = Modifier,
    accent: Color = ConsoleOutline,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(ConsolePanel, RoundedCornerShape(12.dp))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        content = content,
    )
}

@Composable
internal fun HuntPillButton(
    text: String,
    color: Color,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .defaultMinSize(minHeight = 34.dp)
            .background(color.copy(alpha = 0.13f), RoundedCornerShape(9.dp))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        }
        Text(text, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Two-column category picker showing Bluetooth & Wi-Fi categories grouped by calm severity tier. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HuntCategoryPickerSheet(
    counts: Map<Category, Int>,
    selected: Category?,
    flaggedOnly: Boolean,
    totalAll: Int,
    totalFlagged: Int,
    onSelectAll: () -> Unit,
    onSelectFlagged: () -> Unit,
    onSelectCategory: (Category) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val alertCats = remember { AllHuntCategories.filter { categoryTier(it) == DeviceTier.ALERT } }
    val checkCats = remember { AllHuntCategories.filter { categoryTier(it) == DeviceTier.CHECK } }
    val hintCats = remember { AllHuntCategories.filter { categoryTier(it) == DeviceTier.HINT } }
    val alertRows = remember(alertCats) { alertCats.chunked(2) }
    val checkRows = remember(checkCats) { checkCats.chunked(2) }
    val hintRows = remember(hintCats) { hintCats.chunked(2) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ConsoleBackground,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Filter by Category", color = ConsoleText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("${AllHuntCategories.size} Bluetooth & Wi-Fi categories", color = ConsoleMuted, fontSize = 11.5.sp)
                }
                if (selected != null || flaggedOnly) {
                    HuntPillButton("Reset", RadarCyan, onClick = onSelectAll)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val allOn = selected == null && !flaggedOnly
                Row(
                    Modifier.weight(1f).defaultMinSize(minHeight = 44.dp)
                        .background(if (allOn) RadarCyan.copy(alpha = 0.16f) else ConsolePanel, RoundedCornerShape(12.dp))
                        .border(1.5.dp, if (allOn) RadarCyan else ConsoleOutline, RoundedCornerShape(12.dp))
                        .clickable(onClick = onSelectAll)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("All devices", color = ConsoleText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("$totalAll", color = RadarCyan, fontSize = 12.5.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold)
                }
                Row(
                    Modifier.weight(1f).defaultMinSize(minHeight = 44.dp)
                        .background(if (flaggedOnly) WarnAmber.copy(alpha = 0.18f) else ConsolePanel, RoundedCornerShape(12.dp))
                        .border(1.5.dp, if (flaggedOnly) WarnAmber else if (totalFlagged > 0) WarnAmber.copy(alpha = 0.5f) else ConsoleOutline, RoundedCornerShape(12.dp))
                        .clickable(onClick = onSelectFlagged)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).background(WarnAmber, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text("Flagged", color = ConsoleText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("$totalFlagged", color = if (totalFlagged > 0) WarnAmber else ConsoleMuted, fontSize = 12.5.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold)
                }
            }

            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "hdr-alerts") { HuntSectionTitle("Alerts (${alertCats.size})") }
                items(alertRows, key = { "al-" + it.joinToString("-") { c -> c.name } }) { pair ->
                    CategoryGridRow(pair, counts, selected, onSelectCategory)
                }
                if (checkCats.isNotEmpty()) {
                    item(key = "hdr-checks") { HuntSectionTitle("Checks (${checkCats.size})", Modifier.padding(top = 6.dp)) }
                    items(checkRows, key = { "ck-" + it.joinToString("-") { c -> c.name } }) { pair ->
                        CategoryGridRow(pair, counts, selected, onSelectCategory)
                    }
                }
                item(key = "hdr-hints") { HuntSectionTitle("Nearby & everyday (${hintCats.size})", Modifier.padding(top = 6.dp)) }
                items(hintRows, key = { "hi-" + it.joinToString("-") { c -> c.name } }) { pair ->
                    CategoryGridRow(pair, counts, selected, onSelectCategory)
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun CategoryGridRow(
    pair: List<Category>,
    counts: Map<Category, Int>,
    selected: Category?,
    onSelect: (Category) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (cat in pair) {
            val n = counts[cat] ?: 0
            val col = categoryColor(cat)
            val isSel = selected == cat
            val active = n > 0
            Row(
                Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
                    .background(
                        when {
                            isSel -> col.copy(alpha = 0.22f)
                            active -> ConsolePanel
                            else -> ConsolePanel.copy(alpha = 0.55f)
                        },
                        RoundedCornerShape(12.dp),
                    )
                    .border(
                        if (isSel) 1.5.dp else 1.dp,
                        when {
                            isSel -> col
                            active -> col.copy(alpha = 0.55f)
                            else -> ConsoleOutline.copy(alpha = 0.6f)
                        },
                        RoundedCornerShape(12.dp),
                    )
                    .clickable { onSelect(cat) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).background(if (active || isSel) col else col.copy(alpha = 0.35f), CircleShape))
                Spacer(Modifier.width(7.dp))
                Icon(
                    categoryIcon(cat),
                    contentDescription = null,
                    tint = if (active || isSel) col else col.copy(alpha = 0.65f),
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    cat.title,
                    color = if (active || isSel) ConsoleText else ConsoleMuted,
                    fontSize = 12.sp,
                    fontWeight = if (active || isSel) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    lineHeight = 14.sp,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (active) {
                    Spacer(Modifier.width(4.dp))
                    Text("$n", color = col, fontSize = 12.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
    }
}

/** BLE Advert + Drone Telemetry + GATT + Tracker Ring Inspector sheet reusable across Radar & Devices. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun HuntBleInspectorSheet(
    id: String,
    title: String,
    category: Category,
    vendor: String?,
    phy: String,
    rssi: Int,
    txPower1m: Int?,
    rawAdvHex: String?,
    detail: String,
    cadenceText: String?,
    remoteId: RemoteIdInfo?,
    isMine: Boolean,
    onHunt: () -> Unit,
    onDetails: () -> Unit,
    onToggleMine: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var gattRes by remember(id) { mutableStateOf<GattInspector.Result?>(null) }
    var gattCancel by remember(id) { mutableStateOf<(() -> Unit)?>(null) }
    var ringMsg by remember(id) { mutableStateOf<Triple<String, Boolean, Boolean>?>(null) }
    var ringCancel by remember(id) { mutableStateOf<(() -> Unit)?>(null) }

    DisposableEffect(id) {
        onDispose {
            gattCancel?.invoke()
            ringCancel?.invoke()
        }
    }

    val decoded = remember(rawAdvHex, rssi) {
        if (rawAdvHex.isNullOrBlank()) emptyList()
        else runCatching { AdvDecoder.describe(AdvParser.hex(rawAdvHex), rssi = rssi) }.getOrDefault(emptyList())
    }
    val structuralFp = remember(rawAdvHex) {
        if (rawAdvHex.isNullOrBlank()) null
        else runCatching { AdvDecoder.structuralFingerprint(AdvParser.fromRawAdvBytes(AdvParser.hex(rawAdvHex), id, rssi, 0L)) }.getOrNull()
    }
    val calDist = remember(rssi, txPower1m) {
        txPower1m?.let { tx1m ->
            "${AdvDecoder.formatDistance(AdvDecoder.estimateDistanceM(rssi, tx1m))} (calibrated TX1m $tx1m dBm)"
        }
    }
    val canRing = remember(id, category, title, rawAdvHex) {
        TrackerRinger.supportsRing(category == Category.TRACKERS, title, rawAdvHex)
    }
    val addrKind = remember(id) { AdvDecoder.classifyAddress(id) }
    val catColor = categoryColor(category)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ConsoleBackground,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).background(catColor.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(categoryIcon(category), contentDescription = null, tint = catColor, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, color = if (isMine) OkGreen else ConsoleText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        listOfNotNull(category.title, vendor, phy.ifEmpty { null }, "$rssi dBm").joinToString(" · "),
                        color = ConsoleMuted, fontSize = 11.5.sp,
                    )
                }
            }

            HuntCard {
                Text("$id  ($addrKind)", color = ConsoleText, fontSize = 12.sp, fontFamily = HuntMono)
                if (calDist != null) Text("Est. range: $calDist", color = OkGreen, fontSize = 11.5.sp, fontFamily = HuntMono, modifier = Modifier.padding(top = 4.dp))
                if (structuralFp != null) Text("Radio FP: ${structuralFp.id}  (${structuralFp.summary})", color = RadarCyan, fontSize = 10.5.sp, fontFamily = HuntMono, modifier = Modifier.padding(top = 4.dp))
                if (detail.isNotBlank()) Text(detail, color = ConsoleMuted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 4.dp))
                if (cadenceText != null) Text("Cadence: $cadenceText", color = RadarCyan, fontSize = 11.5.sp, fontFamily = HuntMono, modifier = Modifier.padding(top = 4.dp))
            }

            remoteId?.let { ridInfo ->
                val rows = remember(ridInfo) { ridInfo.telemetryLines() }
                if (rows.isNotEmpty()) {
                    HuntCard(accent = if (ridInfo.isEmergency) DangerRed else RadarCyan) {
                        HuntSectionTitle(if (ridInfo.isEmergency) "Drone Emergency Telemetry" else "Live Drone Telemetry")
                        Spacer(Modifier.height(4.dp))
                        for ((k, v) in rows) {
                            Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                                Text("$k:", color = ConsoleMuted, fontSize = 11.5.sp, modifier = Modifier.width(105.dp))
                                Text(v, color = if (ridInfo.isEmergency && k == "Status") DangerRed else ConsoleText, fontSize = 11.5.sp, fontFamily = HuntMono, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HuntPillButton("Hunt", RadarCyan, Icons.Filled.GpsFixed) { onHunt(); onDismiss() }
                HuntPillButton("Details", SignalBlue) { onDetails(); onDismiss() }
                HuntPillButton(
                    if (isMine) "Mine" else "Mark mine",
                    if (isMine) OkGreen else ConsoleMuted,
                    if (isMine) Icons.Filled.Star else Icons.Filled.StarBorder,
                    onToggleMine,
                )
                val gattBusy = gattRes != null && !gattRes!!.done
                HuntPillButton(if (gattBusy) "Inspecting…" else "Inspect GATT", RadarCyan, Icons.Filled.Search) {
                    if (!gattBusy) {
                        gattCancel?.invoke()
                        gattCancel = GattInspector.inspect(ctx, id) { gattRes = it }
                    }
                }
                if (canRing) {
                    val ringBusy = ringMsg != null && !ringMsg!!.second
                    HuntPillButton(if (ringBusy) "Ringing…" else "Play Sound", WarnAmber, Icons.Filled.VolumeUp) {
                        if (!ringBusy) {
                            ringCancel?.invoke()
                            ringCancel = TrackerRinger.ring(ctx, id) { msg, done, ok -> ringMsg = Triple(msg, done, ok) }
                        }
                    }
                }
            }

            ringMsg?.let { (msg, done, ok) ->
                HuntCard(accent = if (ok) OkGreen else if (!done) WarnAmber else DangerRed) {
                    HuntSectionTitle("Tracker Sound")
                    Text(msg, color = if (ok) OkGreen else ConsoleText, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }

            gattRes?.let { r ->
                HuntCard(accent = if (r.error != null) WarnAmber else RadarCyan) {
                    HuntSectionTitle("GATT Inspection")
                    Text(r.status, color = if (r.error != null) WarnAmber else RadarCyan, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    r.error?.let { Text(it, color = ConsoleMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)) }
                    r.batteryPct?.let { pct ->
                        Text("Battery: $pct%", color = OkGreen, fontSize = 12.sp, fontFamily = HuntMono, modifier = Modifier.padding(top = 6.dp))
                    }
                    if (r.deviceInfo.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        for ((k, v) in r.deviceInfo) Text("$k: $v", color = ConsoleText, fontSize = 11.5.sp, fontFamily = HuntMono)
                    }
                    if (r.services.isNotEmpty()) {
                        Text("Services (${r.services.size}):", color = ConsoleMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                        for (s in r.services) Text("• $s", color = ConsoleText, fontSize = 11.sp, fontFamily = HuntMono)
                    }
                }
            }

            HuntCard {
                HuntSectionTitle("Decoded Raw Advert (${decoded.size} structures)")
                if (decoded.isEmpty()) {
                    Text("No raw advertising bytes captured yet for this device.", color = ConsoleMuted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 4.dp))
                } else {
                    for (line in decoded) {
                        Column(Modifier.padding(top = 6.dp)) {
                            Text(line.text, color = ConsoleText, fontSize = 12.sp)
                            Text(line.hex, color = ConsoleMuted, fontSize = 10.5.sp, fontFamily = HuntMono)
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
