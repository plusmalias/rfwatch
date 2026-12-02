package com.rfwatch.core.map

/** Plain WGS-84 fix with horizontal accuracy radius (m), used by [LocationFilter] and [TrackBuilder]. */
data class GeoLocation(val lat: Double, val lon: Double, val accM: Double)
