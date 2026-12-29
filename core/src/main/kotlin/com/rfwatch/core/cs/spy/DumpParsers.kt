package com.rfwatch.core.cs.spy

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * What one dump gave. [cutShort] set: part of it was read, but it stopped early or some lines made no
 * sense, so entries may be missing. A dump with nothing recognisable in it is always a [Reading.NotRead].
 */
data class DumpResult<out T>(val reading: Reading<T>, val cutShort: WhyNot? = null)

/** App-op use from one `dumpsys appops`. A null part means the dump didn't include it, not that there was no use. */
data class AppOpsDump(
    /** The last use of each kind, per app. */
    val latest: List<SensorUse>?,
    /** Use minute by minute, about 7 days. */
    val history: List<SensorUse>?,
    /** The oldest record of any kind in [history]. */
    val historyFromMs: Long?,
)

/**
 * Turns the text of Android's `dumpsys` into facts. That text is for people, not programs: it changes with
 * each release and phone makers edit it. So these look for the few words they need, skip what they don't
 * know, and say FORMAT_NOT_RECOGNISED rather than hand back an empty list that would read as "nothing found".
 * Formats were read from the Android 8 to 17 source (Apache-2.0); no parser code from other projects is used.
 */
object DumpParsers {

    // ---- appops ------------------------------------------------------------------------------

    private val KINDS = mapOf(
        "RECORD_AUDIO" to SensorKind.MICROPHONE,
        "RECORD_AUDIO_HOTWORD" to SensorKind.MICROPHONE,
        "RECORD_INCOMING_PHONE_AUDIO" to SensorKind.MICROPHONE,
        "PHONE_CALL_MICROPHONE" to SensorKind.MICROPHONE,
        "RECEIVE_AMBIENT_TRIGGER_AUDIO" to SensorKind.MICROPHONE,
        "RECEIVE_SOUNDTRIGGER_AUDIO" to SensorKind.MICROPHONE, // the same op, renamed in Android 17
        "RECEIVE_SANDBOX_TRIGGER_AUDIO" to SensorKind.MICROPHONE,
        "CAMERA" to SensorKind.CAMERA,
        "PHONE_CALL_CAMERA" to SensorKind.CAMERA,
        "FINE_LOCATION" to SensorKind.LOCATION,
        "COARSE_LOCATION" to SensorKind.LOCATION,
        "MONITOR_LOCATION" to SensorKind.LOCATION,
        "MONITOR_HIGH_POWER_LOCATION" to SensorKind.LOCATION,
        "EMERGENCY_LOCATION" to SensorKind.LOCATION,
        "GPS" to SensorKind.LOCATION,
        "READ_CLIPBOARD" to SensorKind.CLIPBOARD,
        "READ_SMS" to SensorKind.SMS,
        "RECEIVE_SMS" to SensorKind.SMS,
        "RECEIVE_MMS" to SensorKind.SMS,
        "RECEIVE_WAP_PUSH" to SensorKind.SMS,
        "READ_ICC_SMS" to SensorKind.SMS,
        "READ_CONTACTS" to SensorKind.CONTACTS,
        "READ_CALL_LOG" to SensorKind.CALL_LOG,
        "PROJECT_MEDIA" to SensorKind.SCREEN,
        "BIND_ACCESSIBILITY_SERVICE" to SensorKind.ACCESSIBILITY,
        "ACCESS_ACCESSIBILITY" to SensorKind.ACCESSIBILITY,
        "ACCESS_NOTIFICATIONS" to SensorKind.NOTIFICATIONS,
    )

    /** "CAMERA", "READ_SMS". Asked of every row, so no pattern matching. */
    private fun isOp(s: String): Boolean = s.isNotEmpty() && s[0] in 'A'..'Z' && s.all { it in 'A'..'Z' || it in '0'..'9' || it == '_' }

    /** A pattern is slow to try on a phone, and a report has thousands of lines: [fits] is a quick test every match would pass. */
    private inline fun Regex.on(line: String, fits: (String) -> Boolean): MatchResult? = if (fits(line)) matchEntire(line) else null

    /** The name in "CAMERA (allow):" or "READ_SMS (allow / switch COARSE_LOCATION=foreground):", or null. */
    private fun opOf(line: String): String? {
        if (!line.endsWith(")") && !line.endsWith("):")) return null
        val end = line.indexOf(" (")
        return if (end > 0) line.substring(0, end).takeIf(::isOp) else null
    }

