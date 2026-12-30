package com.rfwatch.core.cs.spy

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Plain lines about what an app did in the background ([recorded]) and what it could do by itself
 * ([allowed]). The two are never mixed: "allowed to use the microphone" is not "used it".
 */
object BackgroundWords {
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE

    // ---- What Android recorded (needs usage access) ----

    fun recorded(app: AppProfile, activity: AppActivity?, report: BackgroundReport, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val runs = activity?.runs.orEmpty()
        if (activity == null || (runs.isEmpty() && activity.timesOpened == 0 && activity.dataBytes == null))
            return listOf("Android has no record of this app in that time")
        fun at(ms: Long) = moment(ms, report.toMs, zone)
        return buildList {
            if (runs.isNotEmpty()) add(ran(activity))
            val unclear = runs.filter { it.startUnclear }
            val going = (runs - unclear.toSet()).filter { it.endMs == null }.minByOrNull { it.startMs ?: Long.MIN_VALUE }
            val before = runs.firstOrNull { it.startMs == null && !it.startUnclear }
            val start = going?.startMs
            if (before != null) add(
                "Was already running when the records begin. " +
                    (before.endMs?.let { "${if (before.endKnown) "Stopped" else "Going until the phone went off"} ${at(it)}." } ?: STILL),
            )
            if (start != null) add("Started ${at(start)}. $STILL")
            if (unclear.isNotEmpty()) add("When it started isn't known, because the phone's clock was changed." + if (unclear.any { it.endMs == null }) " $STILL" else "")
            addAll(whatRan(app, activity))
            if (activity.timesOpened > 0) add(opened(activity, ::at))
            else if (runs.isNotEmpty() && !app.isSystem) add("Not opened since the records begin")
            val data = activity.data?.takeIf { it.sentBytes + it.receivedBytes > 0 }
            if (data != null) {
                add(DataUseWords.total(data, activity.dataSharedWith))
                DataUseWords.screenOff(data)?.let { add(it) }
            } else activity.dataBytes?.takeIf { it > 0 }?.let { add("Used ${amount(it)} of data" + shared(activity.dataSharedWith)) }
            if (report.clockChanged) add(CLOCK_CHANGED)
        }
    }

    const val CLOCK_CHANGED = "The phone's clock was changed in that time, so some of these times may be wrong"
    private const val STILL = "No stop recorded, so it may still be running."

    /** "Up to" when any of the time comes from a run whose real end we don't know. */
    private fun ran(a: AppActivity): String {
        if (a.screenOffMs < MINUTE) return "Ran in the background " + if (a.runs.size == 1) "once" else "${a.runs.size} times"
        val sure = a.runs.none { !it.endKnown && it.screenOffMs >= MINUTE }
        return "Ran ${if (sure) "" else "for up to "}${duration(a.screenOffMs)} while the screen was off"
    }

    private fun opened(a: AppActivity, at: (Long) -> String): String {
        val times = if (a.timesOpened == 1) "Opened once" else "Opened ${a.timesOpened} times"
        return times + (a.lastOpenedMs?.let { (if (a.timesOpened == 1) ", " else ", last ") + at(it) } ?: "")
    }

    /** Android counts data per user id, and apps can share one. */
    fun shared(others: Int) =
        if (others <= 0) "" else ", counted together with $others other app${if (others == 1) "" else "s"}"

    private fun whatRan(app: AppProfile, a: AppActivity): List<String> = buildList {
        val types = a.runs.flatMapTo(HashSet()) { it.allowedTypes }
        val ordinary = looksOrdinary(app, a)
        val senses = listOfNotNull(
            "the microphone".takeIf { "microphone" in types && MIC in app.granted },
            "the camera".takeIf { "camera" in types && CAMERA in app.granted },
            "your location".takeIf { "location" in types && app.granted.any { p -> p in LOCATION } },
        )
        if (senses.isNotEmpty()) add(
            "What ran is allowed to use ${senses.joinToString(" and ")}" +
                (if (ordinary && senses == listOf("your location")) ", as maps and fitness apps do" else "") +
                ". Android doesn't say if it did.",
        )
        if ("mediaPlayback" in types) add(if (ordinary) "What ran is the kind used for music and other sound" else "What ran says it's for playing sound")
    }

