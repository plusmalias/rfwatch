package com.rfwatch.core.cs.spy

/** One app that contains something from the tracker lists. [hits] are most invasive first. */
data class AppTrackers(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val hits: List<TrackerHit>,
    val canSeeLocation: Boolean,
    val canUseMic: Boolean,
) {
    val worst: Int get() = hits.maxOf { it.invasiveness }

    /** Whether the app is allowed what its trackers would need. Null when none of them needs anything special. */
    val access: String? get() {
        val kinds = hits.mapTo(HashSet()) { TrackerKind.of(it) }
        return when {
            TrackerKind.SELLS_LOCATION in kinds || TrackerKind.FOLLOWS_YOU in kinds ->
                if (canSeeLocation) "This app can see your location." else "This app isn't allowed to see your location."
            TrackerKind.LISTENS in kinds -> if (canUseMic) "This app can use the mic." else "This app isn't allowed to use the mic."
            else -> null
        }
    }
}

/** What a tracker means to a person, most invasive first. [phrase] finishes "3 of 84 apps contain ...". */
enum class TrackerKind(val phrase: String) {
    SELLS_LOCATION("a company known for collecting or selling location data"),
    REPORTED("code that was reported for taking people's data"),
    LISTENS("code made to listen for sounds from TVs, adverts or shops"),
    FOLLOWS_YOU("code made to work out where you go"),
    RECORDS_APP("code that can record what you do inside the app"),
    ADVERTS("an advertising or profiling company"),
    ORDINARY("common services such as usage counts, notifications and crash reports");

    companion object {
        fun of(hit: TrackerHit): TrackerKind = when (hit.category) {
            "location_broker" -> SELLS_LOCATION
            "abusive" -> REPORTED
            "audio_beacon" -> LISTENS
            "location_ads", "movement", "location", "network_survey" -> FOLLOWS_YOU
            "session_replay" -> RECORDS_APP
            else -> if (hit.invasiveness >= 3) ADVERTS else ORDINARY
        }
    }
}

/**
 * Tracking code across the phone. A separate finding: it gives no points and never changes the spyware result, because most
 * ordinary apps contain some of it and it isn't someone the person knows watching them.
 */
data class TrackerSummary(
    /** Apps that were read in full, or in which something was found. */
    val checked: Int,
    /** Packages that couldn't be read, with the reason. */
    val notRead: Map<String, Reading.NotRead>,
    /** Apps with at least one tracker, most invasive first. */
    val apps: List<AppTrackers>,
) {
    /** How many apps contain each kind; kinds nobody has are left out. */
    val counts: Map<TrackerKind, Int> = TrackerKind.entries
        .associateWith { kind -> apps.count { a -> a.hits.any { TrackerKind.of(it) == kind } } }.filterValues { it > 0 }

    /** The worst finding in one line. */
    val headline: String get() = when {
        checked == 0 -> "Not checked. No app files could be read."
        counts.isEmpty() -> NONE_FOUND
        else -> line(counts.entries.first().toPair())
    }

    /** One line for each kind found, most invasive first. */
    val lines: List<String> get() = counts.map { line(it.toPair()) }

    val notReadLine: String? get() = when (notRead.size) {
        0 -> null
        1 -> "1 app couldn't be read."
        else -> "${notRead.size} apps couldn't be read."
    }

    private fun line(count: Pair<TrackerKind, Int>) =
        "${count.second} of $checked ${if (checked == 1) "app" else "apps"} ${if (count.second == 1) "contains" else "contain"} ${count.first.phrase}"

    companion object {
        const val INTRO = "These companies come built into ordinary apps. This doesn't mean someone you know is watching you."
        const val NONE_FOUND = "None from our list found"
        /** Always shown with a result: found code may be idle, and missing code may only be renamed. */
        const val LIMITS = "RF Watch can see that the code is in the app, not whether it runs or what it sends. Renamed code can be missed."
        /** The licences ask for this wherever the results are shown, or on a page linked from there. */
        const val CREDIT = "Contains information from the Exodus Privacy tracker database (https://reports.exodus-privacy.eu.org/trackers/), " +
            "which is made available here under the Open Database License (https://opendatacommons.org/licenses/odbl/1-0/). " +
            "More signatures come from App Manager by Muntashir Al-Islam (https://github.com/MuntashirAkon/AppManager), GPL-3.0-or-later. " +
            "RF Watch changed both lists and wrote the ratings."

        fun of(results: List<Pair<AppProfile, Reading<List<TrackerHit>>>>): TrackerSummary {
            val apps = ArrayList<AppTrackers>()
            val notRead = LinkedHashMap<String, Reading.NotRead>()
            var checked = 0
            for ((app, reading) in results) when (reading) {
                is Reading.NotRead -> notRead[app.packageName] = reading
                is Reading.Read -> {
                    checked++
                    if (reading.value.isNotEmpty()) apps += AppTrackers(
                        app.packageName, app.label, app.isSystem, reading.value.sortedWith(TrackerDb.WORST_FIRST),
                        canSeeLocation = app.granted.any { it in LOCATION }, canUseMic = MIC in app.granted,
                    )
                }
            }
            return TrackerSummary(checked, notRead, apps.sortedWith(APP_ORDER))
        }

        private val LOCATION = setOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")
        private const val MIC = "android.permission.RECORD_AUDIO"

        private val APP_ORDER = compareByDescending<AppTrackers> { it.worst }
            .thenBy { a -> a.hits.minOf { TrackerKind.of(it) } }
            // A tracker matters most where the app is allowed what it needs.
            .thenBy { a -> val kind = a.hits.minOf { TrackerKind.of(it) }; if (kind == TrackerKind.LISTENS) !a.canUseMic else !a.canSeeLocation }
            .thenByDescending { a -> a.hits.sumOf { it.invasiveness } }
            .thenBy { it.label.lowercase() }
    }
}