    private val OP_LINE_8 = Regex("([A-Z][A-Z0-9_]*): mode=(.*)")
    private val ACCESS = Regex("Access: \\[([a-z]+)-([^\\]]*)\\] ?(\\S+ \\S+) \\(([^)]*)\\)(?: duration=(\\S+))?.*")
    private val ACCESS_9 = Regex("(?:Access: |Reject: )?(pers|top|fgsvc|fg|bg|cch) *= (\\S+ \\S+) \\(([^)]*)\\)")
    private val DISCRETE = Regex("Access \\[([a-z]+)-([^\\]]*)\\] at (\\S+ \\S+)(?: for (-?\\d+) milliseconds)?.*")

    private enum class Part { LATEST, SKIP, TREE, TABLE }

    /**
     * `dumpsys appops`, with or without `--history` and `--include-discrete`. Reads whichever of the three
     * layouts turn up: last use per app (all versions), the history tree (12 to 15) or the history table (16 on).
     */
    fun appOps(lines: Sequence<String>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): DumpResult<AppOpsDump> =
        read(lines) { text, note ->
            val latest = ArrayList<SensorUse>()
            val history = ArrayList<SensorUse>()
            var part = Part.LATEST
            var pkg: String? = null
            var op: String? = null
            var table: Table? = null
            var half: String? = null // a table row broken in two by a line break in the app's own tag
            var inTag = false
            var tagOf: Pair<String, String>? = null
            var blockFrom = 0
            var blockSkipped = false
            var rejects = false // Android 9 lists refusals the same way as uses
            var lastOf9 = -1
            var packages = 0
            var latestGood = 0
            var latestBad = 0
            var sawHistory = false
            var historyGood = 0
            var historyBad = 0
            var treeApps = 0
            var oldest: Long? = null

            fun use(what: String?, at: Long, durationMs: Long?, state: String, running: Boolean = false): SensorUse? {
                val kind = KINDS[what] ?: return null
                return SensorUse(pkg ?: return null, kind, at, durationMs?.takeIf { it > 0 }, stateOf(state), running)
            }

            fun remember(at: Long) { oldest = minOf(oldest ?: at, at) }

            for (raw in text) {
                val line = raw.trim()
                if (part == Part.TABLE) {
                    if (line.isEmpty() && half == null) { part = Part.LATEST; pkg = null; op = null; continue }
                    val t = table ?: continue
                    val joined = half?.let { "$it $raw" }?.takeIf { !t.starts(raw) } ?: raw
                    val row = t.row(joined)
                    if (row == null && t.starts(joined) && joined.length < LONGEST_ROW) {
                        if (half != null && joined === raw) historyBad++
                        half = joined
                        continue
                    }
                    half = null
                    val at = row?.let { stamp(it[t.time], zone) }?.takeIf { it <= nowMs + DAY }
                    if (row == null || at == null || !isOp(row[t.op]) || row[t.pkg].isBlank()) { historyBad++; continue }
                    historyGood++
                    remember(at)
                    val lasted = if (t.duration >= 0) row[t.duration].trim().toLongOrNull() else null
                    // Only refused, or done for another app that has its own row. Android 17 writes how long a use took in a
                    // row of its own, when it ends, with a count of 0.
                    if (t.count >= 0 && row[t.count].trim() == "0" && (lasted ?: 0) <= 0) continue
                    if (t.flags >= 0 && !countsAsUse(row[t.flags])) continue
                    pkg = row[t.pkg].trim()
                    use(row[t.op], at, lasted, if (t.state >= 0) row[t.state] else "")
                        ?.let { history += it }
                    continue
                }
                if (line.isEmpty()) continue
                val header = Table.of(line)
                if (header != null) { table = header; part = Part.TABLE; sawHistory = true; continue }
                when {
                    line.startsWith("Discrete accesses:") -> { part = Part.TREE; sawHistory = true; pkg = null; op = null; continue }
                    line.startsWith("AppOps Historical Service State") -> { part = Part.SKIP; continue }
                    line.endsWith("AppOps Service state:") -> { part = Part.LATEST; continue }
                }
                when (part) {
                    Part.TREE -> {
                        // The tag is the app's own text. Android always prints an access under it, so skip to that.
                        if (inTag && !line.startsWith("Access")) continue
                        inTag = line.startsWith("Attribution: ")
                        val hit = DISCRETE.on(line) { it.startsWith("Access [") }
                        val at = hit?.let { stamp(it.groupValues[3], zone) }?.takeIf { it <= nowMs + DAY }
                        when {
                            hit != null && at != null && op != null && pkg != null -> {
                                historyGood++
                                remember(at)
                                if (countsAsUse(hit.groupValues[2])) {
                                    use(op, at, hit.groupValues[4].toLongOrNull(), hit.groupValues[1])?.let { history += it }
                                }
                            }
                            line.startsWith("Uid: ") -> { treeApps++; pkg = null; op = null }
                            line.startsWith("Package: ") -> { pkg = line.substring(9).trim(); op = null }
                            line.startsWith("Attribution: ") || line.startsWith("Device: ") || line.startsWith("Largest chain id") -> Unit
                            isOp(line) -> op = line
                            else -> historyBad++
                        }
                    }
                    Part.LATEST -> {
                        if (line.startsWith("Uid ") && line.endsWith(":")) { pkg = null; op = null; continue }
                        if (line.startsWith("Package ") && line.endsWith(":")) { pkg = line.substring(8, line.length - 1).trim(); op = null; packages++; continue }
                        val app = pkg ?: continue
                        val old = OP_LINE_8.on(line) { it.contains(": mode=") }
                        if (old != null) {
                            // Android 8: all on one line.
                            val fields = old.groupValues[2].split(';').map { it.trim() }
                            val ago = fields.firstOrNull { it.startsWith("time=") }?.removePrefix("time=")?.substringBefore(' ') ?: continue
                            val running = old.groupValues[2].contains("(running)")
                            val at = duration(ago)?.let { nowMs - it }
                            if (at == null) { latestBad++; continue }
                            latestGood++
                            val lasted = fields.firstOrNull { it.startsWith("duration=") }?.removePrefix("duration=")?.let(::duration)
                            use(old.groupValues[1], at, lasted, "", running)?.let { latest += it }
                            continue
                        }
                        val opLine = opOf(line)
                        if (opLine != null) { op = opLine; rejects = false; lastOf9 = -1; tagOf = app to opLine; blockFrom = latest.size; blockSkipped = false; continue }
                        if (line.endsWith("=[")) {
                            // A tag always sits under an op, so without one the "Package" line above was part of the tag.
                            if (op == null) tagOf?.let { pkg = it.first; op = it.second }
                            blockFrom = latest.size; blockSkipped = false
                            continue
                        }
                        if (op == null) continue
                        if (line.startsWith("Reject:")) { rejects = true; continue }
                        val hit = ACCESS.on(line) { it.startsWith("Access: [") }
                        if (hit != null) {
                            val at = moment(hit.groupValues[4], hit.groupValues[3], nowMs, zone)
                            if (at == null) { latestBad++; continue }
                            latestGood++
                            if (countsAsUse(hit.groupValues[2])) {
                                use(op, at, hit.groupValues[5].takeIf { it.isNotEmpty() }?.let(::duration), hit.groupValues[1])?.let { latest += it }
                            } else blockSkipped = true
                            continue
                        }
                        val nine = ACCESS_9.on(line) { it.contains("= ") }
                        if (nine != null) {
                            if (line.startsWith("Access:")) rejects = false
                            if (rejects) continue
                            val at = moment(nine.groupValues[3], nine.groupValues[2], nowMs, zone)
                            if (at == null) { latestBad++; continue }
                            latestGood++
                            use(op, at, null, nine.groupValues[1])?.let {
                                latest += it
                                if (lastOf9 < 0 || latest[lastOf9].atMs < at) lastOf9 = latest.lastIndex
                            }
                            continue
                        }
                        when {
                            line.startsWith("Access:") -> latestBad++
                            line.startsWith("Running start at: ") -> duration(line.substring(18).trim())?.let { ago ->
                                // From Android 11 the use still going is in the list above too, and only there does it say how.
                                val same = (blockFrom until latest.size).lastOrNull { abs(latest[it].atMs - (nowMs - ago)) < SAME_START }
                                val kind = KINDS[op]
                                when {
                                    same != null -> latest[same] = latest[same].copy(running = true)
                                    kind != null && !(blockSkipped && latest.size == blockFrom) -> latest += SensorUse(app, kind, nowMs - ago, null, UseState.UNKNOWN, running = true)
                                }
                            } ?: run { latestBad++ }
                            // Android 9 gives one duration, for the most recent use.
                            line.startsWith("duration=") && lastOf9 >= 0 ->
                                latest[lastOf9] = latest[lastOf9].copy(durationMs = duration(line.substring(9).trim())?.takeIf { it > 0 })
                        }
                    }
                    Part.SKIP, Part.TABLE -> Unit
                }
            }

            if (half != null) historyBad++
            // A phone always has apps with some use on record, so none at all means the layout has changed.
            val gotLatest = packages > 0 && latestGood > 0 && latestGood >= latestBad
            val gotHistory = sawHistory && historyGood >= historyBad && (historyGood > 0 || (historyBad == 0 && treeApps == 0))
            if (latestBad + historyBad > 0 || (sawHistory && !gotHistory) || (packages > 0 && !gotLatest)) note(WhyNot.FORMAT_NOT_RECOGNISED)
            if (!gotLatest && !gotHistory) null
            else AppOpsDump(latest.takeIf { gotLatest }, history.takeIf { gotHistory }, oldest.takeIf { gotHistory })
        }

