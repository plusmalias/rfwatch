package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.deviceTier
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.DeviceKind

/* How the Find list is put into groups. No Compose here, so it can be tested. */

internal const val FLAGGED_GROUP = "flagged"
internal const val YOURS = "yours"
/** Usually the longest groups and the ones with least to say; the same two start closed on Radar. */
internal val ClosedByDefault = setOf(Category.UNNAMED, Category.HIDDEN_NETS)

/** One heading and its devices. [category] is null for Flagged and for the ones marked as yours or trusted. */
internal data class FindGroup(val category: Category?, val devices: List<LiveContact>, val flagged: Boolean = false) {
    val key: String get() = if (flagged) FLAGGED_GROUP else category?.name ?: YOURS
}

/** Order of how much a device wants looking at: flagged devices, then trackers, then the rest. */
internal fun huntRank(badge: String?, tracker: Boolean): Int = when { badge == "ALERT" -> 0; badge == "CHECK" -> 1; tracker -> 2; else -> 3 }

/** The same test as the ALERT and CHECK marks on a row; yours and trusted devices never get one. */
private fun isFlagged(c: LiveContact, stored: DeviceEntity?): Boolean {
    if (stored?.isOwnDevice == true || stored?.isAllowlisted == true) return false
    val badge = when (deviceTier(c, stored)) { DeviceTier.ALERT -> "ALERT"; DeviceTier.CHECK -> "CHECK"; else -> null }
    return huntRank(badge, c.kind == DeviceKind.TRACKER || c.trackerType != null) <= 1
}

/** Flagged first, then the same headings in the same order as Devices. Strongest signal first; empty groups left out. */
internal fun findGroups(contacts: Collection<LiveContact>, stored: Map<String, DeviceEntity>): List<FindGroup> {
    val strongest = contacts.sortedWith(compareByDescending<LiveContact> { it.lastRssi }.thenBy { it.id })
    val (flagged, rest) = strongest.partition { isFlagged(it, stored[it.id]) }
    val byCategory = rest.groupBy { c ->
        val row = stored[c.id]
        if (row?.isOwnDevice == true || row?.isAllowlisted == true) null else categoryOf(c, row)
    }
    return listOfNotNull(flagged.takeIf { it.isNotEmpty() }?.let { FindGroup(null, it, flagged = true) }) +
        (Category.entries + null).mapNotNull { c -> byCategory[c]?.let { FindGroup(c, it) } }
}

/**
 * The list while a finger is on it: every row in [shown] stays where it is, with the newest reading if there is one.
 * Devices that weren't shown join the end of their group, and a group that wasn't shown goes at the very end.
 */
internal fun holdOrder(shown: List<FindGroup>, fresh: List<FindGroup>): List<FindGroup> {
    val latest = fresh.flatMap { it.devices }.associateBy { it.id }
    val known = shown.flatMap { it.devices }.mapTo(HashSet()) { it.id }
    val arrivals = fresh.associate { g -> g.key to g.devices.filter { it.id !in known } }
    val held = shown.map { g -> g.copy(devices = g.devices.map { latest[it.id] ?: it } + arrivals[g.key].orEmpty()) }
    val added = fresh.filter { f -> shown.none { it.key == f.key } }
        .mapNotNull { g -> arrivals.getValue(g.key).takeIf { it.isNotEmpty() }?.let { g.copy(devices = it) } }
    return held + added
}

/** A search opens every group. Otherwise what was last chosen, else the usual start. */
internal fun groupOpen(key: String, category: Category?, chosen: Map<String, Boolean>, searching: Boolean): Boolean =
    searching || (chosen[key] ?: (key == FLAGGED_GROUP || (category != null && category !in ClosedByDefault)))
