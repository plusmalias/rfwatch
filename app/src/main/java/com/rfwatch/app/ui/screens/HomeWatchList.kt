package com.rfwatch.app.ui.screens

import com.rfwatch.app.repo.HomeSeen
import com.rfwatch.core.cs.HomeRule
import com.rfwatch.core.cs.TrackerType

/** One line of the Home watch list. Tags change address, so all addresses of one make are one line, not one tag each. */
internal data class HomeGroup(
    val title: String, val ids: List<String>, val visitsHeard: Int, val firstMs: Long, val lastMs: Long, val heardThisVisit: Boolean,
    val isTag: Boolean,
    /** It wasn't there on every early visit, so it may have come after learning. */
    val maybeLater: Boolean,
)

/** [seen] as lines to show: tags first, then what may have come later, then the rest. */
internal fun homeGroups(seen: List<HomeSeen>, visits: Int): List<HomeGroup> =
    seen.groupBy { it.device.trackerType ?: it.device.id }.map { (_, all) ->
        val d = all.maxBy { it.device.lastSeenMs }.device
        val heard = all.maxOf { it.visitsHeard }
        val tag = d.trackerType != null
        HomeGroup(
            title = if (tag) trackerName(d.trackerType) else com.rfwatch.app.ui.friendlyName(d.nickname, d.displayName, d.brand, d.effectiveKind(), d.id, d.model),
            ids = all.map { it.device.id }.sorted(), visitsHeard = heard,
            firstMs = all.minOf { it.device.firstSeenMs }, lastMs = all.maxOf { it.device.lastSeenMs },
            heardThisVisit = all.any { it.heardThisVisit }, isTag = tag,
            // For a tag the count belongs to one address, so it says nothing about when the tag came.
            maybeLater = !tag && HomeRule.mayHaveComeLater(heard, visits),
        )
    }.sortedWith(compareByDescending<HomeGroup> { it.isTag }.thenByDescending { it.maybeLater }.thenByDescending { it.lastMs })

internal fun trackerName(type: String?): String = when (runCatching { TrackerType.valueOf(type.orEmpty()) }.getOrNull()) {
    TrackerType.APPLE_FIND_MY -> "Apple Find My (AirTag, iPhone or earphones)"
    TrackerType.APPLE_FIND_MY_ACCESSORY -> "Tag that works with Apple Find My"
    TrackerType.SAMSUNG_SMARTTAG -> "Samsung SmartTag"
    TrackerType.TILE -> "Tile"
    TrackerType.CHIPOLO -> "Chipolo"
    TrackerType.GOOGLE_FIND_MY -> "Google Find Hub tag"
    TrackerType.DULT_GENERIC, null -> "Item tracker"
}
