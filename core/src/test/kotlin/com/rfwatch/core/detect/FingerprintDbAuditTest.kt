package com.rfwatch.core.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FingerprintDbAuditTest {

    @Test
    fun everyBundledRowParsesAndEveryRegexCompiles() {
        val text = FingerprintDb::class.java.getResourceAsStream("/hunt/fingerprints.tsv")!!.bufferedReader().use { it.readText() }
        val dataLines = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.toList()
        assertEquals("rows were dropped while parsing", dataLines.size, FingerprintDb.bundled.size)
        val badRegex = FingerprintDb.bundled.allRows.filter { it.type == "ble_name" || it.type == "wifi_ssid" }
            .mapNotNull { f -> runCatching { Regex(f.value, RegexOption.IGNORE_CASE) }.exceptionOrNull()?.let { "${f.label}: ${f.value}" } }
        assertTrue(badRegex.joinToString("\n"), badRegex.isEmpty())
        val badOui = FingerprintDb.bundled.allRows.filter { it.type == "mac_oui" && !Regex("[0-9A-Fa-f]{2}([:-]?[0-9A-Fa-f]{2}){2}").matches(it.value) }
        assertTrue("$badOui", badOui.isEmpty())
    }

    @Test
    fun malformedRowsAreSkippedNotFatal() {
        val db = FingerprintDb.parse(
            "# c\r\nmac_oui\t00:25:DF\tpolice\tAxon\tALERT\r\nmac_oui\t11:22:33\tx\ty\tBOGUS\nshort\trow\n",
        )
        assertEquals(1, db.size)
    }

    @Test
    fun ouiMatchingIgnoresSeparatorsAndCase() {
        val db = FingerprintDb.parse("mac_oui\t00-25-df\tpolice\tAxon\tALERT\n")
        assertEquals(1, db.matchWifi("00:25:DF:11:22:33", null).size)
        assertEquals(1, db.matchWifi("0025df112233", null).size)
        assertEquals(1, db.matchBle("00-25-DF-11-22-33", true, emptyList(), emptyList(), null).size)
        assertEquals(0, db.matchBle("00:25:DF:11:22:33", false, emptyList(), emptyList(), null).size)
        assertEquals("MAC prefix 00:25:DF", db.matchWifi("00:25:df:11:22:33", null).single().evidence)
    }
}
