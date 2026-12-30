package com.rfwatch.app.export

import com.rfwatch.app.data.AlertEntity
import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.EventEntity
import com.rfwatch.app.data.ObservationEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.ui.screens.LIVE_BLE_MS
import com.rfwatch.app.ui.screens.LIVE_WIFI_MS
import com.rfwatch.app.ui.screens.isLiveNow
import com.rfwatch.core.model.Band
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceExporterTest {

    private fun sampleDevice(
        id: String = "AA:BB:CC:11:22:33",
        band: String = "BLE",
        displayName: String? = "Tracker \"Alpha\"",
        brand: String? = "Apple",
        category: String? = "Tracker",
        classification: String = "FOLLOWER",
    ) = DeviceEntity(
        id = id,
        band = band,
        displayName = displayName,
        lastMac = id,
        firstSeenMs = 1_700_000_000_000L,
        lastSeenMs = 1_700_000_060_000L,
        lastRssi = -58,
        classification = classification,
        trackerType = "AIRTAG",
        seenCount = 4,
        observedLat = -27.4705,
        observedLon = 153.0260,
        observedAccuracyM = 6.5,
        isAllowlisted = false,
        brand = brand,
        category = category,
        kind = "TRACKER",
        isOwnDevice = false,
        model = "AirTag",
        rssiMin = -72,
        rssiMax = -54,
        wifiBand = null,
        wifiSecurity = null,
        radioDetails = "mfr=0x004C",
        nickname = "Rear bumper tag",
    )

    private fun sampleSighting(
        rowId: Long = 1L,
        deviceId: String = "AA:BB:CC:11:22:33",
        lat: Double? = -27.4705,
        lon: Double? = 153.0260,
    ) = ObservationEntity(
        rowId = rowId,
        deviceId = deviceId,
        band = "BLE",
        rssi = -58,
        timestampMs = 1_700_000_030_000L,
        lat = lat,
        lon = lon,
        gpsAccuracyM = 6.5,
    )

    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()

    /** The whole report as the app writes it; files by name after the dash, the page as "html". Fails if anything is read unpaged. */
    private fun report(
        devices: List<DeviceEntity> = emptyList(), sightings: List<ObservationEntity> = emptyList(),
        alerts: List<AlertEntity> = emptyList(), events: List<EventEntity> = emptyList(), about: DeviceEntity? = null,
    ): Map<String, String> {
        fun <T> List<T>.page(limit: Int): List<T> { assertTrue("page of $limit", limit <= 5_000); return take(limit) }
        val rows = object : EvidenceExporter.Rows {
            override suspend fun device() = about
            override suspend fun devices(afterId: String, limit: Int) = devices.sortedBy { it.id }.filter { it.id > afterId }.page(limit)
            override suspend fun lastHeard(limit: Int) = devices.sortedByDescending { it.lastSeenMs }.page(limit)
            override suspend fun sightings(afterRowId: Long, limit: Int) = sightings.filter { it.rowId > afterRowId }.page(limit)
            override suspend fun latestLocated(limit: Int) = sightings.filter { it.lat != null }.sortedByDescending { it.timestampMs }.page(limit)
            override suspend fun alerts(beforeRowId: Long, limit: Int) = alerts.sortedByDescending { it.rowId }.filter { it.rowId < beforeRowId }.page(limit)
            override suspend fun events(beforeRowId: Long, limit: Int) = events.sortedByDescending { it.rowId }.filter { it.rowId < beforeRowId }.page(limit)
        }
        val dir = folder.newFolder()
        val files = kotlinx.coroutines.runBlocking { EvidenceExporter.writeFiles(dir, "r", rows) }
        assertEquals("nothing left behind", files.toSet(), dir.listFiles()!!.toSet())
        return files.associate { (if (it.name == "r.html") "html" else it.name.removePrefix("r-")) to it.readText() }
    }

    private fun json(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
    private fun kotlinx.serialization.json.JsonObject.size(name: String) = (getValue(name) as kotlinx.serialization.json.JsonArray).size

    private fun devicesCsv(rows: List<DeviceEntity>) = report(devices = rows).getValue("devices.csv")

    private fun kml(devices: List<DeviceEntity>, sightings: List<ObservationEntity>, events: List<EventEntity>) =
        report(devices, sightings, events = events).getValue("map.kml")

    private fun <T> inZone(id: String, block: () -> T): T {
        val before = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(id))
            return block()
        } finally {
            java.util.TimeZone.setDefault(before)
        }
    }

    private fun sampleAlert() = AlertEntity(
        rowId = 1L,
        type = "FOLLOWER_DETECTED",
        timestampMs = 1_700_000_050_000L,
        deviceId = "AA:BB:CC:11:22:33",
        message = "Device \"Alpha\" heard across 3 zones",
        confidence = 0.88,
        acknowledged = false,
    )

    private fun sampleEvent() = EventEntity(
        rowId = 10L,
        timestampMs = 1_700_000_040_000L,
        kind = "DRONE",
        deviceId = "AA:BB:CC:99:88:77",
        detail = "RemoteID <UAV-1> & telemetry",
        lat = -27.4712,
        lon = 153.0275,
    )

    @Test
    fun `isLiveNow enforces 60s window for BLE and 180s window for WIFI`() {
        val nowMs = 1_000_000L
        val bleFresh = LiveContact(
            id = "AA:BB:CC:00:00:01",
            band = Band.BLE,
            label = "BLE tag",
            classification = "UNKNOWN",
            lastSeenMs = nowMs - LIVE_BLE_MS,
        )
        val bleStale = bleFresh.copy(lastSeenMs = nowMs - LIVE_BLE_MS - 1L)

        assertTrue(bleFresh.isLiveNow(nowMs))
        assertFalse(bleStale.isLiveNow(nowMs))

        val wifiFresh = LiveContact(
            id = "AA:BB:CC:00:00:02",
            band = Band.WIFI,
            label = "AP",
            classification = "UNKNOWN",
            lastSeenMs = nowMs - LIVE_WIFI_MS,
        )
        val wifiBeyondBleButInsideWifi = wifiFresh.copy(lastSeenMs = nowMs - 120_000L)
        val wifiStale = wifiFresh.copy(lastSeenMs = nowMs - LIVE_WIFI_MS - 1L)

        assertEquals(60_000L, LIVE_BLE_MS)
        assertEquals(180_000L, LIVE_WIFI_MS)
        assertTrue(wifiFresh.isLiveNow(nowMs))
        assertTrue(wifiBeyondBleButInsideWifi.isLiveNow(nowMs))
        assertFalse(wifiStale.isLiveNow(nowMs))
    }

    @Test
    fun `devicesCsv includes header and escapes quotes`() {
        val csv = devicesCsv(listOf(sampleDevice()))
        val lines = csv.trim().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("id,last_mac,band,display_name,nickname,brand,model,category,kind,classification"))
        assertTrue(lines[1].contains("\"AA:BB:CC:11:22:33\""))
        assertTrue(lines[1].contains("\"Tracker \"\"Alpha\"\"\""))
        assertTrue(lines[1].contains("-27.4705"))
        assertTrue(lines[1].contains("153.026"))
    }

    @Test
    fun `jsonBackup serializes devices sightings alerts and events with valid escaping`() {
        val json = report(
            devices = listOf(sampleDevice()),
            sightings = listOf(sampleSighting()),
            alerts = listOf(sampleAlert()),
            events = listOf(sampleEvent()),
        ).getValue("backup.json")
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"id\": \"AA:BB:CC:11:22:33\""))
        assertTrue(json.contains("\"displayName\": \"Tracker \\\"Alpha\\\"\""))
        assertTrue(json.contains("\"message\": \"Device \\\"Alpha\\\" heard across 3 zones\""))
        assertTrue(json.contains("\"sightings\": ["))
        assertTrue(json.contains("\"alerts\": ["))
        assertTrue(json.contains("\"events\": ["))
    }

    @Test
    fun `kml outputs valid KML 2_2 placemarks with lon lat coordinate order and XML escaping`() {
        val sightingWithCoords = sampleSighting(rowId = 1L, lat = -27.4705, lon = 153.0260)
        val sightingNoCoords = sampleSighting(rowId = 2L, lat = null, lon = null)
        val kml = kml(
            devices = listOf(sampleDevice()),
            sightings = listOf(sightingWithCoords, sightingNoCoords),
            events = listOf(sampleEvent()),
        )
        assertTrue(kml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        assertTrue(kml.contains("<kml xmlns=\"http://www.opengis.net/kml/2.2\">"))
        // KML uses lon,lat,alt order
        assertTrue(kml.contains("<coordinates>153.026000,-27.470500,0</coordinates>"))
        assertTrue(kml.contains("<coordinates>153.027500,-27.471200,0</coordinates>"))
        // XML special chars in event detail must be escaped
        assertTrue(kml.contains("RemoteID &lt;UAV-1&gt; &amp; telemetry"))
    }

    @Test
    fun `kml stays well-formed when a broadcast name holds control characters`() {
        val kml = kml(listOf(sampleDevice(displayName = "Tag\u0000\u0007 <x>")), emptyList(), emptyList())
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(kml.byteInputStream())
        assertEquals(1, doc.getElementsByTagName("Placemark").length)
    }

    @Test
    fun `kml keeps the latest sightings and says when it is cut`() {
        val rows = (1..2_600L).map { sampleSighting(rowId = it).copy(timestampMs = it, rssi = if (it == 2_600L) -11 else -99) }
        val kml = kml(emptyList(), rows, emptyList())
        assertTrue(kml.contains("(-11 dBm)"))
        assertTrue(kml.contains("Sightings (latest 2500; full list in the CSV)"))
    }

    @Test
    fun `csv neutralises names a spreadsheet would run as a formula`() {
        val csv = devicesCsv(listOf(sampleDevice(displayName = "=HYPERLINK(\"x\")")))
        assertTrue(csv.contains("\"'=HYPERLINK(\"\"x\"\")\""))
        assertTrue("numbers stay numbers", csv.contains(",-58,-72,-54,-27.4705,"))
    }

    @Test
    fun `json backup parses with several and with no sightings`() {
        for (n in listOf(0, 1, 3)) {
            val root = json(report(listOf(sampleDevice()), (1..n).map { sampleSighting(it.toLong()) }, listOf(sampleAlert()), listOf(sampleEvent())).getValue("backup.json"))
            assertEquals(listOf(1, n, 1, 1), listOf("devices", "sightings", "alerts", "events").map { root.size(it) })
        }
    }

    @Test
    fun `times follow the phone into another zone and carry the UTC offset`() {
        // 2023-11-14 22:14:10 UTC. India and Ireland both call their zone IST.
        assertTrue(inZone("Asia/Kolkata") { report(alerts = listOf(sampleAlert())).getValue("alerts.csv") }.contains("\"2023-11-15 03:44:10 +05:30\""))
        assertTrue(inZone("America/New_York") { report(alerts = listOf(sampleAlert())).getValue("alerts.csv") }.contains("\"2023-11-14 17:14:10 -05:00\""))
    }

    @Test
    fun `device report counts every sighting, day and square but lists the first 500`() {
        val sightings = (1..1_200L).map { i -> sampleSighting(rowId = i, lat = if (i % 2 == 0L) 10.0 else null).copy(timestampMs = (i - 1) * 3_600_000) }
        val html = inZone("UTC") { report(listOf(sampleDevice()), sightings, about = sampleDevice()).getValue("html") }
        assertTrue(html.contains("Sightings (1200) over 50 day(s)"))
        assertTrue(html.contains("in 1 map square(s)"))
        assertEquals(500, Regex("<td>-58</td>").findAll(html).count())
        assertFalse("network fixes are used too", html.contains("own GPS"))
    }

    @Test
    fun `a stored position carries the time it was taken`() {
        val d = sampleDevice().copy(observedAtMs = 1_690_000_000_000L)
        assertTrue(devicesCsv(listOf(d)).trimEnd().endsWith(",1690000000000"))
        assertTrue(report(listOf(d)).getValue("backup.json").contains("\"observedAtMs\": 1690000000000"))
        assertTrue(kml(listOf(d), emptyList(), emptyList()).contains("2023-07-2"))
    }

    @Test
    fun `a long history is read in pages, complete in the files and cut in the page with a note`() {
        val devices = (1..1_234).map { sampleDevice(id = "id%05d".format(it)).copy(lastSeenMs = it.toLong()) }
        val alerts = (1..6_000L).map { sampleAlert().copy(rowId = it, message = "alert $it.") }
        val events = (1..5_000L).map { sampleEvent().copy(rowId = it, detail = "event $it.") }
        val files = report(devices, (1..10_000L).map { sampleSighting(rowId = it) }, alerts, events)
        val root = json(files.getValue("backup.json"))
        assertEquals(listOf(1_234, 10_000, 6_000, 5_000), listOf("devices", "sightings", "alerts", "events").map { root.size(it) })
        assertEquals(1_235, files.getValue("devices.csv").trim().lines().size)
        assertEquals(10_001, files.getValue("sightings.csv").trim().lines().size)
        assertEquals(11_001, files.getValue("alerts.csv").trim().lines().size)
        val html = files.getValue("html")
        assertTrue(html.contains("<h2>Alerts (6000)</h2><p>Latest 1000 shown; full list in the attached CSV/JSON.</p>"))
        assertTrue(html.contains("alert 6000.") && html.contains("alert 5001.") && !html.contains("alert 5000."))
        assertTrue(html.contains("Devices (1234)") && html.contains("id01234") && html.contains("id00935") && !html.contains("id00934"))
        assertTrue(files.getValue("map.kml").contains("Events (latest 1000; full list in the CSV)"))
    }

    @Test
    fun `an empty history gives a page and a valid backup only`() {
        val files = report()
        assertEquals(setOf("html", "backup.json", "fingerprints.txt"), files.keys)
        assertEquals(0, json(files.getValue("backup.json")).size("events"))
        assertFalse(files.getValue("html").contains("Latest"))
        assertTrue(files.getValue("html").contains("the time zone the phone was in when this report was made"))
    }

    @Test
    fun `html includes CSP and escapes hostile bidi and single quotes while csv guards fullwidth formula`() {
        val hostile = sampleDevice(displayName = "  \uFF1D1+1 'evil'\u202Egpj.exe")
        val files = report(
            devices = listOf(hostile.copy(observedLat = Double.NaN)),
            alerts = listOf(sampleAlert().copy(message = "=SUM(A1:A9)")),
        )
        val html = files.getValue("html")
        assertTrue(html.contains("Content-Security-Policy"))
        assertTrue(html.contains("&#39;evil&#39;[U+202E]gpj.exe"))
        val devCsv = files.getValue("devices.csv")
        assertTrue(devCsv.contains("\"'  \uFF1D1+1 'evil'[U+202E]gpj.exe\""))
        val alertCsv = files.getValue("alerts.csv")
        assertTrue(alertCsv.contains("\"'=SUM(A1:A9)\""))
        val root = json(files.getValue("backup.json"))
        assertTrue(root.toString().contains("\"observedLat\":null"))
    }

    @Test
    fun `every other file is listed with a fingerprint that matches it`() {
        val files = report(listOf(sampleDevice()), listOf(sampleSighting()), listOf(sampleAlert()), listOf(sampleEvent()))
        fun print(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        val list = files.getValue("fingerprints.txt")
        assertEquals(7, files.size)
        for ((name, text) in files - "fingerprints.txt") {
            assertTrue(name, "${print(text)}  ${if (name == "html") "r.html" else "r-$name"}\n" in list)
            if (name != "html") assertTrue(name, print(text) in files.getValue("html"))
        }
        assertTrue("doesn't show who made a file" in list)
    }

    @Test
    fun `the page says in plain words what was recorded, what is a guess and what it covers`() {
        val html = inZone("UTC") { report(listOf(sampleDevice()), listOf(sampleSighting()), listOf(sampleAlert().copy(type = "TRACKER_FOLLOWING")), listOf(sampleEvent())).getValue("html") }
        assertTrue("run from 2023-11-14 22:13:50 Z to 2023-11-14 22:14:10 Z" in html || "run from 2023-11-14 22:13:50 +00:00 to 2023-11-14 22:14:10 +00:00" in html)
        assertTrue("(UTC)" in html && "after ${com.rfwatch.core.data.RetentionPolicy.DEFAULT_RETENTION_DAYS} days" in html)
        assertTrue("Tracker signal travelling with you</td><td>1</td>" in html)
        for (s in listOf("Recorded by the phone", "Worked out by the app, and may be wrong", "who owns a device", "It is not proof", "phone&#39;s own clock".replace("&#39;", "'"))) assertTrue(s, s in html)
        assertTrue("There are no sightings, alerts or events" in report().getValue("html"))
        assertTrue("No alerts are saved" in report().getValue("html"))
    }
}
