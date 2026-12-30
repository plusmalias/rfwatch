package com.rfwatch.core.cs.spy

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One of Android's own blocks of about two hours, for one user id on one kind of network. */
data class DataBlock(val uid: Int, val fromMs: Long, val toMs: Long, val sentBytes: Long, val receivedBytes: Long)

/** Whether the screen was on or off, minute by minute, from Android's records. What they don't cover stays unknown. */
class ScreenTimes private constructor(private val spans: List<Span>, private val nowMs: Long) {
    private class Span(val fromMs: Long, val toMs: Long, val off: Boolean)

    enum class During { OFF, ON, MIXED }

    private val known = HashMap<Pair<Long, Long>, During>()

    /** OFF only when it was off throughout. MIXED also when part of it isn't known. */
    fun during(fromMs: Long, toMs: Long): During = known.getOrPut(fromMs to toMs) {
        val end = minOf(toMs, nowMs)
        if (end <= fromMs) return@getOrPut During.MIXED
        var off = 0L
        var on = 0L
        for (s in spans) {
            val part = minOf(s.toMs, end) - maxOf(s.fromMs, fromMs)
            if (part > 0) if (s.off) off += part else on += part
        }
        when (end - fromMs) { off -> During.OFF; on -> During.ON; else -> During.MIXED }
    }

    companion object {
        /** Records this far out of order are just late; further back means the clock was moved. */
        private const val LATE_MS = 60_000L

        /** Null when the clock was moved: then the times of the records and of the blocks don't belong together. */
        fun of(events: List<UsageEvent>, nowMs: Long): ScreenTimes? {
            var newest = Long.MIN_VALUE
            for (e in events) {
                if (newest != Long.MIN_VALUE && e.atMs < newest - LATE_MS || e.atMs > nowMs + LATE_MS) return null
                newest = maxOf(newest, e.atMs)
            }
            val spans = ArrayList<Span>()
            var off: Boolean? = null
            var from = 0L
            var last = 0L
            fun until(at: Long, next: Boolean?) {
                off?.let { if (at > from) spans += Span(from, at, it) }
                off = next
                from = at
            }
            for (e in events.sortedBy { it.atMs }) {
                when (e.kind) {
                    UsageKind.SCREEN_ON -> until(e.atMs, false)
                    // A phone that is off uses no data either.
                    UsageKind.SCREEN_OFF, UsageKind.SHUTDOWN -> until(e.atMs, true)
                    // The battery may have run flat at any time since the last record. After a start, the next record says how the screen is.
                    UsageKind.STARTUP -> { if (last < e.atMs) until(last, null); until(e.atMs, null) }
                    else -> Unit
                }
                last = e.atMs
                if (e.kind == UsageKind.SHUTDOWN) last = Long.MAX_VALUE // it was switched off properly, so all of it is known
            }
            until(nowMs, null)
            return ScreenTimes(spans, nowMs)
        }
    }
}

/**
 * What each app sent and received. The part with the screen off counts only blocks in which it was off throughout, so it is
 * "at least about": sharing out a mixed block by time would turn a video someone watched into data sent in secret.
 */
object DataUseRules {
    /** [total] as Android gave it, with the split worked out from [blocks] of the same user id. [screen] null: can't be told. */
    fun split(total: DataUse, blocks: List<DataBlock>, screen: ScreenTimes?): DataUse {
        if (screen == null) return total.copy(sentScreenOffBytes = null, receivedScreenOffBytes = null)
        val during = blocks.groupBy { screen.during(it.fromMs, it.toMs) }
        fun part(all: Long, of: (DataBlock) -> Long): Long? {
            val off = during[ScreenTimes.During.OFF].orEmpty().sumOf(of)
            val on = during[ScreenTimes.During.ON].orEmpty().sumOf(of)
            return when {
                off > 0 -> minOf(off, all)
                all == 0L -> 0L
                // "None" needs all of it to be seen with the screen on. What can't be placed, or is in no block, could be either.
                on >= all && during[ScreenTimes.During.MIXED].orEmpty().none { of(it) > 0 } -> 0L
                else -> null
            }
        }
        return total.copy(sentScreenOffBytes = part(total.sentBytes) { it.sentBytes }, receivedScreenOffBytes = part(total.receivedBytes) { it.receivedBytes })
    }

