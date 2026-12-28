package com.rfwatch.app.repo

import com.rfwatch.app.alerts.followerAlertDue
import com.rfwatch.app.alerts.followerHeardLongEnough
import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.FollowerScorer
import com.rfwatch.core.cs.Sighting
import com.rfwatch.core.cs.TrackerAlertGate
import com.rfwatch.core.cs.TrackerParser
import com.rfwatch.core.cs.TrackerState
import com.rfwatch.core.cs.UserPoint
import com.rfwatch.core.geo.haversineM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Runs the real tracker gate, address linker and follower scorer over synthetic journeys, with the repository's
 * wiring around them (sighting throttle, 2 min follower check, query limits, cooldowns) copied here.
 * "SIM" lines are the measurements; the assertions keep the ones that matter.
 */
class TravellingSimulationTest {
    private companion object {
        const val MIN = 60_000L
        const val HOUR = 60 * MIN
        const val AIRTAG = "02011A1EFF4C001219100102030405060708090A0B0C0D0E0F101112131415161700AA"
        const val NEAR_FIND_MY = "02011A07FF4C0012020003"
        const val SMARTTAG_LOST = "02010217165AFD120000000102030405060708C300000000000000"
        const val TILE = "0201060303EDFE"
        const val GOOGLE_NORMAL = "0201061816AAFE400102030405060708090A0B0C0D0E0F1011121314"
        const val GOOGLE_UTP = "0201061816AAFE410102030405060708090A0B0C0D0E0F1011121314"
        const val DULT_SEPARATED = "0201060516B2FC0100"
    }

    private class Radio(val everyMs: Long, val payload: String?, val address: (Long) -> String, val rssi: (Long) -> Int?, val rotates: Boolean = false) {
        /** What the app sees of the address type and of what the device is. */
        fun heardLongEnough(spanMs: Long) =
            followerHeardLongEnough("BLE", if (rotates) "5A:00:00:00:00:01" else "C4:00:00:00:00:01", known = payload != null, spanMs = spanMs)
    }
    private class Row(val rssi: Int, val t: Long, val lat: Double)
    private class Result(val tracker: List<Long>, val follower: List<Pair<Long, String>>) {
        fun firstFollower(prefix: String) = follower.firstOrNull { it.second.startsWith(prefix) }?.first
    }

