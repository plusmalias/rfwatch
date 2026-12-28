package com.rfwatch.core.df

import com.rfwatch.core.math.LinAlg
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** One drive-by sample already projected into the local ENU plane. */
data class EnuSample(
    val east: Double,
    val north: Double,
    val rssi: Double,
    /** Optional Wi-Fi RTT range (m) from this location to the emitter. */
    val rttDistanceM: Double? = null,
    val rttStdM: Double? = null,
)

/**
 * A [PathLossLocalizer.ELLIPSE_CONFIDENCE] (95 %) confidence error ellipse in the ENU plane: the
 * semi-axes are `sqrt(χ²₂(0.95)·λᵢ) ≈ 2.448·σᵢ`, so a Gaussian position error falls inside it 95 % of
 * the time. (A per-axis "2σ" ellipse in 2-D only contains 86.5 %.)
 */
data class ErrorEllipse(
    val semiMajorM: Double,
    val semiMinorM: Double,
    /** Orientation of the major axis, degrees clockwise from north, in [0, 180) (an axis, not a ray). */
    val orientationDeg: Double,
)

/** Result of a path-loss fit in the ENU plane. */
data class LocalizationFit(
    val east: Double,
    val north: Double,
    val p0: Double,
    val n: Double,
    /** 2×2 position covariance [[σxx,σxy],[σxy,σyy]] in m². */
    val covXY: Array<DoubleArray>,
    val ellipse: ErrorEllipse,
    /** Root-mean-square RSSI residual in dB (degrees-of-freedom corrected). */
    val rmsResidualDb: Double,
    val iterations: Int,
    val converged: Boolean,
    /** True when the LM fit failed and the weighted centroid was returned instead. */
    val usedFallback: Boolean,
    /**
     * True when the sample positions are (nearly) collinear, so the emitter could equally be the
     * mirror image across the drive line. The covariance is then inflated across-track to cover
     * both candidates.
     */
    val mirrorAmbiguous: Boolean = false,
) {
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
}

/**
 * Estimates an emitter's position from GPS-tagged RSSI samples using the log-distance
 * path-loss model `rssi = P0 − 10·n·log10(d)`, solved by Levenberg–Marquardt over the
 * four unknowns (east, north, P0, n) in a local ENU frame. The path-loss exponent `n`
 * is clamped to [N_MIN]..[N_MAX] to keep the fit physically plausible.
 *
 * Wi-Fi RTT ranges, when present, enter as additional hard residuals `d − rttDistance`
 * weighted by 1/σ², pinning the geometry far more tightly than RSSI alone can.
 *
 * The RSSI-weighted centroid seeds the solver and is also the fallback when the fit fails
 * to converge or produces a degenerate covariance.
 */
object PathLossLocalizer {

    const val N_MIN = 1.8
    const val N_MAX = 4.0
    private const val N_INIT = 2.7
    private const val MAX_ITER = 100
    private const val LN10_OVER_10 = 0.23025850929940458 // ln(10)/10

    /** Standard deviation (dB) assumed for an RSSI residual when weighting against RTT. */
    private const val RSSI_SIGMA_DB = 4.0

    /** Coverage probability of [ErrorEllipse]. */
    const val ELLIPSE_CONFIDENCE = 0.95

    /** sqrt(χ²₂ quantile at [ELLIPSE_CONFIDENCE]) = sqrt(−2·ln(1 − p)); 2.4477 for p = 0.95. */
    val ELLIPSE_K: Double = sqrt(-2.0 * ln(1.0 - ELLIPSE_CONFIDENCE))

    /**
     * Samples whose across-track standard deviation is below this (m), or below
     * [COLLINEAR_RATIO] of the along-track one, are treated as collinear (mirror-ambiguous).
     */
    private const val COLLINEAR_MIN_M = 3.0
    private const val COLLINEAR_RATIO = 0.05