    /** Someone opens it, it can be seen, and it came from a store: then the ordinary reason for running may be offered. */
    private fun looksOrdinary(app: AppProfile, a: AppActivity) =
        a.timesOpened > 0 && app.icon == IconState.VISIBLE && (app.isSystem || app.install.source in STORES)

    // ---- What it could do by itself (needs no access) ----

    fun allowed(app: AppProfile): List<String> {
        if (!app.enabled) return listOf("Switched off, so it can't run")
        val types = app.selfStart.serviceTypes
        return buildList {
            if (app.stopped) add("Stopped, so it can't start itself until someone opens it")
            else if (app.selfStart.atBoot) add("Starts itself when the phone turns on")
            if (micInBackground(app)) add("Allowed to use the microphone in the background")
            if (cameraInBackground(app)) add("Allowed to use the camera in the background")
            if (ALWAYS in app.granted) add("Allowed to see your location all the time")
            else if ("location" in types && app.granted.any { it in LOCATION }) add("Allowed to use your location in the background, once it has been opened")
            if (app.has(Power.SILENT_SCREEN_CAPTURE)) add("Allowed to record the screen without asking")
            else if ("mediaProjection" in types) add("Can record the screen in the background, once someone agrees to it")
            if (!app.stopped) {
                if (app.has(Power.ACCESSIBILITY)) add("Kept running by Android, as an accessibility service")
                if (app.has(Power.NOTIFICATIONS)) add("Kept running by Android, to read your notifications")
            }
            if (app.has(Power.BATTERY_EXEMPT)) add("Allowed to keep running when Android saves battery")
            if (app.selfStart.declaresJobs && !app.stopped) add("Can wake itself up for short jobs")
        }
    }

    /** For "Can start itself: 41". Jobs don't count: nearly every app has them. */
    fun canStartItself(app: AppProfile): Boolean =
        app.enabled && !app.stopped && (app.selfStart.atBoot || app.has(Power.ACCESSIBILITY) || app.has(Power.NOTIFICATIONS))

    private fun micInBackground(app: AppProfile) = MIC in app.granted && ("microphone" in app.selfStart.serviceTypes || needNotDeclare(app))
    private fun cameraInBackground(app: AppProfile) = CAMERA in app.granted && ("camera" in app.selfStart.serviceTypes || needNotDeclare(app))

    /**
     * Android asks for a microphone or camera service type only from apps built for Android 11 (API 30) or later.
     * Older ones need no more than a foreground service, which from API 28 is a permission of its own.
     */
    private fun needNotDeclare(app: AppProfile) = app.targetSdk in 1..27 || (app.targetSdk in 28..29 && FOREGROUND in app.requested)

    // ---- Lists ----

    /** One line for a list row. [report] null: no usage access, so only what the app could do. */
    fun rowLine(app: AppProfile, activity: AppActivity?, report: BackgroundReport?, zone: ZoneId = ZoneId.systemDefault()): String = when {
        report != null && !activity?.runs.isNullOrEmpty() -> ran(activity!!)
        report != null && activity != null && activity.timesOpened > 0 -> opened(activity) { moment(it, report.toMs, zone) }
        else -> allowed(app).firstOrNull() ?: "No sign that it starts itself"
    }

    /**
     * The owner's own apps first, then built-in ones, RF Watch last of the owner's. Within each, the most
     * telling on top. This only sorts a list: it is never shown and never adds to a verdict.
     */
    fun <T> mostTellingFirst(items: List<T>, ownPackage: String?, app: (T) -> AppProfile, activity: (T) -> AppActivity?): List<T> =
        items.sortedWith(
            compareBy<T> { app(it).isSystem }.thenBy { app(it).packageName == ownPackage }
                .thenByDescending { telling(app(it), activity(it)) }.thenByDescending { activity(it)?.screenOffMs ?: 0L }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { app(it).label },
        )

