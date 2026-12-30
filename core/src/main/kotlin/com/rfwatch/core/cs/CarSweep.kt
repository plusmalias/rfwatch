package com.rfwatch.core.cs

import com.rfwatch.core.id.DeviceKind

/** The places a car sweep stops at. [AWAY] is only for comparison, so skipping it leaves nothing on the car unchecked. */
enum class CarStop(val label: String, val at: String, val hint: String) {
    AWAY("Away from the car", "away from the car", "About 10 big steps from the car, and away from other cars and people if you can. This is only to compare with."),
    FRONT("Front", "at the front", "Hold the phone low by the bumper and number plate, then near each front wheel arch."),
    RIGHT("Right side", "on the right side", "Move slowly along the side. Hold the phone low, near the sill and the wheel arches."),
    BACK("Back", "at the back", "Hold the phone low by the bumper, number plate and tow bar, then near each rear wheel arch."),
    LEFT("Left side", "on the left side", "Move slowly along the side. Hold the phone low, near the sill and the wheel arches."),
    INSIDE("Inside", "inside", "Sit in the car. Hold the phone under the dash, then by each seat and the glovebox."),
    BOOT("Boot", "in the boot", "Open the boot. Hold the phone by the spare-wheel well and the side panels."),
    ;

    companion object {
        /** Every place that has to be done before a sweep can say it found nothing. */
        val ON_CAR = entries - AWAY
    }
}

/** Why a device is on the list to check, most serious first. [label] is saved in the event log: never rename one. */
enum class CarConcern(val label: String, val red: Boolean) {
    TRACKER("Item tracker", true),
    GPS("GPS tracker / telematics", true),
    TRACKER_OWNER_NEAR("Item tracker, owner close by", false),
    UNKNOWN_STRONG("Unidentified, very close", false),
}

/** How a Bluetooth signal changed from stop to stop. It explains a finding; it never clears one. */
sealed interface CarShape {
    data class StrongestAt(val stop: CarStop) : CarShape
    data class OnlyAt(val stop: CarStop) : CarShape
    /** About as strong at every stop, away from the car too: probably moving with the person. */
    data object SameEverywhere : CarShape
    data object StrongerAway : CarShape
    /** Heard round the car with no clear strongest place. */
    data object NoClearPlace : CarShape
    data object TooFew : CarShape
}

object CarSweep {
    const val STRONG_RSSI = -70
    /** Fewer readings than this at a stop say nothing about how strong the signal is there. */
    const val MIN_READINGS = 3
    /** A body or a door in the way moves a reading by this much, so smaller differences mean nothing. */
    const val CLEAR_DB = 8

    /** Camera is here because a chip maker's address is enough to be called one, and home-made trackers use the same chips. */
    private val UNKNOWN_KINDS = setOf(DeviceKind.UNKNOWN, DeviceKind.HOTSPOT, DeviceKind.SMART_HOME, DeviceKind.CAMERA_IOT)

    /**
     * Why to check a device, or null. A tracker counts as "owner close by" only when its own signal says so;
     * a tracker that says nothing stays red.
     */
    fun concern(kind: DeviceKind, isTracker: Boolean, state: TrackerState?, maxRssi: Int): CarConcern? = when {
        isTracker || kind == DeviceKind.TRACKER -> if (state == TrackerState.NEARBY) CarConcern.TRACKER_OWNER_NEAR else CarConcern.TRACKER
        kind == DeviceKind.FLEET -> CarConcern.GPS
        maxRssi >= STRONG_RSSI && kind in UNKNOWN_KINDS -> CarConcern.UNKNOWN_STRONG
        else -> null
    }

    /** What a raw Bluetooth advert (hex) says about a tracker's owner, or null when it can't be read as a tracker. */
    fun trackerState(rawAdvHex: String?, address: String): TrackerState? {
        val hex = rawAdvHex?.takeIf { it.isNotEmpty() && it.length % 2 == 0 } ?: return null
        val bytes = runCatching { ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull() ?: return null
        return TrackerParser.parse(AdvParser.fromRawAdvBytes(bytes, address, 0, 0L))?.state
    }

    /** [readings] are the signal strengths at each stop that was done; a stop where nothing was heard is an empty list. */
    fun shape(readings: Map<CarStop, List<Int>>): CarShape {
        val usable = readings.filterValues { it.size >= MIN_READINGS }.mapValues { median(it.value) }
        val near = usable.filterKeys { it != CarStop.AWAY }
        val away = usable[CarStop.AWAY]
        val best = near.maxByOrNull { it.value }
        if (best == null) {
            // A few readings beside the car are too few to compare, but they are not silence.
            val beside = readings.filterKeys { it != CarStop.AWAY }.values
            return if (away != null && beside.isNotEmpty() && beside.all { it.isEmpty() }) CarShape.StrongerAway else CarShape.TooFew
        }
        if (away != null && away - best.value >= CLEAR_DB) return CarShape.StrongerAway
        if (near.size == 1) {
            // "Only there" needs other places on the car where it was listened for and not heard at all.
            val silent = readings.count { (stop, r) -> stop != CarStop.AWAY && r.isEmpty() }
            val heardAway = !readings[CarStop.AWAY].isNullOrEmpty()
            return if (!heardAway && silent >= 2 && silent == readings.count { it.key != CarStop.AWAY } - 1) CarShape.OnlyAt(best.key) else CarShape.TooFew
        }
        val weakest = usable.values.min()
        if (away != null && near.size >= 4 && best.value - weakest < CLEAR_DB) return CarShape.SameEverywhere
        val next = near.filterKeys { it != best.key }.values.max()
        return if (best.value - next >= CLEAR_DB / 2 && best.value - near.values.min() >= CLEAR_DB) CarShape.StrongestAt(best.key) else CarShape.NoClearPlace
    }

    private fun median(v: List<Int>): Int = v.sorted()[v.size / 2]
}
