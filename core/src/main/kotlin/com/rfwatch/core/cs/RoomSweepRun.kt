package com.rfwatch.core.cs

import com.rfwatch.core.model.Band
import com.rfwatch.core.rules.Threat

enum class RoomGrade {
    CAMERA, // named or addressed like a camera
    CHECK,  // could be one: camera-type chip, hidden network close by
    LOW,    // probably something else, listed so nothing is dropped silently
}

/** One device heard during a sweep that is worth listing. [id] opens it in Hunt. */
data class RoomSignal(
    val id: String, val name: String?, val band: Band, val peakRssi: Int, val grade: RoomGrade, val why: String,
    /** The technical match behind [why], for the record. */
    val match: String? = null,
) {
    /** Strong enough to be in this room. Weaker can still be: walls, furniture and tiny transmitters all cost signal. */
    val close: Boolean get() = peakRssi >= CLOSE_RSSI

    companion object { const val CLOSE_RSSI = -75 }
}

data class RoomSweepResult(
    val startedAtMs: Long, val finishedAtMs: Long, val ranMs: Long,
    val bleHeard: Int, val wifiHeard: Int, val wifiScans: Int,
    val bleChecked: Boolean, val wifiChecked: Boolean, val stoppedEarly: Boolean, val clockMoved: Boolean,
    /** Strongest and most camera-like first. */
    val signals: List<RoomSignal>,
) {
    val complete: Boolean get() = bleChecked && wifiChecked && !stoppedEarly && !clockMoved
    val heard: Int get() = bleHeard + wifiHeard
}

/**
 * Collects what was heard between the start and end of one sweep, so signals left over from another place are not
 * passed off as being in this room. Time spent hearing Bluetooth and fresh Wi-Fi lists are measured, not assumed.
 */
class RoomSweepRecorder(private val startedAtMs: Long, private val plannedMs: Long) {
    private class Heard(val band: Band) {
        var name: String? = null
        var peak = -127
        var cameraHint: String? = null
        val findings = LinkedHashMap<SweepReason, SweepFinding>()
    }

    private val heard = LinkedHashMap<String, Heard>()
    private var lastWifiScanMs = 0L
    private var wifiScans = 0
    private var bleOkMs = 0L

    val signalsHeard: Int get() = heard.size
    val wifiScansSoFar: Int get() = wifiScans

    /** [cameraHint]: why other identification thinks it's a camera (e.g. the model name it broadcasts), if it does. */
    fun onSignal(id: String, band: Band, name: String?, rssi: Int, seenMs: Long, cameraHint: String? = null) {
        if (seenMs < startedAtMs) return
        val h = heard.getOrPut(id) { Heard(band) }
        name?.takeIf { it.isNotBlank() && it != id }?.let { h.name = it }
        h.peak = maxOf(h.peak, rssi)
        cameraHint?.let { h.cameraHint = it }
    }

    fun onFinding(f: SweepFinding, band: Band) {
        if (f.seenMs < startedAtMs) return
        val h = heard.getOrPut(f.key) { Heard(band) }
        h.peak = maxOf(h.peak, f.rssi)
        h.findings[f.reason] = RoomSweep.merge(h.findings[f.reason], f)
    }

    /** Call regularly. [bleOk]: Bluetooth is really being heard now. [lastWifiScanAtMs]: when the last fresh Wi-Fi list came. */
    fun tick(stepMs: Long, bleOk: Boolean, lastWifiScanAtMs: Long) {
        if (bleOk) bleOkMs += stepMs.coerceIn(0, MAX_STEP_MS) // a phone that slept in between heard nothing
        if (lastWifiScanAtMs >= startedAtMs && lastWifiScanAtMs != lastWifiScanMs) { lastWifiScanMs = lastWifiScanAtMs; wifiScans++ }
    }

    fun finish(ranMs: Long, finishedAtMs: Long, clockMoved: Boolean): RoomSweepResult {
        val ble = heard.values.count { it.band == Band.BLE }
        val wifi = heard.size - ble
        val named = heard.filterValues { it.band == Band.WIFI && it.name != null && SweepReason.HIDDEN_SSID !in it.findings }
        return RoomSweepResult(
            startedAtMs, finishedAtMs, ranMs, ble, wifi, wifiScans,
            bleChecked = ble > 0 && bleOkMs >= plannedMs * 3 / 4,
            wifiChecked = wifi > 0 && wifiScans >= MIN_WIFI_SCANS,
            stoppedEarly = ranMs < plannedMs - 1_000, clockMoved = clockMoved,
            signals = heard.mapNotNull { (id, h) -> judge(id, h, named) }
                .sortedWith(compareBy<RoomSignal> { it.grade }.thenByDescending { it.peakRssi }),
        )
    }

