package com.rfwatch.core.sim

import com.rfwatch.core.alerts.LawAction
import com.rfwatch.core.alerts.LawEncounterTracker
import com.rfwatch.core.cs.BleAdvertisement
import com.rfwatch.core.cs.EvilTwinDetector
import com.rfwatch.core.cs.cell.CellObservation
import com.rfwatch.core.cs.cell.CellThreatLevel
import com.rfwatch.core.cs.cell.RadioType
import com.rfwatch.core.cs.cell.StingrayDetector
import com.rfwatch.core.detect.BleCadenceAnalyzer
import com.rfwatch.core.rules.Threat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.random.Random

/** Long synthetic runs with fixed seeds: how often each detector cries wolf, and how fast it reacts. "SIM" lines are the measurements. */
class AlertRateSimulationTest {
    private fun report(s: String) = println("SIM $s")

    // ---- Police encounters: 5 s tick as in the app ----

    /** Loud alerts for hits given as (time, rssi) of one device. */
    private fun loudAlerts(hits: List<Pair<Long, Int>>, threat: Threat, endMs: Long): List<Long> {
        val t = LawEncounterTracker()
        val loud = ArrayList<Long>()
        var next = 0L
        fun tickTo(ms: Long) { while (next <= ms) { if (t.tick(next) == LawAction.ALERT) loud += next; next += 5_000 } }
        for ((ms, rssi) in hits) { tickTo(ms); if (t.onHit("d", "d", threat, rssi, ms) == LawAction.ALERT) loud += ms }
        tickTo(endMs)
        return loud
    }

    @Test fun policeCarPassingAtSpeedAlertsOnceAndEarly() {
        for (kmh in listOf(60, 100, 160)) for (advMs in listOf(100L, 1_000L)) {
            val r = Random(kmh)
            var worst = 0L
            repeat(200) {
                val v = kmh / 3.6
                val start = 1_000_000L + r.nextLong(advMs)
                // Closing from 400 m, 10 m to the side; -60 dBm at 10 m, exponent 2.5, 5 dB fading, heard above -95 dBm.
                val hits = (0..(800 / v * 1000 / advMs).toLong()).mapNotNull { i ->
                    val ms = start + i * advMs
                    val d = hypot(400 - v * i * advMs / 1000.0, 10.0)
                    val rssi = (-60 - 25 * log10(d / 10) + 5 * (r.nextDouble() - r.nextDouble())).toInt()
                    if (rssi < -95 || r.nextDouble() < 0.3) null else ms to rssi
                }
                val loud = loudAlerts(hits, Threat.PRIORITY, start + 600_000)
                assertEquals(1, loud.size)
                val closest = start + (400 / v * 1000).toLong()
                assertTrue("before the closest point", loud[0] < closest)
                worst = maxOf(worst, loud[0] - hits.first().first)
            }
            report("police pass $kmh km/h advert every $advMs ms: 1 loud alert, $worst ms after the first packet heard")
        }
    }

    @Test fun weakFixedRadioThatComesAndGoes() {
        // Heard only in fades: a fixed router at the edge of range, one Wi-Fi scan every 30 s for a 10 h day.
        for (p in listOf(0.05, 0.1, 0.2, 0.5, 0.9)) {
            val r = Random(7)
            val end = 10 * 3_600_000L
            val hits = (0 until end / 30_000).mapNotNull { if (r.nextDouble() < p) 1_000_000L + it * 30_000 to -88 else null }
            val loud = loudAlerts(hits, Threat.NOTABLE, end)
            report("weak fixed router heard in ${(p * 100).toInt()}% of scans: ${loud.size} loud police alerts in 10 h")
            assertTrue("${loud.size}", loud.size <= 20 && loud.zipWithNext().all { (a, b) -> b - a >= 30 * 60_000 })
        }
    }

    // ---- Evil twin ----

    private fun mac(r: Random, vendor: String? = null) =
        vendor?.let { "$it:%02x:%02x:%02x".format(r.nextInt(256), r.nextInt(256), r.nextInt(256)) }
            ?: "%02x:%02x:%02x:%02x:%02x:%02x".format((r.nextInt(64) shl 2) or 2, r.nextInt(256), r.nextInt(256), r.nextInt(256), r.nextInt(256), r.nextInt(256))

    private fun twinAlerts(before: List<Pair<String, String>>, after: List<Pair<String, String>>): Int {
        val d = EvilTwinDetector()
        var n = 0
        for (m in 0..60) for ((b, s) in before) if (d.observe("OurHome", b, s, m * 60_000L, -37.0, 144.0) != null) n++
        for (m in 61..1500) for ((b, s) in after) if (d.observe("OurHome", b, s, m * 60_000L, -37.0, 144.0) != null) n++
        return n
    }

