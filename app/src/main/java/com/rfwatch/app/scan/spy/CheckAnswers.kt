package com.rfwatch.app.scan.spy

import com.rfwatch.app.ui.screens.spyware.CheckAnswer
import com.rfwatch.app.ui.screens.spyware.SpywareWords
import com.rfwatch.core.cs.spy.AppIdentity
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.DomainMatch
import com.rfwatch.core.cs.spy.EvidenceGroup
import com.rfwatch.core.cs.spy.IndicatorMatch
import com.rfwatch.core.cs.spy.LinkCheck
import com.rfwatch.core.cs.spy.LinkResult
import com.rfwatch.core.cs.spy.LinkVerdict
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.PowerState
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SpyScorer
import com.rfwatch.core.cs.spy.VerdictLevel
import com.rfwatch.core.cs.spy.WhyNot

/** Turns what the link and file checks found into the one card the tab shows. */
internal object CheckAnswers {
    const val NOT_LISTED = LinkCheck.NOT_LISTED
    const val PARTLY = "Only partly checked"
    const val BAD_FILE = "Don't install this app"
    const val CAREFUL_FILE = "Be careful with this app"

    /** [lookup] throws when the list can't be opened, and so does this: that must never read as "not on our list". */
    fun text(text: String, lookup: (String) -> DomainMatch?): Reading<CheckAnswer> {
        fun find(host: String, strength: MatchStrength) = lookup(host)?.takeIf { it.strength == strength }?.family
        val r = LinkCheck.check(text, once = { find(it, MatchStrength.WEAK) }, known = { find(it, MatchStrength.STRONG) })
        val cut = listOfNotNull(LinkCheck.CUT_SHORT.takeIf { r.cutShort })
        val worst = r.links.firstOrNull() ?: return Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, (listOf(LinkCheck.NOTHING_FOUND) + cut).joinToString(" "))
        val level = r.links.map(::level).minBy { it.ordinal }
        // The name the phone would really look up, when it differs from how the link reads.
        val technical = r.links.filter { it.ascii != it.host }.map { "${it.host} = ${it.ascii}" }
        if (r.cutShort && r.links.all { it.verdict == LinkVerdict.NOT_LISTED }) {
            // The link that matters may be in the part that wasn't read.
            return Reading.Read(CheckAnswer(VerdictLevel.LOOK, PARTLY, cut + "$NOT_LISTED: ${r.links.joinToString(", ") { it.host }}. ${LinkCheck.NOT_OK}", technical))
        }
        val told = r.links.filter { it.verdict != LinkVerdict.NOT_LISTED }
        val quiet = r.links.filter { it.verdict == LinkVerdict.NOT_LISTED }
        val details = when {
            r.links.size == 1 -> listOf(worst.host) + if (told.isEmpty()) emptyList() else worst.lines
            told.isEmpty() -> quiet.map { it.host }
            else -> told.map { "${it.host}: ${it.lines.joinToString(" ")}" } +
                listOfNotNull(quiet.takeIf { it.isNotEmpty() }?.let { q -> "$NOT_LISTED: ${q.joinToString(", ") { it.host }}. ${LinkCheck.NOT_OK}" })
        }
        return Reading.Read(CheckAnswer(level, worst.heading, details + cut, technical))
    }

    private fun level(r: LinkResult) = when (r.verdict) {
        LinkVerdict.KNOWN -> if (r.family?.category?.honest == true) VerdictLevel.KNOWN_DUAL_USE else VerdictLevel.KNOWN_SPYWARE
        LinkVerdict.CAREFUL -> VerdictLevel.LOOK
        LinkVerdict.NOT_LISTED -> VerdictLevel.ORDINARY
    }

    /**
     * A file nobody has installed has nothing switched on, so "nothing unusual" would mean nothing. Without a match or a
     * trick to point at, the answer is only that it isn't listed, and what it could ask for.
     */
    fun file(app: AppProfile, matches: List<IndicatorMatch>, identity: AppIdentity, nowMs: Long): CheckAnswer {
        val verdict = SpyScorer.assess(app, matches, identity, nowMs)
        val evidence = verdict.evidence.filter { it.group == EvidenceGroup.KNOWN_MATCH || it.group == EvidenceGroup.HIDING }
        val unread = listOfNotNull(
            "Its contents couldn't be compared with the list.".takeIf { app.hashes is Reading.NotRead },
            "Android couldn't read its signature, so it wasn't compared with the list.".takeIf { app.certSha256.isEmpty() },
        )
        val warned = verdict.level != VerdictLevel.ORDINARY && evidence.any { it.points > 0 } || evidence.any { it.group == EvidenceGroup.KNOWN_MATCH }
        val (level, title) = when {
            verdict.level == VerdictLevel.KNOWN_SPYWARE -> verdict.level to BAD_FILE
            verdict.level == VerdictLevel.KNOWN_DUAL_USE -> verdict.level to verdict.headline
            warned || identity.imitates != null -> VerdictLevel.LOOK to CAREFUL_FILE
            unread.isNotEmpty() -> VerdictLevel.LOOK to PARTLY
            else -> VerdictLevel.ORDINARY to NOT_LISTED
        }
        val asks = SpywareWords.canDo(app.copy(granted = app.requested, powers = app.powers.mapValues { if (it.value == PowerState.AVAILABLE) PowerState.ON else it.value }))
        return CheckAnswer(
            level, title,
            listOf(app.label) + evidence.map { it.text } + unread +
                listOfNotNull(asks.takeIf { it.isNotEmpty() }?.let { "If installed, it could: ${it.joinToString(", ") { a -> a.replaceFirstChar(Char::lowercase) }}." }),
            listOfNotNull(
                app.packageName, app.versionName?.let { "Version $it" },
                app.certSha256.firstOrNull()?.let { "Certificate SHA-256 $it" },
                (app.hashes as? Reading.Read)?.value?.let { "File SHA-256 ${it.sha256}" },
            ) + matches.mapNotNull { it.source.ifBlank { null } }.distinct().map { "Listed by $it" },
        )
    }
}
