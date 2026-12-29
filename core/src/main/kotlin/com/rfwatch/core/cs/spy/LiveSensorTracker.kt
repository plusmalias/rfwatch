package com.rfwatch.core.cs.spy

/** Who has a sensor right now, as far as Android lets an app know. It never names the app. */
enum class LiveUse {
    /** Still waiting for the first word from Android. */
    CHECKING,
    NOT_IN_USE,
    IN_USE,
    /** Something is recording, but Android feeds it silence. Microphone only. */
    MUTED,
    RF_WATCH,
    RF_WATCH_AND_ANOTHER,
    /** Android before 10 doesn't say whether it is us. */
    MAYBE_RF_WATCH,
}

data class LiveSensorsNow(val camera: Reading<LiveUse>, val microphone: Reading<LiveUse>, val location: Reading<LiveUse>)

/** Is RF Watch itself using it? Null: Android wouldn't say. */
data class OwnUse(val camera: Boolean?, val microphone: Boolean?, val location: Boolean?)

/** Keeps what Android's callbacks said and turns it into [LiveSensorsNow]. Times are from one steady clock. */
class LiveSensorTracker(private val startedMs: Long) {
    private val taken = HashSet<String>()
    private var cameraHeard = false
    private var microphoneHeard = false
    private var active = 0
    private var muted = 0
    private var gpsSignMs: Long? = null
    private val unwatched = HashMap<SensorKind, WhyNot>()

    @Synchronized fun camera(id: String, inUse: Boolean) { cameraHeard = true; if (inUse) taken += id else taken -= id }

    /** Recordings going now, those that hear something and those Android mutes. */
    @Synchronized fun recordings(active: Int, muted: Int) { microphoneHeard = true; this.active = active; this.muted = muted }

    /** The GPS chip started, or sent satellites, which it only does while it is on. */
    @Synchronized fun gpsSign(atMs: Long) { gpsSignMs = atMs }
    @Synchronized fun gpsStopped() { gpsSignMs = null }

    @Synchronized fun cantWatch(kind: SensorKind, why: WhyNot) { unwatched[kind] = why }
    @Synchronized fun canWatch(kind: SensorKind) { unwatched -= kind }

    @Synchronized fun now(nowMs: Long, own: OwnUse): LiveSensorsNow {
        // Android answers for the camera and microphone as soon as it is asked, so no word at all is not a "no".
        fun read(kind: SensorKind, heard: Boolean = true, ours: Boolean? = null, use: () -> LiveUse): Reading<LiveUse> = when {
            unwatched[kind] != null -> Reading.NotRead(unwatched.getValue(kind))
            heard || ours == true -> Reading.Read(use())
            nowMs - startedMs < WORD_WAIT_MS -> Reading.Read(LiveUse.CHECKING)
            else -> Reading.NotRead(WhyNot.TIMED_OUT)
        }
        return LiveSensorsNow(
            camera = read(SensorKind.CAMERA, cameraHeard, own.camera) { counted(taken.size, own.camera) },
            microphone = read(SensorKind.MICROPHONE, microphoneHeard, own.microphone) {
                counted(active, own.microphone).let { if (it == LiveUse.NOT_IN_USE && muted > 0) LiveUse.MUTED else it }
            },
            location = read(SensorKind.LOCATION) {
                // Satellites arrive every second. A stop can be missed, so silence counts as off too.
                val on = gpsSignMs?.let { nowMs - it < GPS_QUIET_MS } == true
                when {
                    // The chip is on or off for everyone at once: while it's ours, others can't be seen.
                    on -> when (own.location) { true -> LiveUse.RF_WATCH; false -> LiveUse.IN_USE; null -> LiveUse.MAYBE_RF_WATCH }
                    nowMs - startedMs < GPS_WAIT_MS -> LiveUse.CHECKING
                    else -> LiveUse.NOT_IN_USE
                }
            },
        )
    }

    private fun counted(total: Int, own: Boolean?): LiveUse = when {
        own == true -> if (total > 1) LiveUse.RF_WATCH_AND_ANOTHER else LiveUse.RF_WATCH
        total == 0 -> LiveUse.NOT_IN_USE
        own == null -> LiveUse.MAYBE_RF_WATCH
        else -> LiveUse.IN_USE
    }

    private companion object {
        const val WORD_WAIT_MS = 5_000L
        const val GPS_WAIT_MS = 5_000L
        const val GPS_QUIET_MS = 10_000L
    }
}

/** What the "Right now" card says for each sensor. */
object LiveWords {
    fun line(kind: SensorKind, reading: Reading<LiveUse>): String {
        val name = when (kind) { SensorKind.CAMERA -> "camera"; SensorKind.MICROPHONE -> "microphone"; else -> "GPS" }
        val the = if (name == "GPS") "GPS" else "The $name"
        return when (reading) {
            is Reading.NotRead -> when {
                reading.why == WhyNot.NOT_ON_THIS_PHONE -> "This phone has no $name Android will show us."
                reading.why == WhyNot.NEEDS_PERMISSION -> "Couldn't check ${the.replaceFirst("The", "the")}. RF Watch needs the location permission for this."
                else -> "Couldn't check ${the.replaceFirst("The", "the")}."
            }
            is Reading.Read -> when (reading.value) {
                LiveUse.CHECKING -> "Checking ${the.replaceFirst("The", "the")}"
                LiveUse.NOT_IN_USE -> when (kind) {
                    SensorKind.CAMERA -> "No app has the camera open."
                    SensorKind.MICROPHONE -> "No app is recording that Android tells us about. Listening by the phone itself, such as for \"Hey Google\", isn't shown."
                    else -> "GPS is off. Apps can still get your location from Wi-Fi and phone towers, which isn't shown."
                }
                LiveUse.IN_USE -> "$the is on. Android doesn't tell us which app."
                LiveUse.MUTED -> "Something is trying to record, but Android is muting it. Android doesn't tell us which app."
                LiveUse.RF_WATCH -> "$the is on for RF Watch itself." +
                    if (kind == SensorKind.LOCATION) " While it is, we can't tell if another app is too." else ""
                LiveUse.RF_WATCH_AND_ANOTHER -> "$the is on for RF Watch and for something else. Android doesn't tell us which app."
                LiveUse.MAYBE_RF_WATCH -> "$the is on. It may be RF Watch itself. This version of Android doesn't say."
            }
        }
    }
}
