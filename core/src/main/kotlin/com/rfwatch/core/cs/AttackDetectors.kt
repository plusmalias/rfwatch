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
    /** "2.4 GHz", "5 GHz" or "6 GHz", when known. */
    val band: String? = null,
)

/** One access point of a Wi-Fi scan, for [EvilTwinDetector.observeScan]. */
data class ScannedAp(val ssid: String?, val bssid: String, val security: String, val band: String? = null)

/**
 * A saved access point, for [EvilTwinDetector.seed]. [marked]: the user called it mine or trusted. [alerts]: the texts
 * of its saved fake Wi-Fi alerts, newest first.
 */
data class StoredAp(
    val ssid: String, val bssid: String, val security: String, val firstSeenMs: Long,
    val lat: Double? = null, val lon: Double? = null, val band: String? = null,
    val marked: Boolean = false, val alerts: List<String> = emptyList(),
)

/** [newButOrdinary]: names of known networks that gained access points the way a mesh or extender does. */
data class TwinScanResult(val alerts: List<EvilTwinDetection>, val newButOrdinary: List<String>)

data class EvilTwinDetection(val ssid: String, val suspect: ApRecord, val known: List<ApRecord>, val reasons: List<String>) {
    /** Whether the network lost its password protection, the kind that matters most. */
    val securityDropped: Boolean get() = reasons.any { it.startsWith("security dropped") }

    fun describe(): String =
        "\"$ssid\" is now also broadcast by ${suspect.bssid} (${suspect.security}, ${suspect.vendor ?: "unknown maker"}" +
            (if (suspect.randomised) ", randomised address" else "") + "). " +
            "Previously seen only from: " + known.take(MAX_LISTED).joinToString { "${it.bssid} (${it.security}, ${it.vendor ?: "unknown maker"})" } +
            (if (known.size > MAX_LISTED) " and ${known.size - MAX_LISTED} more" else "") + ". " +
            "Why flagged: ${reasons.joinToString("; ")}. Don't join it until you know what it is. " +
            "A new router, mesh unit or extender, or a changed Wi-Fi setting, can cause this too."

    companion object {
        private const val MAX_LISTED = 5
        internal const val SAME_ADDRESS = "on the same address"
        private val BEFORE = Regex("security dropped from (.+?) to .+? $SAME_ADDRESS")

        /** From a saved alert about a real access point's own address: the security it had before. Null for any other alert. */
        fun securityBefore(message: String): String? = BEFORE.find(message)?.groupValues?.get(1)
    }
}

/**
 * Learns which access points normally broadcast each SSID and flags an *evil twin*: a new BSSID
 * for a known SSID that is weaker-secured (e.g. WPA2 → open), or from a different manufacturer /
 * a randomised address when the known ones are a single real vendor. Mesh systems add BSSIDs from
 * the same vendor with the same security, which is not flagged. Hidden and generic/public SSIDs
 * are ignored.
 *
 * The app feeds whole scans to [observeScan]. A network that lost its password is flagged at once; an odd address
 * alone has to stay around first, and is let through when it comes with sister radios as mesh units do. An address
 * that was flagged never counts as a known one, unless the user marks it as theirs.
 */