    /** [metres]: distance travelled at a time. [home]: inside the Home fence. [rowCap]: read the user's own track from that many rows of all devices, as the app once did. */
    private fun run(
        endMs: Long, radios: List<Radio>, metres: (Long) -> Double, home: (Long) -> Boolean = { false }, rowCap: Int? = null,
    ): Result {
        val t0 = 1_000_000_020_000L
        val gate = TrackerAlertGate(); val ids = TrackerVirtualIds()
        val rows = ArrayList<Row>(); val minutes = ArrayList<UserPoint>(); var minuteFrom = 0; val byId = HashMap<String, ArrayList<Row>>(); val radioOf = HashMap<String, Radio>()
        val lastFollower = HashMap<String, Long>()
        val tracker = ArrayList<Long>(); val follower = ArrayList<Pair<Long, String>>()
        val parsed = radios.map { r -> r.payload?.let { TrackerParser.parse(AdvParser.fromRawAdvBytes(AdvParser.hex(it), "D0:00:00:00:00:01", -70, 0)) } }
        radios.forEachIndexed { i, r -> if (r.payload != null) assertNotNull("payload $i parses", parsed[i]) }
        for (t in 0..endMs step 2_000) {
            val lat = -37.0 + metres(t) / 111_195.0
            radios.forEachIndexed { i, r ->
                if ((t + i * 2_000L) % r.everyMs != 0L) return@forEachIndexed
                val rssi = r.rssi(t) ?: return@forEachIndexed
                val id = r.address(t)
                Row(rssi, t0 + t, lat).let { rows += it; byId.getOrPut(id) { ArrayList() } += it }; radioOf[id] = r
                val m = parsed[i] ?: return@forEachIndexed
                val key = ids.resolve(id, rssi, t0 + t, m)
                if (!home(t) && m.state == TrackerState.SEPARATED && gate.shouldAlert(key, t0 + t, m.confidence)) tracker += t
            }
            if (t == 0L || t % (2 * MIN) != 0L) continue
            val now = t0 + t; val since = now - 3 * HOUR
            rows.subList(minuteFrom, rows.size).groupBy { it.t / MIN }.values.forEach { b ->
                minutes += UserPoint(b.map { it.lat }.average(), 144.0, b.map { it.t }.average().toLong())
            }
            minuteFrom = rows.size
            val points = if (rowCap == null) minutes.filter { it.timestampMs >= since } else rows.takeLast(rowCap).map { UserPoint(it.lat, 144.0, it.t) }
            fun user(from: Long, to: Long) = FollowerScorer.reduceUserTrack(points.filter { it.timestampMs in from..to })
            if (user(since, now).zipWithNext().sumOf { (a, b) -> haversineM(a.lat, a.lon, b.lat, b.lon) } < FollowerScorer.MIN_USER_TRAVEL_M) continue
            byId.entries.mapNotNull { (id, all) ->
                val recent = all.filter { it.t >= since }
                if (recent.size >= 3 && recent.last().t - recent.first().t >= FollowerScorer.MIN_SPAN_MS) Triple(id, recent.size, recent) else null
            }.filter { (_, _, recent) -> recent.maxOf { it.lat } - recent.minOf { it.lat } > 0.003 }
                .sortedWith(compareByDescending<Triple<String, Int, List<Row>>> { it.third.last().t }.thenByDescending { it.second }).take(40).forEach { (id, _, recent) ->
                val s = byId.getValue(id).takeLast(500).map { Sighting(it.lat, 144.0, it.t, it.rssi) }
                val score = FollowerScorer.score(id, s, user(s.first().timestampMs, s.last().timestampMs))
                if (score.isFollower && radioOf.getValue(id).heardLongEnough(recent.last().t - recent.first().t) &&
                    followerAlertDue(now, lastFollower[id], byId.getValue(id).last().t, 30 * MIN)) { lastFollower[id] = now; follower += t to id }
            }
        }
        return Result(tracker, follower)
    }
    private fun report(s: String) = println("SIM $s")
    private fun mins(t: Long?) = t?.let { "${it / MIN} min" } ?: "never"

    /** Moves at speed (m/s) between two times, otherwise still. */
    private fun trip(from: Long, to: Long, speed: Double) = { t: Long -> (t.coerceIn(from, to) - from) / 1000.0 * speed }
    private fun rotating(name: String, periodMs: Long, offset: Long = 0) = { t: Long -> "$name-${(t + offset) / periodMs}" }
    private fun near(r: Random, base: Int, loss: Double = 0.2) = { _: Long -> if (r.nextDouble() < loss) null else base + r.nextInt(-8, 9) }

    /** Roadside radios, each heard for about 12 s while moving. */
    private fun passing(r: Random, count: Int, moving: (Long) -> Boolean) =
        List(count) { i -> Radio(4_000, null, { t -> "road-$i-${t / 12_000}" }, { t -> if (moving(t)) -70 - r.nextInt(25) else null }) }

    private fun phone(r: Random, i: Int, payload: String?) =
        Radio(10_000, payload, rotating("phone$i", 15 * MIN, r.nextLong(15 * MIN)), near(r, -60 - r.nextInt(30)), rotates = true)

    // ---- False alarms ----

