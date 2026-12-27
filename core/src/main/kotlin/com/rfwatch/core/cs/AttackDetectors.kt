package com.rfwatch.core.cs

import com.rfwatch.core.geo.haversineM
import com.rfwatch.core.id.VendorDb

/** A burst of fake pairing pop-up adverts (Flipper / ESP32 "BLE spam"). */
data class BleSpamDetection(
    val distinctAddresses: Int,
    val adverts: Int,
    val windowMs: Long,
    val byType: Map<String, Int>,
    val strongestRssi: Int,
    val sampleAddresses: List<String>,
) {
    fun describe(): String =
        "$distinctAddresses different Bluetooth addresses sent $adverts pairing pop-up adverts in ${windowMs / 1000} s " +
            "(${byType.entries.sortedByDescending { it.value }.joinToString { "${it.key} ×${it.value}" }}), strongest $strongestRssi dBm. " +
            "Real accessories use one address each; dozens of rotating addresses advertising pop-ups is the signature of a BLE-spam tool. " +
            "Sample addresses: ${sampleAddresses.joinToString()}."
}

/**
 * Detects BLE pop-up spam: many *distinct* addresses advertising pairing-request payloads
 * (Apple proximity pairing / nearby action, Google Fast Pair, Samsung EasySetup, Microsoft
 * Swift Pair) within a short window. Genuine devices advertise these from one address at a time;
 * spam tools rotate the address on every packet to trigger pop-ups on every phone nearby.
 */
class BleSpamDetector(
    private val windowMs: Long = 10_000L,
    private val minDistinctAddresses: Int = 12,
    private val cooldownMs: Long = 5 * 60_000L,
    private val maxRssiSpreadDb: Int = 12,
) {
    private data class Hit(val address: String, val type: String, val rssi: Int?, val ts: Long)

    private val hits = ArrayDeque<Hit>()
    private var lastAlertMs = Long.MIN_VALUE / 2

    /** Feed every pop-up-type advert; returns a detection when the burst threshold is crossed. */
    @Synchronized
    fun onPopupAdvert(address: String, type: String, rssi: Int? = null, ts: Long): BleSpamDetection? {
        hits.addLast(Hit(address, type, rssi, ts))
        while (hits.isNotEmpty() && ts - hits.first().ts > windowMs) hits.removeFirst()
        if (ts - lastAlertMs < cooldownMs) return null
        val byAddr = LinkedHashMap<String, Hit>()
        for (h in hits) byAddr[h.address] = h
        if (byAddr.size < minDistinctAddresses) return null

        val withRssi = byAddr.values.filter { it.rssi != null }
        val cluster: List<Hit> = if (withRssi.isEmpty()) {
            byAddr.values.toList()
        } else {
            val sorted = withRssi.sortedBy { it.rssi!! }
            var bestLo = 0; var bestHi = -1; var lo = 0
            for (hi in sorted.indices) {
                while (sorted[hi].rssi!! - sorted[lo].rssi!! > maxRssiSpreadDb) lo++
                if (hi - lo > bestHi - bestLo) { bestLo = lo; bestHi = hi }
            }
            if (bestHi >= bestLo) sorted.subList(bestLo, bestHi + 1) else emptyList()
        }
        if (cluster.size < minDistinctAddresses) return null

        val clusterAddrs = cluster.map { it.address }.toSet()
        val clusterHits = hits.filter { it.address in clusterAddrs }
        val detection = BleSpamDetection(
            distinctAddresses = cluster.size,
            adverts = clusterHits.size,
            windowMs = ts - hits.first().ts,
            byType = clusterHits.groupingBy { it.type }.eachCount(),
            strongestRssi = cluster.mapNotNull { it.rssi }.maxOrNull() ?: 0,
            sampleAddresses = clusterAddrs.take(5),
        )
        lastAlertMs = ts
        hits.clear()
        return detection
    }

    companion object {
        /** Classify an advert as a pairing pop-up type, or null. Inputs are already-parsed AD fields. */
        fun popupType(adv: BleAdvertisement): String? {
            adv.manufacturerData[0x004C]?.let { d ->
                var found: String? = null
                TrackerParser.walkAppleContinuity(d) { type, _, _, _ ->
                    if (found == null) {
                        if (type == 0x07) found = "Apple proximity pairing"
                        else if (type == 0x0F) found = "Apple nearby action"
                    }
                }
                if (found != null) return found
            }
            adv.serviceData16[0xFE2C]?.let { d ->
                if (d.size == 3) return "Google Fast Pair"
            }
            adv.manufacturerData[0x0075]?.let { d -> if (d.size >= 2 && (d[0].toInt() and 0xFF) == 0x42 && (d[1].toInt() and 0xFF) == 0x09) return "Samsung EasySetup" }
            adv.manufacturerData[0x0006]?.let { d -> if ((d.firstOrNull()?.toInt()?.and(0xFF)) == 0x03) return "Microsoft Swift Pair" }
            return null
        }
    }
}