    /** The history table names its columns, and they move between releases, so go by name. */
    private class Table(
        val width: Int, val pkg: Int, val op: Int, val time: Int,
        val tag: Int, val state: Int, val flags: Int, val duration: Int, val count: Int,
    ) {
        /** An attribution tag is the app's own text and may hold a '|': count from the right after it. */
        fun row(line: String): List<String>? {
            val cells = line.split('|')
            if (cells.size == width) return cells
            if (cells.size < width || tag < 0) return null
            val extra = cells.size - width
            return cells.subList(0, tag) + cells.subList(tag, tag + extra + 1).joinToString("|") + cells.subList(tag + extra + 1, cells.size)
        }

        /** Whole up to the tag, which is the only part that can hold a line break. */
        fun starts(line: String): Boolean {
            val cells = line.split('|')
            return tag > maxOf(pkg, op) && cells.size > tag && cells[0].trim().toIntOrNull() != null && isOp(cells[op])
        }

        companion object {
            fun of(line: String): Table? {
                if (!line.contains("|PACKAGE_NAME|") || !line.contains("OP_NAME")) return null
                val names = line.split('|').map { it.trim() }
                val t = Table(
                    names.size, names.indexOf("PACKAGE_NAME"), names.indexOf("OP_NAME"), names.indexOf("ACCESS_TIME"),
                    names.indexOf("ATTRIBUTION_TAG"), names.indexOf("UID_STATE"), names.indexOf("OP_FLAGS"),
                    names.indexOf("DURATION"), names.indexOf("ACCESS_COUNTS"),
                )
                return t.takeIf { it.pkg >= 0 && it.op >= 0 && it.time >= 0 }
            }
        }
    }

