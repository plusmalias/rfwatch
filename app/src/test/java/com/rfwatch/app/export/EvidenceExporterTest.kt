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
        val csv = EvidenceExporter.devicesCsv(listOf(sampleDevice()))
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
        val json = EvidenceExporter.jsonBackup(
            devices = listOf(sampleDevice()),
            sightings = listOf(sampleSighting()),
            alerts = listOf(sampleAlert()),
            events = listOf(sampleEvent()),
            exportedAtMs = 1_700_000_100_000L,
        )
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"exportedAtMs\": 1700000100000"))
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
        val kml = EvidenceExporter.kml(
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
        val kml = EvidenceExporter.kml(listOf(sampleDevice(displayName = "Tag\u0000\u0007 <x>")), emptyList(), emptyList())
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(kml.byteInputStream())
        assertEquals(1, doc.getElementsByTagName("Placemark").length)
    }

    @Test
    fun `kml keeps the latest sightings and says when it is cut`() {
        val rows = (1..2_600L).map { sampleSighting(rowId = it).copy(timestampMs = it, rssi = if (it == 2_600L) -11 else -99) }
        val kml = EvidenceExporter.kml(emptyList(), rows, emptyList())
        assertTrue(kml.contains("(-11 dBm)"))
        assertTrue(kml.contains("Sightings (latest 2500; full list in the CSV)"))
    }

    @Test
    fun `csv neutralises names a spreadsheet would run as a formula`() {
        val csv = EvidenceExporter.devicesCsv(listOf(sampleDevice(displayName = "=HYPERLINK(\"x\")")))
        assertTrue(csv.contains("\"'=HYPERLINK(\"\"x\"\")\""))
        assertTrue("numbers stay numbers", csv.contains(",-58,-72,-54,-27.4705,"))
    }

    @Test
    fun `json backup parses with several and with no sightings`() {
        for (n in listOf(0, 1, 3)) {
            val json = EvidenceExporter.jsonBackup(listOf(sampleDevice()), (1..n).map { sampleSighting(it.toLong()) }, listOf(sampleAlert()), listOf(sampleEvent()))
            val root = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
            assertEquals(n, (root.getValue("sightings") as kotlinx.serialization.json.JsonArray).size)
        }
    }
}
