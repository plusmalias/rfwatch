package com.rfwatch.core.sim

import com.rfwatch.core.cs.cell.CellAlertGate
import com.rfwatch.core.cs.cell.CellObservation
import com.rfwatch.core.cs.cell.CellThreatLevel
import com.rfwatch.core.cs.cell.RadioType
import com.rfwatch.core.cs.cell.StingrayDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Whole made-up days (16 h, a reading every 6 s) in a country that still has 2G, through the detector and the alert
 * rule the app runs. How often towers list no neighbours, how long calls last and so on are assumptions, not
 * measurements from phones. "SIM" lines are the results.
 */
class CellAlertDaysTest {
    private class Step(val scan: List<CellObservation>, val lat: Double?, val inCall: Boolean = false)
    private val lon = -1.5
    private val LAST_PLACE_KEPT_MS = 2 * 60_000L

    private fun cell(radio: RadioType, id: Long, dbm: Int, serving: Boolean, mnc: Int = 10) =
        CellObservation(radio, 234, mnc, (id / 50).toInt(), id, null, null, dbm, serving, serving, 0)

    private inner class Day(val r: Random, val gps: Boolean) {
        val steps = ArrayList<Step>()
        var pos = 52.0
        var tower = 1_000L
        fun min(from: Int, to: Int) = r.nextInt(from, to + 1) * 10

        fun lteScan(dbm: Int, mnc: Int = 10) = listOf(cell(RadioType.LTE, tower, dbm, true, mnc)) +
            List(1 + r.nextInt(4)) { cell(RadioType.LTE, tower + 1 + it, dbm - 5 - r.nextInt(10), false, mnc) }
        fun gsmScan(id: Long, dbm: Int, lone: Boolean, mnc: Int = 10) = listOf(cell(RadioType.GSM, id, dbm, true, mnc)) +
            if (lone) emptyList() else List(1 + r.nextInt(4)) { cell(RadioType.GSM, id + 1 + it, dbm - 8, false, mnc) }
        fun add(scan: List<CellObservation>, call: Boolean = false) { steps += Step(scan, if (gps) pos else null, call) }

        fun still(n: Int, dbm: Int = -92) = repeat(n) { add(lteScan(dbm + r.nextInt(-6, 7))) }
        /** Calls carried on 2G, some towers without neighbours, the phone slow to go back to 4G. */
        fun call() {
            val gsm = 50_000L + tower * 10 + r.nextInt(4); val lone = r.nextBoolean(); val dbm = -60 - r.nextInt(30)
            repeat(min(1, 20)) { add(gsmScan(gsm, dbm, lone), call = true) }
            repeat(r.nextInt(0, 6)) { add(gsmScan(gsm, dbm, lone)) }
        }
        /** A lift or basement: 4G gone from one reading to the next, a faint 2G tower left. */
        fun basement() {
            val gsm = 60_000L + r.nextInt(500); val lone = r.nextInt(3) > 0; val base = -98 - r.nextInt(10)
            repeat(min(3, 25)) { add(gsmScan(gsm, base + r.nextInt(-2, 3), lone)) }
        }
        /** Train or car at [mps], a new tower every 1 to 2 km, 2G only for the share [gap] of them. */
        fun ride(n: Int, mps: Double, gap: Double) {
            var left = 0; var gsm = false; var lone = false; var dbm = -90
            repeat(n) {
                pos += mps * 6 / 111_000
                if (left-- <= 0) { left = (r.nextInt(1_000, 2_000) / (mps * 6)).toInt(); tower += 7; gsm = r.nextDouble() < gap; lone = r.nextBoolean(); dbm = -75 - r.nextInt(25) }
                add(if (gsm) gsmScan(90_000L + tower, dbm, lone) else lteScan(dbm - 5))
            }
        }
        fun freezePlaces() {
            val every = (LAST_PLACE_KEPT_MS / 6_000L).toInt()
            for (i in steps.indices) steps[i] = steps[i].let { Step(it.scan, steps[i - i % every].lat, it.inCall) }
        }
        fun village2g(n: Int) { val g = 90_000L + r.nextInt(900); val lone = r.nextBoolean(); val d = -70 - r.nextInt(20); repeat(n) { add(gsmScan(g, d, lone)) } }
    }

    private class Result(val alertDays: Int, val alerts: Int, val high: Int)

    private fun run(days: Int, gps: Boolean, restarts: Boolean = false, build: Day.() -> Unit): Result {
        var alertDays = 0; var alerts = 0; var high = 0
        repeat(days) { n ->
            val day = Day(Random(n), gps).apply(build)
            var d = StingrayDetector(); var gate = CellAlertGate(); var today = 0
            day.steps.forEachIndexed { i, s ->
                if (restarts && i % 1_200 == 1_199) { d = StingrayDetector(); gate = CellAlertGate() }
                val a = d.analyze(s.scan, i * 6_000L, s.lat, s.lat?.let { lon }, s.inCall)
                if (a.level == CellThreatLevel.HIGH) high++
                if (gate.onAssessment(a, i * 6_000L)) today++
            }
            alerts += today; if (today > 0) alertDays++
        }
        return Result(alertDays, alerts, high)
    }

