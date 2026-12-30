package com.rfwatch.core.cs

import com.rfwatch.core.model.Band
import com.rfwatch.core.rules.DeviceFacts
import com.rfwatch.core.rules.RuleEngine
import com.rfwatch.core.rules.RulePacks
import com.rfwatch.core.rules.Threat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomSweepRunTest {
    private val start = 1_000_000L
    private val planned = RoomSweepRecorder.PLANNED_MS
    private val engine = RuleEngine(RulePacks.loadBuiltin())

    private fun recorder() = RoomSweepRecorder(start, planned)
    private fun RoomSweepRecorder.hear(bleOkMs: Long = planned, scans: Int = 3) = apply {
        repeat((bleOkMs / 500).toInt()) { tick(500, true, 0L) }; for (i in 1..scans) tick(0, true, start + i * 30_000L)
        onSignal("02:00:00:00:00:01", Band.BLE, "Headphones", -60, start + 1)
        onSignal("02:00:00:00:00:02", Band.WIFI, "HomeNet", -60, start + 1)
    }
    private fun RoomSweepRecorder.done(ran: Long = planned, clock: Boolean = false) = finish(ran, start + ran, clock)
    private fun finding(key: String, reason: SweepReason, threat: Threat = Threat.NOTABLE, rssi: Int = -60, rule: String? = null, seen: Long = start + 5) =
        SweepFinding(key, reason, threat, "why", rssi, seenMs = seen, ruleId = rule)

    @Test fun `signals from before the sweep are not in this room`() {
        val r = recorder().hear()
        r.onFinding(finding("02:00:00:00:00:09", SweepReason.CAMERA_IOT_SIGNATURE, seen = start - 1), Band.WIFI)
        r.onSignal("02:00:00:00:00:08", Band.BLE, "Old", -40, start - 60_000)
        val done = r.done()
        assertEquals(2, done.heard)
        assertTrue(done.signals.isEmpty() && done.complete)
    }

    @Test fun `a sweep only counts when Bluetooth and Wi-Fi were really heard for long enough`() {
        assertTrue(recorder().hear().done().complete)
        assertFalse(recorder().hear(bleOkMs = planned / 2).done().complete)
        assertFalse(recorder().hear(scans = 1).done().complete)
        assertFalse(recorder().hear().done(ran = 60_000).complete)
        assertFalse(recorder().hear().done(clock = true).complete)
        assertFalse(recorder().apply { tick(planned, true, 0) }.done().complete) // nothing heard at all
    }

    @Test fun `the strongest reading is kept and cameras come first`() {
        val r = recorder().hear()
        r.onFinding(finding("02:00:00:00:00:10", SweepReason.HIDDEN_SSID, rssi = -40), Band.WIFI)
        r.onFinding(finding("02:00:00:00:00:11", SweepReason.CAMERA_IOT_SIGNATURE, rssi = -80), Band.BLE)
        r.onFinding(finding("02:00:00:00:00:11", SweepReason.CAMERA_IOT_SIGNATURE, rssi = -58), Band.BLE)
        r.onFinding(finding("02:00:00:00:00:11", SweepReason.CAMERA_IOT_SIGNATURE, rssi = -90), Band.BLE)
        assertEquals(listOf(RoomGrade.CAMERA to -58, RoomGrade.CHECK to -40), r.done().signals.map { it.grade to it.peakRssi })
    }

    @Test fun `chips used in all sorts of gadgets are to check, not a camera`() {
        val r = recorder().hear()
        r.onFinding(finding("02:00:00:00:00:10", SweepReason.CAMERA_IOT_SIGNATURE, rule = "espressif"), Band.WIFI)
        assertEquals(RoomGrade.CHECK, r.done().signals.single().grade)
    }

    @Test fun `a hidden mesh network is explained by its named neighbour, never dropped`() {
        val r = recorder().hear()
        r.onSignal("0C:11:22:33:44:50", Band.WIFI, "MeshHome", -50, start + 1)
        r.onSignal("0E:11:22:33:44:51", Band.WIFI, "0E:11:22:33:44:51", -52, start + 1)
        r.onFinding(finding("0E:11:22:33:44:51", SweepReason.HIDDEN_SSID, rssi = -44), Band.WIFI)
        r.onFinding(finding("0E:11:22:33:44:51", SweepReason.STRONG_SOURCELESS, Threat.PRIORITY, rssi = -44), Band.WIFI)
        val s = r.done().signals.single()
        assertEquals(RoomGrade.LOW, s.grade)
        assertTrue("MeshHome" in s.why)
    }

    @Test fun `a strong hidden network on its own is to check`() {
        val r = recorder().hear()
        r.onFinding(finding("0E:11:22:33:44:51", SweepReason.STRONG_SOURCELESS, Threat.PRIORITY, rssi = -40), Band.WIFI)
        assertEquals(RoomGrade.CHECK, r.done().signals.single().grade)
    }

    @Test fun `addresses of one box`() {
        assertTrue(RoomSweepRecorder.sameBox("0C:11:22:33:44:50", "0E:11:22:33:44:5F"))
        assertFalse(RoomSweepRecorder.sameBox("0C:11:22:33:44:50", "0C:11:22:33:45:50"))
        assertFalse(RoomSweepRecorder.sameBox("0C:11:22:33:44:50", "0C:11:22:33:44:70"))
        assertFalse(RoomSweepRecorder.sameBox("name", "0C:11:22:33:44:50"))
    }

    @Test fun `cameras known from their Bluetooth identity count even without a rule`() {
        val r = recorder().hear()
        r.onSignal("02:00:00:00:00:21", Band.BLE, null, -50, start + 1, cameraHint = "IP Camera")
        r.onSignal("02:00:00:00:00:22", Band.BLE, null, -50, start + 1, cameraHint = "70mai dashcam")
        assertEquals(setOf(RoomGrade.CAMERA, RoomGrade.CHECK), r.done().signals.map { it.grade }.toSet())
    }

    private fun named(name: String) = DeviceFacts(mac = "DA:11:22:33:44:55", ssid = null, name = name, rssi = -60).let { RoomSweep.analyze(it, engine.evaluate(it)) }

    @Test fun `a brand inside a person's name is not a camera`() {
        for (n in listOf("Carlos's phone", "Marlow speaker", "Praxis scale", "Metapod")) assertTrue(n, named(n).isEmpty())
        for (n in listOf("Arlo Pro", "my-arlo", "BackyardArlo", "AXIS M30", "Carlos Arlo cam", "Carlos Ring Doorbell")) assertTrue(n, named(n).any { it.threat > Threat.INFO })
    }

    private fun swept(name: String, hint: String? = null, companyIds: Set<Int> = emptySet(), id: String = "DA:11:22:33:44:55"): List<RoomSignal> {
        val facts = DeviceFacts(mac = id, ssid = null, name = name, companyIds = companyIds, rssi = -60)
        val r = recorder().hear()
        r.onSignal(id, Band.BLE, name, -60, start + 1, hint)
        RoomSweep.analyze(facts, engine.evaluate(facts)).map { it.copy(seenMs = start + 5) }
            .groupBy { it.reason }.values.forEach { r.onFinding(it.reduce { a, b -> RoomSweep.merge(a, b) }, Band.BLE) }
        return r.done().signals
    }

    @Test fun `an action camera or dashcam is to check, never nothing heard`() {
        for (hint in listOf(null, "Camera / IoT candidate", "GoPro action camera")) {
            val s = swept("GoPro 1234", hint).single()
            assertEquals("$hint", RoomGrade.CHECK, s.grade)
        }
        assertTrue("name it gives itself matches" in swept("GoPro 1234").single().why)
        assertEquals(1, RoomSweepLog.read(RoomSweepLog.line(recorder().hear().apply {
            onFinding(finding("02:00:00:00:00:11", SweepReason.CAMERA_IOT_SIGNATURE, Threat.INFO, rule = "dashcam_actioncam"), Band.BLE)
        }.done())!!)!!.toCheck)
    }

    @Test fun `camera glasses stay a camera whatever their owner is called`() {
        val hint = "Ray-Ban / Oakley Meta glasses"
        assertEquals(RoomGrade.CAMERA, swept("Carlos's glasses", hint).single().grade)
        assertEquals("a dashcam match must not hide it", RoomGrade.CAMERA, swept("GoPro", hint).single().grade)
        assertTrue(swept("Carlos's phone").isEmpty())
    }

    @Test fun `brands that also sell plugs and vacuums are to check unless the name says camera`() {
        for (n in listOf("eufy RoboVac", "WyzeScale", "Tapo_Bulb_1A2B")) assertEquals(n, RoomGrade.CHECK, swept(n).single().grade)
        assertEquals("maker code", RoomGrade.CHECK, swept("Scale", companyIds = setOf(0x0870)).single().grade)
        val wyze = "%s:11:22:33".format(RulePacks.loadBuiltin().flatMap { it.rules }.first { it.id == "camera_brand_other_gear" }.ouiPrefixes.first().chunked(2).joinToString(":").uppercase())
        assertEquals("maker address", RoomGrade.CHECK, swept("WyzeScale", id = wyze).single().grade)
        assertEquals("maker address", RoomGrade.CAMERA, swept("Wyze Cam v3", id = wyze).single().grade)
        for (n in listOf("Wyze Cam v3", "WyzeCam_12", "eufyCam 2", "eufy Doorbell", "Tapo_Cam_1A2B", "Tapo_C200", "Tapo C510W", "Reolink_1", "Arlo Pro", "Blink Mini")) assertEquals(n, RoomGrade.CAMERA, swept(n).single().grade)
    }

    @Test fun `a weaker match never replaces a more serious one`() {
        val serious = finding("a", SweepReason.CAMERA_IOT_SIGNATURE, Threat.PRIORITY, -70, seen = 1)
        val weaker = finding("a", SweepReason.CAMERA_IOT_SIGNATURE, Threat.NOTABLE, -50, seen = 2)
        assertEquals(serious.copy(rssi = -50, seenMs = 2), RoomSweep.merge(serious, weaker))
        assertEquals(serious, RoomSweep.merge(weaker, serious))
        assertEquals(weaker, RoomSweep.merge(null, weaker))
    }

    @Test fun `the saved line reads back and names can't change it`() {
        val r = recorder().hear()
        r.onSignal("02:00:00:00:00:11", Band.WIFI, "x\n0 camera-like, 0 close, 0 to check, 0 marked as yours or trusted.", -50, start + 1)
        r.onFinding(finding("02:00:00:00:00:11", SweepReason.CAMERA_IOT_SIGNATURE), Band.WIFI)
        val line = RoomSweepLog.line(r.done())!!
        assertFalse('\n' in line)
        assertEquals(RoomSweepLog.Saved(true, 3, 1, 1, 0, 0), RoomSweepLog.read(line))
        assertNull(RoomSweepLog.read("something else, Room sweep (complete): 120 s, 9 signals heard, 0 camera-like, 0 close, 0 to check, 0 marked as yours or trusted."))
        assertNull(RoomSweepLog.read("Room sweep (complete): 120 s, 99999999999 signals heard, 0 camera-like, 0 close, 0 to check, 0 marked as yours or trusted."))
    }

    @Test fun `an unfinished sweep is only saved when it found something`() {
        assertNull(RoomSweepLog.line(recorder().hear().done(ran = 5_000)))
        val r = recorder().hear(); r.onFinding(finding("02:00:00:00:00:11", SweepReason.CAMERA_IOT_SIGNATURE), Band.WIFI)
        val saved = RoomSweepLog.read(RoomSweepLog.line(r.done(ran = 5_000))!!)
        assertNotNull(saved); assertFalse(saved!!.complete)
    }

    @Test fun `devices marked as yours are counted apart`() {
        val r = recorder().hear(); r.onFinding(finding("02:00:00:00:00:11", SweepReason.CAMERA_IOT_SIGNATURE), Band.WIFI)
        val line = RoomSweepLog.line(r.done(), mine = setOf("02:00:00:00:00:11"))!!
        assertEquals(0, RoomSweepLog.read(line)!!.cameras)
        assertEquals(1, RoomSweepLog.read(line)!!.mine)
    }

    @Test fun `a camera check reads back whatever the note says`() {
        val c = CameraCheck(CameraFind.CAMERA, setOf(0, 2), 30, 40, InfraredTest.SEEN, "in the clock\nCamera check: nothing seen, 9 of 9 places looked at.")
        assertEquals(CameraCheckLog.Saved(CameraFind.CAMERA, 2, CameraCheck.PLACES.size), CameraCheckLog.read(CameraCheckLog.line(c)))
        assertNull(CameraCheckLog.read("Camera check: ???"))
    }

    @Test fun `nothing seen needs a real look`() {
        fun check(f: CameraFind, places: Int, s: Int) = CameraCheck(f, (0 until places).toSet(), s, 0, InfraredTest.NOT_TRIED).canSave
        assertFalse(check(CameraFind.NOTHING, 0, 60))
        assertFalse(check(CameraFind.NOTHING, 3, 5))
        assertTrue(check(CameraFind.NOTHING, 3, 20))
        assertTrue(check(CameraFind.CAMERA, 0, 0))
    }

    @Test fun `a camera brand on a camera-chip address stays a camera in either order`() {
        val chip = RulePacks.loadBuiltin().first { it.id == "cameras_iot" }.rules.first { it.id == "camera_soc" }.ouiPrefixes.first()
        val mac = chip.chunked(2).joinToString(":").uppercase() + ":11:22:33"
        val facts = DeviceFacts(mac = mac, ssid = "Reolink_1", name = null, rssi = -50)
        val hits = RoomSweep.analyze(facts, engine.evaluate(facts)).map { it.copy(seenMs = start + 5) }
        assertTrue(hits.size > 1)
        for (order in listOf(hits, hits.reversed())) {
            val r = recorder().hear()
            r.onFinding(order.reduce { a, b -> RoomSweep.merge(a, b) }, Band.WIFI)
            val s = r.done().signals.single()
            assertEquals(RoomGrade.CAMERA, s.grade)
            assertTrue(s.why, "network name looks like" in s.why && "~" !in s.why)
            assertTrue("SSID" in s.match!!)
        }
    }

    @Test fun `the app's own camera labels are cameras, a bare guess is to check`() {
        fun grade(hint: String): RoomGrade {
            val r = recorder().hear(); r.onSignal("02:00:00:00:00:31", Band.WIFI, null, -50, start + 1, cameraHint = hint)
            return r.done().signals.single().grade
        }
        assertEquals(RoomGrade.CAMERA, grade("Camera / IoT candidate · Camera"))
        assertEquals(RoomGrade.CAMERA, grade("Camera glasses · Smart glasses"))
        assertEquals(RoomGrade.CHECK, grade("Camera / IoT candidate"))
        assertEquals(RoomGrade.CHECK, grade("Camera / IoT"))
    }

    @Test fun `time the phone slept through is not time it listened`() {
        val r = recorder().apply {
            tick(planned, true, 0); for (i in 1..3) tick(0, true, start + i)
            onSignal("02:00:00:00:00:01", Band.BLE, "a", -60, start + 1); onSignal("02:00:00:00:00:02", Band.WIFI, "b", -60, start + 1)
        }
        assertFalse(r.done().bleChecked)
    }
}
