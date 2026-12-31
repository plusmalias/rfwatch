package com.rfwatch.app.ui.screens

import com.rfwatch.core.model.Heading
import com.rfwatch.core.model.SensorAccuracy

/** What the round radar can say about direction. */
internal enum class RadarView {
    /** A direction is known now: devices sit where they are. */
    DIRECTION,
    /** The phone has a compass, but no direction can be trusted now: rings only, with no letters and no devices on them. */
    NO_DIRECTION,
    /** No compass in this phone: devices sit by type. */
    SECTORS,
}

internal fun radarView(hasCompass: Boolean, headingDeg: Double?): RadarView = when {
    !hasCompass -> RadarView.SECTORS
    headingDeg != null -> RadarView.DIRECTION
    else -> RadarView.NO_DIRECTION
}

internal const val COMPASS_ADVICE =
    "Move away from metal, magnets and computers. Then move the phone in a figure of eight a few times."

/**
 * Whether the compass advice fits on the radar itself, between the texts in its corners. Where it doesn't, as at large
 * text sizes with a notice above, it goes above the list instead.
 */
internal fun adviceFits(radarHeightDp: Float, fontScale: Float): Boolean = radarHeightDp >= 88f + 100f * fontScale

/** What the full screen radar must still say, because the notices that say it are hidden there. Null when there is nothing. */
internal fun fullScreenNote(problem: String?, lawActive: Boolean, followers: Int): String? = listOfNotNull(
    problem,
    if (lawActive) "Public-safety notice" else null,
    if (followers > 0) "Travelling with you: $followers" else null,
).joinToString(" · ").ifEmpty { null }

/** What to do about a lost direction. Null when there is one, when there is no compass, or before the compass has said anything. */
internal fun compassAdvice(hasCompass: Boolean, heading: Heading): String? =
    COMPASS_ADVICE.takeIf { radarView(hasCompass, heading.deg) == RadarView.NO_DIRECTION && heading.accuracy != SensorAccuracy.NO_CONTACT }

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
