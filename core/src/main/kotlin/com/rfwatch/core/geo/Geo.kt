package com.rfwatch.core.geo

import com.rfwatch.core.model.Enu
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Local tangent-plane (ENU) conversions anchored at a reference lat/lon. Over the
 * ~1 km scales used for drive-by localisation an equirectangular projection about the
 * reference latitude is accurate to well under a metre, and it is cheap and invertible.
 *
 * Longitude metres shrink by cos(lat), which is why east uses cos(refLat).
 */
class LocalFrame(val refLatDeg: Double, val refLonDeg: Double) {

    /**
     * cos(refLat), floored so a frame anchored exactly at a pole (cos = 0, or a tiny negative from
     * rounding of 90°) never divides by zero in [toLatLon]. Within ~1 m of a pole the east axis is
     * meaningless anyway.
     */
    private val cosRef = cos(refLatDeg * DEG2RAD).coerceAtLeast(MIN_COS)

    /**
     * Project a WGS84 coordinate into the local ENU plane (metres). The longitude difference is
     * wrapped to [-180, 180) so a frame at 179.999° E and a point at 179.999° W are ~200 m apart,
     * not ~40 000 km.
     */
    fun toEnu(latDeg: Double, lonDeg: Double): Enu {
        val north = (latDeg - refLatDeg) * DEG2RAD * EARTH_R
        val east = wrapLonDeltaDeg(lonDeg - refLonDeg) * DEG2RAD * EARTH_R * cosRef
        return Enu(east, north)
    }

    /** Inverse of [toEnu]: ENU metres back to WGS84 degrees, longitude normalised to [-180, 180). */
    fun toLatLon(east: Double, north: Double): Pair<Double, Double> {
        val lat = refLatDeg + (north / EARTH_R) / DEG2RAD
        val lon = normalizeLonDeg(refLonDeg + (east / (EARTH_R * cosRef)) / DEG2RAD)
        return lat to lon
    }

    companion object {
        /** WGS84 mean radius (m). */
        const val EARTH_R = 6_371_008.8
        const val DEG2RAD = PI / 180.0
        const val RAD2DEG = 180.0 / PI
        private const val MIN_COS = 1e-9
    }
}

/** Wrap a longitude difference (degrees) into [-180, 180). Non-finite input is returned unchanged. */
fun wrapLonDeltaDeg(d: Double): Double {
    if (!d.isFinite()) return d
    if (d >= -180.0 && d < 180.0) return d
    val r = ((d + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
    return if (r >= 180.0) r - 360.0 else r
}

/** Normalise a longitude (degrees) into [-180, 180). */
fun normalizeLonDeg(lon: Double): Double = wrapLonDeltaDeg(lon)

/** Normalise a bearing/heading (degrees) into [0, 360). Non-finite input is returned unchanged. */
fun normalizeDeg(d: Double): Double {
    if (!d.isFinite()) return d
    val r = ((d % 360.0) + 360.0) % 360.0
    return if (r >= 360.0) 0.0 else r
}

/**
 * Circular mean of longitudes (degrees), so a set straddling the antimeridian (179.9, -179.9)
 * averages to ±180 rather than 0. Falls back to the arithmetic mean when the vectors cancel.
 */
fun meanLonDeg(lons: Collection<Double>): Double {
    require(lons.isNotEmpty()) { "no longitudes" }
    // Fast path: a set spanning < 180° that does not cross the antimeridian (the normal case) —
    // its arithmetic mean is exact and bit-for-bit identical to the old behaviour.
    val mn = lons.min(); val mx = lons.max()
    if (mx - mn < 180.0) return lons.average()
    return circularMeanDeg(lons)?.let { normalizeLonDeg(it) } ?: lons.average()
}

/**
 * Circular mean of angles (degrees) via atan2 of the summed unit vectors, in [0, 360). Null when
 * the input is empty or the resultant length is ~0 (e.g. {0°, 180°}) and no mean direction exists.
 * Never use an arithmetic mean of degrees: mean(359°, 1°) is 0°, not 180°.
 */
fun circularMeanDeg(degs: Collection<Double>, weights: Collection<Double>? = null): Double? {
    if (degs.isEmpty()) return null
    require(weights == null || weights.size == degs.size) { "weights size mismatch" }
    var sx = 0.0; var sy = 0.0; var sw = 0.0
    val wIt = weights?.iterator()
    for (d in degs) {
        val w = wIt?.next() ?: 1.0
        if (!d.isFinite() || !w.isFinite() || w <= 0.0) continue
        val r = d * LocalFrame.DEG2RAD
        sx += w * cos(r); sy += w * sin(r); sw += w
    }
    if (sw <= 0.0 || hypot(sx, sy) / sw < 1e-9) return null
    return normalizeDeg(atan2(sy, sx) * LocalFrame.RAD2DEG)
}

/**
 * Mean resultant length R ∈ [0, 1] of a set of angles: 1 when all agree, ~0 when uniformly spread.
 * Circular standard deviation is sqrt(-2 ln R).
 */
fun meanResultantLength(degs: Collection<Double>): Double {
    var sx = 0.0; var sy = 0.0; var n = 0
    for (d in degs) {
        if (!d.isFinite()) continue
        val r = d * LocalFrame.DEG2RAD
        sx += cos(r); sy += sin(r); n++
    }
    return if (n == 0) 0.0 else hypot(sx, sy) / n
}

/**
 * Bearing (degrees clockwise from north, 0..360) from an ENU origin to a target point.
 * East is +x, north is +y, so bearing = atan2(east, north).
 */
fun bearingDeg(east: Double, north: Double): Double = normalizeDeg(atan2(east, north) * LocalFrame.RAD2DEG)

/** Planar distance (m) in the ENU frame. */
fun distanceM(east: Double, north: Double): Double = hypot(east, north)

/**
 * Great-circle distance (m) between two WGS84 points via the haversine formula. Used for
 * follower scoring where points may be kilometres apart and the flat-plane approximation
 * no longer holds.
 */
fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = (lat2 - lat1) * LocalFrame.DEG2RAD
    val dLon = (lon2 - lon1) * LocalFrame.DEG2RAD
    // sin² is periodic, so the antimeridian needs no special handling; but rounding can push `a`
    // a hair outside [0, 1] for antipodal points, which made sqrt(1 - a) NaN.
    val a = (sin(dLat / 2).let { it * it } +
        cos(lat1 * LocalFrame.DEG2RAD) * cos(lat2 * LocalFrame.DEG2RAD) *
        sin(dLon / 2).let { it * it }).coerceIn(0.0, 1.0)
    return 2 * LocalFrame.EARTH_R * atan2(sqrt(a), sqrt(1 - a))
}

/** Smallest absolute difference between two bearings, in degrees (0..180). */
fun angularDiffDeg(a: Double, b: Double): Double {
    var d = ((a - b) % 360.0 + 540.0) % 360.0 - 180.0
    if (d < -180.0) d += 360.0
    return kotlin.math.abs(d)
}