class EvilTwinDetector(
    private val minKnownAgeMs: Long = 10 * 60_000L,
    private val maxScopeMeters: Double = 500.0,
    private val maxSsids: Int = 10_000,
    private val maxApsPerSsid: Int = 256,
    private val oddStayMs: Long = 90_000L,
    private val oddScans: Int = 3,
) {
    private class Ap(val key: String, var record: ApRecord, var lastHeardMs: Long?) {
        /** Reported as a possible fake, now or in an earlier run. */
        var reported = false
        /** Not cleared yet, so not to be compared against. */
        var pending = false
        var scans = 1
    }
    private class Judged(val established: List<ApRecord>, val reasons: List<String>, val drop: Boolean, val odd: Boolean, val ordinary: Boolean)

    /**
     * A capped map for things heard on air, where a beacon flooder (or a long drive) supplies new ones without end.
     * Entries [keep] was called for are proven; the rest were only ever heard for a moment. When full, the unproven
     * go first while they fill over a quarter, else the proven one heard longest ago makes room for something new.
     */
    private class HeardMap<V>(private val max: Int) {
        private val unproven = LinkedHashMap<String, V>(16, 0.75f, true)
        private val proven = LinkedHashMap<String, V>(16, 0.75f, true)

        val size get() = unproven.size + proven.size
        val entries get() = proven.entries.asSequence() + unproven.entries.asSequence()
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

    private val bySsid = HeardMap<HeardMap<Ap>>(maxSsids)
    private val alerted = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>) = size > maxSsids
    }

    /** Addresses the user marked as mine or trusted. */
    private val marked = HashSet<String>()

    /** Not to be compared against. The user's own mark overrules the report. */
    private val Ap.flagged get() = reported && key !in marked

    /** Access points currently remembered, over all SSIDs. */
    @Synchronized
    internal fun trackedAps(): Int = bySsid.values.sumOf { it.size }

    /**
     * Loads the access points saved by earlier runs, the most recently heard last. Alert rows are deleted after a while
     * and access points are not, so a missing alert does not prove that an access point is genuine.
     */
    @Synchronized
    fun seed(rows: List<StoredAp>, nowMs: Long) {
        rows.forEach { if (it.marked) marked += it.bssid.lowercase() }
        val untrusted = rows.filter { !it.ssid.isBlank() }.groupBy { it.ssid }.values.flatMapTo(HashSet(), ::openLatecomers)
        for (row in rows) {
            val before = row.alerts.firstNotNullOfOrNull(EvilTwinDetection::securityBefore)
            val asCopy = row.alerts.any { EvilTwinDetection.securityBefore(it) == null }
            // The network's own address that lost its password: remember what it had, and that this was reported.
            val stillOpen = before != null && rank(row.security) < 2
            learn(
                row.ssid, row.bssid, if (stillOpen) before!! else row.security, minOf(row.firstSeenMs, nowMs), row.lat, row.lon, row.band,
                flagged = asCopy || row in untrusted,
            )
            if (stillOpen && row.ssid.isNotBlank()) alerted[row.ssid + row.bssid.lowercase()] = Unit
        }
    }

    /**
     * Rows of one name without a password that were first heard well after a secured one nearby: a fake whose alert is
     * gone looks like that. Where the first ones heard included an open one, the network really mixes both.
     */
    private fun openLatecomers(rows: List<StoredAp>): List<StoredAp> {
        val trusted = ArrayList<StoredAp>()
        val late = ArrayList<StoredAp>()
        for (row in rows.sortedBy { it.firstSeenMs }) {
            // Reported as a copy, or an open one the user marked: no yardstick for the others.
            val asCopy = row.alerts.any { EvilTwinDetection.securityBefore(it) == null }
            if (if (row.marked) isPasswordless(row.security) else asCopy) continue
            // One whose own password was dropped and reported counts with what it had.
            if (isPasswordless(row.security) && row.alerts.isEmpty()) {
                val here = trusted.filter {
                    row.firstSeenMs - it.firstSeenMs >= minKnownAgeMs && inScope(record(it.bssid, it.security, 0, it.lat, it.lon, null), row.lat, row.lon) == true
                }
                if (here.isNotEmpty() && here.none { isPasswordless(it.security) && it.alerts.isEmpty() }) { late += row; continue }
            }
            trusted += row
        }
        return late
    }

    /** Open or WEP. OWE has no password either, but routers offer it beside an open network on purpose. */
    private fun isPasswordless(security: String) = rank(security) == 0 || "wep" in security.lowercase()

    /** The user marked [bssid] as mine or trusted, or took the mark back. */
    @Synchronized
    fun setMarked(bssid: String, isMarked: Boolean) {
        val key = bssid.lowercase()
        if (!isMarked) { marked -= key; return }
        marked += key
        for ((ssid, aps) in bySsid.entries) {
            val ap = aps[key] ?: continue
            ap.pending = false
            // It is a known one from now on, so losing its password is news again.
            if (ap.reported) alerted.remove(ssid + key)
        }
    }

    /** Seed from stored history without alerting. [flagged]: it was reported before, so it is known but not trusted. */
    @Synchronized
    fun learn(
        ssid: String, bssid: String, security: String, ts: Long, lat: Double? = null, lon: Double? = null,
        band: String? = null, flagged: Boolean = false,
    ) {
        if (ssid.isBlank() || isIgnoredSsid(ssid)) return
        val aps = bySsid[ssid] ?: HeardMap<Ap>(maxApsPerSsid).also { bySsid.add(ssid, it, isProven = true) }
        bySsid.keep(ssid)
        val key = bssid.lowercase()
        if (aps[key] == null) aps.add(key, Ap(key, record(bssid, security, ts, lat, lon, band), null).also { it.reported = flagged }, isProven = true)
    }

    /** Judges one access point on its own, at once. */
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
        val aps = apsOf(ssid)
        val key = bssid.lowercase()
        aps[key]?.let { return heardAgain(ssid, key, it, aps, security, ts, lat, lon) }
        val ap = Ap(key, record(bssid, security, ts, lat, lon, null), ts)
        aps.add(key, ap, isProven = false)
        val j = judge(key, ap.record, aps, ts, lat, lon, needPlace = false)
        return if (j.drop || j.odd) flag(ssid, key, ap, j) else null
    }

    /** Judges a whole scan together, so the order of its rows doesn't matter and radios of one unit vouch for each other. */
    @Synchronized
    fun observeScan(scan: List<ScannedAp>, ts: Long, lat: Double? = null, lon: Double? = null): TwinScanResult {
        val alerts = ArrayList<EvilTwinDetection>()
        val ordinary = LinkedHashSet<String>()
        val open = ArrayList<Triple<String, String, Ap>>()
        for (row in scan) {
            val ssid = row.ssid
            if (ssid.isNullOrBlank() || isIgnoredSsid(ssid) || rank(row.security) < 0) continue
            val aps = apsOf(ssid)
            val key = row.bssid.lowercase()
            val known = aps[key]
            if (known == null) {
                val ap = Ap(key, record(row.bssid, row.security, ts, lat, lon, row.band), ts).also { it.pending = true }
                aps.add(key, ap, isProven = false)
                open += Triple(ssid, key, ap)
            } else {
                heardAgain(ssid, key, known, aps, row.security, ts, lat, lon)?.let { alerts += it }
                if (known.pending) { known.scans++; open += Triple(ssid, key, known) }
            }
        }
        for ((ssid, key, ap) in open) {
            if (!ap.pending) continue
            val aps = apsOf(ssid)
            val j = judge(key, ap.record, aps, ts, lat, lon, needPlace = true)
            when {
                j.drop -> flag(ssid, key, ap, j)?.let { alerts += it }
                !j.odd || key in marked -> { ap.pending = false; if (j.ordinary) ordinary += ssid }
                ap.scans >= oddScans && ts - ap.record.firstSeenMs >= oddStayMs -> flag(ssid, key, ap, j)?.let { alerts += it }
            }
        }
        return TwinScanResult(alerts, ordinary.toList())
    }

    private fun apsOf(ssid: String) = bySsid[ssid] ?: HeardMap<Ap>(maxApsPerSsid).also { bySsid.add(ssid, it, isProven = false) }

    private fun flag(ssid: String, key: String, ap: Ap, j: Judged): EvilTwinDetection? {
        ap.pending = false
        ap.reported = true
        if (alerted[ssid + key] != null) return null
        alerted[ssid + key] = Unit
        return EvilTwinDetection(ssid, ap.record, j.established, j.reasons)
    }

    /** A known address. A fake can copy it, so losing the password on it is flagged as well. */
    private fun heardAgain(
        ssid: String, key: String, ap: Ap, aps: HeardMap<Ap>, security: String, ts: Long, lat: Double?, lon: Double?,
    ): EvilTwinDetection? {
        // First heard while the clock was ahead: it would not count as known until that date.
        if (ap.record.firstSeenMs > ts) ap.record = ap.record.copy(firstSeenMs = ts)
        val was = ap.record
        val old = ts - was.firstSeenMs >= minKnownAgeMs
        if (old) { aps.keep(key); bySsid.keep(ssid) }
        ap.lastHeardMs = ts
        if (was.lat == null || was.lon == null) ap.record = was.copy(lat = lat, lon = lon)
        val now = rank(security); val before = rank(was.security)
        if (now >= 2 && before >= 0 && now != before) { if (!ap.flagged) ap.record = ap.record.copy(security = security); return null }
        if (!old || ap.flagged || ap.pending || before < 2 || now !in 0..1 || alerted[ssid + key] != null) return null
        alerted[ssid + key] = Unit
        return EvilTwinDetection(
            ssid, was.copy(security = security), listOf(was),
            listOf("security dropped from ${was.security} to $security ${EvilTwinDetection.SAME_ADDRESS}"),
        )
    }

    /** [needPlace]: without positions, only an access point heard lately shows that this is the same place. */
    private fun judge(key: String, rec: ApRecord, aps: HeardMap<Ap>, ts: Long, lat: Double?, lon: Double?, needPlace: Boolean): Judged {
        val established = aps.values.filter { ap ->
            !ap.flagged && !ap.pending && ap.record.bssid.lowercase() != key && ts - ap.record.firstSeenMs >= minKnownAgeMs &&
                (inScope(ap.record, lat, lon) ?: (!needPlace || ap.lastHeardMs?.let { ts - it <= HEARD_LATELY_MS } == true))
        }.map { it.record }.toList()
        if (established.isEmpty()) return Judged(established, emptyList(), drop = false, odd = false, ordinary = false)
        val reasons = ArrayList<String>()
        // Routers derive extra BSSIDs (5 GHz radio, guest / mesh backhaul) from their own address by setting the
        // locally-administered bit and bumping the last bytes, so those look "randomised" but are the same box.
        val derived = aps.entries.any { (k, ap) -> k != key && !ap.flagged && derivedFrom(key, k) }
        // 6 GHz allows nothing below WPA3, so there it says nothing about the same network's other bands.
        // An open one the user marked as theirs says nothing about what other new ones should be.
        val yardstick = established.filterNot { rank(it.security) < 2 && it.bssid.lowercase() in marked }
        val estMinRank = yardstick.minOfOrNull { if (it.band == BAND_6 && rec.band != BAND_6) minOf(rank(it.security), 3) else rank(it.security) } ?: -1
        val recRank = rank(rec.security)
        val before = yardstick.map { it.security }.distinct().joinToString("/")
        val lower = estMinRank >= 2 && recRank >= 0 && recRank < estMinRank
        // WPA2 next to WPA2/WPA3 is normal (older mesh units and extenders), and so is a second radio of a known box.
        val harmless = recRank >= 3 && (estMinRank <= 4 || derived)
        val passwordless = "owe" in rec.security.lowercase() || "enhanced" in rec.security.lowercase()
        val drop = lower && !harmless && !passwordless
        if (drop) reasons += "security dropped from $before to ${rec.security}"
        val knownVendors = established.mapNotNull { it.vendor }.toSet()
        val differentVendor = knownVendors.isNotEmpty() && rec.vendor != null && rec.vendor !in knownVendors
        val oweOfOther = lower && passwordless && differentVendor
        if (lower && passwordless) reasons += "security changed from $before to ${rec.security} (no password)"
        val randomised = established.none { it.randomised } && rec.randomised
        // Three or more new ones with the same security within half an hour is someone setting up a mesh.
        val arrivals = aps.values.count {
            !it.flagged && rank(it.record.security) == recRank && kotlin.math.abs(it.record.firstSeenMs - rec.firstSeenMs) <= SETUP_MS &&
                ts - it.record.firstSeenMs < minKnownAgeMs + SETUP_MS && it.record !in established
        }
        val several = arrivals >= 3 && !lower
        val oddAddress = randomised && !derived && !several
        if (oddAddress) reasons += "known access points use real manufacturer addresses, this one uses a randomised address"
        // A different maker alone is common (extenders).
        if (differentVendor) reasons += "different manufacturer (${rec.vendor} vs ${knownVendors.joinToString()})"
        return Judged(established, reasons, drop || oweOfOther, oddAddress, ordinary = true)
    }

    /** Null when either position is missing. */
    private fun inScope(ap: ApRecord, lat: Double?, lon: Double?): Boolean? {
        if (lat == null || lon == null || ap.lat == null || ap.lon == null) return null
        return haversineM(lat, lon, ap.lat, ap.lon) <= maxScopeMeters
    }

    companion object {
        private const val BAND_6 = "6 GHz"
        private const val HEARD_LATELY_MS = 30 * 60_000L
        private const val SETUP_MS = 30 * 60_000L
        private val GENERIC_SSID_RE = Regex(
            "^(guest(\\s*(wi-?fi|net(work)?))?|eduroam|free\\s*wi-?fi|telstra\\s*air|optus(\\s*(wi-?fi|air))?|xfinitywifi|androidap.*|hp-print-.*|direct-.*)$|\\b(iphone|ipad)\\b",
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

    private fun record(bssid: String, security: String, ts: Long, lat: Double?, lon: Double?, band: String?): ApRecord {
        val first = bssid.substringBefore(':').toIntOrNull(16)
        return ApRecord(bssid, security, VendorDb.ouiVendor(bssid), first?.let(VendorDb::isLocallyAdministered) ?: false, ts, lat, lon, band)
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
