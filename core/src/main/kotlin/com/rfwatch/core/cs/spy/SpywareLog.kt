package com.rfwatch.core.cs.spy

/**
 * The line kept in the event log for each check, and reading it back for the status on the Protect page.
 * The counts come first and are read from the start of the line only, so an app can't fake them with its name.
 */
object SpywareLog {
    data class Summary(val apps: Int, val known: Int, val toLookAt: Int, val gaps: Int, val partly: Boolean)

    fun line(report: ScanReport): String = buildString {
        append("Spyware check: ${report.apps.size} apps, ${report.known.size} known spyware, ${report.toLookAt.size} to look at, ${NotChecked.all(report).size} not checked")
        if (report.partlyChecked) append(", only partly done")
        // "0 known spyware" in the log must not stand alone when nothing could be compared.
        append(if (report.db.builtOn.isBlank()) ". The list of known spyware couldn't be used." else ". List built ${SpywareRecord.visible(report.db.builtOn, 20)}.")
        fun name(r: AppReport) = "\"${SpywareRecord.visible(r.app.label, 40)}\" (${r.app.packageName})"
        if (report.known.isNotEmpty()) append(" Known spyware: ").append(
            report.known.joinToString("; ") { r ->
                name(r) + (r.matches.firstOrNull { it.strength == MatchStrength.STRONG }?.let { ", ${it.family.name}" } ?: "")
            },
        ).append('.')
        if (report.toLookAt.isNotEmpty()) append(" To look at: ").append(report.toLookAt.take(LISTED).joinToString("; ") { name(it) })
            .append(if (report.toLookAt.size > LISTED) "; and ${report.toLookAt.size - LISTED} more." else ".")
    }

    /** Null when [line] isn't one of ours. */
    fun read(line: String): Summary? {
        val m = FORMAT.find(line) ?: return null
        val n = (1..4).map { m.groupValues[it].toIntOrNull() ?: return null }
        return Summary(apps = n[0], known = n[1], toLookAt = n[2], gaps = n[3], partly = m.groupValues[5].isNotEmpty())
    }

    private const val LISTED = 10
    private val FORMAT = Regex("^Spyware check: (\\d+) apps, (\\d+) known spyware, (\\d+) to look at, (\\d+) not checked(, only partly done)?\\.")
}

/** When to suggest another check. Shown inside the app only, never as a notification. */
object SpywareReminder {
    const val AFTER_DAYS = 30
    private const val DAY_MS = 86_400_000L

    /** [newApps]: apps installed since [lastScanMs], or null if that can't be counted. Null result: nothing to suggest. */
    fun suggestion(lastScanMs: Long?, nowMs: Long, newApps: Int?): String? {
        lastScanMs ?: return null // the first-run card already asks
        val days = (nowMs - lastScanMs) / DAY_MS
        return when {
            newApps != null && newApps > 0 -> "${SpywareRecord.count(newApps, "new app")} since the last check. Scan again to include ${if (newApps == 1) "it" else "them"}."
            days < 0 -> "The phone's clock has changed since the last check. Scan again."
            days >= AFTER_DAYS -> "Last checked $days days ago. Scan again."
            else -> null
        }
    }
}