    /**
     * When one app acts for another, Android writes it down twice. Keep the entry of the app that got the
     * data and drop the go-between's, as Android's own privacy dashboard does (OP_FLAGS_ALL_TRUSTED).
     */
    private fun countsAsUse(flags: String): Boolean {
        val f = flags.trim().split('|')
        return f.none { it == "tp" || it == "upd" } || f.any { it == "s" || it == "up" || it == "tpd" }
    }

    /** "fg" also covers a service another app is using, and "pers" is part of the system: neither says "on screen". */
    private fun stateOf(s: String): UseState = when (s.trim()) {
        "top" -> UseState.ON_SCREEN
        "fgsvc", "fgsvcl" -> UseState.SERVICE
        "bg", "cch" -> UseState.BACKGROUND
        else -> UseState.UNKNOWN
    }

    /**
     * Joins uses that touch, newest first. The history is kept in one-minute steps, so an hour of recording
     * arrives as 60 rows, and precise and rough location come as separate rows for the same minute.
     */
    fun join(uses: List<SensorUse>): List<SensorUse> {
        val out = ArrayList<SensorUse>()
        uses.filter { !it.running }.groupBy { Triple(it.packageName, it.what, it.state) }.values.forEach { group ->
            var start = 0L
            var end = 0L
            var touches = 0L
            var cur: SensorUse? = null
            fun flush() { cur?.let { out += it.copy(atMs = start, durationMs = (end - start).takeIf { d -> d > 0 }) } }
            for (u in group.sortedBy { it.atMs }) {
                val uEnd = u.atMs + (u.durationMs ?: 0)
                // A row stands for its whole minute, so the next one touches it. A quiet minute in between ends the use.
                val reach = maxOf(uEnd, u.atMs + MINUTE)
                if (cur != null && u.atMs <= touches) {
                    end = maxOf(end, uEnd); touches = maxOf(touches, reach)
                } else {
                    flush()
                    cur = u; start = u.atMs; end = uEnd; touches = reach
                }
            }
            flush()
        }
        return (out + uses.filter { it.running }.distinct()).sortedByDescending { it.atMs }
    }

    // ---- activity services -------------------------------------------------------------------

    private val SERVICE = Regex("\\* ServiceRecord\\{\\S+ u\\d+ ([^/\\s]+)/(.+?)(?: c:\\S+)?\\}")
    private val TYPES = Regex("(?:^| )types=(?:0x)?([0-9A-Fa-f]{1,8})(?: |$)")

