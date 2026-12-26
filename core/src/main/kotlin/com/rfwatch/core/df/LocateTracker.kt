package com.rfwatch.core.df

import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.MapAgg
import com.rfwatch.core.map.Place

/**
 * Signal chart data for one device at a time (the radar's "Signal chart", as in RFWatch): every spot it was heard from
 * with the strongest level there, its recent levels, and the same position estimate the map uses.
 */
class LocateTracker(private val maxDevices: Int = 1500, private val maxSpots: Int = 200) {
    data class Spot(val lat: Double, val lon: Double, val rssi: Int, val count: Int, val lastMs: Long, val accM: Double)
    data class View(val spots: List<Spot>, val hearings: Int, val recent: List<Int>, val place: Place?)

    private class Track { val spots = LinkedHashMap<Long, Spot>(); val recent = ArrayDeque<Int>(); var lastMs = 0L; var hearings = 0 }

    private val tracks = object : LinkedHashMap<String, Track>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Track>) = size > maxDevices
    }

    /** One hearing at the position the phone had when it was heard. The same advert is only counted once. */
    @Synchronized fun observe(id: String, rssi: Int, lat: Double, lon: Double, accM: Double, tMs: Long) {
        val norm = id.lowercase()
        val t = tracks.getOrPut(norm) { Track() }
        if (tMs <= t.lastMs) return
        t.lastMs = tMs
        t.recent.addLast(rssi)
        while (t.recent.size > RECENT) t.recent.removeFirst()
        if (accM > MAX_FIX_M) return
        t.hearings++
        val gy = Math.round(lat / CELL_DEG)
        val gx = Math.round(lon / CELL_DEG)
        val key = (gy shl 32) xor (gx and 0xFFFFFFFFL)   // one spot per ~5 m square, collision-free
        val old = t.spots.remove(key)
        t.spots[key] = if (old == null) Spot(lat, lon, rssi, 1, tMs, accM)
            else if (rssi > old.rssi) Spot(lat, lon, rssi, old.count + 1, tMs, accM) else old.copy(count = old.count + 1, lastMs = tMs)
        if (t.spots.size > maxSpots) t.spots.remove(t.spots.keys.first())
    }

    @Synchronized fun view(id: String, layer: Layer = Layer.BLE): View? {
        val t = tracks[id.lowercase()] ?: return null
        val spots = t.spots.values.toList()
        var m: com.rfwatch.core.map.MapItem? = null
        for (s in spots.sortedBy { it.lastMs })
            m = MapAgg.merge(m, layer, id, "", "other", null, "", s.rssi, s.lat, s.lon, s.lastMs / 1000.0, accM = s.accM)
        return View(spots, t.hearings, t.recent.toList(), m?.place)
    }

    companion object {
        const val MAX_FIX_M = 25.0
        private const val RECENT = 60
        private const val CELL_DEG = 0.00005
    }
}
