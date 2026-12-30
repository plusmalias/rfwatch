package com.rfwatch.core.cs.cell

import com.rfwatch.core.geo.haversineM

/**
 * Heuristic IMSI-catcher ("stingray") detector working only from the cell information a
 * **non-rooted** Android app can read (`TelephonyManager` / `CellInfo`): serving + neighbour
 * cells, radio type, area codes, cell ids and signal strength.
 *
 * HONEST LIMITS — state these in the UI:
 *  - This cannot see the baseband or layer-3 signalling that SnoopSnitch (root + Qualcomm)
 *    uses, so it cannot observe silent SMS, cipher/authentication downgrades or paging.
 *  - It is a set of behavioural heuristics. Legitimate events — roaming, travelling onto a
 *    new tower, a genuine 2G fallback in a coverage hole, a femtocell — can trip them, and
 *    a careful catcher that mimics the real network can evade them. No app reliably detects
 *    every catcher; treat HIGH as "worth looking into", not proof.
 *
 * Heuristics (each contributes a weight; the sum maps to a threat level):
 *  - NO_2G_NETWORK: registered on GSM with an operator that has no GSM network left ([switchedOff2g]).
 *  - DOWNGRADE_2G: now on GSM where good LTE/NR was heard, and no everyday reason explains it. With one
 *    (a phone call, weak 4G just before, travelling, another operator, a 2G tower used before) it is FALLBACK_2G.
 *  - LONE_CELL: serving cell reports no neighbours where neighbours are normally present.
 *  - UNKNOWN_CELL: serving cell never seen before, once past the learning window. On 2G it stays for the whole
 *    stay on 2G, because the tower that took the phone over must not vouch for itself.
 *  - AREA_INCONSISTENT: a known cell id suddenly advertises a different LAC/TAC.
 *  - RAPID_RESELECTION: serving cell changes far more often than movement explains.
 *  - SIGNAL_ANOMALY: serving signal implausibly strong (the catcher is in the room/car). LTE/NR only in practice:
 *    Android's GSM reading stops at -51 dBm (CellSignalStrengthGsm.GSM_RSSI_MAX), as strong as an ordinary near tower.
 *
 * HIGH needs two different kinds of evidence. A new tower and fast tower changes are what travel looks like, so
 * they add weight but never count as a kind. The one exception is NO_2G_NETWORK.
 */
