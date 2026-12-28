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

    private val xss = "<img src=x onerror=alert(1)>\"'&"

    @Test
    fun `html report escapes attacker controlled device names in every view`() {
        val evil = sampleDevice(displayName = xss).copy(nickname = null, radioDetails = "</td><script>x()</script>")
        val alert = sampleAlert().copy(message = "<b>$xss</b>")
        val event = sampleEvent().copy(detail = "<iframe src=//evil>")
        val single = EvidenceExporter.html(evil, listOf(evil), listOf(sampleSighting()), listOf(alert), listOf(event), generatedAtMs = 0L)
        val full = EvidenceExporter.html(null, listOf(evil), emptyList(), listOf(alert), listOf(event), generatedAtMs = 0L)
        for (html in listOf(single, full)) {
            assertFalse(html.contains("<img"))
            assertFalse(html.contains("<script"))
            assertFalse(html.contains("<iframe"))
            assertFalse(html.contains("<b>"))
            assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;&quot;&#39;&amp;"))
            assertTrue(html.contains("Content-Security-Policy"))
        }
    }

    @Test
    fun `devicesCsv guards formula injection in names and details`() {
        val evil = sampleDevice(displayName = "=HYPERLINK(\"http://evil\")").copy(nickname = "@cmd", radioDetails = "+1")
        val line = EvidenceExporter.devicesCsv(listOf(evil)).trim().lines()[1]
        assertTrue(line.contains("\"'=HYPERLINK(\"\"http://evil\"\")\""))
        assertTrue(line.contains("\"'@cmd\""))
        assertTrue(line.contains("\"'+1\""))
        // Numeric columns stay numeric (negative RSSI / coordinates are not prefixed).
        assertTrue(line.contains(",-58,"))
        assertTrue(line.contains(",-27.4705,"))
    }

    @Test
    fun `alertCsv quotes and guards type and detail columns`() {
        val csv = EvidenceExporter.alertCsv(
            listOf(sampleAlert().copy(message = "-1+2")),
            listOf(sampleEvent().copy(kind = "=EVIL()", detail = "ok")),
        )
        assertTrue(csv.contains("\"'-1+2\""))
        assertTrue(csv.contains("\"'=EVIL()\""))
        assertFalse(csv.contains(",=EVIL()"))
    }

    @Test
    fun `jsonBackup stays valid with control characters and non finite numbers`() {
        val json = EvidenceExporter.jsonBackup(
            devices = listOf(sampleDevice(displayName = "a\u0000b\u001b").copy(observedLat = Double.NaN)),
            sightings = listOf(sampleSighting().copy(gpsAccuracyM = Double.POSITIVE_INFINITY)),
            alerts = listOf(sampleAlert().copy(confidence = Double.NaN)),
            events = emptyList(),
            exportedAtMs = 0L,
        )
        assertTrue(json.contains("\"displayName\": \"a\\u0000b\\u001b\""))
        assertTrue(json.contains("\"observedLat\": null"))
        assertTrue(json.contains("\"gpsAccuracyM\": null"))
        assertTrue(json.contains("\"confidence\": null"))
        assertFalse(json.contains("NaN"))
        assertFalse(json.contains("Infinity"))
    }

    @Test
    fun `kml escapes device names and strips XML-illegal characters`() {
        val evil = sampleDevice(displayName = "</name><script/>\u0001").copy(nickname = null)
        val kml = EvidenceExporter.kml(listOf(evil), emptyList(), emptyList())
        assertFalse(kml.contains("<script"))
        assertFalse(kml.contains("\u0001"))
        assertTrue(kml.contains("&lt;/name&gt;&lt;script/&gt;\uFFFD"))
    }
}
