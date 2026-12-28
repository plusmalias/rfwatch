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
import androidx.compose.material3.ExperimentalMaterial3Api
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
import com.rfwatch.app.ui.isThreat
import com.rfwatch.app.ui.theme.ConsoleBackground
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
import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.detect.Category
import com.rfwatch.core.detect.Tile
import com.rfwatch.core.id.AdvDecoder
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.id.RemoteIdInfo
import com.rfwatch.core.model.Band

internal val HuntMono = FontFamily.Monospace

/** Every strict category shown in Radar/Map pickers (threats first, then everyday devices & infrastructure). */
internal val AllHuntCategories: List<Category> = Category.entries.filter { it != Category.OTHER }

/**
 * Bold, solid colour of a category: matches Hunt across Radar, Map, and Category Picker.
 * Every entry is also used as text colour, so each keeps >= 4.5:1 contrast on ConsolePanel (WCAG AA).
 */
internal fun categoryColor(c: Category): Color = when (c) {
    Category.FIRE_RESCUE -> Color(0xFFFF5722)
    Category.AMBULANCE -> Color(0xFF00E676)
    Category.MILITARY -> Color(0xFF7CB342)
    Category.SURVEILLANCE_HUB -> Color(0xFFDD4DFF)
    Category.MARINE -> Color(0xFF00B0FF)
    Category.AGRICULTURE -> Color(0xFF9CCC65)
    Category.ENVIRONMENT -> Color(0xFF00ACC1)
    Category.INFRASTRUCTURE -> Color(0xFFFFB300)
    else -> when (c.tile) {
        Tile.DRONES -> Color(0xFFFF1744)
        Tile.TRACKERS -> Color(0xFFFF338F)
        Tile.CAMERAS -> Color(0xFFB266FF)
        Tile.POLICE -> Color(0xFF5C8DFF)
        Tile.RADIO -> Color(0xFF00BCD4)
        Tile.CELL -> Color(0xFFFF9100)
        Tile.JAMMING -> Color(0xFFFF3D00)
        Tile.HACKING -> Color(0xFFFFD600)
        null -> when (c) {
            Category.PHONES -> Color(0xFF1E9BFF)
            Category.COMPUTERS -> Color(0xFF7380FF)
            Category.AUDIO -> Color(0xFFFFC400)
            Category.WEARABLES -> Color(0xFFFF6D00)
            Category.MEDICAL -> Color(0xFFFF4081)
            Category.TV -> Color(0xFFBF5CFF)
            Category.SMART_HOME -> Color(0xFF00A88F)
            Category.LOCKS -> Color(0xFFC77DD4)
            Category.VEHICLES -> Color(0xFFC77700)
            Category.ENERGY -> Color(0xFF76FF03)
            Category.TOOLS -> Color(0xFFFFA000)
            Category.RETAIL -> Color(0xFF26A69A)
            Category.INPUT -> Color(0xFFE64DBA)
            Category.BEACONS -> Color(0xFF8BC400)
            Category.NAMED -> Color(0xFFF5F5F5)
            Category.ROUTERS -> Color(0xFF00C853)
            Category.HOTSPOTS -> Color(0xFF00D68F)
            Category.HIDDEN_NETS -> Color(0xFF2E9E4F)
            Category.TOWERS -> Color(0xFFB0BEC5)
            Category.AIRCRAFT -> Color(0xFF38BDF8)
            else -> Color(0xFF78909C)
        }
    }
}

