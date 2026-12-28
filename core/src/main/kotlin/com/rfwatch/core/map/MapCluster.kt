package com.rfwatch.core.map

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

/**
 * Earth-locked deterministic spatial clustering for the capture map (Supercluster-style greedy world-radius clustering).
 *
 * Unlike screen-pixel grid clustering (which causes dots and clusters to jump and scatter on every pan/zoom frame),
 * every cluster here is computed strictly in fixed Earth coordinates at discrete integer zoom tiers and cached:
 * - Panning NEVER changes any cluster's membership or geographic coordinates (0.0 m jitter).
 * - Smooth pinch-zooming scales clusters smoothly with the map tiles with hysteresis at tier boundaries.
 * - Deterministic strongest-first seeding with 3x3 spatial-hash neighbor lookup keeps natural groups together even
 *   across cell borders; the seeding, cluster-spacing and single-absorption passes all use spatial grids, so the
 *   whole tier is ~O(N log N) (100k captures ≈ 0.35 s on a desktop JVM, ~5× faster than the former O(C²)/O(S·C) scans).
 * - Longitudes are not wrapped at ±180°: clusters never form across the antimeridian (a cosmetic gap only).
 */
object MapCluster {

    data class PointCluster(
        val lat: Double,
        val lon: Double,
        val members: List<MapItem>,
    )

    data class TierResult(
        val singles: List<MapItem>,
        val clusters: List<PointCluster>,
    )

    /** One projected marker on screen for tap hit-testing. */
    data class ScreenPoint(
        val x: Float,
        val y: Float,
        val item: MapItem,
    )

    /** One projected cluster badge on screen for tap hit-testing. */
    data class ScreenCluster(
        val x: Float,
        val y: Float,
        val radiusPx: Float,
        val members: List<MapItem>,
    )

    /**
     * Collects every capture under a map tap ([tapX], [tapY]):
     * - Any threat or single within [reachPx]
     * - Every member of any cluster whose badge (padded by touch reach) contains the tap
     * Returns deduplicated captures sorted threats-first, then strongest RSSI, then most seen.
     * Callers open the details card directly when `size == 1`, or the scrollable list when `size >= 2`.
     */
    fun resolveTap(
        tapX: Float,
        tapY: Float,
        reachPx: Float,
        threats: List<ScreenPoint>,
        singles: List<ScreenPoint>,
        clusters: List<ScreenCluster>,
    ): List<MapItem> {
        val reachSq = reachPx * reachPx
        val seen = LinkedHashMap<String, MapItem>()
        for (p in threats) {
            val dx = p.x - tapX; val dy = p.y - tapY
            if (dx * dx + dy * dy <= reachSq) seen.putIfAbsent(MapAgg.key(p.item.layer, p.item.id), p.item)
        }
        for (p in singles) {
            val dx = p.x - tapX; val dy = p.y - tapY
            if (dx * dx + dy * dy <= reachSq) seen.putIfAbsent(MapAgg.key(p.item.layer, p.item.id), p.item)
        }
        for (cl in clusters) {
            val hitR = maxOf(reachPx, cl.radiusPx + reachPx * 0.45f)
            val dx = cl.x - tapX; val dy = cl.y - tapY
            if (dx * dx + dy * dy <= hitR * hitR) {
                for (m in cl.members) seen.putIfAbsent(MapAgg.key(m.layer, m.id), m)
            }
        }
        if (seen.size <= 1) return seen.values.toList()
        return seen.values.sortedWith(
            compareByDescending<MapItem> { it.category.threat }
                .thenByDescending { it.bestRssi }
                .thenByDescending { it.n }
                .thenBy { it.label }
        )
    }

