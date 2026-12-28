package com.rfwatch.core.map

import java.util.Random
import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves the grid-bucketed [MapCluster.clusterAtTier] gives the same answer as a brute-force
 * reference of the documented algorithm (full O(N²) neighbour scans), and that it scales.
 */
class MapClusterScaleTest {

    private fun item(id: String, lat: Double, lon: Double, rssi: Int): MapItem =
        MapAgg.merge(null, Layer.BLE, id, "Dev $id", "other", null, "", rssi, lat, lon, 100.0, group = "Phones & tablets")

    /** Straightforward reference: same passes, every candidate scanned linearly in index order. */
    private fun reference(items: List<MapItem>, zoomTier: Int, density: Double): MapCluster.TierResult {
        val rLat = MapCluster.radiusDegLatForTier(zoomTier, density)
        if (rLat <= 0.0) return MapCluster.TierResult(items, emptyList())
        val sorted = items.sortedWith(compareByDescending<MapItem> { it.bestRssi }.thenByDescending { it.n }.thenBy { it.id })
        val n = sorted.size
        val lats = DoubleArray(n) { sorted[it].drawLat }
        val lons = DoubleArray(n) { sorted[it].drawLon }
        val used = BooleanArray(n)
        val singles = ArrayList<MapItem>()
        val raw = ArrayList<MapCluster.PointCluster>()
        for (i in 0 until n) {
            if (used[i]) continue
            used[i] = true
            val sc = cos(Math.toRadians(lats[i])).coerceAtLeast(0.2)
            val mem = ArrayList<MapItem>(); mem.add(sorted[i])
            var sLat = lats[i]; var sLon = lons[i]
            for (j in 0 until n) {
                if (used[j]) continue
                val dLat = lats[j] - lats[i]; val dLon = (lons[j] - lons[i]) * sc
                if (dLat * dLat + dLon * dLon <= rLat * rLat) { used[j] = true; mem.add(sorted[j]); sLat += lats[j]; sLon += lons[j] }
            }
            if (mem.size == 1) singles += sorted[i] else raw += MapCluster.PointCluster(sLat / mem.size, sLon / mem.size, mem)
        }
        if (raw.isEmpty()) return MapCluster.TierResult(singles, emptyList())
        val ordered = raw.sortedWith(compareByDescending<MapCluster.PointCluster> { it.members.size }
            .thenByDescending { it.members.first().bestRssi }.thenBy { it.members.first().id })
        val sepSq = (rLat * 0.96) * (rLat * 0.96)
        val merged = ArrayList<MapCluster.PointCluster>()
        val absorbed = BooleanArray(ordered.size)
        for (i in ordered.indices) {
            if (absorbed[i]) continue
            absorbed[i] = true
            var curLat = ordered[i].lat; var curLon = ordered[i].lon
            var mem: MutableList<MapItem>? = null
            var total = ordered[i].members.size
            var sumLat = curLat * total; var sumLon = curLon * total
            var changed = true
            while (changed) {
                changed = false
                val cc = cos(Math.toRadians(curLat)).coerceAtLeast(0.2)
                for (j in i + 1 until ordered.size) {
                    if (absorbed[j]) continue
                    val o = ordered[j]
                    val dLat = o.lat - curLat; val dLon = (o.lon - curLon) * cc
                    if (dLat * dLat + dLon * dLon < sepSq) {
                        absorbed[j] = true
                        if (mem == null) mem = ArrayList(ordered[i].members)
                        mem.addAll(o.members)
                        sumLat += o.lat * o.members.size; sumLon += o.lon * o.members.size; total += o.members.size
                        curLat = sumLat / total; curLon = sumLon / total
                        changed = true
                    }
                }
            }
            merged += if (mem == null) ordered[i] else MapCluster.PointCluster(curLat, curLon, mem)
        }
        val absSq = (rLat * 0.70) * (rLat * 0.70)
        val kept = ArrayList<MapItem>()
        val fm = Array(merged.size) { merged[it].members.toMutableList() }
        val fLat = DoubleArray(merged.size) { merged[it].lat * merged[it].members.size }
        val fLon = DoubleArray(merged.size) { merged[it].lon * merged[it].members.size }
        for (s in singles) {
            val sc = cos(Math.toRadians(s.drawLat)).coerceAtLeast(0.2)
            var hit = -1; var best = absSq
            for (ci in merged.indices) {
                val dLat = s.drawLat - merged[ci].lat; val dLon = (s.drawLon - merged[ci].lon) * sc
                val d2 = dLat * dLat + dLon * dLon
                if (d2 < best) { best = d2; hit = ci }
            }
            if (hit >= 0) { fm[hit].add(s); fLat[hit] += s.drawLat; fLon[hit] += s.drawLon } else kept += s
        }
        return MapCluster.TierResult(kept, merged.indices.map { MapCluster.PointCluster(fLat[it] / fm[it].size, fLon[it] / fm[it].size, fm[it]) })
    }

