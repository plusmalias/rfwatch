package com.rfwatch.core.cs.spy

import java.time.ZoneId

/** Words for the diary of the microphone, camera and location. */
object SensorDiaryWords {
    const val MEANING = "This lists when something other than RF Watch had the microphone, camera or location on while monitoring ran. " +
        "Android doesn't say which app it was, and most of it is ordinary, such as a voice message or a photo."

    /** Always shown with the diary: without it, no location entries would look like no use of the location. */
    const val LOCATION_LIMIT = "Location is mostly not covered. RF Watch uses location itself while it monitors, and then it can't see if another app does too."
    const val LIMITS = "Not listed: anything while monitoring was off, recordings Android muted, location from Wi-Fi and phone towers, and listening by the phone itself, such as for \"Hey Google\"."

    /** One line on top. */
    fun summary(r: Reading<SensorDiary>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String = when (r) {
        is Reading.NotRead -> couldNot(r)
        is Reading.Read -> {
            val d = r.value
            val mic = d.entries.count { it.what == SensorKind.MICROPHONE }
            val camera = d.entries.count { it.what == SensorKind.CAMERA }
            val location = d.entries.count { it.what == SensorKind.LOCATION }
            when {
                d.entries.isNotEmpty() -> listOfNotNull("Microphone ${times(mic)}".takeIf { mic > 0 }, "camera ${times(camera)}".takeIf { camera > 0 }, "location ${times(location)}".takeIf { location > 0 })
                    .joinToString(", ").replaceFirstChar { it.uppercase(java.util.Locale.ENGLISH) } + " while RF Watch was watching"
                d.watched.isEmpty() -> "RF Watch hasn't watched the microphone and camera yet. It does while monitoring is on."
                else -> "No use of the microphone or camera seen while RF Watch was watching. " + (watchedLast(d, nowMs, zone) ?: "")
            }.trim()
        }
    }

    fun couldNot(r: Reading.NotRead): String = when (r.why) {
        WhyNot.NEEDS_PERMISSION -> "The diary isn't kept, because remembering scans is switched off."
        WhyNot.PHONE_LOCKED -> "Couldn't open the diary. The phone hasn't been unlocked since it started."
        WhyNot.FORMAT_NOT_RECOGNISED -> "The earlier diary can't be opened any more. A new one starts now."
        else -> "Couldn't open the diary. Try again in a moment."
    }

    /** When RF Watch last looked. Null: never. */
    fun watchedLast(d: SensorDiary, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String? = d.watched.firstOrNull()?.let { "Last watched ${span(it, nowMs, zone)}." }

    /** One line per stretch of watching, newest first. */
    fun watched(d: SensorDiary, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<String> = d.watched.map { span(it, nowMs, zone).replaceFirstChar { c -> c.uppercase(java.util.Locale.ENGLISH) } }

    fun title(e: SensorDiaryEntry): String = when (e.what) {
        SensorKind.MICROPHONE -> "Microphone"
        SensorKind.CAMERA -> "Camera"
        else -> "Location"
    }

    /** The lines under [title]. [label]: an app's name, or null when it is no longer there. */
    fun lines(e: SensorDiaryEntry, d: SensorDiary, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), label: (String) -> String?): List<String> = buildList {
        val start = BackgroundWords.moment(e.startMs, nowMs, zone)
        // On at the very first look, it began before that.
        val before = d.watched.any { e.startMs - it.first in 0..FIRST_LOOK_MS }
        val end = e.endMs
        add(
            (if (before) "Already on when RF Watch began to look, $start" else "On $start") +
                (if (end != null) ", for ${BackgroundWords.duration(end - e.startMs)}" else ". Its end wasn't seen: it may still be on, or RF Watch stopped watching first"),
        )
        when (e.screenOn) { true -> add("The screen was on"); false -> add("The screen was off"); null -> Unit }
        if (e.duringCall) add("The phone was in a phone or video call, which would explain it. If you weren't in a call then, it isn't explained.")
        e.likelyApp?.let { add("Likely ${label(it) ?: it}. It was the only app RF Watch could find running that may use it, but Android doesn't confirm it.") }
    }

    /** Below the diary when it isn't saved as it should be. */
    fun notSaved(r: Reading.NotRead?): String? = when (r?.why) {
        null -> null
        WhyNot.NEEDS_PERMISSION -> "Remembering scans is switched off, so this goes when RF Watch closes."
        else -> "The diary may be incomplete, or may not be kept. ${r.detail.orEmpty()}".trim()
    }

    private fun span(r: LongRange, nowMs: Long, zone: ZoneId): String =
        "from ${BackgroundWords.moment(r.first, nowMs, zone).removePrefix("at ")} to ${BackgroundWords.moment(r.last, nowMs, zone).removePrefix("at ")}"

    private fun times(n: Int) = if (n == 1) "once" else "$n times"

    /** Android answers within seconds of being asked. */
    private const val FIRST_LOOK_MS = 6_000L
}