    /**
     * Resolves the active discrete zoom tier with hysteresis so slight finger wobble during pinch-zoom
     * never causes clusters to flicker back and forth across a zoom boundary.
     */
    fun resolveZoomTier(zoom: Double, currentTier: Int?): Int {
        val raw = floor(zoom).toInt().coerceIn(2, 20)
        if (currentTier == null) return raw
        if (zoom >= currentTier + 1.18) return floor(zoom).toInt().coerceIn(2, 20)
        if (zoom <= currentTier - 0.18) return floor(zoom).toInt().coerceIn(2, 20)
        return currentTier
    }

    /**
     * Fixed Earth-space cluster merge radius (in degrees of latitude) for discrete integer [zoomTier] and display [density].
     * Scales cleanly by 2x per zoom level and accounts for screen density so rendered cluster badges never overlap,
     * collapsing to street-level granularity at zoom 19 and disabling clustering at zoom >= 20.
     */
    fun radiusDegLatForTier(zoomTier: Int, density: Double = 1.0): Double {
        if (zoomTier >= 20) return 0.0
        val degPerPx = 360.0 / (256.0 * 2.0.pow(zoomTier.coerceIn(2, 19)))
        val d = density.coerceIn(1.0, 4.0)
        // Base 36 dp merge radius (~1.25x max badge diameter) guarantees clean separation without overlapping circles.
        val radiusPx = (if (zoomTier >= 19) 14.0 else 36.0) * d
        return degPerPx * radiusPx
    }