    fun locate(input: List<EnuSample>): LocalizationFit {
        // NaN/Inf from a bad fix or a sensor glitch would make every cost NaN, so `newCost < prevCost`
        // is never true and the solver silently exits with a NaN covariance. Drop them up front.
        val samples = input.mapNotNull { s ->
            if (!s.east.isFinite() || !s.north.isFinite() || !s.rssi.isFinite()) null
            else if (s.rttDistanceM != null && (!s.rttDistanceM.isFinite() || s.rttDistanceM < 0.0 ||
                    (s.rttStdM != null && !s.rttStdM.isFinite()))) s.copy(rttDistanceM = null, rttStdM = null)
            else s
        }
        require(samples.size >= 3) { "need at least 3 finite samples to fit 4 parameters (RSSI) " +
            "— gating should enforce 8" }

        val centroid = weightedCentroid(samples)
        var x = centroid.first
        var y = centroid.second
        // Collinear drive: the weighted centroid lies ON the drive line, which is a saddle of the
        // cost — by mirror symmetry the across-track gradient there is exactly zero, so LM never
        // leaves the line and the fit stalls at a wrong, on-road position. Seed off to one side
        // (the two sides are indistinguishable; [LocalizationFit.mirrorAmbiguous] reports that).
        val line = collinearity(samples)
        if (line != null) {
            val off = (0.5 * line[4]).coerceAtLeast(20.0)
            x += -line[3] * off
            y += line[2] * off
        }
        var p0 = samples.maxOf { it.rssi } + 5.0 // strongest sample ≈ closest approach
        var n = N_INIT

        var lambda = 1e-3
        var prevCost = cost(samples, x, y, p0, n)
        var converged = false
        var iter = 0

        while (iter < MAX_ITER) {
            iter++
            val (jtj, jtr) = normalEquations(samples, x, y, p0, n)
            // Levenberg–Marquardt damping on the diagonal. Floored so a parameter with a zero
            // diagonal (e.g. the across-track position for perfectly collinear samples) still gets
            // damped instead of leaving the system singular for every λ.
            val diagFloor = 1e-9 * (0 until 4).maxOf { jtj[it][it] }.coerceAtLeast(1e-30)
            val damped = Array(4) { i -> DoubleArray(4) { j ->
                jtj[i][j] + if (i == j) lambda * jtj[i][j].coerceAtLeast(diagFloor) else 0.0
            } }
            val delta = LinAlg.solve(damped, jtr.map { -it }.toDoubleArray())
            if (delta == null) {
                lambda *= 10
                if (lambda > 1e7) break
                continue
            }
            val nx = x + delta[0]
            val ny = y + delta[1]
            val np0 = p0 + delta[2]
            val nn = (n + delta[3]).coerceIn(N_MIN, N_MAX)
            val newCost = cost(samples, nx, ny, np0, nn)
            if (newCost < prevCost) {
                val rel = (prevCost - newCost) / prevCost.coerceAtLeast(1e-9)
                x = nx; y = ny; p0 = np0; n = nn
                lambda = (lambda / 3).coerceAtLeast(1e-9)
                prevCost = newCost
                if (rel < 1e-6 || hypot(delta[0], delta[1]) < 1e-3) {
                    converged = true
                    break
                }
            } else {
                // A rejected step that is already below a millimetre (and 1e-4 dB in P0) means we
                // are sitting on the minimum to working precision — e.g. noise-free data whose cost
                // has bottomed out at ~0. That is convergence, not failure.
                if (prevCost.isFinite() && hypot(delta[0], delta[1]) < 1e-3 && abs(delta[2]) < 1e-4) {
                    converged = true
                    break
                }
                lambda *= 3
                if (lambda > 1e7) break
            }
        }

        val dof = (samples.size + samples.count { it.rttDistanceM != null } - 4).coerceAtLeast(1)
        val rms = rssiRmsDb(samples, x, y, p0, n)

        // Covariance = reduced χ² × (JᵀWJ)⁻¹ over the position block. The residuals are already
        // weighted by 1/σ², so prevCost/dof is the reduced χ²; it is floored at 1 so a lucky,
        // unusually clean fit of a handful of points never claims better precision than the
        // assumed RSSI noise supports.
        val (jtj, _) = normalEquations(samples, x, y, p0, n)
        val inv = LinAlg.inverse(jtj)
        val sigma2 = (prevCost / dof).coerceAtLeast(1.0)
        var cov = if (inv == null) {
            null
        } else {
            arrayOf(
                doubleArrayOf(inv[0][0] * sigma2, inv[0][1] * sigma2),
                doubleArrayOf(inv[1][0] * sigma2, inv[1][1] * sigma2),
            )
        }

        // Collinear drive (one straight road): the emitter and its mirror image across the road
        // explain the RSSI equally well. Inflate the across-track variance by the squared
        // distance to the line so the ellipse covers both candidates.
        if (line != null && cov != null && cov.isFinitePosDef()) {
            val cx = line[0]; val cy = line[1]
            val px = -line[3]; val py = line[2] // unit normal to the drive line
            val off = (x - cx) * px + (y - cy) * py
            val add = off * off
            cov = arrayOf(
                doubleArrayOf(cov[0][0] + add * px * px, cov[0][1] + add * px * py),
                doubleArrayOf(cov[1][0] + add * px * py, cov[1][1] + add * py * py),
            )
        }

        if (cov == null || !cov.isFinitePosDef() || !x.isFinite() || !y.isFinite()) {
            // Degenerate fit → fall back to the weighted centroid with a coarse circular
            // uncertainty from the spatial spread of samples.
            val spread = sampleSpread(samples)
            val fallbackCov = arrayOf(
                doubleArrayOf(spread * spread, 0.0),
                doubleArrayOf(0.0, spread * spread),
            )
            return LocalizationFit(
                east = centroid.first, north = centroid.second, p0 = p0, n = n,
                covXY = fallbackCov, ellipse = ellipseFrom(fallbackCov),
                rmsResidualDb = if (rms.isFinite()) rms else Double.MAX_VALUE,
                iterations = iter, converged = false, usedFallback = true,
                mirrorAmbiguous = line != null,
            )
        }

        return LocalizationFit(
            east = x, north = y, p0 = p0, n = n,
            covXY = cov, ellipse = ellipseFrom(cov),
            rmsResidualDb = rms, iterations = iter, converged = converged, usedFallback = false,
            mirrorAmbiguous = line != null,
        )
    }