    private fun telling(app: AppProfile, a: AppActivity?): Int {
        val off = a?.screenOffMs ?: 0L
        val ran = !a?.runs.isNullOrEmpty()
        var n = if (off >= 8 * HOUR) 3 else if (off >= HOUR) 2 else if (off >= MINUTE) 1 else 0
        if (ran && a?.timesOpened == 0) n += 3
        if (app.icon != IconState.VISIBLE) n += 3
        n += when (app.install.source) { InstallSource.FILE, InstallSource.COMPUTER -> 2; InstallSource.UNKNOWN -> 1; else -> 0 }
        if (app.enabled) {
            if (micInBackground(app)) n++
            if (cameraInBackground(app)) n++
            if (ALWAYS in app.granted) n++
            if (app.has(Power.ACCESSIBILITY)) n += 2
            if (app.has(Power.SILENT_SCREEN_CAPTURE)) n += 2
            if (app.has(Power.NOTIFICATIONS)) n++
            if (app.selfStart.atBoot && !app.stopped) n++
        }
        // Music with the screen off is what music apps are for. The app's own word only counts when the rest fits.
        if (a != null && looksOrdinary(app, a) && a.runs.any { "mediaPlayback" in it.allowedTypes }) n -= 3
        return n
    }

    /** Apps with something running now that is allowed to use [kind]: a hint for a live sensor, never an answer. */
    fun mayBeUsing(kind: SensorKind, report: BackgroundReport): List<String> {
        val type = when (kind) {
            SensorKind.MICROPHONE -> "microphone"
            SensorKind.CAMERA -> "camera"
            SensorKind.LOCATION -> "location"
            SensorKind.SCREEN -> "mediaProjection"
            else -> return emptyList()
        }
        return report.apps.filter { a -> a.runs.any { it.endMs == null && type in it.allowedTypes } }.map { it.packageName }
    }

    fun withPossible(line: String, labels: List<String>): String =
        if (labels.isEmpty()) line else "$line ${labels.joinToString(" and ")} had something running that is allowed to use it."

    // ---- Times and amounts ----

    /** Header for the page: how far back Android's records really go. */
    fun period(report: BackgroundReport, zone: ZoneId = ZoneId.systemDefault()): String =
        "From ${moment(report.fromMs, report.toMs, zone).removePrefix("at ")} to now. That's the oldest record Android kept."

    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val date = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    /** "at 2:10 pm today", "at 6 pm on Tue 22 Dec". */
    fun moment(ms: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val day = when (t.toLocalDate()) {
            today -> "today"
            today.minusDays(1) -> "yesterday"
            else -> "on ${date.format(t)}"
        }
        return "at ${clock.format(t).lowercase(Locale.ENGLISH).replace(":00", "")} $day"
    }

    fun duration(ms: Long): String {
        val minutes = ms / MINUTE
        val hours = minutes / 60
        return when {
            minutes < 1 -> "less than a minute"
            hours < 1 -> "$minutes min"
            hours < 48 -> "$hours h" + (minutes % 60).let { if (it == 0L) "" else " $it min" }
            else -> "${hours / 24} days" + (hours % 24).let { if (it == 0L) "" else " $it h" }
        }
    }

    /** Thousands, as Android's own settings count. */
    fun amount(bytes: Long): String {
        if (bytes < 1_000) return "less than 1 KB"
        // Move up a unit at 999.5, so rounding never shows "1000 KB".
        val (unit, size) = listOf("KB" to 1e3, "MB" to 1e6, "GB" to 1e9).let { u -> u.firstOrNull { bytes / it.second < 999.5 } ?: u.last() }
        val n = bytes / size
        return (if (n >= 9.95 || unit == "KB") "%.0f" else "%.1f").format(Locale.ENGLISH, n).removeSuffix(".0") + " $unit"
    }

    private const val MIC = "android.permission.RECORD_AUDIO"
    private const val CAMERA = "android.permission.CAMERA"
    private const val ALWAYS = "android.permission.ACCESS_BACKGROUND_LOCATION"
    private const val FOREGROUND = "android.permission.FOREGROUND_SERVICE"
    private val LOCATION = setOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION", ALWAYS)
    private val STORES = setOf(InstallSource.BUILT_IN, InstallSource.PLAY, InstallSource.OTHER_STORE)
}