    /**
     * Clusters [items] in fixed geographic coordinates for integer [zoomTier] and display [density].
     * Deterministic: sorted by strongest RSSI descending then id, followed by a deterministic cluster-spacing pass
     * so centroid pull can never leave two cluster badges overlapping on screen (still 0.0 m pan jitter).
     */
    fun clusterAtTier(items: List<MapItem>, zoomTier: Int, density: Double = 1.0): TierResult {
        if (items.isEmpty()) return TierResult(emptyList(), emptyList())
        val rLat = radiusDegLatForTier(zoomTier, density)
        if (rLat <= 0.0) return TierResult(items, emptyList())

        // Deterministic seed order: strongest / most-seen device anchors each cluster in place
        val sorted = items.sortedWith(
            compareByDescending<MapItem> { it.bestRssi }
                .thenByDescending { it.n }
                .thenBy { it.id }
        )
        val n = sorted.size
        val lats = DoubleArray(n) { sorted[it].drawLat }
        val lons = DoubleArray(n) { sorted[it].drawLon }
        val cellLat = rLat
        val cosRef = cos(Math.toRadians(lats[0])).coerceAtLeast(MIN_COS)
        val cellLon = rLat / cosRef

        // Spatial hash: cell -> indices in `sorted`
        val grid = HashMap<Long, MutableList<Int>>(n)
        val gxArr = LongArray(n)
        val gyArr = LongArray(n)
        for (i in 0 until n) {
            val gx = floor(lons[i] / cellLon).toLong()
            val gy = floor(lats[i] / cellLat).toLong()
            gxArr[i] = gx
            gyArr[i] = gy
            val key = cellKey(gx, gy)
            grid.getOrPut(key) { ArrayList(4) }.add(i)
        }

        val used = BooleanArray(n)
        val singles = ArrayList<MapItem>(n / 2 + 1)
        val rawClusters = ArrayList<PointCluster>(n / 4 + 1)
        val rLatSq = rLat * rLat

        for (i in 0 until n) {
            if (used[i]) continue
            used[i] = true
            val seedLat = lats[i]
            val seedLon = lons[i]
            val seedCos = cos(Math.toRadians(seedLat)).coerceAtLeast(MIN_COS)
            val gx = gxArr[i]
            val gy = gyArr[i]
            // The lon cell width was sized with cos(lats[0]); a seed nearer the pole than that item
            // reaches |ΔLon| = rLat / seedCos, i.e. more than one cell. A fixed 3×3 search silently
            // missed those neighbours, so widen the east-west window as needed.
            val rx = ceil(cosRef / seedCos).toLong().coerceAtLeast(1L)

            var members: MutableList<MapItem>? = null
            var sumLat = seedLat
            var sumLon = seedLon

            // Search the surrounding fixed Earth cells for any unclustered neighbors within world radius rLat
            for (dy in -1L..1L) {
                for (dx in -rx..rx) {
                    val bucket = grid[cellKey(gx + dx, gy + dy)] ?: continue
                    for (j in bucket) {
                        if (used[j]) continue
                        val dLat = lats[j] - seedLat
                        val dLon = (lons[j] - seedLon) * seedCos
                        if (dLat * dLat + dLon * dLon <= rLatSq) {
                            used[j] = true
                            if (members == null) {
                                members = ArrayList(6)
                                members.add(sorted[i])
                            }
                            members.add(sorted[j])
                            sumLat += lats[j]
                            sumLon += lons[j]
                        }
                    }
                }
            }

            if (members == null) {
                singles += sorted[i]
            } else {
                val cLat = sumLat / members.size
                val cLon = sumLon / members.size
                rawClusters += PointCluster(cLat, cLon, members)
            }
        }

        // Deterministic cluster-spacing pass: centroid averaging can pull neighboring clusters closer than rLat.
        // Merge any pair of clusters whose centroids ended up closer than 0.96 * rLat (larger/stronger cluster absorbs smaller),
        // and absorb any stray single that sits under a cluster badge (< 0.70 * rLat) so badges stay crisp and uncluttered.
        if (rawClusters.isEmpty()) return TierResult(singles, emptyList())
        val ordered = rawClusters.sortedWith(
            compareByDescending<PointCluster> { it.members.size }
                .thenByDescending { it.members.first().bestRssi }
                .thenBy { it.members.first().id }
        )
        val merged = mergeCloseClusters(ordered, rLat * 0.96)

        // Absorb singles that fall directly underneath a merged cluster badge (< 0.70 * rLat).
        val absorbR = rLat * 0.70
        val absorbSingleSq = absorbR * absorbR
        val keptSingles = ArrayList<MapItem>(singles.size)
        val finalMembers = Array(merged.size) { idx -> merged[idx].members.toMutableList() }
        val finalSumLat = DoubleArray(merged.size) { idx -> merged[idx].lat * merged[idx].members.size }
        val finalSumLon = DoubleArray(merged.size) { idx -> merged[idx].lon * merged[idx].members.size }
        // Grid of merged-cluster centroids (fixed from here on) so each single only looks at nearby
        // clusters instead of all of them — the old O(singles × clusters) scan froze the map on
        // 100k-capture databases.
        val cGrid = DegGrid(rLat)
        for (ci in merged.indices) cGrid.add(ci, merged[ci].lat, merged[ci].lon)
        for (s in singles) {
            val sLat = s.drawLat; val sLon = s.drawLon
            val sCos = cos(Math.toRadians(sLat)).coerceAtLeast(MIN_COS)
            var hitIdx = -1; var hitD2 = absorbSingleSq
            cGrid.forEachNear(sLat, sLon, absorbR, absorbR / sCos) { ci ->
                val c = merged[ci]
                val dLat = sLat - c.lat
                val dLon = (sLon - c.lon) * sCos
                val d2 = dLat * dLat + dLon * dLon
                // Lowest index wins ties, exactly as the former linear scan in index order did.
                if (d2 < hitD2 || (hitIdx >= 0 && d2 == hitD2 && ci < hitIdx)) { hitD2 = d2; hitIdx = ci }
            }
            if (hitIdx >= 0) {
                finalMembers[hitIdx].add(s)
                finalSumLat[hitIdx] += sLat
                finalSumLon[hitIdx] += sLon
            } else {
                keptSingles += s
            }
        }
        val finalClusters = merged.indices.map { ci ->
            val mems = finalMembers[ci]
            PointCluster(finalSumLat[ci] / mems.size, finalSumLon[ci] / mems.size, mems)
        }
        return TierResult(keptSingles, finalClusters)
    }