/** Consistent icon for every strict [Category] across Radar, Map Layers, and Captures. */
internal fun categoryIcon(c: Category): String = when (c) {
    Category.DRONES -> "🛸"
    Category.DRONE_LINKS -> "🎮"
    Category.TRACKERS -> "📍"
    Category.FOLLOWERS -> "👣"
    Category.FLEET -> "🚚"
    Category.CAMERAS -> "📷"
    Category.GLASSES -> "🕶"
    Category.PLATE_READERS -> "🚘"
    Category.SURVEILLANCE_HUB -> "🏛"
    Category.POLICE -> "🚓"
    Category.FIRE_RESCUE -> "🚒"
    Category.AMBULANCE -> "🚑"
    Category.EMERGENCY -> "🚨"
    Category.MILITARY -> "🎖"
    Category.AIRCRAFT_WATCH -> "🚁"
    Category.VHF -> "📻"
    Category.UHF_CB -> "🚧"
    Category.FAKE_CELLS -> "🗼"
    Category.NEW_CELLS -> "📶"
    Category.UPLINKS -> "📤"
    Category.JAMMING -> "📡"
    Category.DIRECTED_ENERGY -> "⚡"
    Category.HACKING -> "⚠"
    Category.PHONES -> "📱"
    Category.COMPUTERS -> "💻"
    Category.AUDIO -> "🎧"
    Category.WEARABLES -> "⌚"
    Category.MEDICAL -> "🏥"
    Category.TV -> "📺"
    Category.SMART_HOME -> "🏠"
    Category.LOCKS -> "🔒"
    Category.VEHICLES -> "🚗"
    Category.MARINE -> "⚓"
    Category.AGRICULTURE -> "🚜"
    Category.ENVIRONMENT -> "🌊"
    Category.INFRASTRUCTURE -> "🛣"
    Category.ENERGY -> "🔋"
    Category.TOOLS -> "🔧"
    Category.RETAIL -> "💳"
    Category.INPUT -> "⌨"
    Category.BEACONS -> "📍"
    Category.NAMED -> "🏷"
    Category.ROUTERS -> "📶"
    Category.HOTSPOTS -> "📲"
    Category.HIDDEN_NETS -> "🕵"
    Category.TOWERS -> "🗼"
    Category.AIRCRAFT -> "✈"
    Category.UNNAMED -> "ᛒ"
    Category.OTHER -> "•"
}