    /** One line per app per day. A block belongs to the day it began in. */
    fun days(blocks: List<DataBlock>, packagesByUid: Map<Int, List<String>>, screen: ScreenTimes?, zone: ZoneId): List<DataDay> =
        blocks.groupBy { Instant.ofEpochMilli(it.fromMs).atZone(zone).toLocalDate() to it.uid }.flatMap { (key, all) ->
            val (day, uid) = key
            val packages = packagesByUid[uid].orEmpty()
            val total = DataUse(all.sumOf { it.sentBytes }, all.sumOf { it.receivedBytes })
            if (packages.isEmpty() || total.sentBytes + total.receivedBytes <= 0) emptyList()
            else split(total, all, screen).let { use -> packages.map { DataDay(day, it, use, packages.size - 1) } }
        }
}

/** What one app sent and received on one day. [sharedWith]: other apps counted in it, because Android counts them together. */
data class DataDay(val day: LocalDate, val packageName: String, val use: DataUse, val sharedWith: Int = 0)

/** The daily lines, one line of text each, because the whole file is written anew every time. */
data class DataUseFile(val days: List<DataDay> = emptyList()) {

    /**
     * Joined with what was read now or earlier. The larger count of a day stays: a check in the morning sees only part of the
     * day, and Android can lose its own counts. Apps removed since keep their lines.
     */
    fun with(new: List<DataDay>): DataUseFile {
        val all = LinkedHashMap<Pair<LocalDate, String>, DataDay>()
        for (d in days + new) {
            val key = d.day to d.packageName
            val old = all[key]
            all[key] = when {
                old == null -> d
                total(d) < total(old) -> old.copy(use = withMost(old.use, d.use))
                else -> d.copy(use = withMost(d.use, old.use))
            }
        }
        // By days with a line and not by the date of today: a clock that was wrong for a moment mustn't erase everything.
        val keep = all.values.mapTo(HashSet()) { it.day }.sortedDescending().take(KEEP_DAYS).toHashSet()
        return DataUseFile(all.values.filter { it.day in keep }.sortedWith(compareByDescending<DataDay> { it.day }.thenBy { it.packageName }))
    }

    private fun total(d: DataDay) = d.use.sentBytes + d.use.receivedBytes

    /**
     * The most that was ever known of the part with the screen off. Android drops its screen records after some days, so a later
     * look at the same day can tell less than an earlier one.
     */
    private fun withMost(use: DataUse, other: DataUse): DataUse {
        // A "none" from the other reading was about a smaller amount, or is no better than this one's "not known".
        fun part(mine: Long?, theirs: Long?, all: Long) = listOfNotNull(mine, theirs?.takeIf { it > 0 }).maxOrNull()?.coerceAtMost(all)
        return use.copy(
            sentScreenOffBytes = part(use.sentScreenOffBytes, other.sentScreenOffBytes, use.sentBytes),
            receivedScreenOffBytes = part(use.receivedScreenOffBytes, other.receivedScreenOffBytes, use.receivedBytes),
        )
    }

    fun of(pkg: String): List<DataDay> = days.filter { it.packageName == pkg }

    fun encode(): String = buildString {
        append(HEADER)
        for (d in days) append('\n').append(d.day).append('\t').append(d.packageName).append('\t').append(d.use.sentBytes).append('\t').append(d.use.receivedBytes)
            .append('\t').append(d.use.sentScreenOffBytes ?: "-").append('\t').append(d.use.receivedScreenOffBytes ?: "-").append('\t').append(d.sharedWith)
    }

    companion object {
        const val KEEP_DAYS = 90
        const val UNREADABLE = "The daily data amounts can't be opened any more."
        private const val HEADER = "rfwatch data days 1"

        fun decode(text: String): Reading<DataUseFile> = try {
            val lines = text.split('\n')
            require(lines.first() == HEADER)
            Reading.Read(DataUseFile(lines.drop(1).map { line ->
                val f = line.split('\t')
                require(f.size == 7)
                fun part(s: String) = if (s == "-") null else s.toLong()
                DataDay(LocalDate.parse(f[0]), f[1], DataUse(f[2].toLong(), f[3].toLong(), part(f[4]), part(f[5])), f[6].toInt())
            }))
        } catch (_: IllegalArgumentException) {
            Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
        } catch (_: java.time.DateTimeException) {
            Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
        }
    }
}