    @Test fun ownThingsOnAnOrdinaryWorkday() {
        val r = Random(1)
        // From midnight: home until 8:00, 30 min drive, work, 30 min drive back at 17:30, home.
        val out = 8 * HOUR; val back = 17 * HOUR + 30 * MIN; val drive = 30 * MIN
        val there = trip(out, out + drive, 14.0); val again = trip(back, back + drive, 14.0)
        val moving = { t: Long -> t in out..out + drive || t in back..back + drive }
        val atHome = { t: Long -> t < out || t > back + drive }
        val own = listOf(
            Radio(10_000, NEAR_FIND_MY, rotating("airpods", 15 * MIN), near(r, -55)),
            Radio(10_000, null, rotating("watch", 15 * MIN, 4 * MIN), near(r, -58), rotates = true),
            Radio(10_000, null, { "car" }, { t -> if (moving(t)) -60 else null }),
        )
        val neighbours = List(15) { i -> Radio(20_000, null, { "neighbour-$i" }, { t -> if (atHome(t)) -75 - r.nextInt(15) else null }) }
        val office = List(20) { i -> Radio(20_000, null, { "office-$i" }, { t -> if (t in out + drive..back) -65 - r.nextInt(20) else null }) }
        val res = run(24 * HOUR, own + neighbours + office + passing(r, 8, moving), { t -> there(t) - again(t) }, atHome)
        val who = res.follower.groupingBy { it.second.substringBefore('-') }.eachCount()
        report("workday, own AirPods, watch and car not marked mine: ${res.tracker.size} tracker, ${res.follower.size} follower alerts $who")
        assertEquals("nothing separated is nearby", 0, res.tracker.size)
        assertTrue("a parked car is not reported again and again: $who", who.getValue("car") <= 4)
        assertTrue("things that stay put never follow", who.keys.none { it == "neighbour" || it == "office" || it == "road" })
    }

    @Test fun crowdedTrain() {
        for (people in listOf(20, 60, 150)) {
            val r = Random(people)
            // 40 min ride; every phone takes a new address each 15 min at its own moment and is stored about every 10 s.
            for (earbuds in listOf(0, people / 5)) {
                val radios = List(people) { i -> phone(r, i, NEAR_FIND_MY.takeIf { i < earbuds }) }
                val res = run(50 * MIN, radios, trip(5 * MIN, 45 * MIN, 17.0))
                report("train, $people people of whom $earbuds with AirPods in use, 40 min: ${res.follower.size} follower, ${res.tracker.size} tracker alerts")
                assertEquals(0, res.tracker.size)
                if (earbuds == 0) assertTrue("phones on a train do not follow: ${res.follower.size}", res.follower.size <= 2)
            }
        }
    }

    // ---- Planted trackers ----

    private fun planted(name: String, payload: String, rotateMs: Long, base: Int): Result {
        val r = Random(9)
        // Tag already separated at 0; 20 min in a cafe, 40 min drive, then still.
        val from = 20 * MIN; val to = 60 * MIN
        val tag = Radio(2_000, payload, rotating("tag", rotateMs), near(r, base))
        val res = run(2 * HOUR, listOf(tag) + passing(r, 10) { it in from..to }, trip(from, to, 14.0))
        report("planted $name at $base dBm: tracker alert after ${mins(res.tracker.firstOrNull())} (${res.tracker.size} in 2 h), " +
            "follower alert ${mins(res.firstFollower("tag")?.minus(from))} into the drive")
        return res
    }

    @Test fun plantedTrackersAreFound() {
        val day = 24 * HOUR
        for (base in listOf(-70, -92)) {
            for ((name, payload, rotate) in listOf(
                Triple("AirTag", AIRTAG, day), Triple("SmartTag, new address every 15 min", SMARTTAG_LOST, 15 * MIN),
                Triple("DULT tag", DULT_SEPARATED, day), Triple("Google tag, unwanted-tracking frame", GOOGLE_UTP, day),
            )) {
                val first = planted(name, payload, rotate, base).tracker.firstOrNull()
                assertTrue("$name at $base: $first", first != null && first <= 6 * MIN)
            }
            planted("Google tag, normal frame, new address every 17 min", GOOGLE_NORMAL, 1_024_000, base)
            val tile = planted("Tile", TILE, day, base)
            if (base == -70) assertNotNull(tile.firstFollower("tag"))
        }
    }

