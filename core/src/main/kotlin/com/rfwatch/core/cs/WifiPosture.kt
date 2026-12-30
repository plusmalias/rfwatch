package com.rfwatch.core.cs

import com.rfwatch.core.id.VendorDb

data class WifiApSample(
    val bssid: String,
    val ssid: String?,
    val capabilities: String,
    val freqMhz: Int,
    val rssiDbm: Int,
)

data class WifiPostureSummary(
    val totalAps: Int,
    val openCount: Int,
    val legacyWepWpa1Count: Int,
    val hiddenCount: Int,
    val band24Count: Int,
    val band5Count: Int,
    val band6Count: Int,
    val congestedChannel: Int?,
    val congestedChannelCount: Int,
    val hotspotClusterCount: Int,
    val notes: List<String>,
    val updatedAtMs: Long,
    /** Known networks that lately gained access points the way a mesh or extender does. */
    val grownNetworks: List<String> = emptyList(),
)

/**
 * Strictly passive summariser of a Wi-Fi scan snapshot: encryption posture, hidden SSIDs,
 * band/channel congestion, and mobile-hotspot / locally-administered AP clusters.
 */
object WifiPostureAnalyzer {

    private val WPA1_TOKEN = Regex("""(^|[^A-Z0-9])WPA(?![0-9A-Z])""")
    private val HOTSPOT_HINT = Regex(
        """\b(iphone|ipad|pixel|galaxy|androidap|android\s*hotspot|mobile\s*hotspot|oneplus|redmi|xiaomi|mifi|jetpack)\b""",
        RegexOption.IGNORE_CASE,
    )

    private enum class PostureSecurity { OPEN, LEGACY_WEP_WPA1, MODERN }

    fun analyze(samples: List<WifiApSample>, nowMs: Long): WifiPostureSummary {
        var openCount = 0
        var legacyCount = 0
        var hiddenCount = 0
        var band24Count = 0
        var band5Count = 0
        var band6Count = 0

        val channelCounts = HashMap<Pair<Int, Int>, Int>()
        val laaOuiCounts = HashMap<String, Int>()
        val hotspotNamedSsids = HashSet<String>()
        val apLaaOui = ArrayList<String?>(samples.size)
        val apHotspotSsid = ArrayList<String?>(samples.size)

        for (ap in samples) {
            when (classifySecurity(ap.capabilities)) {
                PostureSecurity.OPEN -> openCount++
                PostureSecurity.LEGACY_WEP_WPA1 -> legacyCount++
                PostureSecurity.MODERN -> Unit
            }

            val rawSsid = ap.ssid
            val isHidden = rawSsid.isNullOrBlank() || rawSsid.all { it == '\u0000' || it.isWhitespace() }
            if (isHidden) hiddenCount++

            val band = when (ap.freqMhz) {
                in 2400..2500 -> {
                    band24Count++
                    24
                }
                in 4900..5899 -> {
                    band5Count++
                    5
                }
                in 5925..7125 -> {
                    band6Count++
                    6
                }
                else -> null
            }
            val ch = freqToChannel(ap.freqMhz)
            if (band != null && ch != null) {
                val key = band to ch
                channelCounts[key] = (channelCounts[key] ?: 0) + 1
            }

            val oui = locallyAdministeredOui(ap.bssid)
            apLaaOui += oui
            if (oui != null) {
                laaOuiCounts[oui] = (laaOuiCounts[oui] ?: 0) + 1
            }

            val hotspotKey = if (!isHidden && rawSsid != null && isHotspotName(rawSsid)) {
                rawSsid.trim().lowercase()
            } else {
                null
            }
            apHotspotSsid += hotspotKey
        }

        val congestedEntry = channelCounts.entries.minWithOrNull(
            compareByDescending<Map.Entry<Pair<Int, Int>, Int>> { it.value }
                .thenByDescending { it.key.first }
                .thenBy { it.key.second },
        )

        val clusteredLaaOuis = laaOuiCounts.filterValues { it >= LAA_CLUSTER_MIN_SIZE }.keys
        for (i in samples.indices) {
            val hotspotKey = apHotspotSsid[i] ?: continue
            // Avoid double-counting hotspot-named APs already grouped in a counted LAA OUI cluster.
            val oui = apLaaOui[i]
            if (oui == null || oui !in clusteredLaaOuis) {
                hotspotNamedSsids += hotspotKey
            }
        }
        val hotspotClusterCount = clusteredLaaOuis.size + hotspotNamedSsids.size

        val notes = ArrayList<String>()
        if (samples.isEmpty()) {
            notes += "No Wi-Fi access points in scan"
        } else {
            if (openCount > 0) notes += "$openCount open (unencrypted) network(s) nearby"
            if (legacyCount > 0) notes += "$legacyCount network(s) using legacy WEP/WPA1 security"
            if (hiddenCount > 0) notes += "$hiddenCount hidden SSID network(s)"
            if (congestedEntry != null && congestedEntry.value >= CONGESTION_NOTE_MIN_APS) {
                notes += "Channel ${congestedEntry.key.second} is crowded (${congestedEntry.value} APs)"
            }
            if (hotspotClusterCount > 0) {
                notes += "$hotspotClusterCount mobile hotspot or locally-administered AP group(s)"
            }
            if (notes.isEmpty()) {
                notes += "No notable posture anomalies observed"
            }
        }

        return WifiPostureSummary(
            totalAps = samples.size,
            openCount = openCount,
            legacyWepWpa1Count = legacyCount,
            hiddenCount = hiddenCount,
            band24Count = band24Count,
            band5Count = band5Count,
            band6Count = band6Count,
            congestedChannel = congestedEntry?.key?.second,
            congestedChannelCount = congestedEntry?.value ?: 0,
            hotspotClusterCount = hotspotClusterCount,
            notes = notes,
            updatedAtMs = nowMs,
        )
    }

