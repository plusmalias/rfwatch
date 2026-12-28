package com.rfwatch.core.math

import kotlin.math.abs

/**
 * Minimal dense linear algebra for small systems (≤ 4×4 here): the normal equations of
 * the sweep least-squares fit and the Levenberg–Marquardt step of the localiser. Kept
 * dependency-free and square-matrix focused; not a general BLAS.
 *
 * Matrices are row-major `Array<DoubleArray>`.
 */
object LinAlg {

    /** C = A · B. */
    fun matMul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val n = a.size
        val m = b[0].size
        val k = b.size
        require(a[0].size == k) { "inner dimensions must match" }
        return Array(n) { i ->
            DoubleArray(m) { j ->
                var s = 0.0
                for (p in 0 until k) s += a[i][p] * b[p][j]
                s
            }
        }
    }

    /** y = A · x. */
    fun matVec(a: Array<DoubleArray>, x: DoubleArray): DoubleArray =
        DoubleArray(a.size) { i ->
            var s = 0.0
            for (j in x.indices) s += a[i][j] * x[j]
            s
        }

    /** Aᵀ. */
    fun transpose(a: Array<DoubleArray>): Array<DoubleArray> {
        val rows = a.size
        val cols = a[0].size
        return Array(cols) { j -> DoubleArray(rows) { i -> a[i][j] } }
    }

    /**
     * Relative pivot tolerance. A pivot smaller than `PIVOT_EPS × max|A|` is treated as zero, so the
     * singularity test is invariant to the units of A (the localiser's normal matrix mixes m⁻² and
     * dB² terms; an absolute 1e-12 cut-off both accepted numerically singular matrices of large
     * scale and rejected well-conditioned ones of tiny scale).
     */
    const val PIVOT_EPS = 1e-12

    private fun maxAbs(a: Array<DoubleArray>): Double {
        var m = 0.0
        for (row in a) for (v in row) { val av = abs(v); if (av > m) m = av }
        return m
    }

    private fun allFinite(a: Array<DoubleArray>): Boolean = a.all { row -> row.all { it.isFinite() } }

    private fun requireSquare(a: Array<DoubleArray>) {
        require(a.isNotEmpty() && a.all { it.size == a.size }) { "matrix must be square and non-empty" }
    }

    /**
     * Solve A·x = b for a square A via Gauss–Jordan elimination with partial pivoting.
     * Returns null if A is singular or numerically singular (relative pivot below [PIVOT_EPS]),
     * if any input is NaN/Inf, or if the result is not finite.
     */
    fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        requireSquare(a)
        val n = a.size
        require(b.size == n) { "rhs length must match" }
        if (!allFinite(a) || !b.all { it.isFinite() }) return null
        val scale = maxAbs(a)
        if (scale == 0.0) return null
        val tol = PIVOT_EPS * scale
        val m = Array(n) { i -> DoubleArray(n + 1).also { row ->
            for (j in 0 until n) row[j] = a[i][j]
            row[n] = b[i]
        } }
        for (col in 0 until n) {
            // Partial pivot.
            var pivot = col
            for (r in col + 1 until n) if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
            if (abs(m[pivot][col]) <= tol) return null
            val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            val pv = m[col][col]
            for (j in col..n) m[col][j] /= pv
            for (r in 0 until n) {
                if (r == col) continue
                val f = m[r][col]
                if (f == 0.0) continue
                for (j in col..n) m[r][j] -= f * m[col][j]
            }
        }
        val x = DoubleArray(n) { i -> m[i][n] }
        return if (x.all { it.isFinite() }) x else null
    }

    /**
     * Inverse of a square matrix via Gauss–Jordan with partial pivoting, or null if
     * singular / numerically singular (see [solve]) or non-finite. Used to turn the LM normal
     * matrix into a parameter covariance.
     */
    fun inverse(a: Array<DoubleArray>): Array<DoubleArray>? {
        requireSquare(a)
        val n = a.size
        if (!allFinite(a)) return null
        val scale = maxAbs(a)
        if (scale == 0.0) return null
        val tol = PIVOT_EPS * scale
        val m = Array(n) { i -> DoubleArray(2 * n).also { row ->
            for (j in 0 until n) row[j] = a[i][j]
            row[n + i] = 1.0
        } }
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
            if (abs(m[pivot][col]) <= tol) return null
            val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            val pv = m[col][col]
            for (j in 0 until 2 * n) m[col][j] /= pv
            for (r in 0 until n) {
                if (r == col) continue
                val f = m[r][col]
                if (f == 0.0) continue
                for (j in 0 until 2 * n) m[r][j] -= f * m[col][j]
            }
        }
        val inv = Array(n) { i -> DoubleArray(n) { j -> m[i][n + j] } }
        return if (allFinite(inv)) inv else null
    }

    /**
     * Eigen-decomposition of a symmetric 2×2 matrix [[a, b], [b, c]] in closed form.
     * Returns (λ1 ≥ λ2, angle of λ1's eigenvector in radians measured from the +x axis toward +y,
     * in (-π/2, π/2]). Uses the numerically stable `hypot((a−c)/2, b)` discriminant, which never goes
     * negative from cancellation the way `tr²/4 − det` does for nearly-equal eigenvalues.
     */
    fun symEig2(a: Double, b: Double, c: Double): Triple<Double, Double, Double> {
        val mean = (a + c) / 2.0
        val r = kotlin.math.hypot((a - c) / 2.0, b)
        val l1 = mean + r
        val l2 = mean - r
        // Principal-axis angle: θ = ½·atan2(2b, a − c). Exact for every sign combination, including
        // b = 0 (θ = 0 when a ≥ c, π/2 when c > a).
        var theta = 0.5 * kotlin.math.atan2(2.0 * b, a - c)
        if (theta <= -Math.PI / 2) theta += Math.PI
        return Triple(l1, l2, theta)
    }
}