    private val ordinary: Map<String, Day.() -> Unit> = mapOf(
        "city day, 8 calls on 2G" to { repeat(8) { still(min(60, 110)); call() } },
        "commuter day by train, 2G gaps" to { still(3_000); ride(600, 35.0, 0.25); still(3_000); call(); ride(600, 35.0, 0.25); still(2_000) },
        "country drive, stops in 2G villages" to { still(2_000); repeat(4) { ride(500, 22.0, 0.4); village2g(min(10, 60)) }; still(1_500) },
        "basements and lifts" to { repeat(6) { still(min(60, 120)); basement() } },
        "weak 4G at home that keeps falling back" to { repeat(40) { still(min(5, 15), -114); village2g(min(1, 10)) } },
        "abroad, moves between operators" to { repeat(12) { still(min(20, 60)); repeat(min(2, 20)) { add(gsmScan(70_000, -80, true, mnc = 20)) } } },
    )

    @Test fun ordinaryDaysRaiseNoFakeTowerAlert() {
        for ((name, day) in ordinary) for (gps in listOf(true, false)) for (restarts in listOf(false, true)) {
            val x = run(100, gps, restarts, day)
            println("SIM cell days: $name, ${if (gps) "place known" else "no place"}${if (restarts) ", restarted every 2 h" else ""}: ${x.alerts} alerts on ${x.alertDays} of 100 days, ${x.high} HIGH readings")
            assertEquals("$name gps=$gps restarts=$restarts", 0, x.alerts)
        }
    }

    /**
     * The app keeps the last position for a while after the phone stops getting new ones, so underground or in a train
     * carriage the phone seems to stand still. Here a new position gets through only every [LAST_PLACE_KEPT_MS].
     */
    @Test fun aPositionThatStopsUpdatingRaisesNothing() {
        for (name in listOf("commuter day by train, 2G gaps", "country drive, stops in 2G villages")) {
            val x = run(100, true) { ordinary.getValue(name)(); freezePlaces() }
            println("SIM cell days: $name, position up to 2 min old: ${x.alerts} alerts on ${x.alertDays} of 100 days, ${x.high} HIGH readings")
            assertEquals(name, 0, x.alerts)
        }
    }

    /** What this can't tell from a fake tower: 4G fails where the phone lies still and a 2G tower it never used takes over. */
    @Test fun a4gFaultLooksLikeAFakeTower() {
        val lone = run(100, true) { still(2_000); repeat(300) { add(gsmScan(77_000, -75, true)) }; still(500) }
        val listed = run(100, true) { still(2_000); repeat(300) { add(gsmScan(77_000, -75, false)) }; still(500) }
        println("SIM cell days: 30 min 4G fault: 2G tower without neighbours ${lone.alerts} alerts in 100 faults, with neighbours ${listed.alerts}")
        assertEquals(100, lone.alerts); assertEquals(0, listed.alerts)
    }

    @Test fun aLoneFakeTowerThatHoldsThePhoneAlertsOnce() {
        for (gps in listOf(true, false)) for (dbm in listOf(-51, -65, -80, -92)) {
            val x = run(100, gps) { still(1_000); repeat(200) { add(gsmScan(77_000, dbm, true)) }; still(500) }
            println("SIM cell days: lone fake 2G tower for 20 min at $dbm dBm, ${if (gps) "place known" else "no place"}: found on ${x.alertDays} of 100 days, ${x.alerts} alerts")
            assertEquals(100, x.alertDays); assertEquals(100, x.alerts)
        }
    }

    @Test fun fakeTowersThisMisses() {
        val short = run(100, true) { still(1_000); repeat(8) { add(gsmScan(77_000, -60, true)) }; still(500) }
        val twoMinutes = run(100, true) { still(1_000); repeat(20) { add(gsmScan(77_000, -60, true)) }; still(500) }
        val fourG = run(100, true) { still(1_000); repeat(200) { add(listOf(cell(RadioType.LTE, 77_000, -60, true))) }; still(500) }
        val neighbours = run(100, true) { still(1_000); repeat(200) { add(gsmScan(77_000, -60, false)) }; still(500) }
        val duringCall = run(100, true) { still(1_000); repeat(50) { add(gsmScan(77_000, -60, true), call = true) }; still(500) }
        println("SIM cell days: missed: 48 s visit ${short.alertDays}, 2 min visit ${twoMinutes.alertDays}, 4G fake tower ${fourG.alertDays}, 2G one with neighbours ${neighbours.alertDays}, only during a call ${duringCall.alertDays} of 100 found")
        assertTrue(listOf(short, twoMinutes, fourG, neighbours, duringCall).all { it.alerts == 0 })
    }
}