class StingrayDetector(
    private val learningScans: Int = 20,
    private val strongSignalDbm: Int = -45,
    private val reselectionWindowMs: Long = 60_000,
    private val reselectionLimit: Int = 4,
) {
    private data class CellIdKey(val radio: RadioType, val mcc: Int?, val mnc: Int?, val cellId: Long)

    private class Good4gSpot(val lat: Double, val lon: Double)
    private data class Placed(val lat: Double, val lon: Double, val ms: Long)

    /** Towers heard, whether used or only listed. */
    private val knownCells = capped<String, Unit>(MAX_CELLS)
    /** Towers this phone was on, and since when. One only heard nearby is not one it has used. */
    private val usedCells = capped<String, Long>(MAX_CELLS)
    private val areaByCellId = capped<CellIdKey, Int>(MAX_CELLS)
    private val good4gSpots = ArrayDeque<Good4gSpot>()
    private var last4g: CellObservation? = null
    private var last4gMs = 0L
    /** Whether each of the latest 4G/5G readings was good. One lucky reading at a weak spot must not count as good 4G. */
    private val recent4gGood = ArrayDeque<Boolean>()
    private var lastCallMs: Long? = null
    private val recentPlaces = ArrayDeque<Placed>()
    private val recentChanges = ArrayDeque<Long>()
    /** 4G/5G towers used, and when last: several in a few minutes means travel, two taking turns does not. */
    private val recentTowers = capped<String, Long>(50)
    /** When the current stay on 2G began, and whether 4G was working right before it. */
    private var on2gSinceMs: Long? = null
    private var had4gBefore2g = false
    private var travellingBefore2g = false
    private var settledBefore2g = false
    private var steady4gScans = 0
    private var lastServedMs: Long? = null
    private var lastPlace: Placed? = null
    /** Last signal of the 2G tower in use, for readings that come without one. */
    private var last2gDbm: Int? = null
    /** 2G towers that reached HIGH: hearing one again later does not make it a tower "used before". */
    private val suspects = capped<String, Unit>(MAX_CELLS)
    private var scanCount = 0
    private var lastServingKey: String? = null
    private val reselectionTimes = ArrayDeque<Long>()
    // Rolling record of neighbour counts to learn what "normal" looks like here.
    private val neighborHistory = ArrayDeque<Int>()

    /** [lat]/[lon]: where the phone is, null when unknown. [inCall]: a phone call is going on. */
    fun analyze(
        scan: List<CellObservation>, nowMs: Long, lat: Double? = null, lon: Double? = null, inCall: Boolean = false,
    ): CellAssessment {
        scanCount++
        val learning = scanCount <= learningScans
        val serving = scan.firstOrNull { it.isServing }
            ?: return CellAssessment(CellThreatLevel.NONE, 0.0, emptyList(), "no serving cell", learning, scanCount, learningScans, null, emptyList(), nowMs)
        // A registered cell that isn't the serving one belongs to the other SIM: no neighbour, and not used by this one.
        val neighbors = scan.filter { !it.isServing && !it.isRegistered }
        val findings = ArrayList<CellFinding>()
        val hasId = serving.hasValidIdentity()
        val hasSignal = serving.hasValidSignal()
        val on2g = serving.radio.generation == 2
        if (inCall) lastCallMs = nowMs
        val servingKey = serving.key()
        // After a break the phone may be somewhere else, and what is known about the old stay on 2G says nothing there.
        // On the same tower the stay goes on: readings may simply be rare, and a fake tower must not profit from that.
        val moved = lastPlace?.let { lat != null && lon != null && haversineM(it.lat, it.lon, lat, lon) > TRAVEL_M } == true
        if (on2gSinceMs != null && (isBreak(lastServedMs, nowMs, lastServingKey, servingKey.takeIf { hasId }, sameTowerGoesOn = true) || (moved && nowMs - (lastServedMs ?: nowMs) > BREAK_MS))) {
            on2gSinceMs = null
        }
        lastServedMs = nowMs
        notePlace(lat, lon, nowMs)

        // Track reselection cadence (ignore cells with missing cellId/areaCode).
        if (hasId && lastServingKey != null && lastServingKey != servingKey) {
            reselectionTimes.addLast(nowMs)
            recentChanges.addLast(nowMs)
        }
        // Also those dated after now, from before the clock was set back.
        recentChanges.removeAll { nowMs - it !in 0..TRAVEL_WINDOW_MS }
        while (reselectionTimes.isNotEmpty() && nowMs - reselectionTimes.first() > reselectionWindowMs) {
            reselectionTimes.removeFirst()
        }

        if (on2g && on2gSinceMs == null) {
            on2gSinceMs = nowMs
            had4gBefore2g = last4g != null && nowMs - last4gMs <= RECENT_4G_MS
            travellingBefore2g = recentTowers.values.count { nowMs - it in 0..TRAVEL_WINDOW_MS } >= TRAVEL_TOWERS || movedM(nowMs) > TRAVEL_M
            settledBefore2g = if (recentPlaces.isEmpty()) steady4gScans >= STEADY_4G_SCANS else stayedMs(nowMs) >= STAY_MS
        } else if (!on2g) on2gSinceMs = null
        if (!on2g || lastServingKey != servingKey) last2gDbm = null

        // 1. 2G. Any registered cell counts for the switched-off check, so a second SIM is covered too.
        val gone = serving.takeIf { switchedOff2g(it, lat, lon) } ?: scan.firstOrNull { it.isRegistered && switchedOff2g(it, lat, lon) }
        if (gone != null) {
            findings.add(CellFinding(CellFindingType.NO_2G_NETWORK, 0.75,
                "The phone is on a 2G tower, but this operator switched its 2G network off years ago"))
        }
        val goodSpotHere = lat != null && lon != null && good4gSpots.any { haversineM(lat, lon, it.lat, it.lon) <= SAME_PLACE_M }
        if (on2g && (had4gBefore2g || goodSpotHere)) {
            val why = everydayReason(serving, nowMs, goodSpotHere)
            findings.add(
                if (why == null) CellFinding(CellFindingType.DOWNGRADE_2G, 0.5, "Moved to 2G where 4G or 5G was working well, and no everyday reason was found")
                else CellFinding(CellFindingType.FALLBACK_2G, 0.2, "Moved to 2G. Likely reason: $why"),
            )
        }

        // 2. Lone cell — no neighbours where neighbours are usually present (decoupled from signal strength).
        val typicalNeighbors = if (neighborHistory.isEmpty()) 0.0 else neighborHistory.average()
        if (neighbors.isEmpty() && typicalNeighbors >= 1.0) {
            findings.add(CellFinding(CellFindingType.LONE_CELL, 0.3,
                "Serving cell reports no neighbours (usually ~${"%.1f".format(typicalNeighbors)})"))
        }

        // 3. Unknown cell (only once we've learned the area and cell identity is present).
        if (!learning && hasId && (if (on2g) !usedBefore(servingKey) else servingKey !in knownCells)) {
            findings.add(CellFinding(CellFindingType.UNKNOWN_CELL, 0.25,
                if (on2g) "2G tower ${serving.cellId} was not used by this phone before" else "Serving cell ${serving.cellId} not seen here before"))
        }

        // 4. Area-code inconsistency for a known (radio, mcc, mnc, cellId).
        val cid = serving.cellId
        val area = serving.areaCode
        val idKey = if (cid != null && area != null) CellIdKey(serving.radio, serving.mcc, serving.mnc, cid) else null
        if (idKey != null && area != null) {
            val prevArea = areaByCellId[idKey]
            if (prevArea != null && prevArea != area) {
                findings.add(CellFinding(CellFindingType.AREA_INCONSISTENT, 0.4,
                    "Cell $cid changed area code $prevArea → $area"))
            }
        }

        // 5. Rapid reselection.
        if (hasId && reselectionTimes.size >= reselectionLimit) {
            findings.add(CellFinding(CellFindingType.RAPID_RESELECTION, 0.3,
                "${reselectionTimes.size} cell changes in ${reselectionWindowMs / 1000}s"))
        }

        // 6. Signal anomaly (ignore UNAVAILABLE / out-of-range readings like Int.MAX_VALUE).
        if (hasSignal && serving.signalDbm >= strongSignalDbm) {
            findings.add(CellFinding(CellFindingType.SIGNAL_ANOMALY, 0.3,
                "Serving signal ${serving.signalDbm} dBm is implausibly strong"))
        }

        val score = combine(findings)
        // Without a position, travel can only be ruled out by a long steady spell on 4G; failing that, a strong signal must agree.
        val mayBeTravel = on2g && recentPlaces.isEmpty() && !settledBefore2g && findings.none { it.type == CellFindingType.SIGNAL_ANOMALY }
        val level = when {
            learning -> CellThreatLevel.NONE
            gone != null || (score >= 0.7 && !mayBeTravel && findings.count { it.type in SEPARATE_KINDS } >= 2) -> CellThreatLevel.HIGH
            // A new tower without neighbours is an ordinary sight on the road.
            score >= 0.4 && findings.any { it.type in SEPARATE_KINDS && it.type != CellFindingType.LONE_CELL } -> CellThreatLevel.MEDIUM
            score > 0.0 -> CellThreatLevel.LOW
            else -> CellThreatLevel.NONE
        }

        // Update learned state AFTER assessing this scan.
        if (hasId) {
            knownCells[servingKey] = Unit
            if (servingKey !in usedCells) usedCells[servingKey] = nowMs
            if (on2g && hasSignal) last2gDbm = serving.signalDbm
            if (on2g && level == CellThreatLevel.HIGH) suspects[servingKey] = Unit
            lastServingKey = servingKey
        }
        neighbors.forEach { if (it.hasValidIdentity()) knownCells[it.key()] = Unit }
        if (idKey != null && area != null) areaByCellId[idKey] = area
        steady4gScans = if (serving.radio.generation >= 4) steady4gScans + 1 else 0
        if (serving.radio.generation >= 4 && hasSignal) {
            last4g = serving; last4gMs = nowMs
            recent4gGood.addLast(serving.signalDbm >= GOOD_4G_DBM)
            if (recent4gGood.size > STEADY_READINGS) recent4gGood.removeFirst()
            if (hasId) recentTowers[servingKey] = nowMs
            // Only where the phone stayed: 4G heard in passing doesn't show that the next stop has it.
            if (recent4gGood.size == STEADY_READINGS && steadyGood4g() && stayedMs(nowMs) >= STAY_MS && lat != null && lon != null &&
                good4gSpots.none { haversineM(lat, lon, it.lat, it.lon) <= SPOT_SPACING_M }
            ) {
                good4gSpots.addLast(Good4gSpot(lat, lon))
                if (good4gSpots.size > MAX_SPOTS) good4gSpots.removeFirst()
            }
        }
        // Not while on 2G: a lone fake tower would soon make "no neighbours" look normal.
        if (!on2g) {
            neighborHistory.addLast(neighbors.size)
            if (neighborHistory.size > 50) neighborHistory.removeFirst()
        }

        val sigText = if (hasSignal) "${serving.signalDbm} dBm" else "signal unknown"
        return CellAssessment(
            level = level,
            score = score,
            findings = findings,
            servingSummary = "${serving.radio.name} cell ${serving.cellId} / area ${serving.areaCode} @ $sigText, ${neighbors.size} neighbours",
            learning = learning,
            scanCount = scanCount,
            learningScans = learningScans,
            serving = serving,
            neighbors = neighbors,
            updatedAtMs = nowMs,
            evidence = gone?.takeIf { it !== serving },
        )
    }

    /** Combine finding weights with diminishing returns so one weak signal never reads HIGH. */
    private fun combine(findings: List<CellFinding>): Double {
        var remaining = 1.0
        for (f in findings.sortedByDescending { it.weight }) {
            remaining *= (1.0 - f.weight.coerceIn(0.0, 1.0))
        }
        return 1.0 - remaining
    }

    private fun steadyGood4g() = recent4gGood.count { it } >= STEADY_SHARE * recent4gGood.size

    private fun usedBefore(key: String): Boolean {
        val first = usedCells[key] ?: return false
        val since = on2gSinceMs ?: return true
        return first < since && key !in suspects
    }

    /** What normally moves a phone to 2G, in words, or null when nothing of the kind was seen. */
    private fun everydayReason(serving: CellObservation, nowMs: Long, goodSpotHere: Boolean): String? {
        val since = on2gSinceMs ?: nowMs
        val before = last4g?.takeIf { since - last4gMs in 0..RECENT_4G_MS }
        return when {
            lastCallMs?.let { nowMs - it in 0..CALL_TAIL_MS } == true -> "a phone call (some networks carry calls on 2G)"
            before != null && !steadyGood4g() -> "the 4G or 5G signal was weak"
            before != null && (before.mcc != serving.mcc || before.mnc != serving.mnc) -> "the phone changed to another operator"
            // A trip that ends where 4G is known to work no longer explains staying on 2G.
            movedM(nowMs) > TRAVEL_M || (travellingBefore2g && !goodSpotHere) -> "you were travelling"
            recentPlaces.isNotEmpty() && !settledBefore2g && !goodSpotHere -> "the app hasn't seen 4G or 5G hold steady here yet"
            // Passing from one 2G tower to the next means travel too: the held position may be minutes old, or missing.
            recentChanges.any { it > since && nowMs - it <= SETTLED_MS } -> "you were travelling"
            // A fake tower wins phones over by being strong; a faint one is what is left in a basement or a dead spot.
            (if (serving.hasValidSignal()) serving.signalDbm else last2gDbm ?: 0) < FAINT_2G_DBM -> "there is little signal here"
            serving.hasValidIdentity() && usedBefore(serving.key()) -> "your phone has used this 2G tower before"
            else -> null
        }
    }

    private fun notePlace(lat: Double?, lon: Double?, nowMs: Long) {
        if (lat != null && lon != null) Placed(lat, lon, nowMs).let { recentPlaces.addLast(it); lastPlace = it }
        while (recentPlaces.isNotEmpty() && nowMs - recentPlaces.first().ms !in 0..TRAVEL_PLACE_MS) recentPlaces.removeFirst()
    }

    /** How long the phone has been in one place, as far as the kept positions show. */
    private fun stayedMs(nowMs: Long): Long = if (recentPlaces.isEmpty() || movedM(nowMs) > SPOT_SPACING_M) 0L else nowMs - recentPlaces.first().ms

    private fun movedM(nowMs: Long): Double {
        val last = recentPlaces.lastOrNull() ?: return 0.0
        return recentPlaces.maxOf { haversineM(it.lat, it.lon, last.lat, last.lon) }
    }

    companion object {
        private const val MAX_CELLS = 4_000
        private const val MAX_SPOTS = 200
        private const val BREAK_MS = 2 * 60_000L
        private const val LONG_BREAK_MS = 10 * 60_000L

        /**
         * Whether readings stopped for so long, or resumed on another tower, that the old ones no longer count.
         * Keys are null when the tower gave no number. [sameTowerGoesOn]: a long gap on one tower is no break.
         */
        internal fun isBreak(lastMs: Long?, nowMs: Long, lastKey: String?, key: String?, sameTowerGoesOn: Boolean): Boolean {
            val gap = nowMs - (lastMs ?: return false)
            val known = lastKey != null && key != null
            return if (gap > LONG_BREAK_MS) !(sameTowerGoesOn && known && lastKey == key) else gap > BREAK_MS && known && lastKey != key
        }

        /** LTE/NR reference power from which staying on 4G is expected. Below it a move to 2G is ordinary. */
        private const val GOOD_4G_DBM = -110
        private const val STEADY_READINGS = 10
        private const val STEADY_SHARE = 0.8
        private const val FAINT_2G_DBM = -95
        private const val SAME_PLACE_M = 500.0
        private const val SPOT_SPACING_M = 150.0
        private const val RECENT_4G_MS = 2 * 60_000L
        private const val CALL_TAIL_MS = 60_000L
        private const val TRAVEL_WINDOW_MS = 10 * 60_000L
        private const val TRAVEL_TOWERS = 3
        private const val TRAVEL_PLACE_MS = 5 * 60_000L
        private const val SETTLED_MS = 2 * 60_000L
        /** About 10 minutes at a reading every 6 s. */
        private const val STEADY_4G_SCANS = 100
        /** Longer than the app keeps a position after updates stop (2 min), or a tunnel would look like staying put. */
        private const val STAY_MS = 3 * 60_000L
        private const val TRAVEL_M = 300.0

        private val SEPARATE_KINDS = setOf(
            CellFindingType.DOWNGRADE_2G, CellFindingType.LONE_CELL, CellFindingType.AREA_INCONSISTENT, CellFindingType.SIGNAL_ANOMALY,
        )

        private fun <K, V> capped(max: Int) = object : LinkedHashMap<K, V>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > max
        }

        /**
         * GSM of Telstra, Optus or Vodafone on the Australian mainland or Tasmania: all three closed it between
         * December 2016 and 2018. Telstra kept 2G on Christmas Island, so the place must be known.
         */
        internal fun switchedOff2g(c: CellObservation, lat: Double?, lon: Double?): Boolean =
            c.radio == RadioType.GSM && c.mcc == 505 && c.mnc in 1..3 &&
                lat != null && lon != null && lat in -44.0..-10.0 && lon in 112.0..154.0
    }
}