    @Test fun evilTwinOnRouterSwapsMeshAndRealTwins() {
        val r = Random(3)
        val tp = "50:c7:bf"; val netgear = "a0:40:a0"
        val old = listOf(mac(r, tp) to "WPA2")
        fun rate(after: () -> List<Pair<String, String>>) = (1..200).count { twinAlerts(old, after()) > 0 } / 2
        val swap = rate { listOf(mac(r, netgear) to "WPA2") }
        val meshSame = rate { old + List(3) { mac(r, tp) to "WPA2" } }
        val meshRandom = rate { old + List(3) { mac(r) to "WPA2" } }
        val hotspot = rate { old + listOf(mac(r) to "WPA2") }
        val open = rate { old + listOf(mac(r, netgear) to "Open") }
        val clone = rate { old + listOf(mac(r, netgear) to "WPA2") }
        report("evil twin alerts: new router other maker $swap%, mesh same maker $meshSame%, mesh with unrelated local addresses $meshRandom%, " +
            "real twin: open $open%, WPA2 random address $hotspot%, WPA2 real-looking address of other maker $clone%")
        assertEquals("router replacement", 0, swap)
        assertEquals("mesh of one maker", 0, meshSame)
        assertEquals("open twin", 100, open)
        assertEquals("twin on a random address", 100, hotspot)
    }

    // ---- Cell ----

    private fun cell(radio: RadioType, id: Long, area: Int, dbm: Int, serving: Boolean) =
        CellObservation(radio, 505, 1, area, id, null, null, dbm, serving, serving, 0)

    /** The app's rule: HIGH three scans in a row over at least 18 s, scans every 6 s, 60 s cooldown. */
    private fun cellAlerts(scans: List<List<CellObservation>>): Pair<Int, Int> {
        val d = StingrayDetector()
        var run = 0; var first = 0L; var last = -1_000_000L; var alerts = 0; var high = 0
        scans.forEachIndexed { i, s ->
            val now = i * 6_000L
            if (d.analyze(s, now).level != CellThreatLevel.HIGH) { run = 0; return@forEachIndexed }
            high++
            if (run++ == 0) first = now
            if (run >= 3 && now - first >= 18_000 && now - last >= 60_000) { alerts++; last = now }
        }
        return alerts to high
    }

    private fun lte(r: Random, serving: Long, neighbours: Int) =
        listOf(cell(RadioType.LTE, serving, (serving / 50).toInt(), -80 - r.nextInt(25), true)) +
            (1..neighbours).map { cell(RadioType.LTE, serving + it, ((serving + it) / 50).toInt(), -90 - r.nextInt(20), false) }

    @Test fun ordinaryHandoversNeverRaiseAFakeTowerAlert() {
        val r = Random(5)
        // A day: 8 h still, then driving with a new cell about every 40 s and some ping-pong, for 4 h.
        var cellId = 1_000L
        val day = List(8 * 600) { lte(r, 1_000L + if (r.nextInt(20) == 0) 1 else 0, 1 + r.nextInt(5)) } +
            List(4 * 600) { if (r.nextInt(7) == 0) cellId += r.nextInt(3); lte(r, cellId, r.nextInt(6)) }
        val (alerts, high) = cellAlerts(day)
        report("cell: ordinary day with 4 h driving: $alerts alerts, $high HIGH scans of ${day.size}")
        assertEquals(0, alerts)
    }

    @Test fun fakeTowersByStrength() {
        for (dbm in listOf(-40, -60, -80)) for (radio in listOf(RadioType.GSM, RadioType.LTE)) {
            val r = Random(6)
            val scans = List(100) { lte(r, 1_000, 3) } + List(100) { listOf(cell(radio, 777, 9, dbm, true)) }
            val (alerts, high) = cellAlerts(scans)
            report("cell: forced onto a lone unknown $radio cell at $dbm dBm for 10 min: $alerts alerts, $high HIGH scans")
        }
    }

    // ---- Bluetooth pop-up floods ----

    @Test fun crowdOfEarbudsIsNotAFloodButASpammerIs() {
        fun adv(a: String, rssi: Int, t: Long, cid: Int, d: ByteArray) = BleAdvertisement(mapOf(cid to d), emptyMap(), emptySet(), a, rssi, t)
        val airpods = byteArrayOf(0x07, 0x19, 0x01, 0x0E, 0x20)
        for (n in listOf(10, 30, 60, 120)) {
            val r = Random(n)
            val a = BleCadenceAnalyzer()
            val rssi = IntArray(n) { -55 - r.nextInt(40) }
            var alerts = 0
            // One hour; each case advertises for about 10 s when opened or worn, a tenth of them at any time.
            for (s in 0 until 3600) for (i in 0 until n) if ((s / 10 * 7919 + i * 104729) % 10 == 0) {
                val m = "4A:00:00:%02X:%02X:%02X".format(s / 900, i / 256, i % 256)
                alerts += a.observe(m, s * 1000L + i, rssi[i] + r.nextInt(5), adv(m, rssi[i], s * 1000L + i, 0x004C, airpods)).size
            }
            report("BLE flood: crowd of $n earbud cases for 1 h: $alerts alerts")
            if (n <= 60) assertEquals(0, alerts)
        }
        val a = BleCadenceAnalyzer()
        val r = Random(1)
        val first = (0 until 600).first { i ->
            a.observe(mac(r).uppercase(), i * 100L, -60 - r.nextInt(6), adv("x", -60, i * 100L, 0x004C, airpods)).isNotEmpty()
        }
        report("BLE flood: spammer sending 10 addresses/s found after ${first * 100} ms")
        assertTrue(first <= 30)
    }
}