/** One access point seen for an SSID. */
data class ApRecord(
    val bssid: String,
    val security: String,
    val vendor: String?,
    val randomised: Boolean,
    val firstSeenMs: Long,
    val lat: Double? = null,
    val lon: Double? = null,
)

data class EvilTwinDetection(val ssid: String, val suspect: ApRecord, val known: List<ApRecord>, val reasons: List<String>) {
    fun describe(): String =
        "\"$ssid\" is now also broadcast by ${suspect.bssid} (${suspect.security}, ${suspect.vendor ?: "unknown maker"}" +
            (if (suspect.randomised) ", randomised address" else "") + "). " +
            "Previously seen only from: " + known.joinToString { "${it.bssid} (${it.security}, ${it.vendor ?: "unknown maker"})" } + ". " +
            "Why flagged: ${reasons.joinToString("; ")}. Don't join it; if it's your own network, check your router."
}

/**
 * Learns which access points normally broadcast each SSID and flags an *evil twin*: a new BSSID
 * for a known SSID that is weaker-secured (e.g. WPA2 → open), or from a different manufacturer /
 * a randomised address when the known ones are a single real vendor. Mesh systems add BSSIDs from
 * the same vendor with the same security, which is not flagged. Hidden and generic/public SSIDs
 * are ignored.
 */