    /** The names used in an app's manifest, by their bit in ServiceInfo. */
    private val SERVICE_TYPES = listOf(
        0 to "dataSync", 1 to "mediaPlayback", 2 to "phoneCall", 3 to "location", 4 to "connectedDevice", 5 to "mediaProjection",
        6 to "camera", 7 to "microphone", 8 to "health", 9 to "remoteMessaging", 10 to "systemExempted", 11 to "shortService",
        13 to "mediaProcessing", 30 to "specialUse",
    )

    /**
     * `dumpsys activity services`: every service running now. Ones waiting to be restarted are left out. Any app
     * can put its own lines into its record, in the intent or the notification, so a line that would take a service
     * off the list, or make it look smaller, never beats one that says it's running.
     */
    fun services(lines: Sequence<String>, nowMs: Long): DumpResult<List<RunningService>> = read(lines) { text, note ->
        val out = ArrayList<RunningService>()
        var records = 0
        var none = false
        var indent = 0
        var cur: RunningService? = null
        var hosted = true
        var stopped = 0
        val seen = HashSet<String>()
        fun flush() { cur?.takeIf { hosted }?.let { out += it }; cur = null }

        for (raw in text) {
            val line = raw.trim()
            if (line == "(nothing)" && records == 0) { none = true; continue }
            val depth = raw.length - raw.trimStart().length
            if (line.startsWith("* ") && (cur == null || depth <= indent)) {
                // Android prints "packageName=" straight after the intent, so a new record can't start before it.
                if (cur != null && "intent" in seen && "packageName" !in seen) { stopped++; continue }
                flush()
                if (!line.startsWith("* ServiceRecord{")) continue
                val hit = SERVICE.matchEntire(line)
                if (hit == null) { note(WhyNot.FORMAT_NOT_RECOGNISED); continue }
                val (pkg, cls) = hit.destructured
                records++
                indent = depth
                hosted = true
                seen.clear()
                cur = RunningService(pkg, if (cls.startsWith(".")) pkg + cls else cls, foreground = false, sinceMs = null)
                continue
            }
            val s = cur ?: continue
            when (val key = line.substringBefore('=', "")) {
                "intent" -> seen += key
                "packageName" -> { seen += key; stopped = 0 }
                "app" -> if (line != "app=null") { hosted = true; seen += key } else if (seen.add(key)) hosted = false
                "isForeground" -> cur = s.copy(
                    foreground = s.foreground || line.startsWith("isForeground=true"),
                    types = s.types + TYPES.find(line.substringBefore(" foregroundNoti="))?.let { typeNames(it.groupValues[1]) }.orEmpty(),
                )
                "createTime", "created" -> duration(line.substringAfter('=').substringBefore(' '))?.let { nowMs - abs(it) }?.let { at ->
                    cur = s.copy(sinceMs = minOf(s.sinceMs ?: at, at))
                }
            }
        }
        flush()
        if (stopped > 0) note(WhyNot.FORMAT_NOT_RECOGNISED)
        // Every phone runs some services, so an empty list is only believed when Android says "(nothing)".
        if (records == 0 && !none) null else out
    }

    private fun typeNames(hex: String): Set<String> {
        val bits = hex.toLong(16)
        if (bits == 0xFFFFFFFFL) return emptySet() // "whatever the manifest says"
        return SERVICE_TYPES.filter { (bit, _) -> bits and (1L shl bit) != 0L }.mapTo(LinkedHashSet()) { it.second }
    }

    // ---- jobscheduler ------------------------------------------------------------------------

    private val REGISTERED = Regex("Registered (\\d+) jobs:")
    private const val WORK_MANAGER = "androidx.work.impl.background.systemjob.SystemJobService"

