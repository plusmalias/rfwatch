package com.rfwatch.app.ui

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.ui.screens.categoryOf
import com.rfwatch.app.ui.screens.effectiveKind
import com.rfwatch.core.detect.Category
import com.rfwatch.core.detect.SignalTier
import com.rfwatch.core.id.DeviceKind

/**
 * Calm 3-tier severity shared by Radar, Devices, Map, and Event Log.
 * Neighbor cameras, ambulances, fire, fleets, and unnamed BLE stay [HINT] so only genuine
 * high-risk detections escalate to [ALERT].
 */
enum class DeviceTier(val label: String) {
    HINT("Hint"),
    CHECK("Check"),
    ALERT("Alert"),
}

private val EMS_WORD = Regex("\\bems\\b")

/** [categoryLower] names ambulance / EMS gear. "ems" must be a whole word: "BAE Systems" is not an ambulance. */
internal fun isAmbulanceText(categoryLower: String): Boolean = "ambulance" in categoryLower || EMS_WORD.containsMatchIn(categoryLower)

/** Unified severity tier for any [Category], delegating directly to [Category.tier]. */
fun categoryTier(category: Category): DeviceTier = when (category.tier) {
    SignalTier.HINT -> DeviceTier.HINT
    SignalTier.CHECK -> DeviceTier.CHECK
    SignalTier.ALERT -> DeviceTier.ALERT
}

/** How far back the Devices tab looks, by last time a device was heard. */
enum class TimeWindow(val label: String, val ms: Long?) {
    LIVE("Live", 2 * 60_000L),
    HOUR("1 h", 60 * 60_000L),
    TODAY("24 h", 24 * 60 * 60_000L),
    ALL("All", null),
}

/** Extra status filters; several can be on at once (AND). */
enum class StatusFilter(val label: String) {
    THREATS("Flagged"),
    NEW("New 24 h"),
    HIDE_MINE("Hide mine / trusted"),
    NAMED("Named"),
}

enum class DeviceSort(val label: String) {
    DISCOVERY("Discovery"),
    STRONGEST("Strongest"),
    LAST_HEARD("Last heard"),
    MOST_HEARD("Most heard"),
    NAME("Name A–Z"),
}

enum class BandFilter(val label: String) { WIFI("Wi-Fi"), BLE("BLE") }

data class DeviceFilter(
    val query: String = "",
    /** Empty = every kind. */
    val kinds: Set<DeviceKind> = emptySet(),
    val band: BandFilter? = null,
    /** Null = every category, and your own devices as well. */
    val category: Category? = null,
    val window: TimeWindow = TimeWindow.ALL,
    val status: Set<StatusFilter> = emptySet(),
    val sort: DeviceSort = DeviceSort.DISCOVERY,
) {
    val isDefault: Boolean get() = this == DeviceFilter(sort = sort)
    /** Looking for something in particular: what was found must show, even in a group that starts closed. */
    val opensGroups: Boolean get() = query.isNotBlank() || category != null || kinds.isNotEmpty() || band != null || status.isNotEmpty()
}

/** Devices of one [category], in the chosen sort order. Null = marked as yours or trusted, which are kept apart. */
data class DeviceGroup(val category: Category?, val devices: List<DeviceEntity>, val flagged: Int = 0)

/** One filtered page of the inventory plus the counts the chips show. */
data class DeviceListView(
    val visible: List<DeviceEntity> = emptyList(),
    val total: Int = 0,
    /** Counts within the current window/status/band/search, before the kind filter. */
    val kindCounts: Map<DeviceKind, Int> = emptyMap(),
    val bandCounts: Map<BandFilter, Int> = emptyMap(),
    val statusCounts: Map<StatusFilter, Int> = emptyMap(),
    /** [visible] split up: alert categories first, then everyday ones, yours last. */
    val groups: List<DeviceGroup> = emptyList(),
    /** Counts within every other filter, before the category filter. */
    val categoryCounts: Map<Category, Int> = emptyMap(),
    /** Everything the filters other than category and Flagged let through, yours included. */
    val beforeCategory: Int = 0,
    /** The flagged part of [beforeCategory]. */
    val flaggedBeforeCategory: Int = 0,
    /** With a category chosen: devices of that type left out of [visible] because they are yours or trusted. */
    val yoursLeftOut: DeviceGroup? = null,
    /** The filter this was made with; the screen's own can be a moment ahead. */
    val filter: DeviceFilter = DeviceFilter(),
)

