package com.rfwatch.app.export

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.data.AlertEntity
import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.EventEntity
import com.rfwatch.app.data.ObservationEntity
import com.rfwatch.app.data.RfWatchDatabase
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Builds a user-triggered evidence report — an HTML document (open it in a browser and "Print →
 * Save as PDF"), CSVs of devices/sightings/alerts, a structured JSON backup, and a KML map file —
 * and returns a share-sheet intent for them. Files go to the app cache `exports/` folder only;
 * nothing is uploaded unless the user chooses a destination.
 *
 * The report documents what the phone's radios heard, when and where. It does not prove who owns a
 * device or why it was there, and it says so.
 */
object EvidenceExporter {

    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.US)
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

    /** Reads the zone each time: the phone may have crossed into another one since the app started. */
    private fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    private fun text(ms: Long): String = time.format(local(ms))

    private const val PAGE = 5_000
    private const val KML_SIGHTINGS = 2_500
    private const val HTML_EVENTS = 1_000
    private const val HTML_SIGHTINGS = 500

    private const val POSITION_NOTE = "Positions are where the phone was, not where the device was: a GPS or network location taken within about 2 minutes of the time shown. " +
        "Sightings use only locations accurate to 100 m or better; events may be rougher. Exceptions: a LOCATE event gives an estimated device position, NEW_AT_HOME your Home, and DRONE the drone's own broadcast position when it sent one."

    // One at a time: exports share the folder, and a wipe must not overlap one.
    private val lock = Mutex()

    private fun exportDir(context: Context) = File(context.cacheDir, "exports")

    /** Removes shared reports, which are plain text (part of "wipe all data"). */
    suspend fun deleteExports(context: Context) = lock.withLock { exportDir(context).deleteRecursively() }

    suspend fun export(context: Context, database: RfWatchDatabase, deviceId: String?): Intent =
        withContext(Dispatchers.IO) { lock.withLock { build(context, database, deviceId) } }

    private suspend fun build(context: Context, database: RfWatchDatabase, deviceId: String?): Intent {
        val device = deviceId?.let { database.deviceDao().byId(it) }
        val devices = (if (deviceId != null) listOfNotNull(device) else database.deviceDao().all())
            .sortedByDescending { it.lastSeenMs }
        val alerts = if (deviceId != null) database.alertDao().forDevice(deviceId) else database.alertDao().list(Int.MAX_VALUE)
        val events = database.eventDao().filtered(null).filter { deviceId == null || it.deviceId == deviceId }
        val mapSightings = database.observationDao().run {
            if (deviceId != null) recentGeoForDevice(deviceId, KML_SIGHTINGS + 1) else recentGeoTrack(KML_SIGHTINGS + 1)
        }

        val dir = exportDir(context).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // keep only the latest export on disk
        val base = "rfwatch-evidence-" + (deviceId?.replace(":", "")?.take(12)?.let { "$it-" } ?: "full-") + stamp.format(local(System.currentTimeMillis()))
        val files = try {
            writeFiles(dir, base, database, device, deviceId, devices, alerts, events, mapSightings)
        } catch (e: Throwable) {
            dir.deleteRecursively() // half a report is no use, and may be what filled the storage
            throw e
        }

        val uris = ArrayList(files.map { FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.exports", it) })
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "RFWatch evidence report" + (device?.let { " — ${label(it)}" } ?: " — Full backup"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share evidence report").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private suspend fun writeFiles(
        dir: File, base: String, database: RfWatchDatabase, device: DeviceEntity?, deviceId: String?,
        devices: List<DeviceEntity>, alerts: List<AlertEntity>, events: List<EventEntity>, mapSightings: List<ObservationEntity>,
    ): List<File> {
        val htmlFile = File(dir, "$base.html")
        val files = mutableListOf(htmlFile)
        if (devices.isNotEmpty()) files += File(dir, "$base-devices.csv").apply { bufferedWriter().use { writeDevicesCsv(it, devices) } }
        val sightingsFile = File(dir, "$base-sightings.csv")
        val jsonFile = File(dir, "$base-backup.json")
        val summary = SightingSummary()
        sightingsFile.bufferedWriter().use { csvOut ->
            jsonFile.bufferedWriter().use { jsonOut ->
                csvOut.write(SIGHTINGS_HEADER)
                writeJsonHead(jsonOut, devices, System.currentTimeMillis())
                // In pages: a month of one device heard all day is over a million rows.
                var last = 0L
                while (true) {
                    val page = database.observationDao().run { if (deviceId != null) pageForDevice(deviceId, last, PAGE) else pageAfter(last, PAGE) }
                    page.forEach { o ->
                        csvOut.write(csvRow(o))
                        if (summary.count > 0) jsonOut.write(",\n")
                        jsonOut.write(jsonSighting(o))
                        summary.add(o)
                    }
                    if (page.size < PAGE) break
                    last = page.last().rowId
                }
                if (summary.count > 0) jsonOut.write("\n")
                jsonOut.write(jsonTail(alerts, events))
            }
        }
        htmlFile.writeText(html(device, devices, summary, alerts, events))
        if (summary.count > 0) files += sightingsFile else sightingsFile.delete()
        if (alerts.isNotEmpty() || events.isNotEmpty()) files += File(dir, "$base-alerts.csv").apply { writeText(alertCsv(alerts, events)) }
        files += jsonFile
        val hasGeo = devices.any { it.observedLat != null && it.observedLon != null } ||
            mapSightings.isNotEmpty() || events.any { it.lat != null && it.lon != null }
        if (hasGeo) files += File(dir, "$base-map.kml").apply { bufferedWriter().use { writeKml(it, devices, mapSightings, events) } }
        return files
    }

    /** What the HTML page says about the sightings, gathered while they are written out. */
    internal class SightingSummary {
        var count = 0; private set
        val days = HashSet<LocalDate>()
        val squares = HashSet<String>()
        val first = ArrayList<ObservationEntity>()

        fun add(o: ObservationEntity) {
            count++
            days += local(o.timestampMs).toLocalDate()
            if (o.lat != null && o.lon != null) squares += "%.3f,%.3f".format(Locale.US, o.lat, o.lon)
            if (first.size < HTML_SIGHTINGS) first += o
        }
    }

    private val XML_INVALID = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\uFFFE\\uFFFF]")

    private fun label(d: DeviceEntity) = listOfNotNull(d.nickname, d.displayName, d.brand, d.model ?: d.category).distinct().joinToString(" · ").ifBlank { d.id }

    /** Names come from radio broadcasts; XML allows no control characters, so one would break the whole map file. */
    private fun esc(s: String?) = (s ?: "").replace(XML_INVALID, "\uFFFD").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun osm(lat: Double?, lon: Double?) = if (lat == null || lon == null) "" else
        "<a href=\"https://www.openstreetmap.org/?mlat=%.6f&amp;mlon=%.6f#map=18/%.6f/%.6f\">%.6f, %.6f</a>".format(Locale.US, lat, lon, lat, lon, lat, lon)

    internal fun html(
        device: DeviceEntity?,
        devices: List<DeviceEntity>,
        sightings: SightingSummary,
        alerts: List<AlertEntity>,
        events: List<EventEntity>,
    ): String = buildString {
        append("<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">")
        append("<title>RFWatch evidence report</title><style>body{font-family:sans-serif;max-width:900px;margin:auto;padding:12px;color:#111}")
        append("table{border-collapse:collapse;width:100%;font-size:12px}td,th{border:1px solid #bbb;padding:4px;text-align:left}")
        append("th{background:#eee}.note{color:#555;font-size:12px}h2{margin-top:28px}</style></head><body>")
        append("<h1>RFWatch evidence report</h1>")
        append("<p>Generated ${esc(text(System.currentTimeMillis()))} by RFWatch ${esc(BuildConfig.VERSION_NAME)} on this phone. ")
        append("Times are shown in the time zone the phone was in when this report was made, with the offset from UTC. ${esc(POSITION_NOTE)}</p>")
        append("<p class=\"note\">This report records radio signals (Bluetooth / Wi-Fi) that this phone passively received, with time and the phone's location. ")
        append("Device types and brands are inferred from advertised identifiers and may be wrong; a signal being near you does not by itself show who owns it or why it was there. ")
        append("The phone does not hear every signal, and sightings, alerts and events older than the period chosen in Settings are deleted, so a gap does not show that a device was absent. ")
        append("Keep the original phone and this file unaltered if you intend to give them to police or a lawyer.</p>")

        if (device != null) {
            append("<h2>Device</h2><table>")
            fun row(k: String, v: String?) { if (!v.isNullOrBlank()) append("<tr><th>${esc(k)}</th><td>${esc(v)}</td></tr>") }
            row("Identifier (MAC / BSSID)", device.lastMac ?: device.id)
            row("Advertised name / SSID", device.displayName)
            row("Nickname", device.nickname)
            row("Brand (inferred)", device.brand)
            row("Type (inferred)", listOfNotNull(device.kind, device.model, device.category).distinct().joinToString(" · "))
            row("Radio", device.band)
            row("Classification", device.classification + (device.trackerType?.let { " · $it" } ?: ""))
            row("First seen", text(device.firstSeenMs))
            row("Last seen", text(device.lastSeenMs))
            row("Times heard since first seen", "${device.seenCount} (at most one every 2 seconds; can include sightings deleted since)")
            row("Signal range", if (device.rssiMin != null) "${device.rssiMin} … ${device.rssiMax} dBm" else null)
            row("Wi-Fi", listOfNotNull(device.wifiBand, device.wifiSecurity).joinToString(" · "))
            row("Marked by user", listOfNotNull("mine".takeIf { device.isOwnDevice }, "trusted".takeIf { device.isAllowlisted }).joinToString(", "))
            row("Raw radio details", device.radioDetails)
            append("</table>")

            append("<h2>Sightings (${sightings.count}) over ${sightings.days.size} day(s)</h2>")
            append("<p>The phone was in ${sightings.squares.size} map square(s) of about 100 m when it heard this device; location error alone can add squares. ")
            append("Full list in the attached CSV; first $HTML_SIGHTINGS rows below.</p>")
            append("<table><tr><th>Time</th><th>Signal (dBm)</th><th>Phone position</th><th>GPS ±m</th></tr>")
            sightings.first.forEach { o ->
                append("<tr><td>${esc(text(o.timestampMs))}</td><td>${o.rssi}</td><td>${osm(o.lat, o.lon)}</td><td>${o.gpsAccuracyM?.toInt() ?: ""}</td></tr>")
            }
            append("</table>")
        } else if (devices.isNotEmpty()) {
            append("<h2>Devices (${devices.size})</h2>")
            append("<p>Full list in the attached CSV/JSON; first 300 devices ordered by last seen below.</p>")
            append("<table><tr><th>Identifier</th><th>Name / Brand</th><th>Band</th><th>Classification</th><th>Seen</th><th>Last seen</th><th>Phone position when last located</th></tr>")
            devices.take(300).forEach { d ->
                append("<tr><td>${esc(d.lastMac ?: d.id)}</td><td>${esc(label(d))}</td><td>${esc(d.band)}</td>")
                append("<td>${esc(d.classification)}</td><td>${d.seenCount}</td><td>${esc(text(d.lastSeenMs))}</td>")
                append("<td>${osm(d.observedLat, d.observedLon)}${d.observedAtMs?.let { " at ${text(it)}" } ?: ""}</td></tr>")
            }
            append("</table>")
        }

        append("<h2>Alerts (${alerts.size})</h2><table><tr><th>Time</th><th>Type</th><th>Detail</th><th>Device</th></tr>")
        alerts.forEach { a ->
            append("<tr><td>${esc(text(a.timestampMs))}</td><td>${esc(a.type)}</td><td>${esc(a.message)}</td><td>${esc(a.deviceId)}</td></tr>")
        }
        append("</table><h2>Events (${events.size})</h2>")
        if (events.size > HTML_EVENTS) append("<p>Latest $HTML_EVENTS shown; full list in the attached CSV/JSON.</p>")
        append("<table><tr><th>Time</th><th>Kind</th><th>Detail</th><th>Position</th></tr>")
        events.take(HTML_EVENTS).forEach { e ->
            append("<tr><td>${esc(text(e.timestampMs))}</td><td>${esc(e.kind)}</td><td>${esc(e.detail)}</td><td>${osm(e.lat, e.lon)}</td></tr>")
        }
        append("</table></body></html>")
    }

    /**
     * Names are chosen by whoever is broadcasting, and a spreadsheet runs a cell starting with = + - @
     * as a formula even when quoted, so those get a leading apostrophe. The JSON file keeps the exact text.
     */
    private fun csvField(s: String?): String {
        val text = s ?: ""
        val safe = if (text.isNotEmpty() && text[0] in "=+-@\t\r") "'$text" else text
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }

    internal fun writeDevicesCsv(out: Appendable, rows: List<DeviceEntity>) {
        out.append("id,last_mac,band,display_name,nickname,brand,model,category,kind,classification,tracker_type,first_seen_ms,last_seen_ms,seen_count,last_rssi,rssi_min,rssi_max,observed_lat,observed_lon,observed_accuracy_m,is_own_device,is_allowlisted,wifi_band,wifi_security,radio_details,observed_at_ms\n")
        rows.forEach { d ->
            out.append(
                listOf(
                    csvField(d.id),
                    csvField(d.lastMac),
                    csvField(d.band),
                    csvField(d.displayName),
                    csvField(d.nickname),
                    csvField(d.brand),
                    csvField(d.model),
                    csvField(d.category),
                    csvField(d.kind),
                    csvField(d.classification),
                    csvField(d.trackerType),
                    d.firstSeenMs,
                    d.lastSeenMs,
                    d.seenCount,
                    d.lastRssi,
                    d.rssiMin ?: "",
                    d.rssiMax ?: "",
                    d.observedLat ?: "",
                    d.observedLon ?: "",
                    d.observedAccuracyM ?: "",
                    d.isOwnDevice,
                    d.isAllowlisted,
                    csvField(d.wifiBand),
                    csvField(d.wifiSecurity),
                    csvField(d.radioDetails),
                    d.observedAtMs ?: "",
                ).joinToString(",")
            )
            out.append('\n')
        }
    }

    internal fun csv(rows: List<ObservationEntity>) = buildString {
        append(SIGHTINGS_HEADER)
        rows.forEach { append(csvRow(it)) }
    }

    private const val SIGHTINGS_HEADER = "time_local,time_unix_ms,device_id,band,rssi_dbm,phone_lat,phone_lon,gps_accuracy_m\n"

    private fun csvRow(o: ObservationEntity): String =
        listOf(csvField(text(o.timestampMs)), o.timestampMs, csvField(o.deviceId), o.band, o.rssi, o.lat ?: "", o.lon ?: "", o.gpsAccuracyM ?: "").joinToString(",") + "\n"

    internal fun alertCsv(alerts: List<AlertEntity>, events: List<EventEntity>) = buildString {
        append("source,time_local,time_unix_ms,type,device_id,detail,lat,lon\n")
        alerts.forEach { a -> append(listOf("alert", csvField(text(a.timestampMs)), a.timestampMs, a.type, csvField(a.deviceId), csvField(a.message), "", "").joinToString(",")).append('\n') }
        events.forEach { e -> append(listOf("event", csvField(text(e.timestampMs)), e.timestampMs, e.kind, csvField(e.deviceId), csvField(e.detail), e.lat ?: "", e.lon ?: "").joinToString(",")).append('\n') }
    }

    private fun jsonStr(s: String?): String {
        if (s == null) return "null"
        val sb = StringBuilder(s.length + 2).append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append("\\u%04x".format(Locale.US, ch.code)) else sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    internal fun jsonBackup(
        devices: List<DeviceEntity>,
        sightings: List<ObservationEntity>,
        alerts: List<AlertEntity>,
        events: List<EventEntity>,
        exportedAtMs: Long = System.currentTimeMillis(),
    ): String = buildString { writeJsonHead(this, devices, exportedAtMs) } +
        sightings.joinToString(",\n") { jsonSighting(it) } + (if (sightings.isEmpty()) "" else "\n") +
        jsonTail(alerts, events)

    private fun writeJsonHead(out: Appendable, devices: List<DeviceEntity>, exportedAtMs: Long) {
        out.append("{\n  \"schemaVersion\": 1,\n  \"exportedAtMs\": $exportedAtMs,\n  \"devices\": [\n")
        devices.forEachIndexed { idx, d -> out.append(jsonDevice(d)).append(if (idx < devices.lastIndex) ",\n" else "\n") }
        out.append("  ],\n  \"sightings\": [\n")
    }

    private fun jsonDevice(d: DeviceEntity): String = buildString {
        append("    {")
        append("\"id\": ").append(jsonStr(d.id)).append(", ")
        append("\"lastMac\": ").append(jsonStr(d.lastMac)).append(", ")
        append("\"band\": ").append(jsonStr(d.band)).append(", ")
        append("\"displayName\": ").append(jsonStr(d.displayName)).append(", ")
        append("\"nickname\": ").append(jsonStr(d.nickname)).append(", ")
        append("\"brand\": ").append(jsonStr(d.brand)).append(", ")
        append("\"model\": ").append(jsonStr(d.model)).append(", ")
        append("\"category\": ").append(jsonStr(d.category)).append(", ")
        append("\"kind\": ").append(jsonStr(d.kind)).append(", ")
        append("\"classification\": ").append(jsonStr(d.classification)).append(", ")
        append("\"trackerType\": ").append(jsonStr(d.trackerType)).append(", ")
        append("\"firstSeenMs\": ").append(d.firstSeenMs).append(", ")
        append("\"lastSeenMs\": ").append(d.lastSeenMs).append(", ")
        append("\"seenCount\": ").append(d.seenCount).append(", ")
        append("\"lastRssi\": ").append(d.lastRssi).append(", ")
        append("\"rssiMin\": ").append(d.rssiMin ?: "null").append(", ")
        append("\"rssiMax\": ").append(d.rssiMax ?: "null").append(", ")
        append("\"observedLat\": ").append(d.observedLat ?: "null").append(", ")
        append("\"observedLon\": ").append(d.observedLon ?: "null").append(", ")
        append("\"observedAtMs\": ").append(d.observedAtMs ?: "null").append(", ")
        append("\"observedAccuracyM\": ").append(d.observedAccuracyM ?: "null").append(", ")
        append("\"isOwnDevice\": ").append(d.isOwnDevice).append(", ")
        append("\"isAllowlisted\": ").append(d.isAllowlisted).append(", ")
        append("\"wifiBand\": ").append(jsonStr(d.wifiBand)).append(", ")
        append("\"wifiSecurity\": ").append(jsonStr(d.wifiSecurity)).append(", ")
        append("\"radioDetails\": ").append(jsonStr(d.radioDetails))
        append("}")
    }

    private fun jsonSighting(o: ObservationEntity): String = buildString {
        append("    {")
        append("\"rowId\": ").append(o.rowId).append(", ")
        append("\"deviceId\": ").append(jsonStr(o.deviceId)).append(", ")
        append("\"band\": ").append(jsonStr(o.band)).append(", ")
        append("\"rssi\": ").append(o.rssi).append(", ")
        append("\"timestampMs\": ").append(o.timestampMs).append(", ")
        append("\"lat\": ").append(o.lat ?: "null").append(", ")
        append("\"lon\": ").append(o.lon ?: "null").append(", ")
        append("\"gpsAccuracyM\": ").append(o.gpsAccuracyM ?: "null")
        append("}")
    }

    private fun jsonTail(alerts: List<AlertEntity>, events: List<EventEntity>): String = buildString {
        append("  ],\n")
        append("  \"alerts\": [\n")
        alerts.forEachIndexed { idx, a ->
            append("    {")
            append("\"rowId\": ").append(a.rowId).append(", ")
            append("\"type\": ").append(jsonStr(a.type)).append(", ")
            append("\"timestampMs\": ").append(a.timestampMs).append(", ")
            append("\"deviceId\": ").append(jsonStr(a.deviceId)).append(", ")
            append("\"message\": ").append(jsonStr(a.message)).append(", ")
            append("\"confidence\": ").append(a.confidence).append(", ")
            append("\"acknowledged\": ").append(a.acknowledged)
            append("}").append(if (idx < alerts.lastIndex) ",\n" else "\n")
        }
        append("  ],\n")
        append("  \"events\": [\n")
        events.forEachIndexed { idx, e ->
            append("    {")
            append("\"rowId\": ").append(e.rowId).append(", ")
            append("\"kind\": ").append(jsonStr(e.kind)).append(", ")
            append("\"timestampMs\": ").append(e.timestampMs).append(", ")
            append("\"deviceId\": ").append(jsonStr(e.deviceId)).append(", ")
            append("\"detail\": ").append(jsonStr(e.detail)).append(", ")
            append("\"lat\": ").append(e.lat ?: "null").append(", ")
            append("\"lon\": ").append(e.lon ?: "null")
            append("}").append(if (idx < events.lastIndex) ",\n" else "\n")
        }
        append("  ]\n")
        append("}\n")
    }

    internal fun writeKml(
        out: Appendable,
        devices: List<DeviceEntity>,
        sightings: List<ObservationEntity>,
        events: List<EventEntity>,
    ) = with(out) {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n")
        append("  <Document>\n")
        append("    <name>RFWatch Evidence Map</name>\n")
        append("    <description>${esc(POSITION_NOTE)}</description>\n")

        val geoDevices = devices.filter { it.observedLat != null && it.observedLon != null }
        if (geoDevices.isNotEmpty()) {
            append("    <Folder>\n      <name>Where the phone was when it last placed each device (${geoDevices.size})</name>\n")
            geoDevices.forEach { d ->
                val lat = d.observedLat ?: return@forEach
                val lon = d.observedLon ?: return@forEach
                append("      <Placemark>\n")
                append("        <name>${esc(label(d))}</name>\n")
                append("        <description>${esc("${d.band} · ${d.classification} · ${d.lastRssi} dBm · seen ${d.seenCount}x" + (d.observedAtMs?.let { " · ${text(it)}" } ?: ""))}</description>\n")
                append("        <Point><coordinates>").append("%.6f,%.6f,0".format(Locale.US, lon, lat)).append("</coordinates></Point>\n")
                append("      </Placemark>\n")
            }
            append("    </Folder>\n")
        }

        val geoSightings = sightings.filter { it.lat != null && it.lon != null }
        if (geoSightings.isNotEmpty()) {
            val shown = geoSightings.sortedByDescending { it.timestampMs }.take(KML_SIGHTINGS)
            val title = if (shown.size < geoSightings.size) "Sightings (latest ${shown.size}; full list in the CSV)" else "Sightings (${shown.size})"
            append("    <Folder>\n      <name>$title</name>\n")
            shown.forEach { o ->
                val lat = o.lat ?: return@forEach
                val lon = o.lon ?: return@forEach
                append("      <Placemark>\n")
                append("        <name>${esc("${o.deviceId} (${o.rssi} dBm)")}</name>\n")
                append("        <description>${esc("${o.band} at ${text(o.timestampMs)}")}</description>\n")
                append("        <Point><coordinates>").append("%.6f,%.6f,0".format(Locale.US, lon, lat)).append("</coordinates></Point>\n")
                append("      </Placemark>\n")
            }
            append("    </Folder>\n")
        }

        val geoEvents = events.filter { it.lat != null && it.lon != null }
        if (geoEvents.isNotEmpty()) {
            val title = if (geoEvents.size > HTML_EVENTS) "Events (latest $HTML_EVENTS; full list in the CSV)" else "Events (${geoEvents.size})"
            append("    <Folder>\n      <name>$title</name>\n")
            geoEvents.take(HTML_EVENTS).forEach { e ->
                val lat = e.lat ?: return@forEach
                val lon = e.lon ?: return@forEach
                append("      <Placemark>\n")
                append("        <name>${esc(e.kind)}</name>\n")
                append("        <description>${esc(e.detail)}</description>\n")
                append("        <Point><coordinates>").append("%.6f,%.6f,0".format(Locale.US, lon, lat)).append("</coordinates></Point>\n")
                append("      </Placemark>\n")
            }
            append("    </Folder>\n")
        }

        append("  </Document>\n")
        append("</kml>\n")
        Unit
    }
}