    @Test fun rotatingTagIsOneTrackerNotMany() {
        val res = run(12 * HOUR, listOf(Radio(2_000, SMARTTAG_LOST, rotating("tag", 15 * MIN), near(Random(4), -70))), { 0.0 })
        report("one lost SmartTag beside you for 12 h: ${res.tracker.size} quiet tracker alerts")
        assertTrue("6 h cooldown survives rotation: ${res.tracker.size}", res.tracker.size <= 2)
    }

    @Test fun tileInTheCarAfterHoursAmongHomeDevices() {
        val leave = 2 * HOUR; val end = leave + 40 * MIN
        for (n in listOf(10, 60)) {
            val r = Random(5)
            val home = List(n) { i -> Radio(4_000, null, { "home-$i" }, { t -> if (t < leave) -70 else null }) }
            val tag = Radio(8_000, TILE, { "tag" }, { t -> if (t >= leave) -70 - r.nextInt(8) else null })
            val res = run(end, home + tag + passing(r, 10) { it >= leave }, trip(leave, end, 14.0))
            report("Tile in the car after 2 h among $n home devices: follower alert ${mins(res.firstFollower("tag")?.minus(leave))} into the drive")
        }
    }

    @Test fun oneStrayFixAtHomeDoesNotHideTheTileInTheCar() {
        val leave = 2 * HOUR; val end = leave + 40 * MIN
        for (off in listOf(300.0, 400.0)) {
            val r = Random(5)
            val home = List(60) { i -> Radio(4_000, null, { "home-$i" }, { t -> if (t < leave) -70 else null }) }
            val tag = Radio(8_000, TILE, { "tag" }, { t -> if (t >= leave) -70 - r.nextInt(8) else null })
            val drive = trip(leave, end, 14.0)
            val res = run(end, home + tag + passing(r, 10) { it >= leave }, { t -> drive(t) + if (t in HOUR..HOUR + MIN) off else 0.0 })
            val found = res.firstFollower("tag")?.minus(leave)
            report("Tile in the car after 2 h among 60 home devices, one minute of fixes $off m off: follower alert ${mins(found)} into the drive")
            assertTrue("$off m: ${mins(found)}", found != null && found <= 12 * MIN)
        }
    }

    @Test fun tagsOnACrowdedTrain() {
        for (people in listOf(60, 150, 300)) for ((name, payload, life) in listOf(Triple("Tile", TILE, 24 * HOUR), Triple("Google tag, normal frame", GOOGLE_NORMAL, 1_024_000L))) {
            for (every in listOf(10_000L, 60_000L)) {
                val r = Random(people)
                val phones = List(people) { i -> phone(r, i, null) }
                val res = run(50 * MIN, phones + Radio(every, payload, rotating("tag", life), near(r, -70)), trip(5 * MIN, 45 * MIN, 17.0))
                report("$name heard every ${every / 1000} s on a train with $people phones: follower alert ${mins(res.firstFollower("tag")?.minus(5 * MIN))} into the ride")
                assertNotNull("$name every $every among $people", res.firstFollower("tag"))
            }
        }
    }

    @Test fun walkingWithATileInBusyPlaces() {
        for (n in listOf(10, 40, 80)) {
            fun walk(cap: Int?): Long? {
                val r = Random(6)
                val crowd = List(n) { i -> Radio(4_000, null, { t -> "crowd-$i-${t / MIN}" }, { -70 - r.nextInt(20) }, rotates = true) }
                return run(90 * MIN, crowd + Radio(4_000, TILE, { "tag" }, near(r, -65)), trip(0, 90 * MIN, 1.3), rowCap = cap).firstFollower("tag")
            }
            val capped = walk(10_000); val whole = walk(null)
            report("walking 90 min with a Tile, $n others in range: follower alert after ${mins(whole)} (own track from the last 10,000 rows: ${mins(capped)})")
            assertNotNull("$n others", whole)
        }
    }
}
