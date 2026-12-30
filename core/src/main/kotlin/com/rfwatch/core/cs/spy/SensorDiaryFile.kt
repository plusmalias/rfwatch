package com.rfwatch.core.cs.spy

import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Who has a sensor, for the diary. OWN: RF Watch and, as far as can be told, nobody else. */
enum class DiaryUse { ANOTHER, NONE, OWN, UNKNOWN }

/** One look at the three sensors. [atMs] is the phone's clock, which can be moved; [steadyMs] only ever counts on. */
data class DiarySighting(
    val atMs: Long,
    val steadyMs: Long,
    val microphone: DiaryUse,
    val camera: DiaryUse,
    val location: DiaryUse,
    val screenOn: Boolean?,
    val inCall: Boolean,
) {
    fun of(kind: SensorKind) = when (kind) { SensorKind.MICROPHONE -> microphone; SensorKind.CAMERA -> camera; else -> location }

    /** Location isn't asked for: while RF Watch uses it itself, which is most of the time, nobody else can be seen. */
    val watching: Boolean get() = microphone != DiaryUse.UNKNOWN && camera != DiaryUse.UNKNOWN
}

/** [apps]: on screen or going in the background. [speech]: the keyboard, the assistant and whatever turns speech into text. Null: not known. */
class RunningApps(val apps: Set<String>, val speech: Set<String>?)

object DiaryRules {
    val KINDS = listOf(SensorKind.MICROPHONE, SensorKind.CAMERA, SensorKind.LOCATION)

    /**
     * [ownScreen]: a screen of RF Watch is in front. Before Android 11 the phone doesn't say who is using a sensor, and RF Watch
     * uses the microphone and camera only from its own screens.
     */
    fun use(kind: SensorKind, r: Reading<LiveUse>, ownScreen: Boolean): DiaryUse = when (r) {
        // A phone without a camera has nothing to miss.
        is Reading.NotRead -> if (r.why == WhyNot.NOT_ON_THIS_PHONE) DiaryUse.NONE else DiaryUse.UNKNOWN
        is Reading.Read -> when (r.value) {
            LiveUse.CHECKING -> DiaryUse.UNKNOWN
            // Muted recordings hear nothing.
            LiveUse.NOT_IN_USE, LiveUse.MUTED -> DiaryUse.NONE
            LiveUse.IN_USE, LiveUse.RF_WATCH_AND_ANOTHER -> DiaryUse.ANOTHER
            LiveUse.RF_WATCH -> DiaryUse.OWN
            LiveUse.MAYBE_RF_WATCH -> if (kind == SensorKind.LOCATION || ownScreen) DiaryUse.UNKNOWN else DiaryUse.ANOTHER
        }
    }

    /**
     * The one running app that may use the sensor. Null when none or several fit: then nobody is named. With the screen on, someone
     * may be talking to the keyboard or the assistant, and it mustn't be put on the app behind them, so one of those that may use
     * the microphone counts as another that fits.
     */
    fun likely(kind: SensorKind, running: RunningApps, screenOn: Boolean?, own: String, mayUse: (String) -> Boolean): String? {
        val fits = running.apps.filter { it != own && mayUse(it) }
        val spokenTo = kind == SensorKind.MICROPHONE && screenOn != false && (running.speech == null || running.speech.any { it !in fits && mayUse(it) })
        return if (spokenTo) null else fits.singleOrNull()
    }
}

@Serializable
data class SavedUse(
    val what: SensorKind, val startMs: Long, val endMs: Long? = null, val screenOn: Boolean? = null, val likelyApp: String? = null, val duringCall: Boolean = false,
) {
    fun toEntry() = SensorDiaryEntry(what, startMs, endMs, screenOn, likelyApp, duringCall)
}

@Serializable
data class WatchedSpan(val fromMs: Long, val toMs: Long)