    private fun judge(id: String, h: Heard, named: Map<String, Heard>): RoomSignal? {
        fun signal(grade: RoomGrade, why: String, match: String? = null) = RoomSignal(id, h.name, h.band, h.peak, grade, why, match)
        val camera = h.findings[SweepReason.CAMERA_IOT_SIGNATURE]
        // A bare "Camera / IoT candidate" says no more than the rule that matched.
        val hint = h.cameraHint?.takeIf { camera == null || it !in BARE_HINTS }
        val hidden = SweepReason.HIDDEN_SSID in h.findings || SweepReason.STRONG_SOURCELESS in h.findings
        return when {
            camera != null && camera.threat > Threat.INFO ->
                signal(if (camera.ruleId in RoomSweep.NOT_ONLY_CAMERAS) RoomGrade.CHECK else RoomGrade.CAMERA, plain(camera), camera.matchedOn)
            hint != null -> hint.replace("Camera / IoT candidate · ", "Camera · ").let { signal(gradeOfHint(it), "Identified as: $it") }
            camera != null -> signal(RoomGrade.CHECK, plain(camera), camera.matchedOn) // a dashcam or action camera
            hidden -> {
                val box = named.entries.firstOrNull { (other, o) -> other != id && sameBox(id, other) && kotlin.math.abs(o.peak - h.peak) <= SAME_BOX_DB }
                when {
                    box != null -> signal(RoomGrade.LOW, "Hidden network, probably from the same box as \u201c${box.value.name}\u201d")
                    h.peak >= RoomSignal.CLOSE_RSSI -> signal(RoomGrade.CHECK, "A Wi-Fi network that hides its name. Often a router or mesh Wi-Fi, sometimes a camera")
                    else -> signal(RoomGrade.LOW, "A faint Wi-Fi network that hides its name. Often a neighbour's router")
                }
            }
            else -> null
        }
    }

    companion object {
        const val PLANNED_MS = 120_000L
        /** Android allows an app 4 Wi-Fi scans in 2 minutes; the first can miss a camera that is slow to announce itself. */
        const val MIN_WIFI_SCANS = 2
        private const val SAME_BOX_DB = 15
        private const val MAX_STEP_MS = 2_000L

        private fun plain(f: SweepFinding): String {
            val by = f.matchedOn ?: return f.detail
            val label = f.detail.removeSuffix(" ($by)")
            return label + when {
                by.startsWith("OUI") -> ". Its hardware address belongs to this kind of maker"
                by.startsWith("SSID") -> ". Its network name looks like the ones these use"
                by.startsWith("name") -> ". The name it gives itself matches"
                else -> ". Its Bluetooth maker code matches"
            }
        }

        private val BARE_HINTS = setOf("Camera / IoT candidate", "Camera / IoT")
        private val CAMERA_WORDS = Regex("camera|cctv|doorbell|glasses|webcam|video", RegexOption.IGNORE_CASE)
        private val USUALLY_NOT_HIDDEN = Regex("iot|dash|action|thermal|gopro|insta360|traffic", RegexOption.IGNORE_CASE)

        private fun gradeOfHint(hint: String): RoomGrade =
            if (CAMERA_WORDS.containsMatchIn(hint) && !USUALLY_NOT_HIDDEN.containsMatchIn(hint)) RoomGrade.CAMERA else RoomGrade.CHECK

        /**
         * Routers and mesh units give each of their networks an address that differs only in the first or last part.
         * Used to explain a hidden network, never to drop it.
         */
        fun sameBox(a: String, b: String): Boolean {
            val x = octets(a) ?: return false
            val y = octets(b) ?: return false
            return x.subList(1, 5) == y.subList(1, 5) && kotlin.math.abs(x[5] - y[5]) <= 15
        }

        private fun octets(mac: String): List<Int>? =
            mac.split(':').map { it.toIntOrNull(16) ?: return null }.takeIf { it.size == 6 }
    }
}

/** The saved line of a room sweep and its reader. Network names are other people's text, so only the fixed start is read back. */
object RoomSweepLog {
    data class Saved(val complete: Boolean, val heard: Int, val cameras: Int, val close: Int, val toCheck: Int, val mine: Int)

    /** Null when there is nothing worth saving: an unfinished sweep that found nothing is not a check. */
    fun line(r: RoomSweepResult, mine: Set<String> = emptySet()): String? {
        val (own, others) = r.signals.partition { it.id in mine }
        val cameras = others.filter { it.grade == RoomGrade.CAMERA }
        val check = others.filter { it.grade == RoomGrade.CHECK }
        if (!r.complete && cameras.isEmpty() && check.isEmpty()) return null
        return buildString {
            append("Room sweep (${if (r.complete) "complete" else "partial"}): ${r.ranMs / 1000} s, ${r.heard} signals heard, ")
            append("${cameras.size} camera-like, ${cameras.count { it.close }} close, ${check.size} to check, ${own.size} marked as yours or trusted.")
            if (!r.bleChecked) append(" Bluetooth not fully checked.")
            if (!r.wifiChecked) append(" Wi-Fi not fully checked.")
            list("Camera-like", cameras); list("To check", check)
            list("Marked as yours or trusted, not counted", own)
        }
    }

    private fun StringBuilder.list(title: String, signals: List<RoomSignal>) {
        if (signals.isEmpty()) return
        append(" $title: ")
        append(signals.take(MAX_LISTED).joinToString(" | ") { s ->
            "${(s.name ?: "no name").replace(Regex("\\p{Cntrl}"), " ").take(40)} [${s.id}] ${s.peakRssi} dBm, ${s.why}${s.match?.let { m -> " ($m)" }.orEmpty()}"
        })
        if (signals.size > MAX_LISTED) append(" | and ${signals.size - MAX_LISTED} more")
        append('.')
    }

    fun read(detail: String): Saved? = START.find(detail)?.destructured?.let { (state, heard, cameras, close, check, mine) ->
        Saved(state == "complete", heard.toIntOrNull() ?: return null, cameras.toIntOrNull() ?: return null, close.toIntOrNull() ?: return null, check.toIntOrNull() ?: return null, mine.toIntOrNull() ?: return null)
    }

    private val START = Regex("^Room sweep \\((complete|partial)\\): \\d+ s, (\\d+) signals heard, (\\d+) camera-like, (\\d+) close, (\\d+) to check, (\\d+) marked as yours or trusted\\.")
    private const val MAX_LISTED = 20
}
