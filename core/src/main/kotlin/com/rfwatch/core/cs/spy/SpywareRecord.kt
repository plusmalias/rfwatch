package com.rfwatch.core.cs.spy

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The phone as its maker names it. Never pass the name the owner gave it, which is often their own ("Sam's Pixel"). */
data class RecordPhone(val model: String, val androidVersion: String, val securityPatch: String? = null, val build: String? = null)

/** FINDINGS leaves ordinary apps out: a full list shows a lot about someone, such as health or dating apps. */
enum class RecordScope { FINDINGS, EVERY_APP }

/**
 * "Save a record": one web page that needs nothing else, for police or a support worker. It holds no script,
 * link or remote content, because app names in it are chosen by whoever made the app, who may be hostile.
 *
 * The file ends with a SHA-256 of everything above [END], so a copy can be checked for changes ([isUnchanged]).
 */
object SpywareRecord {
    private const val END = "<!--rfwatch-end-->"
    private const val MAX_TEXT = 400
    private const val MAX_ROWS = 100

    fun html(
        report: ScanReport,
        phone: RecordPhone,
        appVersion: String,
        savedAtMs: Long,
        zone: ZoneId,
        scope: RecordScope = RecordScope.FINDINGS,
    ): String {
        val content = Page(report, phone, appVersion, savedAtMs, zone, scope).build() + "\n$END\n"
        return content + footer(sha256(content))
    }

    /** The SHA-256 printed at the end of [html], or null if this isn't one of our records. */
    fun printedHash(html: String): String? {
        val end = html.indexOf("\n$END\n")
        return if (end < 0) null else Regex("<code id=\"sha256\">([0-9a-f]{64})</code>").find(html, end)?.groupValues?.get(1)
    }

    /** True when nothing in the file has changed, the closing part included. It can't show who changed it, or that nobody made a new one. */
    fun isUnchanged(html: String): Boolean {
        val at = html.indexOf("\n$END\n")
        if (at < 0) return false
        val content = html.substring(0, at + END.length + 2)
        return html == content + footer(sha256(content))
    }

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun footer(hash: String) = """
        |<section><h2>Checking this file for changes</h2>
        |<p>SHA-256 of everything above this heading:<br><code id="sha256">$hash</code></p>
        |<p>If this number was written down or photographed when the file was saved, it can show later that the file is the same.
        |It can't show that by itself, because someone who changes the file can work out a new number.</p>
        |<p class="note">To work it out again on a Mac or Linux computer: <code>sed '/^&lt;!--rfwatch-end--&gt;$/q' FILE.html | shasum -a 256</code></p>
        |</section></body></html>
        |""".trimMargin()

