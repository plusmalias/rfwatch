package com.rfwatch.core.rules

import kotlinx.serialization.Serializable

/** What a matched rule means for the user. Drives alert priority and colour. */
enum class Threat { INFO, NOTABLE, PRIORITY }

/** Which toggleable pack a rule belongs to. */
enum class RuleCategory { LAW_ENFORCEMENT, TRACKER, CAMERA_IOT, FLEET, EMERGENCY_SERVICES, ATTACK_TOOLS, DRONE }

/**
 * A single detection rule. A device matches if ANY of the populated predicates match
 * (logical OR); empty predicates are ignored. All matching is case-insensitive and the
 * OUI/company comparisons are normalised to lowercase hex without separators.
 *
 * [nameSubstrings] match only at the start of a word (start of the name, or after a character
 * that is not a letter or digit), so "ring" matches "Ring Doorbell" but not "Spring" or "Keyring".
 * A substring that itself begins with punctuation or a space matches anywhere.
 */
@Serializable
data class Rule(
    val id: String,
    val label: String,
    val threat: Threat = Threat.NOTABLE,
    /** MAC OUI prefixes, e.g. "4419b6" (first 3 octets, no separators). */
    val ouiPrefixes: List<String> = emptyList(),
    /** Regular expressions matched against Wi-Fi SSID (case-insensitive). */
    val ssidPatterns: List<String> = emptyList(),
    /** BLE manufacturer company IDs (decimal). */
    val companyIds: List<Int> = emptyList(),
    /** 16-bit service UUIDs (decimal). */
    val serviceUuids: List<Int> = emptyList(),
    /** Case-insensitive substrings matched against the advertised device name. */
    val nameSubstrings: List<String> = emptyList(),
    val note: String = "",
)

@Serializable
data class RulePack(
    val id: String,
    val name: String,
    val category: RuleCategory,
    val source: String = "",
    val version: Int = 1,
    val rules: List<Rule> = emptyList(),
)

/** A fact about a device to test rules against, assembled by the :app scan layer. */
data class DeviceFacts(
    val mac: String?,
    val ssid: String?,
    val name: String?,
    val companyIds: Set<Int> = emptySet(),
    val serviceUuids: Set<Int> = emptySet(),
    val hiddenSsid: Boolean = false,
    val rssi: Int = -100,
    /**
     * True when [mac] is known to be a random (not IEEE-assigned) address — e.g. a BLE random static /
     * private address, which can have any first octet. Such an address carries no vendor, so OUI rules
     * are skipped. Addresses with the locally-administered bit set are treated as random regardless.
     */
    val macIsRandom: Boolean = false,
)

data class RuleHit(
    val packId: String,
    val category: RuleCategory,
    val ruleId: String,
    val label: String,
    val threat: Threat,
    val matchedOn: String,
)

/**
 * Evaluates [DeviceFacts] against a set of enabled [RulePack]s. A pack contributes hits
 * only while enabled, so the UI's per-pack toggles simply filter the pack list passed in.
 */
class RuleEngine(private val packs: List<RulePack>) {

    private val nonAlnum = Regex("[^0-9a-z]")

    // SSID patterns are compiled once: evaluate() runs for every scan result, and compiling a
    // Regex per rule per advertisement dominated ingest cost. Invalid patterns never match.
    private val ssidRegexes: Map<String, Regex> = packs.asSequence()
        .flatMap { it.rules.asSequence() }
        .flatMap { it.ssidPatterns.asSequence() }
        .distinct()
        .mapNotNull { p -> runCatching { p to Regex(p, RegexOption.IGNORE_CASE) }.getOrNull() }
        .toMap()

    private fun norm(s: String) = s.lowercase().replace(nonAlnum, "")

    private val normOui = HashMap<String, String>().also { m ->
        packs.forEach { p -> p.rules.forEach { r -> r.ouiPrefixes.forEach { m[it] = norm(it) } } }
    }

    /** Locally-administered bit (0x02 of the first octet): never set in an IEEE-assigned OUI. */
    private fun localBit(hex: String): Boolean = hex.take(2).toIntOrNull(16)?.let { it and 0x02 != 0 } ?: false

    fun evaluate(facts: DeviceFacts): List<RuleHit> {
        val hits = ArrayList<RuleHit>()
        val macNorm = facts.mac?.let { norm(it) }
        for (pack in packs) {
            for (rule in pack.rules) {
                val matchedOn = matchReason(rule, facts, macNorm) ?: continue
                hits.add(RuleHit(pack.id, pack.category, rule.id, rule.label, rule.threat, matchedOn))
            }
        }
        return hits
    }

    private fun matchReason(rule: Rule, facts: DeviceFacts, macNorm: String?): String? {
        if (macNorm != null) {
            val randomMac = facts.macIsRandom || localBit(macNorm)
            rule.ouiPrefixes.firstOrNull {
                val oui = normOui[it] ?: norm(it)
                oui.isNotEmpty() && macNorm.startsWith(oui) &&
                    // A random address matches a real OUI only by chance (one in ~16 M per prefix,
                    // with ~400 prefixes and thousands of addresses a day: a steady trickle of false
                    // "Axon" / "Hikvision" hits). A rule prefix that is itself locally administered
                    // is deliberate and still applies.
                    (!randomMac || (localBit(oui) && !facts.macIsRandom))
            }?.let { return "OUI $it" }
        }
        facts.ssid?.let { ssid ->
            rule.ssidPatterns.firstOrNull { ssidRegexes[it]?.containsMatchIn(ssid) == true }
                ?.let { return "SSID ~ /$it/" }
        }
        facts.name?.let { name ->
            rule.nameSubstrings.firstOrNull { containsAtWordStart(name, it) }
                ?.let { return "name contains \"$it\"" }
        }
        rule.companyIds.firstOrNull { it in facts.companyIds }?.let { return "company 0x${it.toString(16)}" }
        rule.serviceUuids.firstOrNull { it in facts.serviceUuids }?.let { return "service 0x${it.toString(16)}" }
        return null
    }

    companion object {
        /** Case-insensitive [needle] in [hay], starting at a word boundary (see [Rule.nameSubstrings]). */
        fun containsAtWordStart(hay: String, needle: String): Boolean {
            if (needle.isEmpty()) return false
            val anywhere = !needle[0].isLetterOrDigit()
            var i = hay.indexOf(needle, 0, ignoreCase = true)
            while (i >= 0) {
                if (anywhere || i == 0 || !hay[i - 1].isLetterOrDigit()) return true
                i = hay.indexOf(needle, i + 1, ignoreCase = true)
            }
            return false
        }
    }
}
