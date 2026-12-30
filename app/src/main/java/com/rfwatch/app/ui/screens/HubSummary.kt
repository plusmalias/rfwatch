package com.rfwatch.app.ui.screens

/** What a card on the Protect page says about itself besides its colour. */
internal enum class CardState(val label: String?) {
    FOUND("Look at this"),
    LOOK("Needs a look"),
    NOT_CHECKED("Not checked"),
    OLD("Old check"),
    /** Nothing to act on. Not the same as safe. */
    NONE(null),
}

internal data class CardLine(val text: String, val tone: VerdictTone, val state: CardState)

/** Shown until the saved checks have been read, so that not having read them can't pass for never having checked. */
internal val READING_CHECKS = CardLine("Reading saved checks…", VerdictTone.UNKNOWN, CardState.NONE)

/**
 * The line for a check that is saved in the event log. [verdict] is null when there is none, and [ifNone] is shown.
 * An old result is never green and says how old it is; a finding keeps its colour however old it gets.
 */
internal fun savedCheckLine(verdict: Verdict?, ifNone: String, atMs: Long?, nowMs: Long): CardLine {
    if (verdict == null || atMs == null) {
        return CardLine(verdict?.text ?: ifNone, verdict?.tone ?: VerdictTone.UNKNOWN, CardState.NOT_CHECKED)
    }
    val note = oldCheckNote(atMs, nowMs)
    val text = if (note == null) verdict.text else verdict.text.trimEnd('.') + ". " + note
    return when (verdict.tone) {
        VerdictTone.DANGER -> CardLine(text, verdict.tone, CardState.FOUND)
        VerdictTone.WARN -> CardLine(text, verdict.tone, CardState.LOOK)
        else -> if (note == null) CardLine(text, verdict.tone, CardState.NONE) else CardLine(text, VerdictTone.UNKNOWN, CardState.OLD)
    }
}

/** As [savedCheckLine]. [stalkerwareHub] words an old check itself. */
internal fun spywareLine(verdict: Verdict, atMs: Long?, nowMs: Long): CardLine = when {
    atMs == null -> CardLine(verdict.text, verdict.tone, CardState.NOT_CHECKED)
    verdict.tone == VerdictTone.DANGER -> CardLine(verdict.text, verdict.tone, CardState.FOUND)
    isOldCheck(atMs, nowMs) -> CardLine(verdict.text, verdict.tone, CardState.OLD)
    verdict.tone == VerdictTone.WARN -> CardLine(verdict.text, verdict.tone, CardState.LOOK)
    else -> CardLine(verdict.text, verdict.tone, CardState.NONE)
}

/** The line for something watched all the time. Without a reading from now ([current]) it isn't being checked, unless the last one was a finding. */
internal fun liveLine(verdict: Verdict, current: Boolean): CardLine = when (verdict.tone) {
    VerdictTone.DANGER -> CardLine(verdict.text, verdict.tone, CardState.FOUND)
    VerdictTone.WARN -> CardLine(verdict.text, verdict.tone, CardState.LOOK)
    else -> if (current) CardLine(verdict.text, verdict.tone, CardState.NONE) else CardLine(verdict.text, VerdictTone.UNKNOWN, CardState.NOT_CHECKED)
}

/** Home watch: [verdict] is what it would say while running, but it only runs with monitoring on. */
internal fun homeLine(verdict: Verdict, isSet: Boolean, monitoring: Boolean): CardLine = when {
    !isSet -> CardLine(verdict.text, verdict.tone, CardState.NOT_CHECKED)
    !monitoring -> CardLine("Home is set, but nothing is being watched. Needs monitoring: Start on Radar", VerdictTone.UNKNOWN, CardState.NOT_CHECKED)
    else -> liveLine(verdict, current = true)
}

/** One check as the summary sees it, in the order to do them. */
internal data class HubItem(val dest: HubDest, val title: String, val state: CardState)

internal data class HubSummary(val title: String, val text: String, val tone: VerdictTone, val open: HubItem?)

/** What to do first. Findings come before gaps, and it never says that all is well. */
internal fun hubSummary(items: List<HubItem>): HubSummary {
    fun of(state: CardState) = items.filter { it.state == state }
    fun names(list: List<HubItem>) = list.joinToString(", ") { it.title }
    val found = of(CardState.FOUND)
    val look = of(CardState.LOOK)
    val not = of(CardState.NOT_CHECKED)
    val old = of(CardState.OLD)
    val gaps = listOfNotNull(
        not.size.takeIf { it > 0 }?.let { "$it not checked" }, old.size.takeIf { it > 0 }?.let { "$it out of date" },
    ).joinToString(", ").let { if (it.isEmpty()) "" else " Also $it." }
    return when {
        found.isNotEmpty() -> HubSummary("Look at this first", names(found) + "." + (if (look.isEmpty()) "" else " Then: ${names(look)}.") + gaps, VerdictTone.DANGER, found.first())
        look.isNotEmpty() -> HubSummary("Needs a look", names(look) + "." + gaps, VerdictTone.WARN, look.first())
        not.isNotEmpty() -> HubSummary("Start with: ${not.first().title}", "No saved result for: ${names(not)}." + if (old.isEmpty()) "" else " Out of date: ${names(old)}.", VerdictTone.UNKNOWN, not.first())
        old.isNotEmpty() -> HubSummary("Check again: ${old.first().title}", "Out of date: ${names(old)}.", VerdictTone.UNKNOWN, old.first())
        else -> HubSummary("Nothing on this page needs a look right now", "These checks can miss things, so this doesn't prove nothing is there.", VerdictTone.UNKNOWN, null)
    }
}