/** The diary as it is kept, oldest first. What is only true while RF Watch runs isn't written: after a restart every open use has no known end. */
@Serializable
data class DiaryFile(
    val uses: List<SavedUse> = emptyList(),
    val watched: List<WatchedSpan> = emptyList(),
    @Transient val going: Map<SensorKind, Going> = emptyMap(),
    @Transient val last: Last? = null,
) {
    /** [callEnded]: since when the call that explained this use has been over, on both clocks. */
    data class Going(val startMs: Long, val steadyMs: Long, val duringCall: Boolean, val callEnded: Pair<Long, Long>? = null)
    data class Last(val atMs: Long, val steadyMs: Long, val watching: Boolean)

    fun seen(s: DiarySighting): DiaryFile {
        val moved = last != null && abs((s.atMs - last.atMs) - (s.steadyMs - last.steadyMs)) > CLOCK_MOVED_MS
        // Times from before and after a moved clock can't be put together, so what was going gets no end.
        var next = if (moved) copy(going = emptyMap()) else this
        for (kind in DiaryRules.KINDS) next = next.one(kind, s)
        // The phone may have slept between two looks. A sensor in use keeps it awake, so nothing is missed by that.
        val goesOn = !moved && last?.watching == true && s.watching && next.watched.isNotEmpty()
        val spans = when {
            goesOn -> next.watched.dropLast(1) + next.watched.last().let { it.copy(toMs = maxOf(it.toMs, s.atMs)) }
            s.watching -> next.watched + WatchedSpan(s.atMs, s.atMs)
            else -> next.watched
        }
        return next.copy(watched = spans, last = Last(s.atMs, s.steadyMs, s.watching)).trimmed()
    }

    private fun one(kind: SensorKind, s: DiarySighting): DiaryFile {
        val g = going[kind]
        val use = s.of(kind)
        if (use == DiaryUse.ANOTHER) return if (g == null) begin(kind, s.atMs, s.steadyMs, s) else goOn(kind, g, s)
        if (g == null) return this
        // Android tells that a sensor is on a moment before it tells that it is for RF Watch.
        if (use == DiaryUse.OWN && s.steadyMs - g.steadyMs <= OWN_LATE_MS) return copy(uses = uses.filterNot { it.what == kind && it.startMs == g.startMs }, going = going - kind)
        // While RF Watch uses the location, others can't be seen: that is not the end of theirs.
        if (use == DiaryUse.UNKNOWN || use == DiaryUse.OWN && kind == SensorKind.LOCATION) return copy(going = going - kind)
        val ended = g.callEnded
        // It went on after the call, but stopped before the next look.
        if (ended != null && s.steadyMs - ended.second >= AFTER_CALL_MS) return end(kind, g, ended.first).begin(kind, ended.first, ended.second, s.copy(inCall = false)).let { it.end(kind, it.going.getValue(kind), s.atMs) }
        return end(kind, g, s.atMs)
    }

    private fun begin(kind: SensorKind, atMs: Long, steadyMs: Long, s: DiarySighting): DiaryFile {
        // A call explains a microphone and a camera, never a location.
        val call = s.inCall && kind != SensorKind.LOCATION
        return copy(uses = uses + SavedUse(kind, atMs, screenOn = s.screenOn, duringCall = call), going = going + (kind to Going(atMs, steadyMs, call)))
    }

    /** A call explains only what began with it and ends with it. A recording from before or after it stays unexplained. */
    private fun goOn(kind: SensorKind, g: Going, s: DiarySighting): DiaryFile = when {
        kind == SensorKind.LOCATION -> this
        !g.duringCall ->
            if (s.inCall && s.steadyMs - g.steadyMs <= CALL_LATE_MS) change(kind, g) { it.copy(duringCall = true) }.copy(going = going + (kind to g.copy(duringCall = true)))
            else this
        s.inCall -> copy(going = going + (kind to g.copy(callEnded = null)))
        g.callEnded == null -> copy(going = going + (kind to g.copy(callEnded = s.atMs to s.steadyMs)))
        s.steadyMs - g.callEnded.second < AFTER_CALL_MS -> this
        else -> end(kind, g, g.callEnded.first).begin(kind, g.callEnded.first, g.callEnded.second, s)
    }

    private fun end(kind: SensorKind, g: Going, atMs: Long) = change(kind, g) { it.copy(endMs = maxOf(atMs, it.startMs)) }.copy(going = going - kind)

    private fun change(kind: SensorKind, g: Going, how: (SavedUse) -> SavedUse): DiaryFile {
        val i = uses.indexOfLast { it.what == kind && it.startMs == g.startMs }
        return if (i < 0) this else copy(uses = uses.toMutableList().also { it[i] = how(it[i]) })
    }

    /** Monitoring stopped: what was still going has no known end. */
    fun stopped() = copy(going = emptyMap(), last = null)

    fun withLikely(kind: SensorKind, startMs: Long, pkg: String): DiaryFile {
        val i = uses.indexOfLast { it.what == kind && it.startMs == startMs }
        return if (i < 0) this else copy(uses = uses.toMutableList().also { it[i] = it[i].copy(likelyApp = pkg) })
    }

    /** What was seen while the file couldn't be opened, after what was in it. */
    fun after(older: DiaryFile) = copy(uses = older.uses + uses, watched = older.watched + watched).trimmed()

    /** By number and not by age: a clock that was wrong for a moment mustn't erase everything. */
    private fun trimmed() = if (uses.size <= MAX_USES && watched.size <= MAX_SPANS) this else copy(uses = uses.takeLast(MAX_USES), watched = watched.takeLast(MAX_SPANS))

    fun toDiary() = SensorDiary(uses.asReversed().map { it.toEntry() }, watched.asReversed().map { it.fromMs..it.toMs })

    fun encode(): String = json.encodeToString(Envelope.serializer(), Envelope(VERSION, this))

    @Serializable
    private data class Envelope(val version: Int, val data: DiaryFile)

    companion object {
        const val VERSION = 1
        const val MAX_USES = 1_000
        const val MAX_SPANS = 500
        const val UNREADABLE = "The diary can't be opened any more."
        private const val CLOCK_MOVED_MS = 60_000L
        private const val OWN_LATE_MS = 5_000L
        private const val CALL_LATE_MS = 10_000L
        private const val AFTER_CALL_MS = 20_000L
        private val json = Json { encodeDefaults = false; ignoreUnknownKeys = true }

        fun decode(text: String): Reading<DiaryFile> = try {
            val root = json.parseToJsonElement(text).jsonObject
            if (root["version"]?.jsonPrimitive?.intOrNull != VERSION) Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
            else Reading.Read(json.decodeFromJsonElement<Envelope>(root).data)
        } catch (_: IllegalArgumentException) {
            Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
        }
    }
}
