package com.rfwatch.core.cs.spy

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** "Yes, it's mine", said about one app signed with one certificate. */
@Serializable
data class TrustMark(val packageName: String, val certSha256: String) {

    /** An app whose certificate couldn't be read, or isn't the one that was marked, is not covered. */
    fun covers(app: AppProfile): Boolean = packageName == app.packageName && certSha256.isNotBlank() &&
        app.certSha256.any { it.equals(certSha256, ignoreCase = true) }

    /** [covers], but never for known spyware: whoever put it there may have tapped "it's mine" too. */
    fun quiets(app: AppReport): Boolean = app.verdict.level != VerdictLevel.KNOWN_SPYWARE && covers(app.app)
}

@Serializable
data class SavedChange(
    val packageName: String, val label: String, val type: ChangeType,
    val before: String?, val after: String?, val level: ChangeLevel, val atMs: Long,
) {
    fun toChange() = AppChange(packageName, label, type, before, after, level, atMs)

    companion object {
        fun of(c: AppChange) = SavedChange(c.packageName, c.label, c.type, c.before, c.after, c.level, c.atMs)
    }
}

/** Everything the spyware check remembers between scans, kept in one file. */
@Serializable
data class ScanFile(
    val last: ScanSnapshot? = null,
    val mine: List<TrustMark> = emptyList(),
    /** Newest first. Without this, tapping "Scan again" would make the last scan's changes vanish unseen. */
    val changes: List<SavedChange> = emptyList(),
) {
    /** What to keep after a scan: the new snapshot, its changes on top, and only the marks that still fit. */
    fun afterScan(now: ScanSnapshot, report: ChangeReport): ScanFile {
        val apps = now.apps.associateBy { it.packageName }
        val reinstalled = report.changes.filter { it.type == ChangeType.REINSTALLED }.mapTo(HashSet()) { it.packageName }
        val oldest = now.atMs - KEEP_CHANGES_MS
        val all = report.changes.map { SavedChange.of(it) } + changes.filter { it.atMs >= oldest }
        return ScanFile(
            last = now,
            mine = mine.filter { m ->
                val app = apps[m.packageName] ?: return@filter false
                m.packageName !in reinstalled && (app.certs.isEmpty() || app.certs.any { it.equals(m.certSha256, ignoreCase = true) })
            },
            // A system update can list hundreds of small changes. They go before anything worth a look does.
            changes = if (all.size <= MAX_CHANGES) all else all.sortedBy { it.level == ChangeLevel.LISTED }.take(MAX_CHANGES).sortedByDescending { it.atMs },
        )
    }

    fun marking(packageName: String, certSha256: String, on: Boolean): ScanFile {
        val others = mine.filter { it.packageName != packageName }
        return copy(mine = if (on) others + TrustMark(packageName, certSha256.uppercase()) else others)
    }

    fun encode(): String = json.encodeToString(Envelope(VERSION, this))

    @Serializable
    private data class Envelope(val version: Int, val data: ScanFile)

    companion object {
        const val VERSION = 1
        const val MAX_CHANGES = 300
        const val KEEP_CHANGES_MS = 90L * 24 * 3600_000

        const val FROM_NEWER = "The record of your last scan was made by a newer version of RF Watch."
        const val DAMAGED = "The record of your last scan is damaged."

        // Defaults must be written out: "powersKnown" left out would later be read as "knew everything".
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        fun decode(text: String): Reading<ScanFile> = try {
            val root = json.parseToJsonElement(text).jsonObject
            val version = root["version"]?.jsonPrimitive?.intOrNull
            when {
                version == null || version < 1 -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, DAMAGED)
                version > VERSION -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, FROM_NEWER)
                else -> Reading.Read(json.decodeFromJsonElement<Envelope>(root).data)
            }
        } catch (_: IllegalArgumentException) { // SerializationException is one of these
            Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, DAMAGED)
        }
    }
}