    /**
     * RMS of the RSSI residuals in dB with a degrees-of-freedom correction (N − 4). Previously the
     * value reported here was sqrt(reduced χ²), which is dimensionless and 4× smaller than the dB
     * residual (σ = [RSSI_SIGMA_DB]), so [Mobility]'s 8 dB "moving emitter" threshold effectively
     * required a 32 dB RMS residual and never fired.
     */
    private fun rssiRmsDb(samples: List<EnuSample>, x: Double, y: Double, p0: Double, n: Double): Double {
        var ss = 0.0
        for (s in samples) {
            val d = hypot(x - s.east, y - s.north).coerceAtLeast(0.5)
            val r = s.rssi - (p0 - 10.0 * n * log10(d))
            ss += r * r
        }
        return sqrt(ss / (samples.size - 4).coerceAtLeast(1))
    }

    /**
     * Returns (centroidE, centroidN, unitAlongE, unitAlongN, alongStdM) of the sample cloud when it
     * is (nearly) collinear, else null.
     */
    private fun collinearity(samples: List<EnuSample>): DoubleArray? {
        val cx = samples.sumOf { it.east } / samples.size
        val cy = samples.sumOf { it.north } / samples.size
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0
        for (s in samples) {
            val dx = s.east - cx; val dy = s.north - cy
            sxx += dx * dx; sxy += dx * dy; syy += dy * dy
        }
        val k = samples.size.toDouble()
        val (l1, l2, theta) = LinAlg.symEig2(sxx / k, sxy / k, syy / k)
        val along = sqrt(l1.coerceAtLeast(0.0))
        val across = sqrt(l2.coerceAtLeast(0.0))
        if (along <= 0.0) return null // all samples at one point: nothing to be collinear about
        if (across >= COLLINEAR_MIN_M && across >= COLLINEAR_RATIO * along) return null
        return doubleArrayOf(cx, cy, cos(theta), sin(theta), along)
    }

    /**
     * RSSI-weighted centroid, weighting by linear received power 10^(rssi/10). Powers are taken
     * relative to the strongest sample so very weak RSSI (< −300 dBm, or simply many −100s) never
     * underflows the weight sum.
     */
    fun weightedCentroid(samples: List<EnuSample>): Pair<Double, Double> {
        val top = samples.maxOfOrNull { it.rssi } ?: return Double.NaN to Double.NaN
        var sw = 0.0; var sx = 0.0; var sy = 0.0
        for (s in samples) {
            val w = Math.pow(10.0, (s.rssi - top) / 10.0)
            sw += w; sx += w * s.east; sy += w * s.north
        }
        if (sw < 1e-30) {
            return samples.map { it.east }.average() to samples.map { it.north }.average()
        }
        return (sx / sw) to (sy / sw)
    }

