package com.rfwatch.app.ui.screens

import com.rfwatch.app.repo.HomeSeen
import com.rfwatch.core.cs.HomeRule
import com.rfwatch.core.cs.TrackerType

/** One line of the Home watch list. Tags change address, so all addresses of one make are one line, not one tag each. */
internal data class HomeGroup(
    val title: String, val ids: List<String>, val visitsHeard: Int, val firstMs: Long, val lastMs: Long, val heardThisVisit: Boolean,
    val isTag: Boolean,
    /** It missed enough visits that it may have come after learning. */
    val maybeLater: Boolean,
    /** How many of [ids] the person said they don't know. */
    val notKnown: Int,
)

/** [seen] as lines to show: tags first, then what may have come later or isn't known, then the rest. */
internal fun homeGroups(seen: List<HomeSeen>, visits: Int): List<HomeGroup> =
    seen.groupBy { it.device.trackerType ?: it.device.id }.map { (_, all) ->
        val d = all.maxBy { it.device.lastSeenMs }.device
        val heard = all.maxOf { it.visitsHeard }
        val tag = d.trackerType != null
        val notKnown = all.count { it.notKnown }
        HomeGroup(
            title = if (tag) trackerName(d.trackerType) else com.rfwatch.app.ui.friendlyName(d.nickname, d.displayName, d.brand, d.effectiveKind(), d.id, d.model),
            ids = all.map { it.device.id }.sorted(), visitsHeard = heard,
            firstMs = all.minOf { it.device.firstSeenMs }, lastMs = all.maxOf { it.device.lastSeenMs },
            heardThisVisit = all.any { it.heardThisVisit }, isTag = tag,
            // For a tag the count belongs to one address, so it says nothing about when the tag came.
            // Nor does the 0 of a device the person said they don't know.
            maybeLater = !tag && notKnown == 0 && HomeRule.mayHaveComeLater(heard, visits), notKnown = notKnown,
        )
    }.sortedWith(compareByDescending<HomeGroup> { it.isTag }.thenByDescending { it.maybeLater || it.notKnown > 0 }.thenByDescending { it.lastMs })

/** What the list says about [g], before its times. */
internal fun homeGroupText(g: HomeGroup, visits: Int): String = listOfNotNull(
    when {
        g.isTag -> "${g.ids.size} address${if (g.ids.size == 1) "" else "es"} heard. One tag uses many, so this isn't a count of tags."
        g.notKnown > 0 -> null
        g.visitsHeard == 0 -> "Heard on this visit."
        else -> "Heard on ${g.visitsHeard} of $visits home visits."
    },
    when (g.notKnown) {
        0 -> null
        g.ids.size -> "You said you don't know this one, so it isn't treated as normal."
        else -> "You said you don't know ${g.notKnown} of these addresses."
    },
).joinToString(" ")

internal fun trackerName(type: String?): String = when (runCatching { TrackerType.valueOf(type.orEmpty()) }.getOrNull()) {
    TrackerType.APPLE_FIND_MY -> "Apple Find My (AirTag, iPhone or earphones)"
    TrackerType.APPLE_FIND_MY_ACCESSORY -> "Tag that works with Apple Find My"
    TrackerType.SAMSUNG_SMARTTAG -> "Samsung SmartTag"
    TrackerType.TILE -> "Tile"
    TrackerType.CHIPOLO -> "Chipolo"
    TrackerType.GOOGLE_FIND_MY -> "Google Find Hub tag"
    TrackerType.DULT_GENERIC, null -> "Item tracker"
}