    private fun assertSame(expected: MapCluster.TierResult, actual: MapCluster.TierResult, ctx: String) {
        assertEquals("$ctx singles", expected.singles.map { it.id }, actual.singles.map { it.id })
        assertEquals("$ctx cluster count", expected.clusters.size, actual.clusters.size)
        for (k in expected.clusters.indices) {
            val e = expected.clusters[k]; val a = actual.clusters[k]
            assertEquals("$ctx cluster $k members", e.members.map { it.id }.toSet(), a.members.map { it.id }.toSet())
            assertEquals("$ctx cluster $k lat", e.lat, a.lat, 1e-9)
            assertEquals("$ctx cluster $k lon", e.lon, a.lon, 1e-9)
        }
    }

    private fun randomItems(rng: Random, count: Int, lat0: Double, lon0: Double, spanDeg: Double): List<MapItem> =
        (0 until count).map { i ->
            // Clumpy data: half around a few hot spots, half uniform, like a real walk.
            val (la, lo) = if (i % 2 == 0) {
                val hs = rng.nextInt(5)
                (lat0 + hs * spanDeg / 6 + rng.nextGaussian() * spanDeg / 60) to (lon0 + hs * spanDeg / 7 + rng.nextGaussian() * spanDeg / 60)
            } else (lat0 + rng.nextDouble() * spanDeg) to (lon0 + rng.nextDouble() * spanDeg)
            item("D$i", la, lo, -40 - rng.nextInt(60))
        }

    @Test
    fun gridImplementationMatchesBruteForceReference() {
        val rng = Random(99)
        for (trial in 0 until 12) {
            val tier = 12 + rng.nextInt(8)
            val density = listOf(1.0, 2.0, 3.0)[trial % 3]
            val span = MapCluster.radiusDegLatForTier(tier, density) * (5 + rng.nextInt(30))
            val items = randomItems(rng, 300 + rng.nextInt(500), -27.5 + rng.nextGaussian(), 153.0, span)
            assertSame(reference(items, tier, density), MapCluster.clusterAtTier(items, tier, density), "trial $trial tier $tier")
        }
    }

    @Test
    fun highLatitudeNeighboursAreFoundWhenFirstItemIsEquatorial() {
        // Regression: lon cells were sized with cos(lat of the strongest item). A seed at 70°N
        // reaches 1/cos(70°) ≈ 2.9 cells east-west, but only ±1 cell was searched, so two devices
        // ~55 m apart in Tromsø never clustered when the strongest capture was in Singapore.
        val rLat = MapCluster.radiusDegLatForTier(16)
        val items = listOf(
            item("EQ", 1.3, 103.8, -30),
            item("A", 69.65, 18.95, -50),
            item("B", 69.65, 18.95 + 2.0 * rLat, -55),
        )
        val r = MapCluster.clusterAtTier(items, 16)
        assertEquals(listOf("EQ"), r.singles.map { it.id })
        assertEquals(1, r.clusters.size)
        assertEquals(setOf("A", "B"), r.clusters[0].members.map { it.id }.toSet())
        assertSame(reference(items, 16, 1.0), r, "high-lat")
    }

    @Test
    fun wideLatitudeSpreadMatchesReference() {
        val rng = Random(5)
        val rLat = MapCluster.radiusDegLatForTier(14)
        val items = (0 until 400).map { i ->
            val lat = if (i == 0) 0.0 else 55.0 + rng.nextDouble() * 20.0
            item("W$i", lat, 10.0 + rng.nextDouble() * 60 * rLat, if (i == 0) -20 else -40 - rng.nextInt(50))
        }.let { base -> base + (0 until 400).map { i -> item("V$i", 60.0 + rng.nextDouble() * 30 * rLat, 10.0 + rng.nextDouble() * 60 * rLat, -45 - rng.nextInt(40)) } }
        assertSame(reference(items, 14, 1.0), MapCluster.clusterAtTier(items, 14), "wide-lat")
    }

    @Test
    fun hundredThousandCapturesClusterQuickly() {
        val rng = Random(1)
        val items = randomItems(rng, 100_000, -27.6, 152.9, 0.25)
        items.forEach { it.drawLat } // resolve lazy positions outside the timed section
        for (tier in listOf(12, 16, 18)) {
            val t0 = System.nanoTime()
            val r = MapCluster.clusterAtTier(items, tier)
            val ms = (System.nanoTime() - t0) / 1e6
            assertEquals(items.size, r.singles.size + r.clusters.sumOf { it.members.size })
            // Generous bound for a shared CI box. On a desktop JVM this is ~0.35 s vs ~1.4–1.9 s for the
            // former O(C²)/O(S·C) passes at tiers 16/18 (≈5–10× that on a phone, on the UI path).
            assertTrue("tier $tier took $ms ms", ms < 15_000)
        }
    }
}
