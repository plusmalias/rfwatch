package com.rfwatch.core.df

import com.rfwatch.core.geo.LocalFrame
import com.rfwatch.core.geo.bearingDeg
import com.rfwatch.core.geo.distanceM
import com.rfwatch.core.geo.haversineM
import com.rfwatch.core.model.GpsFix
import com.rfwatch.core.model.RadioObservation
import kotlin.math.exp

enum class EstimateStatus { INSUFFICIENT, LOCATED, MOBILE }

/**
 * Outcome of a drive-by localisation for one device.
 *
 * For a stationary emitter, [lat]/[lon], [ellipse], [bearingFromUserDeg] and
 * [distanceFromUserM] describe where it is. For a MOBILE emitter the position is dropped
 * (null) and [trend] carries APPROACHING/STEADY/RECEDING instead. [confidence] is always
 * present.
 */
data class EmitterEstimate(
    val status: EstimateStatus,
    val lat: Double? = null,
    val lon: Double? = null,
    val p0: Double? = null,
    val pathLossExp: Double? = null,
    val ellipse: ErrorEllipse? = null,
    val bearingFromUserDeg: Double? = null,
    val distanceFromUserM: Double? = null,
    val confidence: Double = 0.0,
    val trend: RssiTrend = RssiTrend.UNKNOWN,
    val rmsResidualDb: Double = 0.0,
    val sampleCount: Int = 0,
    val reason: String? = null,
)

/**
 * Turns a device's GPS-tagged RSSI history into an [EmitterEstimate]. Owns the gating
 * rules, ENU framing, mobility decision and the user-relative bearing/distance, delegating
 * the numerical fit to [PathLossLocalizer].
 */
object DriveByEstimator {

    const val MIN_SAMPLES = 8
    const val MIN_SPREAD_M = 100.0
    const val MIN_DISTINCT_HEADINGS = 2
    const val MAX_FIX_ACCURACY_M = 25.0
    private const val HEADING_BUCKET_DEG = 45.0

    /** Semi-major axis (m) at which positional confidence falls to 1/e. */
    private const val CONF_SCALE_M = 120.0

    fun estimate(
        observations: List<RadioObservation>,
        userFix: GpsFix?,
        nowMs: Long,
        previousEstimate: EmitterEstimate? = null,
    ): EmitterEstimate {
        val withFix = observations.filter { it.fix != null && it.fix.accuracyM <= MAX_FIX_ACCURACY_M }
        if (withFix.size < MIN_SAMPLES) {
            return EmitterEstimate(
                EstimateStatus.INSUFFICIENT,
                sampleCount = withFix.size,
                reason = "need $MIN_SAMPLES accurate GPS-tagged samples (≤${MAX_FIX_ACCURACY_M.toInt()} m), have ${withFix.size}",
            )
        }

        // Reject isolated spatial outlier spikes before measuring spread and fitting.
        val cluster = rejectIsolatedOutliers(withFix)
        if (cluster.size < MIN_SAMPLES) {
            return EmitterEstimate(
                EstimateStatus.INSUFFICIENT,
                sampleCount = cluster.size,
                reason = "need $MIN_SAMPLES clustered GPS-tagged samples, have ${cluster.size}",
            )
        }

        // Robust trimmed spatial spread (drops the outermost 10% from median so a single outlier spike cannot pass gating).
        val spread = robustSpreadM(cluster)
        if (spread < MIN_SPREAD_M) {
            return EmitterEstimate(
                EstimateStatus.INSUFFICIENT,
                sampleCount = cluster.size,
                reason = "spatial spread ${spread.toInt()} m < ${MIN_SPREAD_M.toInt()} m",
            )
        }

        if (distinctHeadings(cluster) < MIN_DISTINCT_HEADINGS) {
            return EmitterEstimate(
                EstimateStatus.INSUFFICIENT,
                sampleCount = cluster.size,
                reason = "need $MIN_DISTINCT_HEADINGS distinct headings",
            )
        }

        // Frame anchored at the mean fix of the coherent cluster.
        val lats = cluster.map { it.fix!!.lat }
        val lons = cluster.map { it.fix!!.lon }
        val frame = LocalFrame(lats.average(), lons.average())
        val samples = cluster.map {
            val e = frame.toEnu(it.fix!!.lat, it.fix.lon)
            EnuSample(e.east, e.north, it.rssi.toDouble(), it.rttDistanceM, it.rttStdDevM)
        }

        val fit = PathLossLocalizer.locate(samples)
        if (fit.usedFallback || !fit.converged) {
            return EmitterEstimate(
                status = EstimateStatus.INSUFFICIENT,
                rmsResidualDb = fit.rmsResidualDb,
                sampleCount = cluster.size,
                reason = if (fit.usedFallback) "path-loss fit fell back to centroid" else "path-loss fit did not converge",
            )
        }

        // Drift versus the previous estimate, if any, for the mobility decision.
        val drift = previousEstimate?.let { prev ->
            if (prev.lat != null && prev.lon != null) {
                val (lat, lon) = frame.toLatLon(fit.east, fit.north)
                haversineM(prev.lat, prev.lon, lat, lon)
            } else null
        }
        val mobility = Mobility.classify(fit.rmsResidualDb, drift)

        if (mobility == MobilityClass.MOBILE) {
            return EmitterEstimate(
                status = EstimateStatus.MOBILE,
                trend = Mobility.trend(observations, nowMs),
                confidence = trendConfidence(fit.rmsResidualDb),
                rmsResidualDb = fit.rmsResidualDb,
                sampleCount = cluster.size,
                reason = "high residual/drift → emitter is moving; position suppressed",
            )
        }

        val (lat, lon) = frame.toLatLon(fit.east, fit.north)
        val confidence = positionalConfidence(fit)
        var bearing: Double? = null
        var dist: Double? = null
        if (userFix != null) {
            val u = frame.toEnu(userFix.lat, userFix.lon)
            bearing = bearingDeg(fit.east - u.east, fit.north - u.north)
            dist = distanceM(fit.east - u.east, fit.north - u.north)
        }

        return EmitterEstimate(
            status = EstimateStatus.LOCATED,
            lat = lat, lon = lon, p0 = fit.p0, pathLossExp = fit.n,
            ellipse = fit.ellipse,
            bearingFromUserDeg = bearing, distanceFromUserM = dist,
            confidence = confidence,
            trend = RssiTrend.UNKNOWN,
            rmsResidualDb = fit.rmsResidualDb,
            sampleCount = cluster.size,
        )
    }