class EvilTwinDetector(
    private val minKnownAgeMs: Long = 10 * 60_000L,
    private val maxScopeMeters: Double = 500.0,
    private val maxSsids: Int = 10_000,
    private val maxApsPerSsid: Int = 256,
) {
    /**
     * A capped map for things heard on air, where a beacon flooder (or a long drive) supplies new ones without end.
     * Entries [keep] was called for are proven; the rest were only ever heard for a moment. When full, the unproven
     * go first while they fill over a quarter, else the proven one heard longest ago makes room for something new.
     */
    private class HeardMap<V>(private val max: Int) {
        private val unproven = LinkedHashMap<String, V>(16, 0.75f, true)
        private val proven = LinkedHashMap<String, V>(16, 0.75f, true)

        val size get() = unproven.size + proven.size
        val keys get() = proven.keys.asSequence() + unproven.keys.asSequence()
        val values get() = proven.values.asSequence() + unproven.values.asSequence()

        /** Also marks [key] as just heard. */
        operator fun get(key: String): V? = proven[key] ?: unproven[key]

        /** Adds a [key] that is not in the map yet. */
        fun add(key: String, value: V, isProven: Boolean) {
            (if (isProven) proven else unproven)[key] = value
            while (size > max) {
                val from = if (proven.isEmpty() || unproven.size > max / 4) unproven else proven
                from.remove(from.keys.first())
            }
        }

        fun keep(key: String) { unproven.remove(key)?.let { proven[key] = it } }
    }

    private val bySsid = HeardMap<HeardMap<ApRecord>>(maxSsids)
    private val alerted = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>) = size > maxSsids
    }

    /** Access points currently remembered, over all SSIDs. */
    @Synchronized
    internal fun trackedAps(): Int = bySsid.values.sumOf { it.size }

    /** Seed from stored history (BSSID, SSID, security) without alerting. */
    @Synchronized
    fun learn(ssid: String, bssid: String, security: String, ts: Long, lat: Double? = null, lon: Double? = null) {
        if (ssid.isBlank() || isIgnoredSsid(ssid)) return
        val aps = bySsid[ssid] ?: HeardMap<ApRecord>(maxApsPerSsid).also { bySsid.add(ssid, it, isProven = true) }
        bySsid.keep(ssid)
        val key = bssid.lowercase()
        if (aps[key] == null) aps.add(key, record(bssid, security, ts, lat, lon), isProven = true)
    }

    @Synchronized
    fun observe(
        ssid: String?,
        bssid: String,
        security: String,
        ts: Long,
        lat: Double? = null,
        lon: Double? = null,
    ): EvilTwinDetection? {
        if (ssid.isNullOrBlank() || isIgnoredSsid(ssid)) return null
        val aps = bySsid[ssid] ?: HeardMap<ApRecord>(maxApsPerSsid).also { bySsid.add(ssid, it, isProven = false) }
        val key = bssid.lowercase()
        aps[key]?.let {
            if (ts - it.firstSeenMs >= minKnownAgeMs) { aps.keep(key); bySsid.keep(ssid) }
            return null
        }
        val established = aps.values.filter { ap ->
            ts - ap.firstSeenMs >= minKnownAgeMs && inScope(ap, lat, lon)
        }.toList()
        val rec = record(bssid, security, ts, lat, lon)
        aps.add(key, rec, isProven = false)
        if (established.isEmpty() || alerted[ssid + key] != null) return null
        val reasons = ArrayList<String>()
        val knownSecure = established.all { rank(it.security) >= 2 }
        val estMinRank = established.minOf { rank(it.security) }
        val recRank = rank(rec.security)
        val recLower = rec.security.lowercase()
        val isTransition = (recRank in 3..4 && estMinRank in 3..4) || "owe" in recLower || "enhanced" in recLower
        val secDrop = knownSecure && recRank >= 0 && recRank < estMinRank
        if (secDrop && !isTransition) {
            reasons += "security dropped from ${established.joinToString("/") { it.security }} to ${rec.security}"
        } else if (secDrop && isTransition) {
            reasons += "security changed from ${established.joinToString("/") { it.security }} to ${rec.security} (transition mode)"
        }
        val knownVendors = established.mapNotNull { it.vendor }.toSet()
        val allKnownReal = established.none { it.randomised }
        // Routers derive extra BSSIDs (5 GHz radio, guest / mesh backhaul) from their own address by setting the
        // locally-administered bit and bumping the last bytes, so those look "randomised" but are the same box.
        val derived = aps.keys.any { it != key && derivedFrom(key, it) }
        val hasRandomised = allKnownReal && rec.randomised && !derived
        if (hasRandomised) reasons += "known access points use real manufacturer addresses, this one uses a randomised address"
        val hasDifferentVendor = knownVendors.isNotEmpty() && rec.vendor != null && rec.vendor !in knownVendors
        if (hasDifferentVendor) {
            reasons += "different manufacturer (${rec.vendor} vs ${knownVendors.joinToString()})"
        }
        // A different vendor or transition-mode change alone is common (extenders, WPA3/OWE transitions);
        // require a clear security drop, a non-derived randomised address, or a transition change plus vendor mismatch.
        val hasSecurityDrop = reasons.any { it.startsWith("security dropped") }
        val hasTransitionDrop = reasons.any { it.startsWith("security changed") }
        val strong = hasSecurityDrop || hasRandomised || (hasTransitionDrop && hasDifferentVendor)
        if (!strong) return null
        alerted[ssid + key] = Unit
        return EvilTwinDetection(ssid, rec, established, reasons)
    }

    private fun inScope(ap: ApRecord, lat: Double?, lon: Double?): Boolean {
        if (lat == null || lon == null || ap.lat == null || ap.lon == null) return true
        return haversineM(lat, lon, ap.lat, ap.lon) <= maxScopeMeters
    }

    companion object {
        private val GENERIC_SSID_RE = Regex(
            "^(guest(\\s*(wi-?fi|net(work)?))?|eduroam|free\\s*wi-?fi|telstra\\s*air|optus(\\s*(wi-?fi|air))?|xfinitywifi|androidap.*|hp-print-.*|direct-.*)$|\\biphone\\b",
            RegexOption.IGNORE_CASE,
        )

        private fun isIgnoredSsid(ssid: String): Boolean = GENERIC_SSID_RE.containsMatchIn(ssid.trim())

        /**
         * True when [bssid] looks like an address the same router derived from [known]: multicast bit equal,
         * octets 2–3 identical and octets 4–6 within 0x100 (256) (first octet may differ, e.g. d4 → d6 locally-administered).
         * A random address matches a given known one by chance about once in 10^9.
         */
        fun derivedFrom(bssid: String, known: String): Boolean {
            val a = octets(bssid) ?: return false
            val b = octets(known) ?: return false
            if (((a[0] xor b[0]) and 0x01) != 0) return false
            if (a[1] != b[1] || a[2] != b[2]) return false
            val ta = (a[3] shl 16) or (a[4] shl 8) or a[5]
            val tb = (b[3] shl 16) or (b[4] shl 8) or b[5]
            return kotlin.math.abs(ta - tb) <= 0x100
        }

        private fun octets(mac: String): IntArray? {
            val parts = mac.split(':', '-')
            if (parts.size != 6) return null
            return IntArray(6) { parts[it].toIntOrNull(16) ?: return null }
        }
    }

    private fun record(bssid: String, security: String, ts: Long, lat: Double?, lon: Double?): ApRecord {
        val first = bssid.substringBefore(':').toIntOrNull(16)
        return ApRecord(bssid, security, VendorDb.ouiVendor(bssid), first?.let(VendorDb::isLocallyAdministered) ?: false, ts, lat, lon)
    }

    /** Rough security strength: unknown -1, open 0, OWE/WEP 1, WPA 2, WPA2 3, WPA2/WPA3 4, WPA3/Enterprise 5. */
    private fun rank(label: String): Int {
        val l = label.trim().lowercase()
        return when {
            l.isEmpty() || l == "unknown" -> -1
            "enterprise" in l || l == "wpa3" -> 5
            "wpa2/wpa3" in l -> 4
            "wpa2" in l -> 3
            l == "wpa" -> 2
            "wep" in l || "owe" in l || "enhanced" in l -> 1
            "open" in l -> 0
            else -> -1
        }
    }
}