    /** `dumpsys jobscheduler`: work Android will start for each app. Stops reading once past the list. */
    fun jobs(lines: Sequence<String>): DumpResult<List<SelfWake>> = read(lines) { text, note ->
        val out = LinkedHashSet<SelfWake>()
        var expected = -1
        var found = 0
        var indent = 0
        var pkg: String? = null
        var what: String? = null
        var every: Long? = null
        var persisted = false
        fun flush() {
            pkg?.let { out += SelfWake(it, what ?: JOB, every, null, persisted); found++ }
            pkg = null; what = null; every = null; persisted = false
        }
        for (raw in text) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val depth = raw.length - raw.trimStart().length
            if (expected < 0) {
                REGISTERED.matchEntire(line)?.let { expected = it.groupValues[1].toIntOrNull() ?: 0; indent = depth }
                continue
            }
            if (depth <= indent) break
            when {
                line.startsWith("JOB ") -> flush()
                line.startsWith("Source: ") && pkg == null -> pkg = line.substringAfter(" pkg=", "").substringBefore(' ').ifBlank { null }
                line.startsWith("Service: ") && what == null -> what = line.substring(9).trim().let { name ->
                    if (name.endsWith(WORK_MANAGER)) JOB else "$JOB: ${shortClass(name)}"
                }
                line.startsWith("PERIODIC: interval=") -> every = duration(line.substring(19).substringBefore(' '))?.takeIf { it > 0 }
                line == "PERSISTED" -> persisted = true
            }
        }
        flush()
        if (expected > found) note(WhyNot.FORMAT_NOT_RECOGNISED)
        if (expected < 0 || (expected > 0 && found == 0)) null else out.toList()
    }

    // ---- alarm -------------------------------------------------------------------------------

    private val PENDING = Regex(".*\\bAlarm\\{.* (\\S+)\\}")
    private val REPEAT = Regex("(?:^| )repeatInterval=(\\d+)")
    private val STATS_APP = Regex("(?:\\*ACTIVE\\* )?[^:\\s]+:(\\S+) \\S+ running, \\d+ wakeups:")
    private val STATS_TAG = Regex("(?:\\*ACTIVE\\* )?\\S+ \\d+ wakes (\\d+) alarms, last \\S+:")

    /** `dumpsys alarm`: alarms that repeat, and how often each has gone off since the phone last started. */
    fun alarms(lines: Sequence<String>): DumpResult<List<SelfWake>> = read(lines) { text, note ->
        val every = LinkedHashMap<Pair<String, String>, Long>()
        val counts = LinkedHashMap<Pair<String, String>, Int>()
        var pkg: String? = null
        var tag: String? = null
        var count: Int? = null
        var pending = 0
        var stats = false
        var apps = 0
        var bad = 0
        for (raw in text) {
            val line = raw.trim()
            if (!stats) {
                if (line == "Alarm Stats:") { stats = true; pkg = null; continue }
                // The tag is the app's own text, so look for it first: it may read like the start of another alarm.
                val alarm = if (line.startsWith("tag=")) null else PENDING.on(line) { it.contains("Alarm{") }
                when {
                    alarm != null -> { pkg = alarm.groupValues[1]; tag = null; pending++ }
                    line.startsWith("tag=") -> if (tag == null) tag = line.substring(4)
                    line.contains("repeatInterval=") -> REPEAT.find(line)?.let { hit ->
                        val ms = hit.groupValues[1].toLongOrNull() ?: 0
                        val p = pkg
                        if (ms > 0 && p != null) every[p to (tag ?: "")] = ms
                        pkg = null
                    }
                }
                continue
            }
            if (line.isEmpty()) break
            val app = STATS_APP.matchEntire(line)
            val filter = STATS_TAG.matchEntire(line)
            when {
                app != null -> { pkg = app.groupValues[1]; apps++; count = null }
                filter != null && pkg != null -> count = filter.groupValues[1].toIntOrNull()
                count != null -> { counts.merge(pkg.orEmpty() to line, count!!, Int::plus); count = null }
                else -> bad++
            }
        }
        if (bad > 0 || (!stats && pending > 0)) note(WhyNot.FORMAT_NOT_RECOGNISED)
        if ((!stats && pending == 0) || (stats && apps == 0 && bad > 0)) return@read null
        (every.keys + counts.keys).map { key ->
            SelfWake(key.first, listOf(ALARM, alarmName(key.first, key.second)).filter { it.isNotEmpty() }.joinToString(": "), every[key], counts[key], survivesRestart = false)
        }
    }

    private fun alarmName(pkg: String, tag: String): String =
        tag.removePrefix("*walarm*:").removePrefix("*alarm*:").let { if (it.startsWith("$pkg/")) shortClass(it) else it.removePrefix("$pkg.") }

    private fun shortClass(component: String) = component.substringAfterLast('/').substringAfterLast('.')

    private const val JOB = "Scheduled job"
    private const val ALARM = "Alarm"

    // ---- media_projection --------------------------------------------------------------------

    private val PROJECTION_OLD = Regex("\\((\\S+), uid=\\d+\\): \\S+")

    /** `dumpsys media_projection`: who is recording or sharing the screen now. */
    fun screenCapture(lines: Sequence<String>): DumpResult<List<String>> = read(lines) { text, _ ->
        val out = LinkedHashSet<String>()
        var inside = false
        var none = false
        for (raw in text) {
            val line = raw.trim()
            when {
                line.startsWith("Media Projection:") -> { inside = true; if (line.endsWith(": null")) none = true }
                !inside -> Unit
                line == "null" -> none = true
                line.startsWith("packageName: ") -> out += line.substring(13).trim()
                else -> PROJECTION_OLD.matchEntire(line)?.let { out += it.groupValues[1] }
            }
        }
        if (out.isEmpty() && !none) null else out.toList()
    }

    // ---- media.camera and audio: short logs, used when there is no history ---------------------

    private val EVENT = Regex("(\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d) : (.*)")
    private val CAMERA = Regex("(CONNECT|DISCONNECT) device (\\S+) client for package (\\S+).* \\(PID (\\d+)\\).*")

    /** `dumpsys media.camera`: the last 100 camera events since the phone started. */
    fun camera(lines: Sequence<String>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): DumpResult<List<SensorUse>> = read(lines) { text, note ->
        val events = ArrayList<Pair<Long, List<String>>>()
        var inside = false
        var bad = 0
        for (raw in text) {
            val line = raw.trim()
            if (!inside) { inside = line.contains("events log", ignoreCase = true) || line.contains("client events", ignoreCase = true); continue }
            if (line.isEmpty()) break
            if (line == "..." || line.startsWith("[")) continue
            val hit = EVENT.matchEntire(line)
            val at = hit?.let { stamp(it.groupValues[1], zone, nowMs) }
            if (at == null) { bad++; continue }
            CAMERA.matchEntire(hit.groupValues[2])?.let { events += at to it.groupValues.drop(1) }
        }
        if (bad > 0) note(WhyNot.FORMAT_NOT_RECOGNISED)
        if (!inside || (bad > 0 && events.isEmpty())) return@read null
        // Newest first in the log. Read it backwards so each start meets its stop.
        val open = HashMap<String, SensorUse>()
        val out = ArrayList<SensorUse>()
        for ((at, e) in events.asReversed()) {
            val (what, device, pkg, pid) = e
            val key = "$device $pid"
            if (what == "CONNECT") open.put(key, SensorUse(pkg, SensorKind.CAMERA, at, null, UseState.UNKNOWN))?.let { out += it }
            else open.remove(key)?.let { out += it.copy(durationMs = (at - it.atMs).takeIf { d -> d > 0 }) }
        }
        (out + open.values).sortedByDescending { it.atMs }
    }

    private val RECORDING = Regex("(\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d[:.]\\d{3}) rec (start|update|stop|release) riid:(-?\\d+) uid:(-?\\d+) session:(-?\\d+) src:(.*)")

    /** `dumpsys audio`: the last 50 microphone events since the phone started. "silenced" means the app only got silence. */
    fun recordings(lines: Sequence<String>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): DumpResult<List<SensorUse>> = read(lines) { text, note ->
        val open = LinkedHashMap<String, SensorUse>()
        val out = ArrayList<SensorUse>()
        var inside = false
        for (raw in text) {
            val line = raw.trim()
            if (!inside) { inside = line.contains("recording activity", ignoreCase = true); continue }
            if (line.isEmpty()) break
            val hit = RECORDING.matchEntire(line)
            if (hit == null) { if (EVENT_START.containsMatchIn(line)) note(WhyNot.FORMAT_NOT_RECOGNISED) else if (line.startsWith("#") || line.startsWith("Events log")) break; continue }
            val (time, what, riid, uid, session, rest) = hit.destructured
            val at = stamp(time, zone, nowMs)
            if (at == null) { note(WhyNot.FORMAT_NOT_RECOGNISED); continue }
            val key = if (riid == "-1") "$uid/$session" else riid
            val pkg = rest.substringAfter(" pack:", "").trim()
            val heard = !(" $rest ".contains(" silenced ") && !rest.contains("not silenced"))
            if (what == "stop" || what == "release") open.remove(key)?.let { out += it.copy(durationMs = (at - it.atMs).takeIf { d -> d > 0 }) }
            else if (!heard) open.remove(key)?.let { out += it.copy(durationMs = (at - it.atMs).takeIf { d -> d > 0 }) }
            else if (pkg.isNotEmpty() && key !in open) open[key] = SensorUse(pkg, SensorKind.MICROPHONE, at, null, UseState.UNKNOWN)
        }
        if (!inside) null else (out + open.values).sortedByDescending { it.atMs }
    }

    private val EVENT_START = Regex("^\\d\\d-\\d\\d \\d\\d:")

    // ---- Shared ------------------------------------------------------------------------------

    private const val MINUTE = 60_000L
    private const val DAY = 86_400_000L
    /** Two ways of saying when one use began, rounded and read a moment apart. */
    private const val SAME_START = 5_000L
    private const val LONGEST_ROW = 2_000

    /**
     * Runs one parser. It returns null for "I didn't recognise this". Android's own error lines, which come in
     * place of the dump or in the middle of it, become the reason.
     */
    private inline fun <T> read(lines: Sequence<String>, parse: (Sequence<String>, note: (WhyNot) -> Unit) -> T?): DumpResult<T> {
        var trouble: WhyNot? = null
        var detail: String? = null
        var cut: WhyNot? = null
        val value = parse(lines.onEach { line ->
            troubleIn(line)?.let { if (trouble == null) { trouble = it; detail = line.trim().take(200) } }
        }) { cut = it }
        val why = trouble
        return when {
            value == null -> DumpResult(Reading.NotRead(why ?: WhyNot.FORMAT_NOT_RECOGNISED, detail))
            why == WhyNot.TIMED_OUT || why == WhyNot.FAILED -> DumpResult(Reading.Read(value), why)
            else -> DumpResult(Reading.Read(value), cut)
        }
    }

    private fun troubleIn(line: String): WhyNot? = when {
        line.startsWith("Permission Denial") -> WhyNot.NEEDS_DEEP_SCAN
        line.startsWith("Can't find service") -> WhyNot.ANDROID_HIDES_IT
        line.startsWith("*** SERVICE") && line.contains("DUMP TIMEOUT") -> WhyNot.TIMED_OUT
        line.startsWith("Exception occurred while dumping") || line.startsWith("Security exception: ") -> WhyNot.FAILED
        // dumpsys writes these beside the dump, so they can land in the middle of a line.
        line.contains("Error dumping service") || line.contains("Error with service '") || line.contains("while dumping service") ||
            line.startsWith("Error while dumping") || line.startsWith("Failed to create pipe") -> WhyNot.FAILED
        else -> null
    }

    /** Prefers "how long ago", which has no time zone or calendar to get wrong. */
    private fun moment(ago: String, clock: String, nowMs: Long, zone: ZoneId): Long? =
        duration(ago)?.let { nowMs - abs(it) } ?: stamp(clock, zone)?.takeIf { it <= nowMs + DAY }

    /** Android's own short form: "+1d2h3m4s5ms", "-4m10s2ms", "0". Null for "--" (never) or anything else. */
    internal fun duration(s: String): Long? {
        if (s == "0") return 0
        var i = 0
        val sign = if (s.startsWith("-")) -1 else 1
        if (s.startsWith("-") || s.startsWith("+")) i++
        var total = 0L
        var parts = 0
        while (i < s.length) {
            var n = 0L
            val from = i
            while (i < s.length && s[i] in '0'..'9' && i - from < 12) n = n * 10 + (s[i++] - '0')
            if (i == from) return null
            val unit = when {
                s.startsWith("ms", i) -> { i += 2; 1L }
                s.startsWith("d", i) -> { i++; DAY }
                s.startsWith("h", i) -> { i++; 60 * MINUTE }
                s.startsWith("m", i) -> { i++; MINUTE }
                s.startsWith("s", i) -> { i++; 1000L }
                else -> return null
            }
            total += n * unit
            parts++
        }
        return if (parts == 0) null else sign * total
    }

    /**
     * "2026-12-28 03:12:00.000", or "12-28 03:12:04" when [recentTo] is given to work out the year. Android
     * prints these with the phone's language, so the digits may be Arabic, Persian or others.
     */
    internal fun stamp(s: String, zone: ZoneId, recentTo: Long? = null): Long? {
        val n = ArrayList<Int>(7)
        var cur = -1
        for (c in s) {
            val d = Character.digit(c, 10)
            if (d >= 0) { cur = (if (cur < 0) 0 else cur) * 10 + d; if (cur > 9999) return null }
            else if (cur >= 0) { n += cur; cur = -1 }
        }
        if (cur >= 0) n += cur
        fun at(year: Int, from: Int): Long? = try {
            LocalDateTime.of(year, n[from], n[from + 1], n[from + 2], n[from + 3], n[from + 4], (n.getOrNull(from + 5) ?: 0) * 1_000_000)
                .atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeException) { null }
        if (recentTo == null) return if (n.size in 6..7 && n[0] > 1970) at(n[0], 1) else null
        if (n.size !in 5..6) return null
        val year = Instant.ofEpochMilli(recentTo).atZone(zone).year
        return at(year, 0)?.takeIf { it <= recentTo + DAY } ?: at(year - 1, 0)
    }
}
