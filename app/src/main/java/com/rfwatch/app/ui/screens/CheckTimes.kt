package com.rfwatch.app.ui.screens

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** After this long a check says little about now. */
internal const val CHECK_OLD_MS = 7 * 86_400_000L

/** How far ahead of the phone's clock a saved time may be before the clock must have been changed. */
private const val CLOCK_SLACK_MS = 120_000L

internal fun isAheadOfClock(atMs: Long, nowMs: Long): Boolean = atMs > nowMs + CLOCK_SLACK_MS

/** Too long ago, or dated in the future, which means its real age isn't known. */
internal fun isOldCheck(atMs: Long, nowMs: Long): Boolean = isAheadOfClock(atMs, nowMs) || nowMs - atMs > CHECK_OLD_MS

/**
 * When a check ran, for every card on the Protect page. A weekday alone means one of the last 7 calendar days
 * (today and the 6 before), so it can't be mistaken for the same weekday of an earlier week. Fits after "Last check".
 */
internal fun checkWhen(atMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val at = Instant.ofEpochMilli(atMs).atZone(zone)
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val pattern = when {
        isAheadOfClock(atMs, nowMs) -> "d MMM yyyy HH:mm"
        ChronoUnit.DAYS.between(at.toLocalDate(), today) <= 6 -> "EEE HH:mm"
        at.year == today.year -> "d MMM"
        else -> "d MMM yyyy"
    }
    return DateTimeFormatter.ofPattern(pattern, locale).format(at)
}

/** Added to a card whose check is old, or null when it is recent. */
internal fun oldCheckNote(atMs: Long, nowMs: Long): String? = when {
    isAheadOfClock(atMs, nowMs) -> "The phone's clock has changed since, so its age isn't known. Check again."
    isOldCheck(atMs, nowMs) -> "${(nowMs - atMs) / 86_400_000L} days ago, so things may have changed. Check again."
    else -> null
}

/** Full date and time for the event log. */
internal fun logTime(atMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
    DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm:ss", locale).format(Instant.ofEpochMilli(atMs).atZone(zone))