/** Kinds that warrant [DeviceTier.ALERT] or [DeviceTier.CHECK] even without a rule hit. */
private val ALERT_KINDS = setOf(
    DeviceKind.TRACKER, DeviceKind.LAW_ENFORCEMENT, DeviceKind.ATTACK_TOOL, DeviceKind.DRONE,
)
private val CHECK_KINDS = setOf(
    DeviceKind.MILITARY, DeviceKind.SURVEILLANCE_HUB,
)
private const val NEW_WINDOW_MS = 24 * 60 * 60_000L

private val EVERYDAY_KINDS = setOf(
    DeviceKind.PHONE, DeviceKind.COMPUTER, DeviceKind.AUDIO, DeviceKind.WEARABLE, DeviceKind.TV_MEDIA,
    DeviceKind.INPUT, DeviceKind.HEALTH, DeviceKind.UNKNOWN,
)

/**
 * Computes the single calm [DeviceTier] for a device from its flags, rule classification, kind,
 * category text, decoded model, and brand.
 *
 * - Own / trusted devices, owner-nearby Find My broadcasts, everyday Apple NOTABLE hits,
 *   ambulance/fire, fleet trackers, and unflagged neighbor cameras stay [DeviceTier.HINT].
 * - Rule-flagged cameras and general emergency services become [DeviceTier.CHECK].
 * - Only high-risk detections (separated trackers, drones, police, military, surveillance hubs,
 *   attack tools, PRIORITY) escalate to [DeviceTier.ALERT].
 */
fun deviceTier(
    own: Boolean,
    allowlisted: Boolean,
    classification: String,
    kind: DeviceKind,
    category: String?,
    model: String?,
    brand: String?,
): DeviceTier {
    if (own || allowlisted) return DeviceTier.HINT
    val catLow = category.orEmpty().lowercase()
    val modelLow = model.orEmpty().lowercase()
    val ownerNearby = "owner nearby" in modelLow || "owner nearby" in catLow
    if (ownerNearby && classification == "TRACKER" && kind == DeviceKind.TRACKER) return DeviceTier.HINT
    // trackers.json "apple_findmy" matches Apple's company ID alone, so every iPhone/Mac/AirPod
    // comes out NOTABLE. Real Find My trackers are caught by the tracker parser (TRACKER).
    if (classification == "NOTABLE" && brand == "Apple" && kind in EVERYDAY_KINDS) return DeviceTier.HINT
    // Fire, ambulance, and fleet devices stay calm Hint unless explicitly escalated to PRIORITY.
    if (classification != "PRIORITY" && (kind == DeviceKind.FLEET || "fire & rescue" in catLow || isAmbulanceText(catLow))) {
        return DeviceTier.HINT
    }
    return when {
        classification == "PRIORITY" || classification == "TRACKER" || kind in ALERT_KINDS -> DeviceTier.ALERT
        classification == "NOTABLE" || kind in CHECK_KINDS -> DeviceTier.CHECK
        else -> DeviceTier.HINT
    }
}

fun deviceTier(d: DeviceEntity, kind: DeviceKind = d.effectiveKind()): DeviceTier =
    deviceTier(d.isOwnDevice, d.isAllowlisted, d.classification, kind, d.category, d.model, d.brand)

fun deviceTier(contact: LiveContact, stored: DeviceEntity? = null): DeviceTier {
    val kind = if (contact.kind != DeviceKind.UNKNOWN) contact.kind else stored?.effectiveKind() ?: DeviceKind.UNKNOWN
    if (stored != null) return deviceTier(stored, kind)
    val base = deviceTier(
        own = false,
        allowlisted = false,
        classification = contact.classification,
        kind = kind,
        category = contact.category,
        model = contact.model,
        brand = contact.brand,
    )
    return if (contact.remoteId != null) DeviceTier.ALERT else base
}

/**
 * Worth a look (either [DeviceTier.CHECK] or [DeviceTier.ALERT]). Kept for existing callers and
 * unit tests; delegates to the unified [deviceTier] helper.
 */
internal fun isThreat(d: DeviceEntity, kind: DeviceKind): Boolean = deviceTier(d, kind) != DeviceTier.HINT

private fun searchText(d: DeviceEntity, kind: DeviceKind): String =
    listOfNotNull(d.nickname, d.displayName, d.id, d.lastMac, d.brand, d.category, d.band, d.trackerType, d.model, kind.label)
        .joinToString(" ").lowercase()

/**
 * Applies [filter] to [devices] (already in discovery order). Pure and allocation-light: kind is
 * resolved once per device, search text is built only when there is a query.
 */
