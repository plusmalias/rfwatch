package com.rfwatch.core.cs.spy

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Words for data sent and received. Sending a lot isn't a sign of spying by itself, and none of this counts in a verdict. */
object DataUseWords {
    const val MEANING = "Backups, photos, messages and updates all send and receive data, also while you sleep. " +
        "An app you don't know that sends a lot with the screen off is worth a look."
    const val LIMITS = "Android counts data in blocks of about two hours. Only blocks with the screen off the whole time are counted as screen off, so the real amount can be higher. " +
        "Android doesn't say what was sent, or where to."

    /** "Sent 3 MB, received 40 MB". */
    fun total(use: DataUse, sharedWith: Int = 0): String =
        if (use.sentBytes + use.receivedBytes <= 0) "No data sent or received" + BackgroundWords.shared(sharedWith)
        else "Sent ${amount(use.sentBytes)}, received ${amount(use.receivedBytes)}" + BackgroundWords.shared(sharedWith)

    /** The part with the screen off. Null when there was no data at all. */
    fun screenOff(use: DataUse): String? {
        val sent = use.sentScreenOffBytes
        val received = use.receivedScreenOffBytes
        if (use.sentBytes + use.receivedBytes <= 0) return null
        val known = listOfNotNull(sent?.takeIf { it > 0 }?.let { "sent ${amount(it)}" }, received?.takeIf { it > 0 }?.let { "received ${amount(it)}" })
        val unknown = listOfNotNull("sent".takeIf { sent == null }, "received".takeIf { received == null })
        return when {
            unknown.size == 2 -> "How much of that was with the screen off couldn't be told"
            known.isEmpty() && unknown.isEmpty() -> "All of it while the screen was in use"
            else -> listOfNotNull(
                known.takeIf { it.isNotEmpty() }?.let { "With the screen off, at least about: ${it.joinToString(", ")}" },
                unknown.firstOrNull()?.let { "How much was $it with the screen off couldn't be told" },
            ).joinToString(". ")
        }
    }

    /** For an app whose [AppActivity.data] is null. */
    const val NOT_READ = "Couldn't check how much data this app sent and received"

    fun removedApps(r: Reading<DataUse>): String = when (r) {
        is Reading.Read ->
            if (r.value.sentBytes + r.value.receivedBytes <= 0) "Android has no data counted for apps removed in this time"
            else "Apps removed since: ${total(r.value).replaceFirstChar { it.lowercase(Locale.ENGLISH) }}. Android keeps this as one total and doesn't say which apps."
        is Reading.NotRead -> "Couldn't check the data of removed apps. " + why(r.why)
    }

    /** Above the daily lines of one app. */
    fun days(r: Reading<List<DataDay>>): String = when (r) {
        is Reading.Read -> if (r.value.isEmpty()) "No daily amounts kept for this app yet" else "Kept for up to ${DataUseFile.KEEP_DAYS} days, as each check found them. Days between checks can be missing."
        is Reading.NotRead -> when (r.why) {
            WhyNot.NEEDS_PERMISSION -> "Daily amounts aren't kept, because remembering scans is switched off."
            else -> "Couldn't open the daily amounts. " + why(r.why)
        }
    }

    private val date = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    fun day(d: DataDay, today: LocalDate): String {
        val name = when (d.day) { today -> "Today so far"; today.minusDays(1) -> "Yesterday"; else -> date.format(d.day) }
        return "$name: ${total(d.use, d.sharedWith).replaceFirstChar { it.lowercase(Locale.ENGLISH) }}"
    }

    private fun amount(bytes: Long) = if (bytes <= 0) "nothing" else BackgroundWords.amount(bytes)

    private fun why(w: WhyNot) = when (w) {
        WhyNot.NEEDS_USAGE_ACCESS -> "It needs usage access."
        WhyNot.ANDROID_TOO_OLD -> "This version of Android doesn't allow it."
        WhyNot.PHONE_LOCKED -> "The phone hasn't been unlocked since it started."
        else -> "Try again in a moment."
    }
}
