package com.rfwatch.core.cs.spy

/** The usage records we use, with Android's own numbers (UsageEvents.Event). */
enum class UsageKind(val code: Int) {
    APP_FRONT(1), APP_LEFT(2), SCREEN_ON(15), SCREEN_OFF(16),
    SERVICE_START(19), SERVICE_STOP(20), SHUTDOWN(26), STARTUP(27);

    companion object {
        /** Null for every other kind, including ones newer than this app. */
        fun of(code: Int): UsageKind? = entries.firstOrNull { it.code == code }
    }
}

data class UsageEvent(val atMs: Long, val kind: UsageKind, val packageName: String = "", val className: String? = null)

/** Android's own total for one app and one day: how long any of its foreground services ran. Zero counts too. */
data class ServiceDay(val packageName: String, val fromMs: Long, val toMs: Long, val serviceMs: Long)

/** Foreground service types as an app's manifest spells them (ServiceInfo.foregroundServiceType bits). */
object ServiceTypes {
    private val words = linkedMapOf(
        1 to "dataSync", 2 to "mediaPlayback", 4 to "phoneCall", 8 to "location", 16 to "connectedDevice",
        32 to "mediaProjection", 64 to "camera", 128 to "microphone", 256 to "health", 512 to "remoteMessaging",
        1024 to "systemExempted", 2048 to "shortService", 8192 to "mediaProcessing", (1 shl 30) to "specialUse",
    )

    fun names(bits: Int): Set<String> =
        if (bits <= 0) emptySet() else words.filterKeys { bits and it != 0 }.values.toSet()
}

/**
 * Turns Android's usage records into what ran and when. The records have holes: a service that began
 * before the oldest record has no start, a killed app or a flat battery leaves no stop, and the clock can
 * be moved. Each hole is passed on as "not known", and time is under-counted rather than made up.
 */
object ServiceTimeline {
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    /** Records this far out of order are just late; further back means the clock was moved. */
    private const val LATE_MS = MINUTE
    /** Back in an app this soon is the same visit: a permission question or a turned screen. */
    private const val SAME_VISIT_MS = 10_000L
    /** Android updates its daily totals every 20 minutes, so a short day can't show "all day". */
    private const val SHORTEST_DAY_MS = 4 * HOUR

    private class Open(val startMs: Long?, val offAt: Long)

    private class App {
        val runs = ArrayList<ServiceRun>()
        var going = 0
        /** Screen-off time with any service going: finished stretches, and where the current one began. */
        var off = 0L
        var offAt = 0L
        /** [off] when the phone first restarted. */
        var offBeforeRestart = 0L
        var opened = 0
        var lastOpened: Long? = null
        var inFront = false
        var frontClass: String? = null
        var leftAt: Long? = null
    }