    private fun cost(samples: List<EnuSample>, x: Double, y: Double, p0: Double, n: Double): Double {
        var c = 0.0
        val wRssi = 1.0 / (RSSI_SIGMA_DB * RSSI_SIGMA_DB)
        for (s in samples) {
            val d = hypot(x - s.east, y - s.north).coerceAtLeast(0.5)
            val pred = p0 - 10.0 * n * log10(d)
            val r = s.rssi - pred
            c += wRssi * r * r
            if (s.rttDistanceM != null) {
                val sig = (s.rttStdM ?: 2.0).coerceAtLeast(0.3)
                val wr = 1.0 / (sig * sig)
                val rr = d - s.rttDistanceM
                c += wr * rr * rr
            }
        }
        return c
    }

    /** Returns (JᵀWJ, JᵀWr) for the current parameter vector. */
    private fun normalEquations(
        samples: List<EnuSample>, x: Double, y: Double, p0: Double, n: Double,
    ): Pair<Array<DoubleArray>, DoubleArray> {
        val jtj = Array(4) { DoubleArray(4) }
        val jtr = DoubleArray(4)
        val wRssi = 1.0 / (RSSI_SIGMA_DB * RSSI_SIGMA_DB)
        for (s in samples) {
            val dx = x - s.east
            val dy = y - s.north
            val d = hypot(dx, dy).coerceAtLeast(0.5)
            val pred = p0 - 10.0 * n * log10(d)
            val r = s.rssi - pred
            // ∂r/∂x, ∂r/∂y, ∂r/∂P0, ∂r/∂n
            val k = 10.0 * n / (ln(10.0) * d * d)
            val j = doubleArrayOf(k * dx, k * dy, -1.0, 10.0 * log10(d))
            accumulate(jtj, jtr, j, r, wRssi)
            if (s.rttDistanceM != null) {
                val sig = (s.rttStdM ?: 2.0).coerceAtLeast(0.3)
                val wr = 1.0 / (sig * sig)
                val rr = d - s.rttDistanceM
                val jr = doubleArrayOf(dx / d, dy / d, 0.0, 0.0)
                accumulate(jtj, jtr, jr, rr, wr)
            }
        }
        return jtj to jtr
    }

    private fun accumulate(
        jtj: Array<DoubleArray>, jtr: DoubleArray, j: DoubleArray, r: Double, w: Double,
    ) {
        for (a in 0 until 4) {
            jtr[a] += w * j[a] * r
            for (b in 0 until 4) jtj[a][b] += w * j[a] * j[b]
        }
    }

    private fun sampleSpread(samples: List<EnuSample>): Double {
        val cx = samples.map { it.east }.average()
        val cy = samples.map { it.north }.average()
        return sqrt(samples.sumOf { (it.east - cx) * (it.east - cx) + (it.north - cy) * (it.north - cy) } / samples.size)
    }

    private fun Array<DoubleArray>.isFinitePosDef(): Boolean {
        val a = this[0][0]; val b = this[0][1]; val c = this[1][1]
        if (!a.isFinite() || !b.isFinite() || !c.isFinite()) return false
        return a > 0 && (a * c - b * b) > 0
    }

    /**
     * Eigen-decompose the 2×2 covariance into a [ELLIPSE_CONFIDENCE] confidence ellipse
     * (semi-axes `ELLIPSE_K·sqrt(λ)`), orientation as a compass axis in [0, 180).
     * Negative eigenvalues from rounding are clamped to 0; a non-finite covariance yields an
     * infinite ellipse rather than NaN.
     */
    fun ellipseFrom(cov: Array<DoubleArray>): ErrorEllipse {
        val a = cov[0][0]; val b = 0.5 * (cov[0][1] + cov[1][0]); val c = cov[1][1]
        if (!a.isFinite() || !b.isFinite() || !c.isFinite()) {
            return ErrorEllipse(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0.0)
        }
        val (l1, l2, theta) = LinAlg.symEig2(a, b, c)
        // theta is measured from +east toward +north; compass bearing of that axis = 90° − theta.
        val bearing = ((90.0 - theta * 180.0 / Math.PI) % 180.0 + 180.0) % 180.0
        return ErrorEllipse(
            semiMajorM = ELLIPSE_K * sqrt(l1.coerceAtLeast(0.0)),
            semiMinorM = ELLIPSE_K * sqrt(l2.coerceAtLeast(0.0)),
            orientationDeg = if (bearing >= 180.0) 0.0 else bearing,
        )
    }
}
