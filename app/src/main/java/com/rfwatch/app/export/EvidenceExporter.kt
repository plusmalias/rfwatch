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
import com.rfwatch.app.discreet.Discreet
import com.rfwatch.app.ui.screens.alertTitle
import com.rfwatch.app.ui.screens.eventTitle
import com.rfwatch.core.data.RetentionPolicy
import java.io.File
import java.security.MessageDigest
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
 * Save as PDF"), CSVs of devices/sightings/alerts, a structured JSON backup, a KML map file and a list of
 * the files' fingerprints — and returns a share-sheet intent for them. Files go to the app cache `exports/` folder only;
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
    /** Smaller: a device row carries its raw radio details. */
    private const val DEVICE_PAGE = 500
    private const val KML_SIGHTINGS = 2_500
    private const val HTML_DEVICES = 300
    /** Alerts and events each; the CSV and JSON files hold them all. */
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

    /**
     * Share sheet for one "Save a record" page. The file name and subject say nothing about spyware: they show up
     * in the sharing app, where someone else may see them.
     */
    suspend fun shareRecord(context: Context, name: String, html: String): Intent = withContext(Dispatchers.IO) {
        lock.withLock {
            val dir = exportDir(context).apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // keep only the latest export on disk
            val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.exports", File(dir, name).apply { writeText(html) })
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/html"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Phone record")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(send, "Share this record").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private suspend fun build(context: Context, database: RfWatchDatabase, deviceId: String?): Intent {
        val dir = exportDir(context).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // keep only the latest export on disk
        // File names and the subject show in the sharing app and in Downloads, where someone else may see them.
        val neutral = Discreet.neutralNotifications(context)
        val base = (if (neutral) "phone-record-" else "rfwatch-evidence-") +
            (deviceId?.let { ExportFormat.safeFileComponent(it.replace(":", ""), 12) + "-" } ?: "full-") +
            stamp.format(local(System.currentTimeMillis()))
        val files = try {
            writeFiles(dir, base, rows(database, deviceId), keptDays(context))
        } catch (e: Throwable) {
            dir.deleteRecursively() // half a report is no use, and may be what filled the storage
            throw e
        }

        val device = deviceId?.let { database.deviceDao().byId(it) }
        val uris = ArrayList(files.map { FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.exports", it) })
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, if (neutral) "Phone record" else "RFWatch evidence report" + (device?.let { " — ${label(it)}" } ?: " — Full backup"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, if (neutral) "Share this record" else "Share evidence report").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun keptDays(context: Context) = context.getSharedPreferences("rfwatch_settings", Context.MODE_PRIVATE)
        .getInt("retention_days", RetentionPolicy.DEFAULT_RETENTION_DAYS)

    /** What a report is made of, read in pages: after months, no table is sure to fit in memory. */
    internal interface Rows {
        /** The device a one-device report is about; null for a full backup. */
        suspend fun device(): DeviceEntity?
        suspend fun devices(afterId: String, limit: Int): List<DeviceEntity>
        suspend fun lastHeard(limit: Int): List<DeviceEntity>
        suspend fun sightings(afterRowId: Long, limit: Int): List<ObservationEntity>
        suspend fun latestLocated(limit: Int): List<ObservationEntity>
        /** Newest first, as are [events]. */
        suspend fun alerts(beforeRowId: Long, limit: Int): List<AlertEntity>
        suspend fun events(beforeRowId: Long, limit: Int): List<EventEntity>
    }

    private fun rows(db: RfWatchDatabase, id: String?) = object : Rows {
        override suspend fun device() = id?.let { db.deviceDao().byId(it) }
        override suspend fun devices(afterId: String, limit: Int) =
            if (id == null) db.deviceDao().pageAfter(afterId, limit) else if (afterId.isEmpty()) listOfNotNull(device()) else emptyList()
        override suspend fun lastHeard(limit: Int) = if (id == null) db.deviceDao().lastHeard(limit) else listOfNotNull(device())
        override suspend fun sightings(afterRowId: Long, limit: Int) =
            if (id == null) db.observationDao().pageAfter(afterRowId, limit) else db.observationDao().pageForDevice(id, afterRowId, limit)
        override suspend fun latestLocated(limit: Int) =
            if (id == null) db.observationDao().recentGeoTrack(limit) else db.observationDao().recentGeoForDevice(id, limit)
        override suspend fun alerts(beforeRowId: Long, limit: Int) = db.alertDao().pageBefore(beforeRowId, id, limit)
        override suspend fun events(beforeRowId: Long, limit: Int) = db.eventDao().pageBefore(beforeRowId, id, limit)
    }

    /** Calls [use] for every row and returns how many there were. */
    private inline fun <T, K> eachRow(start: K, size: Int, page: (K) -> List<T>, key: (T) -> K, use: (index: Int, row: T) -> Unit): Int {
        var last = start
        var count = 0
        while (true) {
            val rows = page(last)
            rows.forEach { use(count++, it) }
            if (rows.size < size) return count
            last = key(rows.last())
        }
    }

    /** Writes the report into [dir] and returns the files worth sharing. [keptDays] is how long the app keeps records. */
    internal suspend fun writeFiles(dir: File, base: String, rows: Rows, keptDays: Int = RetentionPolicy.DEFAULT_RETENTION_DAYS): List<File> {
        val html = File(dir, "$base.html")
        val devicesCsv = File(dir, "$base-devices.csv")
        val sightingsCsv = File(dir, "$base-sightings.csv")
        val alertsCsv = File(dir, "$base-alerts.csv")
        val json = File(dir, "$base-backup.json")
        val kml = File(dir, "$base-map.kml")
        val prints = File(dir, "$base-fingerprints.txt")
        val summary = Summary()
        var located = 0

        json.bufferedWriter().use { jsonOut ->
            kml.bufferedWriter().use { kmlOut ->
                /** One JSON array element, after a comma unless it is the first. */
                fun element(index: Int, text: String) { jsonOut.append(if (index > 0) ",\n" else "\n").append(text) }

                jsonOut.write("{\n  \"schemaVersion\": 1,\n  \"exportedAtMs\": ${System.currentTimeMillis()},\n  \"devices\": [")
                kmlHead(kmlOut)
                devicesCsv.bufferedWriter().use { csv ->
                    csv.write(DEVICES_HEADER)
                    summary.devices = eachRow("", DEVICE_PAGE, { rows.devices(it, DEVICE_PAGE) }, { it.id }) { i, d ->
                        csv.write(deviceCsvRow(d))
                        element(i, jsonDevice(d))
                        if (d.observedLat != null && d.observedLon != null) {
                            if (located++ == 0) kmlOut.write("    <Folder>\n      <name>Where the phone was when it last placed each device</name>\n")
                            kmlPlace(kmlOut, label(d), "${d.band} · ${d.classification} · ${d.lastRssi} dBm · seen ${d.seenCount}x" + (d.observedAtMs?.let { " · ${text(it)}" } ?: ""), d.observedLat, d.observedLon)
                        }
                    }
                }
                if (located > 0) kmlOut.write("    </Folder>\n")

                jsonOut.write("\n  ],\n  \"sightings\": [")
                sightingsCsv.bufferedWriter().use { csv ->
                    csv.write(SIGHTINGS_HEADER)
                    eachRow(0L, PAGE, { rows.sightings(it, PAGE) }, { it.rowId }) { i, o ->
                        csv.write(csvRow(o))
                        element(i, jsonSighting(o))
                        summary.add(o)
                    }
                }

                jsonOut.write("\n  ],\n  \"alerts\": [")
                val places = ArrayList<EventEntity>()
                alertsCsv.bufferedWriter().use { csv ->
                    csv.write(ALERTS_HEADER)
                    summary.alerts = eachRow(Long.MAX_VALUE, PAGE, { rows.alerts(it, PAGE) }, { it.rowId }) { i, a ->
                        csv.write(alertCsvRow(a))
                        element(i, jsonAlert(a))
                        summary.add(a)
                        if (i < HTML_EVENTS) summary.latestAlerts += a
                    }
                    jsonOut.write("\n  ],\n  \"events\": [")
                    summary.events = eachRow(Long.MAX_VALUE, PAGE, { rows.events(it, PAGE) }, { it.rowId }) { i, e ->
                        csv.write(eventCsvRow(e))
                        element(i, jsonEvent(e))
                        summary.add(e)
                        if (i < HTML_EVENTS) summary.latestEvents += e
                        if (e.lat != null && e.lon != null && places.size <= HTML_EVENTS) places += e
                    }
                }
                jsonOut.write("\n  ]\n}\n")

                val sightings = rows.latestLocated(KML_SIGHTINGS + 1)
                kmlFolder(kmlOut, "Sightings", sightings, KML_SIGHTINGS) { o -> kmlPlace(kmlOut, "${o.deviceId} (${o.rssi} dBm)", "${o.band} at ${text(o.timestampMs)}", o.lat, o.lon) }
                kmlFolder(kmlOut, "Events", places, HTML_EVENTS) { e -> kmlPlace(kmlOut, e.kind, e.detail, e.lat, e.lon) }
                kmlOut.write("  </Document>\n</kml>\n")
                located += sightings.size + places.size
            }
        }
        val data = listOf(
            devicesCsv to (summary.devices > 0), sightingsCsv to (summary.count > 0),
            alertsCsv to (summary.alerts + summary.events > 0), json to true, kml to (located > 0),
        ).mapNotNull { (file, hasRows) -> file.takeIf { hasRows } ?: run { file.delete(); null } }
        val dataPrints = data.map { it.name to sha256(it) }
        html.bufferedWriter().use { writeHtml(it, rows.device(), rows.lastHeard(HTML_DEVICES), summary, keptDays, dataPrints) }
        // A file can't hold its own fingerprint, so the page's is only in here.
        prints.writeText(
            "SHA-256 fingerprints of the files made at ${text(System.currentTimeMillis())}\n\n" +
                (listOf(html.name to sha256(html)) + dataPrints).joinToString("") { (name, print) -> "$print  $name\n" } + "\n$PRINT_NOTE\n",
        )
        return listOf(html) + data + prints
    }

    private const val PRINT_NOTE = "A file whose SHA-256 fingerprint is still the same has not changed since the fingerprint was made. " +
        "That only helps if the fingerprints were also kept somewhere else at the time, for example written down or sent to someone you trust: " +
        "whoever changes a file can also make a new fingerprint. A fingerprint doesn't show who made a file, or that what it says is right."

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** What the HTML page says and lists, gathered while the other files are written. */
    private class Summary {
        var devices = 0
        var alerts = 0
        var events = 0
        val latestAlerts = ArrayList<AlertEntity>()
        val latestEvents = ArrayList<EventEntity>()
        var count = 0; private set
        val days = HashSet<LocalDate>()
        val squares = HashSet<String>()
        val first = ArrayList<ObservationEntity>()
        var earliest = Long.MAX_VALUE; private set
        var latest = Long.MIN_VALUE; private set
        /** By plain name. */
        val alertKinds = LinkedHashMap<String, Tally>()
        val eventKinds = LinkedHashMap<String, Tally>()

        class Tally { var count = 0; var first = Long.MAX_VALUE; var last = Long.MIN_VALUE }

        private fun seen(ms: Long) { earliest = minOf(earliest, ms); latest = maxOf(latest, ms) }
        private fun tally(to: MutableMap<String, Tally>, name: String, ms: Long) {
            seen(ms)
            to.getOrPut(name) { Tally() }.run { count++; first = minOf(first, ms); last = maxOf(last, ms) }
        }
        fun add(a: AlertEntity) = tally(alertKinds, alertTitle(a.type), a.timestampMs)
        fun add(e: EventEntity) = tally(eventKinds, eventTitle(e.kind), e.timestampMs)

        fun add(o: ObservationEntity) {
            seen(o.timestampMs)
            count++
            days += local(o.timestampMs).toLocalDate()
            if (o.lat != null && o.lon != null) squares += "%.3f,%.3f".format(Locale.US, o.lat, o.lon)
            if (first.size < HTML_SIGHTINGS) first += o
        }
    }

    private fun label(d: DeviceEntity) = listOfNotNull(d.nickname, d.displayName, d.brand, d.model ?: d.category).distinct().joinToString(" · ").ifBlank { d.id }

    /** Names come from radio broadcasts; delegate to [ExportFormat.xml] for XML/HTML safety + bidi markers. */
    private fun esc(s: String?) = ExportFormat.xml(s)

    private fun osm(lat: Double?, lon: Double?) = if (lat == null || lon == null) "" else
        "<a href=\"https://www.openstreetmap.org/?mlat=%.6f&amp;mlon=%.6f#map=18/%.6f/%.6f\">%.6f, %.6f</a>".format(Locale.US, lat, lon, lat, lon, lat, lon)

    private fun writeHtml(
        out: Appendable, device: DeviceEntity?, lastHeard: List<DeviceEntity>, summary: Summary, keptDays: Int, dataPrints: List<Pair<String, String>>,
    ) = with(out) {
        append("<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">")
        // Defence in depth on top of escaping: no scripts, frames, forms, or remote loads.
        append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'\">")
        append("<meta name=\"referrer\" content=\"no-referrer\">")
        append("<title>RFWatch evidence report</title><style>body{font-family:sans-serif;max-width:900px;margin:auto;padding:12px;color:#111}")
        append("table{border-collapse:collapse;width:100%;font-size:12px}td,th{border:1px solid #bbb;padding:4px;text-align:left}")
        append("th{background:#eee}.note{color:#555;font-size:12px}h2{margin-top:28px}td{overflow-wrap:anywhere}</style></head><body>")
        append("<h1>RFWatch evidence report</h1>")
        append("<p>Generated ${esc(text(System.currentTimeMillis()))} by RFWatch ${esc(BuildConfig.VERSION_NAME)} on this phone. ")
        append("Times are shown in the time zone the phone was in when this report was made, with the offset from UTC (${esc(ZoneId.systemDefault().id)}). They come from the phone's own clock: if it was wrong or was changed, they are wrong too.</p>")
        append("<p>")
        if (summary.latest < summary.earliest) append("There are no dated records in this report.")
        else append("Records in this report run from ${esc(text(summary.earliest))} to ${esc(text(summary.latest))}.")
        append(" RFWatch is set to delete sightings, alerts and events after $keptDays days, so older ones may be gone.</p>")
        append("<h2>How to read this</h2><ul>")
        append("<li><b>Recorded by the phone:</b> that a radio signal was heard, when, how strong it was, the name or number it sent out, and where the phone was.</li>")
        append("<li><b>Worked out by the app, and may be wrong:</b> what kind of device it is, its brand, and every alert. An alert means something matched a pattern worth checking. It is not proof.</li>")
        append("<li><b>Not shown by this report:</b> who owns a device, why it was there, or that anyone was followed or watched. A check that found nothing doesn't show that nothing was there.</li>")
        append("<li>${esc(POSITION_NOTE)}</li></ul>")
        append("<p class=\"note\">This report records radio signals (Bluetooth / Wi-Fi) that this phone passively received, with time and the phone's location. ")
        append("Device types and brands are inferred from advertised identifiers and may be wrong; a signal being near you does not by itself show who owns it or why it was there. ")
        append("The phone does not hear every signal, and sightings, alerts and events older than the period chosen in Settings are deleted, so a gap does not show that a device was absent. ")
        append("Keep the original phone and these files unaltered if you intend to give them to police or a lawyer, and don't wipe the app's data first.</p>")

        fun tallies(title: String, kinds: Map<String, Summary.Tally>) {
            if (kinds.isEmpty()) return
            append("<h3>${esc(title)}</h3><table><tr><th>What</th><th>How many</th><th>First</th><th>Last</th></tr>")
            kinds.entries.sortedByDescending { it.value.count }.forEach { (name, t) ->
                append("<tr><td>${esc(name)}</td><td>${t.count}</td><td>${esc(text(t.first))}</td><td>${esc(text(t.last))}</td></tr>")
            }
            append("</table>")
        }
        append("<h2>At a glance</h2>")
        if (summary.alertKinds.isEmpty()) append("<p>No alerts are saved in this report.</p>")
        tallies("Alerts (the app's judgement)", summary.alertKinds)
        tallies("Checks and other events", summary.eventKinds)

        if (device != null) {
            append("<h2>Device</h2><table>")
            fun row(k: String, v: String?) { if (!v.isNullOrBlank()) append("<tr><th>${esc(k)}</th><td>${esc(v)}</td></tr>") }
            row("Identifier (MAC / BSSID)", device.lastMac ?: device.id)
            row("Advertised name / SSID", device.displayName)
            row("Nickname", device.nickname)
            row("Brand (inferred)", device.brand)
            row("Type (inferred)", listOfNotNull(device.kind, device.model, device.category).distinct().joinToString(" · "))
            row("Radio", device.band)
            row("Classification (the app's guess)", device.classification + (device.trackerType?.let { " · $it" } ?: ""))
            row("First seen", text(device.firstSeenMs))
            row("Last seen", text(device.lastSeenMs))
            row("Times heard since first seen", "${device.seenCount} (at most one every 2 seconds; can include sightings deleted since)")
            row("Signal range", if (device.rssiMin != null) "${device.rssiMin} … ${device.rssiMax} dBm" else null)
            row("Wi-Fi", listOfNotNull(device.wifiBand, device.wifiSecurity).joinToString(" · "))
            row("Marked by user", listOfNotNull("mine".takeIf { device.isOwnDevice }, "trusted".takeIf { device.isAllowlisted }).joinToString(", "))
            row("Raw radio details", device.radioDetails)
            append("</table>")

            append("<h2>Sightings (${summary.count}) over ${summary.days.size} day(s)</h2>")
            append("<p>The phone was in ${summary.squares.size} map square(s) of about 100 m when it heard this device; location error alone can add squares. ")
            append("Full list in the attached CSV; first $HTML_SIGHTINGS rows below.</p>")
            append("<table><tr><th>Time</th><th>Signal (dBm)</th><th>Phone position</th><th>GPS ±m</th></tr>")
            summary.first.forEach { o ->
                append("<tr><td>${esc(text(o.timestampMs))}</td><td>${o.rssi}</td><td>${osm(o.lat, o.lon)}</td><td>${o.gpsAccuracyM?.toInt() ?: ""}</td></tr>")
            }
            append("</table>")
        } else if (summary.devices > 0) {
            append("<h2>Devices (${summary.devices})</h2>")
            append("<p>Full list in the attached CSV/JSON; the $HTML_DEVICES heard most recently are below.</p>")
            append("<table><tr><th>Identifier</th><th>Name / Brand</th><th>Band</th><th>Classification (app's guess)</th><th>Seen</th><th>Last seen</th><th>Phone position when last located</th></tr>")
            lastHeard.forEach { d ->
                append("<tr><td>${esc(d.lastMac ?: d.id)}</td><td>${esc(label(d))}</td><td>${esc(d.band)}</td>")
                append("<td>${esc(d.classification)}</td><td>${d.seenCount}</td><td>${esc(text(d.lastSeenMs))}</td>")
                append("<td>${osm(d.observedLat, d.observedLon)}${d.observedAtMs?.let { " at ${esc(text(it))}" } ?: ""}</td></tr>")
            }
            append("</table>")
        }

        append("<h2>Alerts (${summary.alerts})</h2>")
        if (summary.alerts > HTML_EVENTS) append("<p>Latest $HTML_EVENTS shown; full list in the attached CSV/JSON.</p>")
        append("<table><tr><th>Time</th><th>Alert (the app's judgement)</th><th>Detail</th><th>Device</th></tr>")
        summary.latestAlerts.forEach { a ->
            append("<tr><td>${esc(text(a.timestampMs))}</td><td>${esc(alertTitle(a.type))} <span class=\"note\">${esc(a.type)}</span></td><td>${esc(a.message)}</td><td>${esc(a.deviceId)}</td></tr>")
        }
        append("</table><h2>Events (${summary.events})</h2>")
        if (summary.events > HTML_EVENTS) append("<p>Latest $HTML_EVENTS shown; full list in the attached CSV/JSON.</p>")
        append("<table><tr><th>Time</th><th>What</th><th>Detail</th><th>Position</th></tr>")
        summary.latestEvents.forEach { e ->
            append("<tr><td>${esc(text(e.timestampMs))}</td><td>${esc(eventTitle(e.kind))} <span class=\"note\">${esc(e.kind)}</span></td><td>${esc(e.detail)}</td><td>${osm(e.lat, e.lon)}</td></tr>")
        }
        append("</table><h2>Files made with this page</h2><table><tr><th>File</th><th>SHA-256 fingerprint</th></tr>")
        dataPrints.forEach { (name, print) -> append("<tr><td>${esc(name)}</td><td>$print</td></tr>") }
        append("</table><p class=\"note\">The fingerprint of this page is in the file ending in -fingerprints.txt. ${esc(PRINT_NOTE)}</p>")
        append("</body></html>")
        Unit
    }

    /** Delegates to [ExportFormat.csv] so attacker-controlled strings cannot trigger formulas or break CSV. */
    private fun csvField(s: String?): String = ExportFormat.csv(s)

    private const val DEVICES_HEADER = "id,last_mac,band,display_name,nickname,brand,model,category,kind,classification,tracker_type,first_seen_ms,last_seen_ms,seen_count,last_rssi,rssi_min,rssi_max,observed_lat,observed_lon,observed_accuracy_m,is_own_device,is_allowlisted,wifi_band,wifi_security,radio_details,observed_at_ms\n"

    private fun deviceCsvRow(d: DeviceEntity): String =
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
        ).joinToString(",") + "\n"

    private const val SIGHTINGS_HEADER = "time_local,time_unix_ms,device_id,band,rssi_dbm,phone_lat,phone_lon,gps_accuracy_m\n"

    private fun csvRow(o: ObservationEntity): String =
        listOf(csvField(text(o.timestampMs)), o.timestampMs, csvField(o.deviceId), csvField(o.band), o.rssi, o.lat ?: "", o.lon ?: "", o.gpsAccuracyM ?: "").joinToString(",") + "\n"

    private const val ALERTS_HEADER = "source,time_local,time_unix_ms,type,device_id,detail,lat,lon\n"

    private fun alertCsvRow(a: AlertEntity): String =
        listOf(csvField("alert"), csvField(text(a.timestampMs)), a.timestampMs, csvField(a.type), csvField(a.deviceId), csvField(a.message), "", "").joinToString(",") + "\n"

    private fun eventCsvRow(e: EventEntity): String =
        listOf(csvField("event"), csvField(text(e.timestampMs)), e.timestampMs, csvField(e.kind), csvField(e.deviceId), csvField(e.detail), e.lat ?: "", e.lon ?: "").joinToString(",") + "\n"

    private fun jsonStr(s: String?): String = ExportFormat.jsonString(s)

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
        append("\"observedLat\": ").append(ExportFormat.jsonNumber(d.observedLat)).append(", ")
        append("\"observedLon\": ").append(ExportFormat.jsonNumber(d.observedLon)).append(", ")
        append("\"observedAtMs\": ").append(ExportFormat.jsonNumber(d.observedAtMs)).append(", ")
        append("\"observedAccuracyM\": ").append(ExportFormat.jsonNumber(d.observedAccuracyM)).append(", ")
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
        append("\"lat\": ").append(ExportFormat.jsonNumber(o.lat)).append(", ")
        append("\"lon\": ").append(ExportFormat.jsonNumber(o.lon)).append(", ")
        append("\"gpsAccuracyM\": ").append(ExportFormat.jsonNumber(o.gpsAccuracyM))
        append("}")
    }

    private fun jsonAlert(a: AlertEntity): String = buildString {
        append("    {")
        append("\"rowId\": ").append(a.rowId).append(", ")
        append("\"type\": ").append(jsonStr(a.type)).append(", ")
        append("\"timestampMs\": ").append(a.timestampMs).append(", ")
        append("\"deviceId\": ").append(jsonStr(a.deviceId)).append(", ")
        append("\"message\": ").append(jsonStr(a.message)).append(", ")
        append("\"confidence\": ").append(ExportFormat.jsonNumber(a.confidence)).append(", ")
        append("\"acknowledged\": ").append(a.acknowledged)
        append("}")
    }

    private fun jsonEvent(e: EventEntity): String = buildString {
        append("    {")
        append("\"rowId\": ").append(e.rowId).append(", ")
        append("\"kind\": ").append(jsonStr(e.kind)).append(", ")
        append("\"timestampMs\": ").append(e.timestampMs).append(", ")
        append("\"deviceId\": ").append(jsonStr(e.deviceId)).append(", ")
        append("\"detail\": ").append(jsonStr(e.detail)).append(", ")
        append("\"lat\": ").append(ExportFormat.jsonNumber(e.lat)).append(", ")
        append("\"lon\": ").append(ExportFormat.jsonNumber(e.lon))
        append("}")
    }

    private fun kmlHead(out: Appendable) {
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n")
        out.append("  <Document>\n")
        out.append("    <name>RFWatch Evidence Map</name>\n")
        out.append("    <description>${esc(POSITION_NOTE)}</description>\n")
    }

    /** The first [max] of [rows], newest first; [rows] holds one more when there are more to tell of. */
    private inline fun <T> kmlFolder(out: Appendable, name: String, rows: List<T>, max: Int, place: (T) -> Unit) {
        if (rows.isEmpty()) return
        val title = if (rows.size > max) "$name (latest $max; full list in the CSV)" else "$name (${rows.size})"
        out.append("    <Folder>\n      <name>${esc(title)}</name>\n")
        rows.take(max).forEach(place)
        out.append("    </Folder>\n")
    }

    private fun kmlPlace(out: Appendable, name: String, description: String, lat: Double?, lon: Double?) {
        if (lat == null || lon == null) return
        out.append("      <Placemark>\n")
        out.append("        <name>${esc(name)}</name>\n")
        out.append("        <description>${esc(description)}</description>\n")
        out.append("        <Point><coordinates>").append("%.6f,%.6f,0".format(Locale.US, lon, lat)).append("</coordinates></Point>\n")
        out.append("      </Placemark>\n")
    }
}