fun applyDeviceFilter(devices: List<DeviceEntity>, filter: DeviceFilter, nowMs: Long): DeviceListView {
    val needle = filter.query.trim().lowercase()
    val windowStart = filter.window.ms?.let { nowMs - it }
    val kindCounts = HashMap<DeviceKind, Int>()
    val bandCounts = HashMap<BandFilter, Int>()
    val statusCounts = HashMap<StatusFilter, Int>()
    val visible = ArrayList<DeviceEntity>()
    val categories = HashMap<String, Category?>()
    val categoryCounts = HashMap<Category, Int>()
    val flaggedIn = HashMap<Category?, Int>()
    val yoursLeftOut = ArrayList<DeviceEntity>()
    var beforeCategory = 0
    var flaggedBeforeCategory = 0
    for (d in devices) {
        if (windowStart != null && d.lastSeenMs < windowStart) continue
        val kind = d.effectiveKind()
        if (needle.isNotEmpty() && !searchText(d, kind).contains(needle)) continue
        val flagged = isThreat(d, kind)
        val isNew = d.firstSeenMs >= nowMs - NEW_WINDOW_MS
        val mineOrTrusted = d.isOwnDevice || d.isAllowlisted
        val named = !d.displayName.isNullOrBlank() || !d.nickname.isNullOrBlank()
        // Status counts ignore the status filter itself so each chip shows what it would add.
        if (flagged) statusCounts.merge(StatusFilter.THREATS, 1, Int::plus)
        if (isNew) statusCounts.merge(StatusFilter.NEW, 1, Int::plus)
        if (mineOrTrusted) statusCounts.merge(StatusFilter.HIDE_MINE, 1, Int::plus)
        if (named) statusCounts.merge(StatusFilter.NAMED, 1, Int::plus)
        val passesOtherStatus = filter.status.all {
            when (it) {
                StatusFilter.THREATS -> true // checked below
                StatusFilter.NEW -> isNew
                StatusFilter.HIDE_MINE -> !mineOrTrusted
                StatusFilter.NAMED -> named
            }
        }
        if (!passesOtherStatus) continue
        val band = when (d.band) { "WIFI" -> BandFilter.WIFI; "BLE" -> BandFilter.BLE; else -> null }
        if ((filter.band == null || band == filter.band) && (filter.kinds.isEmpty() || kind in filter.kinds)) {
            beforeCategory++
            if (flagged) flaggedBeforeCategory++
        }
        if (StatusFilter.THREATS in filter.status && !flagged) continue
        band?.let { bandCounts.merge(it, 1, Int::plus) }
        if (filter.band != null && band != filter.band) continue
        kindCounts.merge(kind, 1, Int::plus)
        if (filter.kinds.isNotEmpty() && kind !in filter.kinds) continue
        val category = if (mineOrTrusted) null else categoryOf(d, kind)
        category?.let { categoryCounts.merge(it, 1, Int::plus) }
        if (filter.category != null && category != filter.category) {
            // Without the marks: they calm a tracker down to a beacon.
            if (mineOrTrusted && categoryOf(d.copy(isOwnDevice = false, isAllowlisted = false), kind) == filter.category) yoursLeftOut += d
            continue
        }
        if (flagged) flaggedIn.merge(category, 1, Int::plus)
        categories[d.id] = category
        visible += d
    }
    fun sort(list: List<DeviceEntity>) = when (filter.sort) {
        DeviceSort.DISCOVERY -> list
        DeviceSort.STRONGEST -> list.sortedByDescending { it.lastRssi }
        DeviceSort.LAST_HEARD -> list.sortedByDescending { it.lastSeenMs }
        DeviceSort.MOST_HEARD -> list.sortedByDescending { it.seenCount }
        DeviceSort.NAME -> list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.nickname?.ifBlank { null } ?: it.displayName ?: "\uFFFF" + it.id })
    }
    val sorted = sort(visible)
    val byCategory = sorted.groupBy { categories[it.id] }
    val groups = (Category.entries + null).mapNotNull { c -> byCategory[c]?.let { DeviceGroup(c, it, flaggedIn[c] ?: 0) } }
    return DeviceListView(
        sorted, devices.size, kindCounts, bandCounts, statusCounts, groups, categoryCounts, beforeCategory, flaggedBeforeCategory,
        yoursLeftOut = if (yoursLeftOut.isEmpty()) null else DeviceGroup(null, sort(yoursLeftOut)), filter = filter,
    )
}
