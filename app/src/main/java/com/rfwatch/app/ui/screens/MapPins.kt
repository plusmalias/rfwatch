package com.rfwatch.app.ui.screens

import androidx.compose.ui.graphics.Color
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.categoryTier
import com.rfwatch.core.detect.Category
import com.rfwatch.core.df.RadarTracker
import com.rfwatch.core.map.MapAgg
import com.rfwatch.core.map.MapItem

/** The pins each map mode shows. The mode pills count these same lists, so number and pins always agree. */
internal data class MapPins(
    val flagged: List<MapItem> = emptyList(),
    val live: List<MapItem> = emptyList(),
    val all: List<MapItem> = emptyList(),
)

/** Clustering compares pins pairwise, so call this off the main thread. */
internal fun mapPins(items: List<MapItem>, query: String, hidden: Set<Category>, groupRotating: Boolean, liveCutoffS: Double): MapPins {
    val q = query.trim().lowercase()
    val matching = if (q.isEmpty()) items else items.filter { m ->
        q in "${m.label} ${m.id} ${m.vendor.orEmpty()} ${m.detail} ${m.category.title}".lowercase()
    }
    fun group(list: List<MapItem>) = if (groupRotating) MapAgg.collapseTrackerRotations(MapAgg.collapseMapClutter(list)) else list
    val visible = matching.filter { categoryTier(it.category) != DeviceTier.HINT || it.category !in hidden }
    return MapPins(
        flagged = group(matching.filter { categoryTier(it.category) != DeviceTier.HINT }),
        live = group(visible.filter { it.lastT >= liveCutoffS }),
        all = group(visible),
    )
}

/** The same headings in the same order as Radar and Devices; strongest first under each. */
internal fun mapGroups(items: List<MapItem>): List<Pair<Category, List<MapItem>>> =
    RadarTracker.groupByCategory(items, { it.category }, { -it.bestRssi.toDouble() }, { it.bestRssi })

/** What was last chosen, else the same start as on Devices. The [only] group starts open, or a tapped cluster would show no captures. */
internal fun mapGroupOpen(category: Category, only: Boolean, chosen: Map<String, Boolean>): Boolean =
    chosen[category.name] ?: (only || groupOpen(category.name, category, chosen, searching = false))

/** The colour of a capture on the Map, its text included: the same as its category's heading. */
internal fun mapRowColor(item: MapItem): Color = categoryColor(item.category)

/** An open list keeps the captures it was opened with, but not an old category: [latest] is from the last reload, by id. */
internal fun inStep(items: List<MapItem>, latest: Map<String, MapItem>): List<MapItem> = items.map { m ->
    val now = latest[m.id]?.takeIf { it.layer == m.layer }?.category
    if (now == null || now == m.category) m else m.copy(known = now)
}