    /** Drops isolated fixes whose nearest neighbor is far beyond the track's typical spacing. */
    private fun rejectIsolatedOutliers(obs: List<RadioObservation>): List<RadioObservation> {
        if (obs.size < 4) return obs
        val medLat = obs.map { it.fix!!.lat }.sorted()[obs.size / 2]
        val medLon = obs.map { it.fix!!.lon }.sorted()[obs.size / 2]
        val frame = LocalFrame(medLat, medLon)
        val pts = obs.map { frame.toEnu(it.fix!!.lat, it.fix.lon) }
        val nn = DoubleArray(pts.size) { i ->
            var best = Double.POSITIVE_INFINITY
            for (j in pts.indices) {
                if (i == j) continue
                val d = distanceM(pts[i].east - pts[j].east, pts[i].north - pts[j].north)
                if (d < best) best = d
            }
            best
        }
        val medNn = nn.sorted()[nn.size / 2]
        val limit = maxOf(MIN_SPREAD_M, 4.0 * medNn)
        return obs.filterIndexed { i, _ -> nn[i] <= limit }
    }

    /** Pairwise diameter after trimming the outermost 10% (at least 1) farthest from the median fix. */
    private fun robustSpreadM(obs: List<RadioObservation>): Double {
        if (obs.size < 2) return 0.0
        val medLat = obs.map { it.fix!!.lat }.sorted()[obs.size / 2]
        val medLon = obs.map { it.fix!!.lon }.sorted()[obs.size / 2]
        val frame = LocalFrame(medLat, medLon)
        val pts = obs.map { frame.toEnu(it.fix!!.lat, it.fix.lon) }
            .sortedBy { distanceM(it.east, it.north) }
        val trim = if (pts.size >= MIN_SAMPLES) (pts.size / 10).coerceAtLeast(1) else 0
        val kept = pts.subList(0, (pts.size - trim).coerceAtLeast(2))
        var maxD = 0.0
        for (i in kept.indices) for (j in i + 1 until kept.size) {
            val d = distanceM(kept[i].east - kept[j].east, kept[i].north - kept[j].north)
            if (d > maxD) maxD = d
        }
        return maxD
    }

    /** Count of distinct 45°-bucketed travel headings across the samples. */
    private fun distinctHeadings(obs: List<RadioObservation>): Int {
        val buckets = HashSet<Int>()
        var prev: GpsFix? = null
        for (o in obs) {
            val f = o.fix ?: continue
            val h = when {
                f.hasBearing -> f.bearingDeg
                prev != null -> courseBetween(prev!!, f)
                else -> null
            }
            if (h != null) buckets.add((((h % 360.0) + 360.0) % 360.0 / HEADING_BUCKET_DEG).toInt())
            prev = f
        }
        return buckets.size
    }

    private fun courseBetween(a: GpsFix, b: GpsFix): Double? {
        val frame = LocalFrame(a.lat, a.lon)
        val e = frame.toEnu(b.lat, b.lon)
        if (distanceM(e.east, e.north) < 2.0) return null
        return bearingDeg(e.east, e.north)
    }

    private fun positionalConfidence(fit: LocalizationFit): Double {
        val base = exp(-fit.ellipse.semiMajorM / CONF_SCALE_M)
        val conv = if (fit.converged && !fit.usedFallback) 1.0 else 0.5
        return (base * conv).coerceIn(0.0, 1.0)
    }

    private fun trendConfidence(rms: Double): Double =
        (1.0 - (rms - Mobility.residualMobileDb) / 20.0).coerceIn(0.2, 0.8)
}
