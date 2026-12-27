package com.rfwatch.app.scan

import com.rfwatch.core.cs.BleAdvertisement
import com.rfwatch.core.cs.TrackerParser
import com.rfwatch.core.detect.FingerprintDb
import com.rfwatch.core.rules.RuleCategory
import com.rfwatch.core.rules.RulePacks
import com.rfwatch.core.rules.Threat
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenOffIdsTest {

    private val companies = (ScreenOffIds.coreCompanies + ScreenOffIds.extraCompanies).toSet()
    private val services = (ScreenOffIds.trackerUuids + ScreenOffIds.coreServices + ScreenOffIds.extraServices).toSet()

    @Test fun everyTrackerServiceTheParserKnowsIsHeardWithTheScreenOff() {
        val missing = (0xFC00..0xFFFF).filter { uuid ->
            fun adv(data: Map<Int, ByteArray>, uuids: Set<Int>) = BleAdvertisement(emptyMap(), data, uuids, "D0:00:00:00:00:01", -60, 0)
            val known = TrackerParser.parse(adv(emptyMap(), setOf(uuid))) != null ||
                TrackerParser.parse(adv(mapOf(uuid to byteArrayOf(0x41, 1)), emptySet())) != null
            known && uuid !in ScreenOffIds.trackerUuids
        }
        assertEquals(emptyList<String>(), missing.map { "0x%04X".format(it) })
    }

    @Test fun everyAlertingRuleIdIsHeardWithTheScreenOff() {
        val missing = RulePacks.loadBuiltin().flatMap { pack -> pack.rules.map { pack to it } }
            .filter { (_, r) -> r.threat != Threat.INFO }
            .flatMap { (_, r) ->
                r.companyIds.filter { it !in companies }.map { "${r.id} company 0x%04X".format(it) } +
                    r.serviceUuids.filter { it !in services }.map { "${r.id} service 0x%04X".format(it) }
            }
        assertEquals(emptyList<String>(), missing)
    }

    @Test fun everyAlertRowOfTheFingerprintDatabaseIsHeardWithTheScreenOff() {
        fun hex(s: String) = s.removePrefix("0x").toInt(16)
        val missing = FingerprintDb.bundled.allRows.filter { it.grade == FingerprintDb.Grade.ALERT }.filterNot { f ->
            when (f.type) {
                "ble_cid" -> hex(f.value) in companies
                "ble_svc16" -> hex(f.value) in services
                "ble_svc128" -> f.value.lowercase() in ScreenOffIds.extraServices128
                "ble_svc_combo" -> f.value.substringBefore(';').split('|').all { hex(it) in services }
                else -> true // names, address prefixes and Wi-Fi: Android cannot filter on these
            }
        }
        assertEquals(emptyList<String>(), missing.map { "${it.type} ${it.value}" })
    }
}