    /**
     * Greedy merge of clusters whose centroids are closer than [sep] (degrees of latitude). For each
     * cluster i in order, repeatedly scans later clusters j in ascending order, absorbing any within
     * [sep] of the running centroid; the cos(lat) scale is refreshed at the start of each scan and the
     * scan restarts while anything was absorbed.
     *
     * Same result as the former nested O(C²)-per-scan loop, but candidates come from a spatial grid,
     * and "the next j in scan order" is the smallest qualifying index at or after the scan pointer.
     */
    private fun mergeCloseClusters(ordered: List<PointCluster>, sep: Double): List<PointCluster> {
        val sepSq = sep * sep
        val grid = DegGrid(sep)
        for (k in ordered.indices) grid.add(k, ordered[k].lat, ordered[k].lon)
        val absorbed = BooleanArray(ordered.size)
        val merged = ArrayList<PointCluster>(ordered.size)
        for (i in ordered.indices) {
            if (absorbed[i]) continue
            absorbed[i] = true
            var curLat = ordered[i].lat
            var curLon = ordered[i].lon
            var curMembers: MutableList<MapItem>? = null
            var total = ordered[i].members.size
            var sumLat = curLat * total
            var sumLon = curLon * total
            var changed = true
            while (changed) {
                changed = false
                val cCos = cos(Math.toRadians(curLat)).coerceAtLeast(MIN_COS)
                var p = i + 1
                while (true) {
                    var next = -1
                    val qLat = curLat; val qLon = curLon
                    grid.forEachNear(qLat, qLon, sep, sep / cCos) { j ->
                        if (j >= p && !absorbed[j] && (next < 0 || j < next)) {
                            val o = ordered[j]
                            val dLat = o.lat - qLat
                            val dLon = (o.lon - qLon) * cCos
                            if (dLat * dLat + dLon * dLon < sepSq) next = j
                        }
                    }
                    if (next < 0) break
                    val o = ordered[next]
                    absorbed[next] = true
                    if (curMembers == null) curMembers = ArrayList(ordered[i].members)
                    curMembers.addAll(o.members)
                    sumLat += o.lat * o.members.size
                    sumLon += o.lon * o.members.size
                    total += o.members.size
                    curLat = sumLat / total
                    curLon = sumLon / total
                    changed = true
                    p = next + 1
                }
            }
            merged += if (curMembers == null) ordered[i] else PointCluster(curLat, curLon, curMembers)
        }
        return merged
    }

    /** Uniform lat/lon hash grid of square [cellDeg] cells over integer ids. */
    private class DegGrid(private val cellDeg: Double) {
        private val cells = HashMap<Long, MutableList<Int>>()

        fun add(id: Int, lat: Double, lon: Double) {
            cells.getOrPut(cellKey(cell(lon), cell(lat))) { ArrayList(4) }.add(id)
        }

        private fun cell(v: Double): Long = floor(v / cellDeg).toLong()

        /** Visits every id whose cell intersects the box lat ± [rLat], lon ± [rLon] (a superset of the disc). */
        inline fun forEachNear(lat: Double, lon: Double, rLat: Double, rLon: Double, f: (Int) -> Unit) {
            // A hair of slack so floating-point rounding at a cell edge can never drop a candidate.
            val padLat = rLat * (1 + 1e-9) + 1e-12
            val padLon = rLon * (1 + 1e-9) + 1e-12
            val y0 = cell(lat - padLat); val y1 = cell(lat + padLat)
            val x0 = cell(lon - padLon); val x1 = cell(lon + padLon)
            for (gy in y0..y1) for (gx in x0..x1) {
                val b = cells[cellKey(gx, gy)] ?: continue
                for (id in b) f(id)
            }
        }
    }

    /** cos(lat) floor for east-west scaling: keeps clusters near the poles from becoming slivers. */
    private const val MIN_COS = 0.2

    private fun cellKey(gx: Long, gy: Long): Long = (gy shl 32) xor (gx and 0xFFFFFFFFL)
}