    /**
     * [events] in the order Android gave them. [recordsFromMs] is the oldest record of any kind, when it is
     * older than these. [days] reveals services running since before the records: those leave no event at all.
     */
    fun build(
        events: List<UsageEvent>,
        nowMs: Long,
        recordsFromMs: Long? = null,
        days: List<ServiceDay> = emptyList(),
        allowedTypes: (packageName: String, service: String) -> Set<String> = { _, _ -> emptySet() },
    ): BackgroundReport {
        val (ordered, clockMoved) = inOrder(events)
        val fromMs = minOf(events.minOfOrNull { it.atMs } ?: nowMs, recordsFromMs ?: nowMs, nowMs)

        val apps = LinkedHashMap<String, App>()
        val open = LinkedHashMap<Pair<String, String?>, Open>()
        val seen = HashSet<Pair<String, String?>>()
        var last = fromMs
        var screenOff = false
        var offClock = 0L // screen-off time so far; only ever moves forward, whatever the wall clock does
        var firstRestart: Long? = null
        var offAtRestart = 0L
        var shutDown = false
        var front: String? = null

        fun app(pkg: String) = apps.getOrPut(pkg) { App() }
        fun tick(t: Long) {
            if (t <= last || t > nowMs) return
            if (screenOff) offClock += t - last
            last = t
        }
        fun types(pkg: String, service: String?) = service?.let { allowedTypes(pkg, it) } ?: emptySet()
        fun finish(key: Pair<String, String?>, end: Long?, known: Boolean) {
            val o = open.remove(key) ?: return
            val a = app(key.first)
            // Only a clock that was moved can put the start after the end, or in the future.
            val start = o.startMs?.takeIf { it <= (end ?: nowMs) }
            a.runs += ServiceRun(key.first, key.second, start, end, known, offClock - o.offAt, types(key.first, key.second), startUnclear = o.startMs != null && start == null)
            if (--a.going == 0) a.off += offClock - a.offAt
        }
        fun restart(at: Long) {
            open.keys.toList().forEach { finish(it, at, false) }
            screenOff = false
            front?.let { app(it).apply { inFront = false; leftAt = at } }
            front = null
            if (firstRestart == null) {
                firstRestart = at
                offAtRestart = offClock
                apps.values.forEach { it.offBeforeRestart = it.off }
            }
        }

        for (e in ordered) {
            val key = e.packageName to e.className
            // Only a startup with no shutdown before it leaves things open: the phone died at some point after the last record.
            if (e.kind == UsageKind.STARTUP) { if (!shutDown) restart(last); shutDown = false }
            tick(e.atMs)
            when (e.kind) {
                UsageKind.SCREEN_OFF -> screenOff = true
                UsageKind.SCREEN_ON -> screenOff = false
                UsageKind.SHUTDOWN -> { restart(e.atMs); shutDown = true }
                UsageKind.STARTUP -> Unit
                UsageKind.SERVICE_START -> {
                    finish(key, e.atMs, false) // killed without a stop, then started again
                    seen += key
                    open[key] = Open(e.atMs, offClock)
                    app(e.packageName).run { if (going++ == 0) offAt = offClock }
                }
                UsageKind.SERVICE_STOP -> if (key in open) finish(key, e.atMs, true) else if (seen.add(key) && firstRestart == null) {
                    val a = app(e.packageName)
                    a.runs += ServiceRun(e.packageName, e.className, null, e.atMs, true, offClock, types(e.packageName, e.className))
                    a.off = offClock // it was going from the first record until now, whatever else was
                    a.offAt = offClock
                }
                UsageKind.APP_FRONT -> {
                    front?.takeIf { it != e.packageName }?.let { app(it).run { if (inFront) { inFront = false; leftAt = e.atMs } } }
                    front = e.packageName
                    app(e.packageName).run {
                        val sameVisit = inFront || leftAt?.let { e.atMs - it in 0..SAME_VISIT_MS } == true
                        if (!sameVisit) { opened++; if (e.atMs <= nowMs) lastOpened = e.atMs }
                        inFront = true
                        frontClass = e.className
                    }
                }
                UsageKind.APP_LEFT -> app(e.packageName).run { if (frontClass == e.className) { inFront = false; leftAt = e.atMs } }
            }
        }
        tick(nowMs)
        open.keys.toList().forEach { finish(it, null, false) }

        for (pkg in runningSinceBefore(days, firstRestart ?: (nowMs + LATE_MS), fromMs, nowMs, apps)) {
            val a = app(pkg)
            val off = if (firstRestart == null) offClock else offAtRestart
            a.runs += ServiceRun(pkg, null, null, firstRestart, false, off)
            a.off = if (firstRestart == null) offClock else offAtRestart + a.off - a.offBeforeRestart
        }

        return BackgroundReport(
            fromMs = fromMs,
            toMs = nowMs,
            apps = apps.filterValues { it.runs.isNotEmpty() || it.opened > 0 }.map { (pkg, a) ->
                AppActivity(pkg, a.runs.sortedBy { it.startMs ?: Long.MIN_VALUE }, a.lastOpened, a.opened, screenOffMs = a.off)
            },
            screenOffMs = offClock,
            clockChanged = clockMoved || events.any { it.atMs > nowMs + LATE_MS },
        )
    }

