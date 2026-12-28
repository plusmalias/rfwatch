package com.rfwatch.core.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every bundled rule pack must load, compile and be unambiguous. */
class RulePackValidationTest {

    private val packs = RulePacks.loadBuiltin()

    @Test
    fun everyPackOnDiskIsLoadedAndNamedAfterItsFile() {
        val dir = RulePacks::class.java.getResource("/rules/")?.toURI()?.let(::File)
        if (dir != null && dir.isDirectory) {
            val onDisk = dir.listFiles { f -> f.name.endsWith(".json") }!!.map { it.nameWithoutExtension }.toSet()
            assertEquals("a pack file is not in RulePacks.BUILTIN_IDS", onDisk, RulePacks.BUILTIN_IDS.toSet())
        }
        assertEquals(RulePacks.BUILTIN_IDS, packs.map { it.id })
        assertEquals("pack categories must be distinct", packs.size, packs.map { it.category }.toSet().size)
    }

    @Test
    fun ruleIdsAreUniqueWithinAndAcrossPacks() {
        val all = packs.flatMap { p -> p.rules.map { p.id to it.id } }
        val dups = all.groupBy { it.second }.filterValues { it.size > 1 }
        assertTrue("duplicate rule ids: $dups", dups.isEmpty())
        all.forEach { (pack, id) -> assertTrue("$pack has a blank rule id", id.isNotBlank()) }
    }

    @Test
    fun everySsidPatternCompiles() {
        val bad = packs.flatMap { p -> p.rules.flatMap { r -> r.ssidPatterns.mapNotNull { pat ->
            runCatching { Regex(pat, RegexOption.IGNORE_CASE) }.exceptionOrNull()?.let { "${p.id}/${r.id}: /$pat/ ${it.message}" }
        } } }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun predicatesAreWellFormed() {
        for (p in packs) for (r in p.rules) {
            val where = "${p.id}/${r.id}"
            assertTrue("$where has no predicates", r.ouiPrefixes.isNotEmpty() || r.ssidPatterns.isNotEmpty() ||
                r.companyIds.isNotEmpty() || r.serviceUuids.isNotEmpty() || r.nameSubstrings.isNotEmpty())
            assertTrue("$where has a blank label", r.label.isNotBlank())
            r.ouiPrefixes.forEach { assertTrue("$where OUI '$it' is not 6 lower-case hex", Regex("[0-9a-f]{6}").matches(it)) }
            assertEquals("$where duplicate OUIs", r.ouiPrefixes.size, r.ouiPrefixes.toSet().size)
            r.companyIds.forEach { assertTrue("$where company id $it out of range", it in 0..0xFFFF) }
            r.serviceUuids.forEach { assertTrue("$where service uuid $it out of range", it in 0..0xFFFF) }
            r.nameSubstrings.forEach {
                assertTrue("$where name substring '$it' is too short to be specific", it.length >= 3)
                assertEquals("$where name substring '$it' must be lower case", it.lowercase(), it)
            }
            r.ssidPatterns.forEach { assertFalse("$where SSID pattern matches everything", Regex(it, RegexOption.IGNORE_CASE).containsMatchIn("")) }
        }
    }

    @Test
    fun everyPredicateMatchesItsOwnRule() {
        val engine = RuleEngine(packs)
        for (p in packs) for (r in p.rules) {
            r.ouiPrefixes.forEach { oui ->
                val mac = oui.chunked(2).joinToString(":") + ":00:00:01"
                assertTrue("${r.id} OUI $oui", engine.evaluate(DeviceFacts(mac, null, null)).any { it.ruleId == r.id })
            }
            r.nameSubstrings.forEach { n ->
                assertTrue("${r.id} name '$n'", engine.evaluate(DeviceFacts(null, null, n.uppercase() + "-01")).any { it.ruleId == r.id })
            }
            r.companyIds.forEach { c -> assertTrue(engine.evaluate(DeviceFacts(null, null, null, companyIds = setOf(c))).any { it.ruleId == r.id }) }
            r.serviceUuids.forEach { u -> assertTrue(engine.evaluate(DeviceFacts(null, null, null, serviceUuids = setOf(u))).any { it.ruleId == r.id }) }
        }
    }

    @Test
    fun ordinaryNamesDoNotTripRules() {
        val engine = RuleEngine(packs)
        val everyday = listOf(
            "Bruce's AirPods", "Lucas iPhone", "Pierce's Galaxy S24", "Spring Speaker", "Keyring", "Oura Ring",
            "Ringo's Watch", "Bring It", "Anemone", "Nemo's iPad", "Galaxy Buds2", "My Car",
        )
        for (n in everyday) {
            val hits = engine.evaluate(DeviceFacts("a4:83:e7:12:34:56", n, n))
                .filter { it.threat != Threat.INFO }
            assertTrue("'$n' matched $hits", hits.isEmpty())
        }
    }
}

class RuleEngineAuditTest {
    private val engine = RuleEngine(RulePacks.loadBuiltin())

    @Test
    fun randomAddressesNeverMatchOuiRules() {
        // 44:19:B6 is Hikvision. With the locally-administered bit set (46:...) it is a random address.
        assertTrue(engine.evaluate(DeviceFacts("44:19:B6:00:00:01", null, null)).any { it.ruleId == "hikvision" })
        assertTrue(engine.evaluate(DeviceFacts("46:19:B6:00:00:01", null, null)).none { it.ruleId == "hikvision" })
        // A BLE random-static address can have any first octet; the scanner says so via macIsRandom.
        assertTrue(engine.evaluate(DeviceFacts("44:19:B6:00:00:01", null, null, macIsRandom = true)).none { it.ruleId == "hikvision" })
        // Other predicates still apply to random addresses.
        assertTrue(engine.evaluate(DeviceFacts("46:19:B6:00:00:01", null, "Hikvision DS-2CD", macIsRandom = true)).any { it.ruleId == "hikvision" })
    }

    @Test
    fun namesMatchOnlyAtWordStart() {
        assertTrue(RuleEngine.containsAtWordStart("My Ring Doorbell", "ring doorbell"))
        assertTrue(RuleEngine.containsAtWordStart("TASER_X2 ", "x2 "))
        assertTrue(RuleEngine.containsAtWordStart("HIK-IPC-123", "ipc-"))
        assertTrue(RuleEngine.containsAtWordStart("Flipper Zero", "flipper "))
        assertFalse(RuleEngine.containsAtWordStart("Spring", "ring"))
        assertFalse(RuleEngine.containsAtWordStart("Taxis", "axis"))
        assertTrue(RuleEngine.containsAtWordStart("xx (camera)", "camera"))
        assertFalse(RuleEngine.containsAtWordStart("anything", ""))
    }
}
