package com.rfwatch.core.detect

import com.rfwatch.core.geo.haversineM

/**
 * Cross-domain surveillance-kit correlator (Hunt research guide §2.6 & §4 #1; inspired by Flock-You CrossDomainCorrelator).
 *
 * Surveillance gear rarely operates as a single isolated radio. This correlator watches active findings
 * across independent radio domains in a rolling window and fuses them into a single high-confidence
 * "surveillance_kit" finding when multiple distinct signals appear together:
 *  - Patrol / stakeout vehicle kit: gov radio + bodycam/police/emergency BLE or ALPR/vehicle modem.
 *  - Roadside sensor site: ALPR camera + acoustic gunshot sensor, or >= 2 distinct ALPR devices at once.
 *  - Tail + cell anomaly: co-travelling follower + active cell-site simulator / downgrade anomaly.
 */
class SurveillanceKitCorrelator(
    private val windowS: Double = 90.0,
    private val maxDistanceM: Double = 200.0,
) {

    private class Signal(
        val identity: String,
        val domain: String,
        val label: String,
        val t: Double,
        val strengthDb: Double,
        val lat: Double?,
        val lon: Double?,
    )

    private val recent = LinkedHashMap<String, Signal>()
    private val lastEmit = HashMap<String, Double>()
    private var newest = -1e9

    fun observe(f: Finding, now: Double): List<Finding> {
        if (f.kind == "surveillance_kit" || f.tier == Tier.QUIET) return emptyList()
        val domain = domainOf(f.kind) ?: return emptyList()
        // Clock set back: old signals would stay "recent" and hold back every kit until it caught up.
        if (now < newest - CLOCK_TOLERANCE_S) clear()
        newest = maxOf(newest, now)
        // Deduplicate by physical device identity so one Axon emitting both ble-police-<mac> and axon-burst-<mac>
        // counts as ONE unit, never falsely triggering "Multiple police / emergency units nearby (2)".
        val identity = f.deviceId.trim().lowercase()
            .ifEmpty { f.fingerprintId.trim().lowercase().substringAfter(':') }
            .ifEmpty { f.key.lowercase() }
        val slotKey = "$domain|$identity"
        val prev = recent[slotKey]
        val bestStrength = if (prev != null && now - prev.t <= windowS) maxOf(prev.strengthDb, f.strengthDb) else f.strengthDb
        val (lat, lon) = if (f.lat != null && f.lon != null) {
            f.lat to f.lon
        } else if (prev != null && now - prev.t <= windowS) {
            prev.lat to prev.lon
        } else {
            null to null
        }
        recent[slotKey] = Signal(identity, domain, f.title, now, bestStrength, lat, lon)
        recent.values.removeAll { now - it.t > windowS }
        return evaluate(now)
    }

    /** Purge any signals belonging to a device the user marked as theirs or suppressed. */
    fun purgeDevice(id: String) {
        val norm = id.trim().lowercase()
        if (norm.isEmpty()) return
        recent.values.removeAll { it.identity == norm }
    }

    private fun coLocated(a: Signal, b: Signal): Boolean {
        val lat1 = a.lat; val lon1 = a.lon
        val lat2 = b.lat; val lon2 = b.lon
        if (lat1 == null || lon1 == null || lat2 == null || lon2 == null) return true
        return haversineM(lat1, lon1, lat2, lon2) <= maxDistanceM
    }

    private fun findCoLocatedCluster(pool: List<Signal>, distinctDomains: Boolean): List<Signal> {
        var best: List<Signal> = emptyList()
        for (anchor in pool) {
            val cluster = mutableListOf(anchor)
            for (cand in pool) {
                if (cand === anchor) continue
                if (cluster.any { it.identity == cand.identity }) continue
                if (distinctDomains && cluster.any { it.domain == cand.domain }) continue
                if (cluster.all { coLocated(it, cand) }) cluster.add(cand)
            }
            if (cluster.size > best.size) best = cluster
        }
        return best
    }

    private fun domainOf(kind: String): String? = when (kind) {
        "gov_radio" -> "gov_radio"
        "police_ble", "safety_ble", "emergency_vehicle" -> "police_ble"
        "fire_ble" -> "fire_rescue"
        "ambulance_ble" -> "ambulance"
        "military_ble" -> "military"
        "surveillance_hub" -> "surveillance_hub"
        "alpr_camera" -> "alpr"
        "gunshot_sensor" -> "gunshot"
        "follower" -> "follower"
        "cell_narrow", "cell_overload", "cell_sim", "cell_downgrade" -> "cell_anomaly"
        "hpm_pulse", "radar_sweep", "rf_frontend_shock", "rf_jammer" -> "dew_rf"
        else -> null
    }

    private fun evaluate(now: Double): List<Finding> {
        val out = ArrayList<Finding>(2)
        val byDomain = recent.values.groupBy { it.domain }

        // 1. Patrol / stakeout vehicle kit: >= 2 distinct agency domains & distinct units co-located together
        val vehiclePool = listOfNotNull(
            byDomain["gov_radio"],
            byDomain["police_ble"],
            byDomain["alpr"],
        ).flatten()
        val vehicleDomains = findCoLocatedCluster(vehiclePool, distinctDomains = true)
        if (vehicleDomains.size >= 2 && canEmit("kit-vehicle", now)) {
            val parts = vehicleDomains.map { it.label }
            out += Finding(
                key = "kit-vehicle",
                kind = "surveillance_kit",
                title = "Possible patrol / surveillance vehicle kit",
                detail = "Co-located signals across ${vehicleDomains.size} domains within ${windowS.toInt()}s: ${parts.joinToString(" + ")}.",
                tier = Tier.LOUD,
                confidence = 0.90,
                freqMHz = 2440.0,
                strengthDb = vehicleDomains.maxOf { it.strengthDb },
                t = now,
                fingerprintId = "kit:vehicle",
                protocol = "Multi-domain correlation",
                deviceId = "${vehicleDomains.size} paired signals",
                threatFactors = parts.map { "+Member signal: $it" }.toMutableList().apply {
                    add("+${vehicleDomains.size} independent radio domains active together")
                },
            )
        }

        // 1b. Multi-unit police / emergency convergence: >= 2 distinct co-located agency BLE/vehicle emitters
        val policeUnits = findCoLocatedCluster(byDomain["police_ble"].orEmpty(), distinctDomains = false)
        if (policeUnits.size >= 2 && canEmit("kit-police-multi", now)) {
            val members = policeUnits.take(4)
            val parts = members.map { it.label }
            out += Finding(
                key = "kit-police-multi",
                kind = "surveillance_kit",
                title = "Multiple police / emergency units nearby (${policeUnits.size})",
                detail = "${policeUnits.size} distinct police / public-safety / emergency emitters heard within ${windowS.toInt()}s: ${parts.joinToString(" + ")}.",
                tier = Tier.LOUD,
                confidence = 0.92,
                freqMHz = 2440.0,
                strengthDb = members.maxOf { it.strengthDb },
                t = now,
                fingerprintId = "kit:police-multi",
                protocol = "Multi-unit police correlation",
                deviceId = "${policeUnits.size} units",
                threatFactors = parts.map { "+Unit: $it" }.toMutableList().apply {
                    add("+${policeUnits.size} distinct agency emitters active simultaneously")
                },
            )
        }

        // 2. Roadside sensor pole / intersection cluster: co-located ALPR + gunshot, or >= 2 distinct ALPR emitters
        val alprs = byDomain["alpr"].orEmpty()
        val gunshots = byDomain["gunshot"].orEmpty()
        val alprCluster = findCoLocatedCluster(alprs, distinctDomains = false)
        val alprGunshotPair = alprs.firstNotNullOfOrNull { a ->
            gunshots.firstOrNull { g -> g.identity != a.identity && coLocated(a, g) }?.let { g ->
                (listOf(a, g) + alprs.filter { it.identity != a.identity && it.identity != g.identity && coLocated(a, it) && coLocated(g, it) })
            }
        }
        val roadsideMembers = when {
            alprGunshotPair != null -> alprGunshotPair
            alprCluster.size >= 2 -> alprCluster
            else -> emptyList()
        }
        if (roadsideMembers.isNotEmpty() && canEmit("kit-roadside", now)) {
            val members = roadsideMembers.take(4)
            val parts = members.map { it.label }
            out += Finding(
                key = "kit-roadside",
                kind = "surveillance_kit",
                title = "Roadside surveillance sensor cluster (${members.size})",
                detail = "Clustered roadside sensors heard together: ${parts.joinToString(" + ")}.",
                tier = Tier.NOTIFY,
                confidence = 0.85,
                freqMHz = 2440.0,
                strengthDb = members.maxOf { it.strengthDb },
                t = now,
                fingerprintId = "kit:roadside",
                protocol = "Multi-sensor correlation",
                deviceId = "${members.size} roadside sensors",
                threatFactors = parts.map { "+Sensor: $it" }.toMutableList(),
            )
        }

        // 2b. Police station / surveillance hub cluster: hub + co-located distinct ALPR or police gear
        // (hubPartners intentionally excludes hubs itself so two hub beacons alone don't self-correlate).
        val hubs = byDomain["surveillance_hub"].orEmpty()
        val hubPartners = alprs + byDomain["police_ble"].orEmpty()
        val hubMembers = hubs.firstNotNullOfOrNull { hub ->
            val nearby = hubPartners.filter { it.identity != hub.identity && coLocated(hub, it) }
                .distinctBy { it.identity }
            if (nearby.isNotEmpty()) listOf(hub) + nearby else null
        }.orEmpty()
        if (hubMembers.size >= 2 && canEmit("kit-surv-hub", now)) {
            val members = hubMembers.take(4)
            val parts = members.map { it.label }
            out += Finding(
                key = "kit-surv-hub",
                kind = "surveillance_kit",
                title = "Possible police station / surveillance hub (${hubMembers.size})",
                detail = "Co-located surveillance-hub / station signals within ${windowS.toInt()}s: ${parts.joinToString(" + ")}.",
                tier = if (hubMembers.size >= 3) Tier.LOUD else Tier.NOTIFY,
                confidence = 0.88,
                freqMHz = 2440.0,
                strengthDb = members.maxOf { it.strengthDb },
                t = now,
                fingerprintId = "kit:surv-hub",
                protocol = "Multi-signal hub correlation",
                deviceId = "${hubMembers.size} hub signals",
                threatFactors = parts.map { "+Hub signal: $it" }.toMutableList().apply {
                    add("+${hubMembers.size} co-located station / surveillance-hub systems")
                },
            )
        }

        // 3. Co-travel follower + cellular anomaly
        val followers = byDomain["follower"].orEmpty()
        val cells = byDomain["cell_anomaly"].orEmpty()
        val tailCellPair = followers.firstNotNullOfOrNull { fol ->
            cells.firstOrNull { c -> c.identity != fol.identity && coLocated(fol, c) }?.let { fol to it }
        }
        if (tailCellPair != null && canEmit("kit-tail-cell", now)) {
            val (follower, cell) = tailCellPair
            out += Finding(
                key = "kit-tail-cell",
                kind = "surveillance_kit",
                title = "Co-travel + cellular anomaly",
                detail = "Active follower (${follower.label}) coincided with a cellular anomaly (${cell.label}).",
                tier = Tier.LOUD,
                confidence = 0.88,
                freqMHz = 0.0,
                strengthDb = maxOf(follower.strengthDb, cell.strengthDb),
                t = now,
                fingerprintId = "kit:tail-cell",
                protocol = "Multi-domain correlation",
                deviceId = "Follower + Cell",
                threatFactors = mutableListOf(
                    "+Follower: ${follower.label}",
                    "+Cellular anomaly: ${cell.label}",
                ),
            )
        }
        // 4. Directed-energy / C-UAS kill-chain: pulsed HPM / tracking radar / RF shock paired with tactical/defense radio or gear
        val dewRfs = byDomain["dew_rf"].orEmpty()
        val tacticalPool = byDomain["military"].orEmpty() + byDomain["police_ble"].orEmpty() + byDomain["gov_radio"].orEmpty()
        val dewPair = dewRfs.firstNotNullOfOrNull { dew ->
            tacticalPool.firstOrNull { tac -> tac.identity != dew.identity && coLocated(dew, tac) }?.let { dew to it }
        }
        if (dewPair != null && canEmit("kit-dew", now)) {
            val (dewRf, tacticalSupport) = dewPair
            out += Finding(
                key = "kit-dew",
                kind = "surveillance_kit",
                title = "Possible C-UAS / directed-energy kill-chain",
                detail = "High-power RF / radar emission (${dewRf.label}) coincided within ${windowS.toInt()}s with tactical/defence equipment (${tacticalSupport.label}).",
                tier = Tier.LOUD,
                confidence = 0.91,
                freqMHz = 2700.0,
                strengthDb = maxOf(dewRf.strengthDb, tacticalSupport.strengthDb),
                t = now,
                fingerprintId = "kit:dew",
                protocol = "DEW / C-UAS Kill-Chain Correlation",
                deviceId = "RF + Tactical Support",
                threatFactors = mutableListOf(
                    "+High-power RF / radar: ${dewRf.label}",
                    "+Co-located tactical / defence subsystem: ${tacticalSupport.label}",
                    "+Directed-energy weapons require tracking radar + tactical C2 to operate",
                ),
            )
        }
        return out
    }

    private fun canEmit(key: String, now: Double): Boolean {
        val prev = lastEmit[key] ?: -1e9
        if (now - prev < 20.0) return false
        lastEmit[key] = now
        return true
    }

    fun clear() {
        recent.clear()
        lastEmit.clear()
        newest = -1e9
    }

    private companion object {
        /** Wi-Fi results can be up to 120 s old when they arrive. */
        const val CLOCK_TOLERANCE_S = 150.0
    }
}
