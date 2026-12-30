package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.EventEntity
import com.rfwatch.app.repo.CheckKinds
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.core.cs.CarConcern
import com.rfwatch.core.cs.CarShape
import com.rfwatch.core.cs.CarStop
import com.rfwatch.core.cs.CarSweep
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.model.Band

/** Collects what one car sweep hears. Used from one coroutine at a time. */
internal class CarSweepRecorder(private val startedMs: Long) {
    private class Heard(var contact: LiveContact) {
        var maxRssi = -127
        var hits = 0
        var lastMs = 0L
        val byStop = HashMap<CarStop, MutableList<Int>>()
    }

    private val heard = HashMap<String, Heard>()
    val done = LinkedHashSet<CarStop>()
    /** Places where it listened, but no Bluetooth at all came in. They don't count as checked. */
    val quiet = LinkedHashSet<CarStop>()
    private var stopStartedMs = 0L
    private var bleAtStop = 0

    /** Listening at a place starts, or starts again, now. */
    fun startStop(nowMs: Long) { stopStartedMs = nowMs; bleAtStop = 0 }

    /** The time at [stop] is up. False when no Bluetooth was heard there: a scan that has stalled looks just the same. */
    fun endStop(stop: CarStop): Boolean {
        val heardAny = bleAtStop > 0
        if (heardAny) { done += stop; quiet -= stop } else quiet += stop
        return heardAny
    }

    /** [stop] is null while the person walks to the next place: that counts as heard, but not as a place. */
    fun add(contacts: Collection<LiveContact>, stop: CarStop?) {
        for (c in contacts) {
            // Only signals heard since the sweep started, and each reading once.
            if (c.lastSeenMs < startedMs || c.lastSeenMs == heard[c.id]?.lastMs) continue
            val h = heard.getOrPut(c.id) { Heard(c) }
            // A tracker that was recognised once stays one, also when a later advert says less.
            h.contact = if (h.contact.trackerType != null && c.trackerType == null) c.copy(trackerType = h.contact.trackerType, rawAdvHex = h.contact.rawAdvHex) else c
            h.maxRssi = maxOf(h.maxRssi, c.lastRssi); h.hits++; h.lastMs = c.lastSeenMs
            // A reading from the walk can arrive a moment after the stop began.
            if (stop != null && c.band == Band.BLE && c.lastSeenMs >= stopStartedMs) bleAtStop++
            if (stop != null) h.byStop.getOrPut(stop) { ArrayList() } += c.lastRssi
        }
    }

    /** The result as it is now. It is kept as it was, so a later signal or a tap can't change what was found and saved. */
    fun result(devices: Map<String, DeviceEntity>, earlierSweeps: List<EventEntity>, scanOk: Boolean, atMs: Long): CarSweepResult {
        val mine = ArrayList<String>()
        val items = heard.values.mapNotNull { h ->
            val c = h.contact
            val d = devices[c.id]
            val kind = d?.effectiveKind()?.takeIf { it != DeviceKind.UNKNOWN } ?: c.kind
            val isTracker = d?.trackerType != null || c.trackerType != null
            val concern = CarSweep.concern(kind, isTracker, CarSweep.trackerState(c.rawAdvHex, c.id), h.maxRssi) ?: return@mapNotNull null
            val name = com.rfwatch.app.ui.friendlyName(d?.nickname, d?.displayName ?: c.label, d?.brand ?: c.brand, kind, c.id, d?.model ?: c.model)
            if (d?.isOwnDevice == true || d?.isAllowlisted == true) {
                mine += name
                return@mapNotNull null
            }
            CarSweepItem(
                id = c.id, name = name, concern = concern, band = c.band, maxRssi = h.maxRssi, hits = h.hits,
                about = listOfNotNull(d?.brand ?: c.brand, d?.model ?: c.model, d?.category ?: c.category).distinct().joinToString(" · "),
                // Wi-Fi is heard too rarely, and from too far away, to place it round a car.
                // A place that doesn't count as checked still counts here when this signal was heard there.
                shape = if (c.band == Band.BLE) CarSweep.shape((done + h.byStop.keys).associateWith { h.byStop[it].orEmpty() }) else null,
                firstSeenMs = d?.firstSeenMs, timesHeard = d?.seenCount ?: 0, radioDetails = d?.radioDetails,
                earlierSweepMs = earlierSweeps.filter { it.kind == CheckKinds.CAR && c.id in it.detail }.maxOfOrNull { it.timestampMs },
            )
        }.sortedWith(compareBy<CarSweepItem> { it.concern.ordinal }.thenByDescending { it.maxRssi })
        return CarSweepResult(
            items = items, heard = heard.size, bleHeard = heard.values.count { it.contact.band == Band.BLE },
            skipped = CarStop.ON_CAR.filter { it !in done }.map { if (it in quiet) "${it.label} (no Bluetooth heard)" else it.label },
            quiet = CarStop.ON_CAR.any { it in quiet }, scanOk = scanOk, leftOut = mine.sorted(), atMs = atMs,
        )
    }
}

internal data class CarSweepItem(
    val id: String, val name: String, val concern: CarConcern, val band: Band, val maxRssi: Int, val hits: Int,
    val about: String, val shape: CarShape?, val firstSeenMs: Long?, val timesHeard: Int, val radioDetails: String?,
    /** When an earlier sweep listed the same address, or null. */
    val earlierSweepMs: Long?,
)

internal data class CarSweepResult(
    val items: List<CarSweepItem>, val heard: Int, val bleHeard: Int, val skipped: List<String>,
    /** A place was listened at, but no Bluetooth at all was heard there. */
    val quiet: Boolean,
    val scanOk: Boolean,
    /** Names of things that would be listed if they weren't marked as mine or trusted. */
    val leftOut: List<String>,
    val atMs: Long,
) {
    val verdict: Verdict = carSweepVerdict(heard, bleHeard, items.size, items.count { it.concern.red }, scanOk, skipped, leftOut.size, quiet)

    /** The text to save, or null when nothing could be checked: that is not a finished check. */
    val log: String? = if (items.isEmpty() && (!scanOk || bleHeard == 0 || skipped.size == CarStop.ON_CAR.size)) null
    else carSweepLog(heard, bleHeard, items.map { CarLine(it.concern, it.name, it.id, it.maxRssi, it.shape?.saved()) }, scanOk, skipped, leftOut.size)
}

/** The last result, kept in memory while the app runs so that going to Hunt and back doesn't lose it. */
internal object CarSweepKeeper {
    private const val KEEP_MS = 60 * 60_000L
    private var last: CarSweepResult? = null
    fun put(r: CarSweepResult?) { last = r }
    fun get(nowMs: Long): CarSweepResult? = last?.takeIf { nowMs - it.atMs in 0..KEEP_MS }
}