/**
 * When a HIGH reading becomes an alert: it must hold for [minSpanMs] over [minScans] readings (one odd reading in
 * between is forgiven), long enough to drive out of one tower's reach. Not shorter when the position is known,
 * because a position that stopped updating is held for 2 minutes and makes a moving phone look still.
 * A tower that stays is reported once, not every minute. Readings from before a break count only for the same tower,
 * and never after more than 10 minutes without any: nothing shows that it held all that time.
 */
class CellAlertGate(
    private val minScans: Int = 3,
    private val minSpanMs: Long = 3 * 60_000L,
    private val sameTowerMs: Long = 60 * 60_000L,
    private val anyTowerMs: Long = 10 * 60_000L,
) {
    private var highs = 0
    private var misses = 0
    private var firstHighMs = 0L
    private var lastAlertMs: Long? = null
    private val alerted = HashMap<String, Long>()
    private var lastMs: Long? = null
    private var lastKey: String? = null

    fun onAssessment(a: CellAssessment, nowMs: Long): Boolean {
        a.suspect?.let { cell ->
            val key = cell.key().takeIf { cell.hasValidIdentity() }
            if (StingrayDetector.isBreak(lastMs, nowMs, lastKey, key, sameTowerGoesOn = false)) { highs = 0; misses = 0 }
            lastMs = nowMs; lastKey = key
        }
        if (a.level != CellThreatLevel.HIGH) {
            if (++misses >= 2) { highs = 0; misses = 0 }
            return false
        }
        misses = 0
        // A clock set back must neither hold alerts off nor speed them up.
        if (highs == 0 || nowMs < firstHighMs) { firstHighMs = nowMs; highs = 0 }
        highs++
        if (highs < minScans || nowMs - firstHighMs < minSpanMs) return false
        fun cooling(since: Long?, ms: Long) = since != null && nowMs - since in 0 until ms
        val key = a.suspect?.key().orEmpty()
        if (cooling(lastAlertMs, anyTowerMs) || cooling(alerted[key], sameTowerMs)) return false
        alerted.values.removeAll { !cooling(it, sameTowerMs) }
        lastAlertMs = nowMs
        alerted[key] = nowMs
        return true
    }
}
