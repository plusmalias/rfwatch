package com.rfwatch.app.ui.screens

/** How the Radar tab shares its space between the radar and the list of what is nearby. */
internal enum class RadarLayout {
    /** Radar in the top half, list in the bottom half. */
    SPLIT,
    /** Radar on the left, list on the right: a phone on its side, or a tablet. */
    SIDE_BY_SIDE,
    /** One long page: too little height for two useful halves, e.g. in split screen or with several notices showing. */
    SCROLL,
}

internal fun radarLayout(widthDp: Float, heightDp: Float): RadarLayout = when {
    widthDp >= 560f && widthDp > heightDp && heightDp >= 180f -> RadarLayout.SIDE_BY_SIDE
    heightDp >= 440f -> RadarLayout.SPLIT
    else -> RadarLayout.SCROLL
}

/**
 * First visible row and its offset once the selected device's card and chart ([cards] rows from [cardAt] on) are
 * gone, so the list can go back there when they are closed.
 */
internal fun placeWithoutCards(first: Int, offset: Int, cardAt: Int, cards: Int): Pair<Int, Int> = when {
    first >= cardAt + cards -> first - cards to offset
    first >= cardAt -> cardAt to 0
    else -> first to offset
}

/** Radius of the radar's ring in a box of this size, leaving [margin] on every side. Used to draw and to find what was tapped. */
internal fun radarRadius(width: Float, height: Float, margin: Float): Float = (minOf(width, height) / 2f - margin).coerceAtLeast(1f)