/** Maps a live RFWatch contact (+ optional stored row) cleanly onto Hunt's strict updated-DB [Category]. */
internal fun categoryOf(c: LiveContact, stored: DeviceEntity? = null): Category {
    if (c.remoteId != null) return Category.DRONES
    val kind = if (c.kind != DeviceKind.UNKNOWN) c.kind else stored?.effectiveKind() ?: DeviceKind.UNKNOWN
    val cat = (c.category ?: stored?.category).orEmpty().lowercase()
    val name = (stored?.nickname ?: stored?.displayName ?: c.label).takeIf { it != c.id && it.isNotBlank() }
    val threat = stored?.let { isThreat(it, kind) } ?: (c.classification == "PRIORITY" || (c.classification == "TRACKER" && "owner nearby" !in cat))
    return when {
        kind == DeviceKind.DRONE -> Category.DRONES
        kind == DeviceKind.LAW_ENFORCEMENT || "axon" in cat || "taser" in cat || "law-enforcement" in cat -> Category.POLICE
        "fire & rescue" in cat -> Category.FIRE_RESCUE
        "ambulance" in cat || "ems" in cat -> Category.AMBULANCE
        kind == DeviceKind.EMERGENCY -> Category.EMERGENCY
        kind == DeviceKind.MILITARY -> Category.MILITARY
        kind == DeviceKind.SURVEILLANCE_HUB -> Category.SURVEILLANCE_HUB
        kind == DeviceKind.ATTACK_TOOL -> Category.HACKING
        "licence-plate" in cat || "alpr" in cat -> Category.PLATE_READERS
        "camera glasses" in cat -> Category.GLASSES
        kind == DeviceKind.CAMERA_IOT -> Category.CAMERAS
        kind == DeviceKind.FLEET -> Category.FLEET
        (kind == DeviceKind.TRACKER || c.trackerType != null) && "owner nearby" !in cat && threat -> Category.TRACKERS
        kind == DeviceKind.HOTSPOT -> Category.HOTSPOTS
        c.band == Band.WIFI -> when {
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
            name == null -> Category.HIDDEN_NETS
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
            else -> if (name != null || !c.model.isNullOrBlank() || !stored?.model.isNullOrBlank()) Category.NAMED else Category.UNNAMED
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
internal fun HuntPillButton(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .defaultMinSize(minHeight = 34.dp)
            .background(color.copy(alpha = 0.13f), RoundedCornerShape(9.dp))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Two-column tactical category picker showing all strict updated-DB categories with live counts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HuntCategoryPickerSheet(
    counts: Map<Category, Int>,
    selected: Category?,
    threatsOnly: Boolean,
    totalAll: Int,
    totalThreats: Int,
    onSelectAll: () -> Unit,
    onSelectThreats: () -> Unit,
    onSelectCategory: (Category) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val threatCats = remember { AllHuntCategories.filter { it.threat } }
    val everydayCats = remember { AllHuntCategories.filter { !it.threat } }
    val threatRows = remember(threatCats) { threatCats.chunked(2) }
    val everydayRows = remember(everydayCats) { everydayCats.chunked(2) }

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
                    Text("All ${AllHuntCategories.size} updated-database categories", color = ConsoleMuted, fontSize = 11.5.sp)
                }
                if (selected != null || threatsOnly) {
                    HuntPillButton("Reset", RadarCyan, onSelectAll)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val allOn = selected == null && !threatsOnly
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
                        .background(if (threatsOnly) DangerRed.copy(alpha = 0.18f) else ConsolePanel, RoundedCornerShape(12.dp))
                        .border(1.5.dp, if (threatsOnly) DangerRed else if (totalThreats > 0) DangerRed.copy(alpha = 0.5f) else ConsoleOutline, RoundedCornerShape(12.dp))
                        .clickable(onClick = onSelectThreats)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).background(DangerRed, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text("Threats", color = ConsoleText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("$totalThreats", color = if (totalThreats > 0) DangerRed else ConsoleMuted, fontSize = 12.5.sp, fontFamily = HuntMono, fontWeight = FontWeight.Bold)
                }
            }

            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "hdr-threats") { HuntSectionTitle("Threats & alerts (${threatCats.size})") }
                items(threatRows, key = { "tr-" + it.joinToString("-") { c -> c.name } }) { pair ->
                    CategoryGridRow(pair, counts, selected, onSelectCategory)
                }
                item(key = "hdr-everyday") { HuntSectionTitle("Everyday devices & infrastructure (${everydayCats.size})", Modifier.padding(top = 6.dp)) }
                items(everydayRows, key = { "ev-" + it.joinToString("-") { c -> c.name } }) { pair ->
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
                Box(Modifier.size(8.dp).background(if (active || isSel) col else col.copy(alpha = 0.35f), CircleShape))
                Spacer(Modifier.width(7.dp))
                Text(categoryIcon(cat), fontSize = 14.sp)
                Spacer(Modifier.width(6.dp))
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

/** Hunt-grade BLE Advert + Drone Telemetry + GATT + Tracker Ring Inspector sheet reusable across Radar & Devices. */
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
                Text(categoryIcon(category), fontSize = 22.sp)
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
                        HuntSectionTitle(if (ridInfo.isEmergency) "⚠ Drone Emergency Telemetry" else "Live Drone Telemetry")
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
                HuntPillButton("⌖ Hunt", RadarCyan) { onHunt(); onDismiss() }
                HuntPillButton("Details", SignalBlue) { onDetails(); onDismiss() }
                HuntPillButton(if (isMine) "★ Mine" else "☆ Mine", if (isMine) OkGreen else ConsoleMuted, onToggleMine)
                val gattBusy = gattRes != null && !gattRes!!.done
                HuntPillButton(if (gattBusy) "Inspecting…" else "Inspect GATT", RadarCyan) {
                    if (!gattBusy) {
                        gattCancel?.invoke()
                        gattCancel = GattInspector.inspect(ctx, id) { gattRes = it }
                    }
                }
                if (canRing) {
                    val ringBusy = ringMsg != null && !ringMsg!!.second
                    HuntPillButton(if (ringBusy) "Ringing…" else "🔊 Play Sound", WarnAmber) {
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