    private fun classifySecurity(capabilities: String): PostureSecurity {
        val c = capabilities.uppercase()
        val hasModern = "WPA2" in c || "WPA3" in c || "RSN" in c || "SAE" in c || "OWE" in c
        val hasWep = "WEP" in c
        val hasWpa1 = WPA1_TOKEN.containsMatchIn(c)
        val hasAnyAuth = hasModern || hasWep || hasWpa1 ||
            "PSK" in c || "EAP" in c || "FT/" in c || "WAPI" in c || "OSEN" in c || "DPP" in c

        return when {
            hasModern -> PostureSecurity.MODERN
            hasWep || hasWpa1 -> PostureSecurity.LEGACY_WEP_WPA1
            !hasAnyAuth -> PostureSecurity.OPEN
            else -> PostureSecurity.MODERN
        }
    }

    private fun freqToChannel(freqMhz: Int): Int? = when (freqMhz) {
        2484 -> 14
        in 2412..2472 -> if ((freqMhz - 2407) % 5 == 0) (freqMhz - 2407) / 5 else null
        in 4900..4999 -> if ((freqMhz - 4000) % 5 == 0) (freqMhz - 4000) / 5 else null
        in 5000..5895 -> if ((freqMhz - 5000) % 5 == 0) (freqMhz - 5000) / 5 else null
        5935 -> 2
        in 5955..7115 -> if ((freqMhz - 5950) % 5 == 0) (freqMhz - 5950) / 5 else null
        else -> null
    }

    private fun locallyAdministeredOui(bssid: String): String? {
        val hex = bssid.filter { it.isLetterOrDigit() }.uppercase()
        if (hex.length < 6) return null
        val firstOctet = hex.substring(0, 2).toIntOrNull(16) ?: return null
        return if (VendorDb.isLocallyAdministered(firstOctet)) hex.substring(0, 6) else null
    }

    private fun isHotspotName(ssid: String): Boolean {
        val normalized = ssid.replace('_', ' ').replace('-', ' ')
        return HOTSPOT_HINT.containsMatchIn(normalized)
    }

    private const val LAA_CLUSTER_MIN_SIZE = 3
    private const val CONGESTION_NOTE_MIN_APS = 4
}