    /** Late records are put in place; a real step back in time is kept as it came. */
    private fun inOrder(events: List<UsageEvent>): Pair<List<UsageEvent>, Boolean> {
        val out = ArrayList<UsageEvent>(events.size)
        var stretch = 0
        var newest = Long.MIN_VALUE
        for (e in events) {
            if (newest != Long.MIN_VALUE && e.atMs < newest - LATE_MS) {
                out.subList(stretch, out.size).sortBy { it.atMs }
                stretch = out.size
                newest = e.atMs
            } else newest = maxOf(newest, e.atMs)
            out += e
        }
        out.subList(stretch, out.size).sortBy { it.atMs }
        return out to (stretch > 0)
    }

    /**
     * Apps with a service going all day by Android's own count, on the last full day before [untilMs], where
     * the runs we have explain less than half of it.
     */
    private fun runningSinceBefore(days: List<ServiceDay>, untilMs: Long, fromMs: Long, nowMs: Long, apps: Map<String, App>): List<String> {
        val whole = days.filter { it.toMs <= untilMs && it.toMs - it.fromMs >= SHORTEST_DAY_MS }
        val lastDay = whole.maxOfOrNull { it.fromMs } ?: return emptyList()
        return whole.filter { it.fromMs == lastDay && it.serviceMs >= (it.toMs - it.fromMs) / 10 * 9 }.map { d ->
            d to covered(apps[d.packageName]?.runs.orEmpty(), d, fromMs, nowMs)
        }.filter { (d, explained) -> explained < (d.toMs - d.fromMs) / 2 }.map { it.first.packageName }.distinct()
    }

    /** How much of [day] these runs fill, overlaps counted once. */
    private fun covered(runs: List<ServiceRun>, day: ServiceDay, fromMs: Long, nowMs: Long): Long {
        var sum = 0L
        var upTo = day.fromMs
        for ((a, b) in runs.map { (it.startMs ?: fromMs) to (it.endMs ?: nowMs) }.sortedBy { it.first }) {
            val from = maxOf(a, upTo)
            val to = minOf(b, day.toMs)
            if (to > from) { sum += to - from; upTo = to }
        }
        return sum
    }

    /**
     * Adds bytes used, counted by Android per user id. Apps that share an id each get the shared figure and are
     * marked. An app that is no longer installed keeps null, because we can't tell which id was its own.
     */
    fun withData(report: BackgroundReport, bytesByUid: Map<Int, Long>, packagesByUid: Map<Int, List<String>>): BackgroundReport {
        val known = LinkedHashMap(report.apps.associateBy { it.packageName })
        for ((uid, packages) in packagesByUid) {
            val bytes = bytesByUid[uid] ?: 0L
            for (pkg in packages) {
                val a = known[pkg] ?: if (bytes > 0) AppActivity(pkg) else continue
                known[pkg] = a.copy(dataBytes = bytes, dataSharedWith = packages.size - 1)
            }
        }
        return report.copy(apps = known.values.toList())
    }

    /** [withData], with what was sent and received kept apart. */
    fun withDataUse(report: BackgroundReport, useByUid: Map<Int, DataUse>, packagesByUid: Map<Int, List<String>>): BackgroundReport {
        val uids = packagesByUid.flatMap { (uid, packages) -> packages.map { it to uid } }.toMap()
        val totals = withData(report, useByUid.mapValues { it.value.sentBytes + it.value.receivedBytes }, packagesByUid)
        return totals.copy(apps = totals.apps.map { a -> uids[a.packageName]?.let { a.copy(data = useByUid[it] ?: DataUse(0, 0, 0, 0)) } ?: a })
    }

    /** Apps on screen at the end of [events], as far as Android recorded them leaving. */
    fun inFront(events: List<UsageEvent>): Set<String> {
        val here = LinkedHashSet<Pair<String, String?>>()
        for (e in events) when (e.kind) {
            UsageKind.APP_FRONT -> here += e.packageName to e.className
            UsageKind.APP_LEFT -> here -= e.packageName to e.className
            UsageKind.SCREEN_OFF, UsageKind.SHUTDOWN, UsageKind.STARTUP -> here.clear()
            else -> Unit
        }
        return here.mapTo(LinkedHashSet()) { it.first }
    }
}