    /** Text from outside made fit to show: nothing invisible, nothing that reorders the line, nothing endless. */
    internal fun visible(raw: String?, max: Int = MAX_TEXT): String {
        val s = raw.orEmpty()
        val out = StringBuilder()
        var seen = false
        var marks = 0
        var i = 0
        while (i < s.length) {
            if (out.length >= max) { out.append("… (cut short, ${s.length} characters in all)"); break }
            val c = s.codePointAt(i)
            i += Character.charCount(c)
            val type = Character.getType(c)
            // Marks stack upwards without end, over the lines around them. No script needs more than a few on one letter.
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()) {
                if (++marks <= MAX_MARKS) { out.appendCodePoint(c); seen = seen || !drawsNothing(c) }
                continue
            }
            if (marks > MAX_MARKS) out.append("(${marks - MAX_MARKS} more marks)")
            marks = 0
            when {
                Character.isWhitespace(c) || Character.isSpaceChar(c) || c == 0x85 -> out.append(' ')
                // Joiners shape letters in several scripts and join emoji, so they stay.
                c == 0x200C || c == 0x200D -> out.appendCodePoint(c)
                type == Character.FORMAT.toInt() || type == Character.UNASSIGNED.toInt() || c in AppRules.DRAWN_AS_NOTHING -> { out.append("[U+%04X]".format(Locale.ROOT, c)); seen = true }
                type == Character.CONTROL.toInt() || type == Character.SURROGATE.toInt() -> { out.append('\uFFFD'); seen = true }
                else -> { out.appendCodePoint(c); seen = true }
            }
        }
        if (marks > MAX_MARKS) out.append("(${marks - MAX_MARKS} more marks)")
        return if (seen) out.toString().trim() else ""
    }

    private const val MAX_MARKS = 8

    /** Marks that only change how the letter before them is drawn. */
    private fun drawsNothing(c: Int) = c == 0x034F || c in 0x17B4..0x17B5 || c in 0x180B..0x180F || c in 0xFE00..0xFE0F || c in 0xE0100..0xE01EF

    internal fun esc(raw: String?, max: Int = MAX_TEXT): String = visible(raw, max)
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    private class Page(
        val report: ScanReport,
        val phone: RecordPhone,
        val appVersion: String,
        val savedAtMs: Long,
        val zone: ZoneId,
        val scope: RecordScope,
    ) {
        private val sb = StringBuilder()
        // The offset is printed on every time because it differs between summer and winter.
        private val stamp = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm:ss 'UTC'xxx", Locale.ENGLISH)

        private fun time(ms: Long): String = stamp.format(Instant.ofEpochMilli(ms).atZone(zone))
        private fun name(a: AppProfile) = "<bdi>${esc(a.label).ifEmpty { "(no visible name)" }}</bdi>"
        private fun nameOf(pkg: String) = report.apps.firstOrNull { it.app.packageName == pkg }?.let { "${name(it.app)} (${esc(pkg)})" } ?: esc(pkg)
        /** False when the bundled list couldn't be opened, so nothing was compared with it. */
        private val compared = report.db.total > 0
        private fun list(items: Collection<String>) = items.joinToString("", "<ul>", "</ul>") { "<li>$it</li>" }
        private fun p(html: String, cls: String? = null) { sb.append(if (cls == null) "<p>" else "<p class=\"$cls\">").append(html).append("</p>\n") }
        private fun h2(text: String) { sb.append("<h2>").append(text).append("</h2>\n") }

        /** Rows are (heading, html). A null value is left out, so pass "Not checked" words where silence would mislead. */
        private fun facts(vararg rows: Pair<String, String?>) {
            sb.append("<table class=\"facts\">")
            rows.forEach { (k, v) -> if (!v.isNullOrEmpty()) sb.append("<tr><th>").append(k).append("</th><td>").append(v).append("</td></tr>\n") }
            sb.append("</table>\n")
        }

        private fun grid(head: List<String>, rows: List<List<String>>) {
            sb.append("<table><thead><tr>").append(head.joinToString("") { "<th>$it</th>" }).append("</tr></thead><tbody>\n")
            rows.forEach { r -> sb.append("<tr>").append(r.joinToString("") { "<td>$it</td>" }).append("</tr>\n") }
            sb.append("</tbody></table>\n")
        }

        private fun why(n: Reading.NotRead) = whyWords(n.why) + (visible(n.detail).takeIf { it.isNotEmpty() }?.let { " (${esc(it)})" } ?: "")
        private fun notChecked(n: Reading.NotRead) = "Not checked. ${why(n)}."

        fun build(): String {
            sb.append("<!doctype html>\n<html lang=\"en-AU\"><head><meta charset=\"utf-8\">\n")
                .append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">\n")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n<title>Phone check record</title>\n<style>").append(CSS).append("</style></head><body>\n")
                .append("<h1>Phone check record</h1>\n")
            p("Made by RF Watch, an app that looks for spyware on the phone it runs on.")
            summary()
            findings()
            health()
            changes()
            paired()
            removedData()
            notChecked()
            if (scope == RecordScope.EVERY_APP) everyApp()
            return sb.toString()
        }

        private fun summary() {
            val known = report.known.size
            val dual = report.apps.count { it.verdict.level == VerdictLevel.KNOWN_DUAL_USE }
            val look = report.apps.count { it.verdict.level == VerdictLevel.LOOK }
            val result = when {
                report.apps.isEmpty() -> "No result. The app list couldn't be read, so no app was checked."
                known > 0 -> count(known, "known spyware app")
                !compared -> "Only partly checked. $LIST_BROKEN"
                report.partlyChecked -> "Only partly checked. No known spyware in what could be checked."
                else -> "No known spyware found"
            }
            sb.append("<p class=\"result\">").append(result).append("</p>\n")
            if (report.apps.isNotEmpty()) {
                val others = listOfNotNull(
                    count(dual, "known app that can be misused", "known apps that can be misused").takeIf { dual > 0 },
                    count(look, "other app to look at", "other apps to look at").takeIf { look > 0 },
                )
                p((others + "${count(report.apps.size, "app")} checked").joinToString(". ") + ". New or hidden spyware can be missed." + if (known > 0 && report.partlyChecked) " Part of the check failed: see \"What was not checked\"." else "")
            }
            facts(
                "Checked" to "${time(report.atMs)}<br>${stamp.format(Instant.ofEpochMilli(report.atMs).atOffset(ZoneOffset.UTC))}",
                "This file saved" to time(savedAtMs),
                "Phone" to esc(phone.model).ifEmpty { "Not known" },
                "Android" to esc(phone.androidVersion).ifEmpty { "Not known" },
                "Security update" to esc(phone.securityPatch),
                "Android build" to esc(phone.build),
                "RF Watch version" to esc(appVersion),
                "Known spyware list" to if (compared) "Built ${esc(report.db.builtOn)}. ${count(report.db.total, "entry", "entries")} covering ${count(report.db.families, "family", "families")}." else "Couldn't be opened",
            )
            h2("How to read this")
            sb.append(
                list(
                    listOf(
                        "It lists what one app could see on this phone at the time above. It doesn't show who installed an app or why.",
                        "Times come from this phone's own clock and from Android's records.",
                        "If this may be needed as evidence, don't remove the app or reset the phone first. Removing an app can also tell the person who installed it.",
                        "Keep this file where only people you trust can open it.",
                    ),
                ),
            ).append("\n")
        }

        private fun findings() {
            val groups = listOf(
                VerdictLevel.KNOWN_SPYWARE to "Known spyware",
                VerdictLevel.KNOWN_DUAL_USE to "Known apps that can be misused",
                VerdictLevel.LOOK to "Other apps to look at",
            )
            groups.forEach { (level, title) ->
                val apps = report.apps.filter { it.verdict.level == level }
                if (apps.isEmpty() && level != VerdictLevel.KNOWN_SPYWARE) return@forEach
                h2("$title (${apps.size})")
                when {
                    apps.isEmpty() -> p(
                        when {
                            report.apps.isEmpty() -> "No app was checked."
                            !compared -> LIST_BROKEN
                            report.partlyChecked -> "None found in what could be checked. New or hidden spyware can be missed."
                            else -> "None found. New or hidden spyware can be missed."
                        },
                    )
                    level == VerdictLevel.KNOWN_DUAL_USE -> p("These are sold openly for other uses, such as family location or remote help. They can also be used to watch someone.")
                    level == VerdictLevel.LOOK && apps.any { r -> r.matches.any { it.strength == MatchStrength.STRONG } } ->
                        p("Nothing here proves these are spyware. If one is on the list for another reason, such as ads, it says so below. Many ordinary apps look like the rest.")
                    level == VerdictLevel.LOOK -> p("Nothing here proves these are spyware. Many ordinary apps look like this.")
                }
                apps.sortedByDescending { it.verdict.score }.forEach(::app)
            }
        }

        private fun app(r: AppReport) {
            val a = r.app
            sb.append("<section class=\"app\"><h3>").append(name(a)).append("</h3>\n")
            if (r.verdict.headline.isNotBlank()) p("<strong>${esc(r.verdict.headline)}</strong>")
            val (listed, inFavour) = r.verdict.evidence.partition { it.group != EvidenceGroup.REASSURING }
            sb.append("<h4>Why it's listed</h4>")
            sb.append(if (listed.isEmpty()) "<p>No reason was recorded.</p>" else list(listed.map { esc(it.text) })).append("\n")
            if (inFavour.isNotEmpty()) sb.append("<h4>In its favour</h4>").append(list(inFavour.map { esc(it.text) })).append("\n")

            r.matches.forEach { m ->
                val f = m.family
                sb.append("<h4>Match with the known list</h4>")
                facts(
                    "Name on the list" to esc(f.name) + if (f.aliases.isEmpty()) "" else " (also called ${esc(f.aliases.joinToString())})",
                    "Kind" to (SpyScorer.kind(f)?.let { esc("On a list of $it") } ?: categoryWords(f.category)),
                    "What matched" to "${indicatorWords(m.kind)}${if (m.addOn) " (an add-on file, not the main one)" else ""}<br><code>${esc(m.value)}</code>",
                    "How sure" to if (m.strength == MatchStrength.STRONG) "This alone identifies it." else "Not proof. Ordinary apps can share this.",
                    "What it collects" to esc(f.does.joinToString()),
                    "How it hides" to esc(f.hides),
                    "Sold as" to esc(f.soldAs),
                    "Where the entry came from" to listOf(esc(m.source), esc(m.seen.ifEmpty { f.seen })).filter { it.isNotEmpty() }.joinToString(", "),
                    "Reports" to f.refs.joinToString("<br>") { esc(it) },
                )
            }

            sb.append("<h4>The app</h4>")
            facts(
                "Name on its icon" to a.iconLabels.joinToString("<br>") { "<bdi>${esc(it).ifEmpty { "(no visible name)" }}</bdi>" },
                "Package name" to "<code>${esc(a.packageName)}</code>",
                "What it is" to listOfNotNull(r.identity.what, r.identity.maker?.let { "Made by $it" }).joinToString(". ") { esc(it) },
                "Copies another app" to esc(r.identity.imitates),
                "Maker's signature" to when (r.identity.cert) {
                    CertCheck.MATCHES -> "Matches the maker's known signature"
                    CertCheck.DIFFERENT -> "Different from the maker's known signature"
                    CertCheck.NO_RECORD -> null
                },
                "Version" to listOf(esc(a.versionName), "(${a.versionCode})").filter { it.isNotEmpty() }.joinToString(" "),
                "Installed" to installed(a.install.firstInstallMs, a),
                "Last updated" to installed(a.install.lastUpdateMs, a),
                "Came from" to sourceWords(a.install.source) + (a.install.installer?.let { " (<code>${esc(it)}</code>)" } ?: ""),
                "Part of the phone's software" to if (a.isSystem) (if (a.isUpdatedSystem) "Yes, since updated" else "Yes") else "No",
                "Icon" to when (a.icon) {
                    IconState.VISIBLE -> "Shows in the app drawer"
                    IconState.NONE -> "None in the app drawer"
                    IconState.SWITCHED_OFF -> "Switched off, so it doesn't show in the app drawer"
                },
                "Switched on" to if (!a.enabled) "No, it's disabled" else if (a.stopped) "Yes, but not started since it was last force stopped" else "Yes",
            )

            sb.append("<h4>What it can do</h4>")
            fun powers(s: PowerState) = a.powers.filterValues { it == s }.keys.sorted().map { powerWords(it) }
            val allowed = a.granted.mapNotNull { PERMISSIONS[it.substringAfterLast('.')] }.distinct().sorted()
            facts(
                "Special powers on now" to (powers(PowerState.ON).takeIf { it.isNotEmpty() }?.let(::list) ?: "None seen"),
                "Accessibility lets it" to a.accessibility.sorted().joinToString { abilityWords(it) },
                "Offered but off now" to powers(PowerState.AVAILABLE).joinToString(),
                "Couldn't be read" to powers(PowerState.UNKNOWN).joinToString(),
                "Allowed to" to (allowed.takeIf { it.isNotEmpty() }?.let(::list) ?: "None of the sensitive permissions"),
                "Starts by itself" to listOfNotNull(
                    "when the phone starts".takeIf { a.selfStart.atBoot }, "on a schedule".takeIf { a.selfStart.declaresJobs },
                ).joinToString().ifEmpty { "Not seen in its setup" },
                "Background work it declares" to esc(a.selfStart.serviceTypes.sorted().joinToString()),
            )
            activity(r)

            sb.append("<h4>For an examiner</h4>")
            val hashes = a.hashes
            facts(
                "Signing certificate SHA-256" to certs(a.certSha256),
                "Signing certificate SHA-1" to certs(a.certSha1),
                "App file (base.apk)" to when (hashes) {
                    is Reading.Read -> "SHA-256 <code>${esc(hashes.value.sha256)}</code><br>SHA-1 <code>${esc(hashes.value.sha1)}</code><br>MD5 <code>${esc(hashes.value.md5)}</code>"
                    is Reading.NotRead -> notChecked(hashes)
                },
                "Files" to a.apkPaths.joinToString("<br>") { "<code>${esc(it)}</code>" },
                "User ID, target SDK" to "${a.uid}, ${a.targetSdk}",
                "Permissions granted" to a.granted.sorted().joinToString("<br>") { "<code>${esc(it)}</code>" }.ifEmpty { "None" },
            )
            sb.append("</section>\n")
        }

        private fun certs(all: List<String>) =
            if (all.isEmpty()) "Not read" else all.mapIndexed { i, c -> "<code>${esc(c)}</code>" + if (i > 0) " (earlier)" else "" }.joinToString("<br>")

        /** Android gives its own apps a made-up date years before the phone existed. */
        private fun installed(ms: Long, a: AppProfile) = when {
            ms <= 0 -> "Not recorded"
            a.isSystem && ms < FACTORY_BEFORE_MS -> "Set at the factory"
            else -> time(ms)
        }

        private fun activity(r: AppReport) {
            val pkg = r.app.packageName
            sb.append("<h4>Activity in the background</h4>")
            val background = report.background
            val a = r.activity
            facts(
                "Android's records" to when (background) {
                    is Reading.NotRead -> notChecked(background)
                    is Reading.Read -> "From ${time(background.value.fromMs)} to ${time(background.value.toMs)}" + (if (a == null) "<br>Nothing recorded for this app" else "") +
                        if (background.value.clockChanged) "<br>${BackgroundWords.CLOCK_CHANGED}" else ""
                },
                "Last opened" to a?.lastOpenedMs?.let(::time),
                "Times opened" to a?.timesOpened?.toString(),
                "Data sent and received" to (a?.data?.let { d -> listOfNotNull(DataUseWords.total(d, a.dataSharedWith), DataUseWords.screenOff(d)).joinToString("<br>") }
                    ?: a?.dataBytes?.let { bytes(it) + BackgroundWords.shared(a.dataSharedWith) }),
            )
            if (a != null && a.runs.isNotEmpty()) {
                p("Times it ran in the background, newest first" + (if (a.runs.size > MAX_ROWS) " ($MAX_ROWS of ${a.runs.size} shown)" else "") + ":")
                grid(listOf("Started", "Stopped", "With the screen off", "Allowed to use", "Service"), a.runs.sortedByDescending { it.startMs ?: 0 }.take(MAX_ROWS).map { run ->
                    listOf(
                        run.startMs?.let(::time) ?: if (run.startUnclear) "Not known, the clock was changed" else "Before the records begin",
                        run.endMs?.let { time(it) + if (run.endKnown) "" else " (about)" } ?: "No stop recorded",
                        duration(run.screenOffMs), esc(run.allowedTypes.sorted().joinToString()), "<code>${esc(run.service)}</code>",
                    )
                })
            }
            when (val deep = report.deep) {
                is Reading.NotRead -> facts("Use of the mic, camera, location and more" to notChecked(deep))
                is Reading.Read -> {
                    val d = deep.value
                    fun <T> row(part: DeepPart, reading: Reading<List<T>>, mine: (T) -> Boolean, say: (T) -> String): String = when (reading) {
                        is Reading.NotRead -> notChecked(reading)
                        is Reading.Read -> reading.value.filter(mine).let { hits ->
                            if (hits.isEmpty()) if (part in d.incomplete) "None in the part that could be read" else "None recorded"
                            else list(hits.take(MAX_ROWS).map(say)) + if (hits.size > MAX_ROWS) "$MAX_ROWS of ${hits.size} shown" else ""
                        }
                    }
                    facts(
                        "Use of the mic, camera, location and more" to if (r.sensorUse.isNotEmpty() && d.sensorUse is Reading.NotRead) list(r.sensorUse.take(MAX_ROWS).map(::use))
                        else row(DeepPart.SENSOR_USE, d.sensorUse, { it.packageName == pkg }, ::use),
                        "Running at the time" to row(DeepPart.RUNNING, d.running, { it.packageName == pkg }) { s ->
                            "<code>${esc(s.service)}</code>" + (s.sinceMs?.let { " since ${time(it)}" } ?: "") + if (s.types.isEmpty()) "" else ", using ${esc(s.types.sorted().joinToString())}"
                        },
                        "Wakes itself" to row(DeepPart.WAKES, d.wakes, { it.packageName == pkg }) { w -> esc(w.what) + (w.everyMs?.let { ", every ${duration(it)}" } ?: "") + (w.count?.let { ", $it times" } ?: "") },
                        "Recording the screen at the time" to when (val s = d.screenCapture) {
                            is Reading.NotRead -> notChecked(s)
                            is Reading.Read -> if (pkg in s.value) "Yes" else "No"
                        },
                        "How far back that goes" to if (d.sensorUse is Reading.NotRead) null else d.sensorUseFromMs?.let { "Mic, camera and location use since ${time(it)}" } ?: "Android kept no history, only the last use of each",
                    )
                }
            }
        }

        private fun use(u: SensorUse) = "${sensorWords(u.what)}, ${time(u.atMs)}" + (u.durationMs?.let { " for ${if (it % 60_000 == 0L) "up to " else ""}${duration(it)}" } ?: "") + when (u.state) {
            UseState.ON_SCREEN -> ", while on screen"
            UseState.SERVICE -> ", from a background service"
            UseState.BACKGROUND -> ", in the background"
            UseState.UNKNOWN -> ""
        } + if (u.running) ", still in use when checked" else ""

        private fun health() {
            h2("Phone health")
            if (report.health.isEmpty()) return p("Not checked.")
            grid(listOf("Check", "Result", "What was found", "What it means"), report.health.sortedByDescending { it.state.ordinal.takeIf { o -> o < HealthState.COULD_NOT_CHECK.ordinal } ?: -1 }.map { c ->
                listOf(
                    esc(c.title), healthWords(c.state),
                    listOfNotNull(esc(c.found).ifEmpty { null }, c.why?.let { whyWords(it) }, named(c)).joinToString("<br>"),
                    esc(c.meaning),
                )
            })
        }

        /** A check with nothing wrong names ordinary apps, which the short file promises to leave out. */
        private fun named(c: HealthCheck): String? = when {
            c.packages.isEmpty() -> null
            c.state == HealthState.GOOD && scope == RecordScope.FINDINGS -> "${count(c.packages.size, "app")}, not named here"
            else -> c.packages.joinToString("<br>") { nameOf(it) }
        }

        private fun changes() {
            h2("Changes since the last check")
            when (val r = report.changes) {
                is Reading.NotRead -> p(notChecked(r))
                is Reading.Read -> {
                    val since = r.value.sinceMs ?: return p("This was the first check that was remembered, so there is nothing to compare with.")
                    val all = r.value.changes
                    val shown = if (scope == RecordScope.EVERY_APP) all else all.filter { it.level != ChangeLevel.LISTED }
                    p("Compared with ${time(since)}. " + if (shown.isEmpty()) "Nothing to look at." else "")
                    if (shown.isNotEmpty()) grid(listOf("App", "What changed", "Before", "After"), shown.sortedBy { it.level }.map { c ->
                        listOf("<bdi>${esc(c.label)}</bdi>" + if (c.type == ChangeType.PHONE_SETTING) "" else "<br><code>${esc(c.packageName)}</code>", changeWords(c.type), esc(c.before), esc(c.after))
                    })
                    if (shown.size < all.size) p("${count(all.size - shown.size, "ordinary change")} left out.", "note")
                }
            }
        }

        /** The short file names only new devices: the rest say a lot about someone and nothing about spying. Never the id. */
        private fun paired() {
            val r = report.paired ?: return
            h2("Paired Bluetooth devices")
            when (r) {
                is Reading.NotRead -> p(notChecked(r))
                is Reading.Read -> {
                    val shown = if (scope == RecordScope.EVERY_APP) r.value else r.value.filter { it.isNew }
                    p("${count(r.value.size, "device")} paired with this phone, ${r.value.count { it.isNew }} marked as new since an earlier check.")
                    if (shown.isNotEmpty()) grid(listOf("Name", "Kind", "First seen by RF Watch", "Marked"), shown.map { d ->
                        listOf("<bdi>${esc(PairedWords.name(d))}</bdi>", PairedWords.kind(d.kind), time(d.firstSeenMs), if (d.isNew) "New" else if (d.mine) "The owner's" else "")
                    })
                }
            }
        }

        private fun removedData() {
            val r = report.background.valueOrNull()?.removedApps ?: return
            h2("Data of apps removed since")
            p(DataUseWords.removedApps(r))
        }

        private fun notChecked() {
            h2("What was not checked")
            val rows = NotChecked.all(report).map { g ->
                val apps = g.packages.distinct()
                listOf(
                    esc(g.what), "${whyWords(g.why)}.",
                    when {
                        apps.isEmpty() -> ""
                        scope == RecordScope.EVERY_APP -> apps.joinToString("<br>") { nameOf(it) }
                        else -> count(apps.size, "app")
                    },
                )
            }.toMutableList()
            // A missing part must never pass for a good result, so ask each one, not only the list of what went wrong.
            report.deep.valueOrNull()?.let { d ->
                fun add(what: String, r: Reading<*>) { if (r is Reading.NotRead && d.gaps.none { it.why == r.why }) rows += listOf(what, "${why(r)}.", "") }
                add("Use of the mic, camera and location over time", d.sensorUse)
                add("What was running", d.running)
                add("Apps that wake themselves", d.wakes)
                add("Screen recording", d.screenCapture)
            }
            val said = report.gaps.filter { it.what == NotChecked.APP_FILES }.flatMapTo(HashSet()) { it.packages }
            report.apps.count { a -> a.app.packageName !in said && (a.app.hashes as? Reading.NotRead)?.let { it.why != WhyNot.ANDROID_HIDES_IT } == true }.let { n ->
                if (n > 0) rows += listOf(NotChecked.APP_FILES, "The file couldn't be read, so it wasn't compared with the list.", count(n, "app"))
            }
            if (rows.isEmpty()) p("Every part of this check ran.") else grid(listOf("Part", "Why", "Apps"), rows)
            p("No app on an ordinary phone can see inside other apps' private files, find spyware hidden in the phone's own system software, or tell if someone is following you through your Google account.")
            if (scope == RecordScope.FINDINGS) {
                val left = report.apps.count { it.verdict.level == VerdictLevel.ORDINARY }
                if (left > 0) p("${count(left, "other app")} had nothing to list. They were left out of this file, to keep it short and private.")
            }
        }

        private fun everyApp() {
            h2("Every app (${report.apps.size})")
            sb.append("<div class=\"every\">")
            grid(listOf("App", "Dates and source", "Special powers on", "Signing certificate and file, SHA-256"), report.apps.sortedWith(compareBy({ it.verdict.level.ordinal }, { it.app.label.lowercase(Locale.ROOT) }, { it.app.packageName })).map { r ->
                val a = r.app
                listOf(
                    "${name(a)}<br><code>${esc(a.packageName)}</code><br>${esc(a.versionName)}" + when (r.verdict.level) {
                        VerdictLevel.KNOWN_SPYWARE -> "<br><strong>Known spyware</strong>"
                        VerdictLevel.KNOWN_DUAL_USE, VerdictLevel.LOOK -> "<br><strong>To look at</strong>"
                        VerdictLevel.ORDINARY -> ""
                    },
                    "Installed: ${installed(a.install.firstInstallMs, a)}<br>Updated: ${installed(a.install.lastUpdateMs, a)}<br>${sourceWords(a.install.source)}",
                    a.powers.filterValues { it == PowerState.ON }.keys.sorted().joinToString("<br>") { powerWords(it) }.ifEmpty { "None seen" } +
                        if (a.powers.any { it.value == PowerState.UNKNOWN }) "<br>Some couldn't be read" else "",
                    "Certificate: ${a.certSha256.firstOrNull()?.let { "<code>${esc(it)}</code>" } ?: "not read"}<br>File: ${a.hashes.valueOrNull()?.let { "<code>${esc(it.sha256)}</code>" } ?: "not read"}",
                )
            })
            sb.append("</div>\n")
        }
    }

    private const val LIST_BROKEN = "The list of known spyware couldn't be opened, so no app was compared with it."
    private const val FACTORY_BEFORE_MS = 1_262_304_000_000L // 1 January 2010

    internal fun count(n: Int, one: String, many: String = one + "s") = "%,d %s".format(Locale.ENGLISH, n, if (n == 1) one else many)

    internal fun duration(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            s < 86_400 -> "${s / 3600} h ${s % 3600 / 60} min"
            else -> "${s / 86_400} d ${s % 86_400 / 3600} h"
        }
    }

    private fun bytes(n: Long) = when {
        n < 1_000 -> "$n bytes"
        n < 1_000_000 -> "%.1f kB".format(Locale.ENGLISH, n / 1e3)
        n < 1_000_000_000 -> "%.1f MB".format(Locale.ENGLISH, n / 1e6)
        else -> "%.1f GB".format(Locale.ENGLISH, n / 1e9)
    }

    internal fun whyWords(w: WhyNot) = when (w) {
        WhyNot.ANDROID_HIDES_IT -> "Android doesn't let ordinary apps read this"
        WhyNot.NEEDS_USAGE_ACCESS -> "Usage access wasn't turned on for RF Watch"
        WhyNot.NEEDS_DEEP_SCAN -> "The deep scan wasn't set up"
        WhyNot.NEEDS_PERMISSION -> "RF Watch didn't have permission"
        WhyNot.ANDROID_TOO_OLD -> "This phone's Android version doesn't offer it"
        WhyNot.PHONE_LOCKED -> "The phone was locked"
        WhyNot.NOT_ON_THIS_PHONE -> "This phone doesn't have it"
        WhyNot.FIRST_SCAN -> "This was the first check, so there was nothing to compare with"
        WhyNot.FORMAT_NOT_RECOGNISED -> "The phone's answer was in a form RF Watch doesn't know"
        WhyNot.TIMED_OUT -> "It took too long and was stopped"
        WhyNot.BLUETOOTH_OFF -> "Bluetooth is off, so Android gives no answer"
        WhyNot.FAILED -> "It was tried and didn't work"
    }

    private fun categoryWords(c: ThreatCategory) = when (c) {
        ThreatCategory.STALKERWARE -> "Known spyware, sold to watch someone's phone"
        ThreatCategory.PARENTAL -> "Parental control app"
        ThreatCategory.TRACKING -> "Location tracking app"
        ThreatCategory.REMOTE_ACCESS -> "Remote control app"
        ThreatCategory.MERCENARY -> "Spyware sold to governments"
        ThreatCategory.STATE -> "State-linked spyware"
        ThreatCategory.BANKER -> "Steals bank logins"
        ThreatCategory.RAT -> "Remote access malware"
        ThreatCategory.SPYLOAN -> "Loan app that takes your data"
        ThreatCategory.ADWARE -> "App that shows aggressive ads"
        ThreatCategory.FRAUD -> "Scam app"
        ThreatCategory.TROJAN -> "Harmful app"
        ThreatCategory.OTHER -> "Other, not a kind of spyware"
        ThreatCategory.HACKTOOL -> "Hacking tool"
    }

    private fun indicatorWords(k: IndicatorKind) = when (k) {
        IndicatorKind.PACKAGE -> "Package name"
        IndicatorKind.CERT_SHA1 -> "Signing certificate, SHA-1"
        IndicatorKind.CERT_SHA256 -> "Signing certificate, SHA-256"
        IndicatorKind.APK_SHA256 -> "Exact app file, SHA-256"
        IndicatorKind.APK_SHA1 -> "Exact app file, SHA-1"
        IndicatorKind.APK_MD5 -> "Exact app file, MD5"
    }

    private fun sourceWords(s: InstallSource) = when (s) {
        InstallSource.BUILT_IN -> "Came with the phone"
        InstallSource.PLAY -> "Google Play"
        InstallSource.OTHER_STORE -> "Another app store"
        InstallSource.FILE -> "A file, not an app store"
        InstallSource.COMPUTER -> "A computer connected to the phone"
        InstallSource.UNKNOWN -> "Not known"
    }

    private fun powerWords(p: Power) = when (p) {
        Power.ACCESSIBILITY -> "Accessibility"
        Power.NOTIFICATIONS -> "Reads notifications"
        Power.DEVICE_ADMIN -> "Device admin"
        Power.DEVICE_OWNER -> "Manages the whole phone"
        Power.PROFILE_OWNER -> "Manages a work profile"
        Power.USAGE_ACCESS -> "Sees which apps you use"
        Power.OVERLAY -> "Draws over other apps"
        Power.INSTALL_APPS -> "Installs apps"
        Power.ALL_FILES -> "Reads all shared files"
        Power.WRITE_SETTINGS -> "Changes settings"
        Power.VPN -> "VPN, so internet traffic can pass through it"
        Power.SILENT_SCREEN_CAPTURE -> "Records the screen without asking"
        Power.MOCK_LOCATION -> "Fakes the phone's location"
        Power.BATTERY_EXEMPT -> "Not limited by battery saving"
        Power.KEYBOARD -> "Keyboard"
        Power.DEFAULT_SMS -> "Main messages app"
        Power.DEFAULT_PHONE -> "Main phone app"
        Power.ASSISTANT -> "Assistant"
        Power.CALL_SCREENING -> "Screens calls"
        Power.AUTOFILL -> "Fills in passwords"
        Power.LAUNCHER -> "Home screen"
        Power.BROWSER -> "Main web browser"
    }

    private fun abilityWords(a: AccessibilityAbility) = when (a) {
        AccessibilityAbility.READS_SCREEN -> "read the screen"
        AccessibilityAbility.SEES_KEYS -> "see keys pressed"
        AccessibilityAbility.TAPS_FOR_YOU -> "tap and swipe for you"
        AccessibilityAbility.TAKES_SCREENSHOTS -> "take screenshots"
    }

    private fun sensorWords(s: SensorKind) = when (s) {
        SensorKind.MICROPHONE -> "Mic"
        SensorKind.CAMERA -> "Camera"
        SensorKind.LOCATION -> "Location"
        SensorKind.CLIPBOARD -> "Clipboard"
        SensorKind.SMS -> "Messages"
        SensorKind.CONTACTS -> "Contacts"
        SensorKind.CALL_LOG -> "Call history"
        SensorKind.SCREEN -> "Screen"
        SensorKind.ACCESSIBILITY -> "Accessibility"
        SensorKind.NOTIFICATIONS -> "Notifications"
    }

    private fun healthWords(s: HealthState) = when (s) {
        HealthState.GOOD -> "As expected"
        HealthState.LOOK -> "Worth a look"
        HealthState.RISK -> "Needs attention"
        HealthState.COULD_NOT_CHECK -> "Couldn't check"
    }

    private fun changeWords(c: ChangeType) = when (c) {
        ChangeType.INSTALLED -> "Installed"
        ChangeType.REMOVED -> "Removed"
        ChangeType.REINSTALLED -> "Removed and installed again"
        ChangeType.POWER_ON -> "Special power turned on"
        ChangeType.POWER_OFF -> "Special power turned off"
        ChangeType.PERMISSION_ON -> "Permission given"
        ChangeType.PERMISSION_OFF -> "Permission taken away"
        ChangeType.CERT_CHANGED -> "Signed by someone else"
        ChangeType.ICON_GONE -> "Icon no longer shows"
        ChangeType.ICON_BACK -> "Icon shows again"
        ChangeType.SOURCE_CHANGED -> "Now comes from somewhere else"
        ChangeType.PHONE_SETTING -> "Phone setting changed"
    }

    /** Sensitive permissions by the last part of their name. The full list is printed for an examiner as well. */
    private val PERMISSIONS = mapOf(
        "READ_SMS" to "Read messages", "RECEIVE_SMS" to "Read messages as they arrive", "SEND_SMS" to "Send messages",
        "READ_CALL_LOG" to "See calls made and received", "PROCESS_OUTGOING_CALLS" to "See numbers as they're called",
        "READ_PHONE_STATE" to "See when a call is on", "READ_CONTACTS" to "Read contacts", "READ_CALENDAR" to "Read the calendar",
        "RECORD_AUDIO" to "Use the mic", "CAMERA" to "Use the camera",
        "ACCESS_FINE_LOCATION" to "See exact location", "ACCESS_COARSE_LOCATION" to "See rough location",
        "ACCESS_BACKGROUND_LOCATION" to "See location in the background",
        "READ_EXTERNAL_STORAGE" to "Read shared files", "READ_MEDIA_IMAGES" to "See photos", "READ_MEDIA_VIDEO" to "See videos", "READ_MEDIA_AUDIO" to "Read audio files",
        "BODY_SENSORS" to "Read body sensors", "ACTIVITY_RECOGNITION" to "Know when you're walking or driving",
        "NEARBY_WIFI_DEVICES" to "Find devices on Wi-Fi", "BLUETOOTH_SCAN" to "Find Bluetooth devices",
    )

    private const val CSS =
        "body{font-family:sans-serif;font-size:15px;line-height:1.4;max-width:900px;margin:auto;padding:12px;color:#111;background:#fff}" +
            "table{border-collapse:collapse;width:100%;margin:6px 0 14px;font-size:14px}th,td{border:1px solid #999;padding:5px;text-align:left;vertical-align:top;overflow-wrap:anywhere}" +
            "th{background:#eee}.facts th{width:30%}ul{margin:4px 0;padding-left:20px}code{font-family:monospace;font-size:12px;overflow-wrap:anywhere}" +
            ".result{font-size:20px;font-weight:bold;border:2px solid #111;padding:10px}.note{color:#444;font-size:13px}" +
            "h2{margin-top:28px;border-bottom:2px solid #111}h4{margin:14px 0 4px}.app{border-left:4px solid #111;padding-left:10px;margin:16px 0}.every table{font-size:12px}" +
            "@page{margin:14mm}@media print{body{max-width:none;padding:0 1px;font-size:11pt}thead{display:table-header-group}tr{break-inside:avoid}h2,h3,h4{break-after:avoid}}"
}
