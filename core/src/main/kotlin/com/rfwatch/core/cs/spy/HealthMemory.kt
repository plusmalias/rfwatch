package com.rfwatch.core.cs.spy

/**
 * The tripwire key: made with the fingerprints and faces of that moment, and destroyed by Android when they change.
 * LOST: a plain key made beside it is gone too, or it can't be read at all. An update can do that; a new finger can't.
 */
enum class TripwireKey { WORKS, DESTROYED, MISSING, LOST }

/** NOT_READY: the phone hasn't listed all its SIMs yet, so there is nothing to say and nothing to remember. */
enum class SimChange { NOTHING_TO_COMPARE, SAME, CHANGED, NOT_READY }

/** What the last scan left behind about fingerprints and faces. */
enum class BiometricBefore { NONE_SET_UP, KEY_MADE }

/** Rules for the checks that compare with an earlier scan. Pure, so they can be tested without a phone. */
object HealthMemory {

    /** Keep saying it for a week: the first scan to notice may have been closed before anyone read it. */
    const val REPEAT_MS = 7L * 24 * 60 * 60 * 1000

    /** A key we made that is gone counts as a change: Android deletes it when the screen lock is taken off. */
    fun biometrics(before: BiometricBefore?, enrolledNow: Boolean, key: TripwireKey): Reading<BiometricState> = when {
        before == null -> if (enrolledNow) Reading.NotRead(WhyNot.FIRST_SCAN) else Reading.Read(BiometricState.NONE_SET_UP)
        before == BiometricBefore.NONE_SET_UP -> Reading.Read(if (enrolledNow) BiometricState.CHANGED else BiometricState.NONE_SET_UP)
        key == TripwireKey.WORKS -> Reading.Read(BiometricState.SAME)
        key == TripwireKey.LOST -> Reading.NotRead(WhyNot.FAILED)
        else -> Reading.Read(BiometricState.CHANGED)
    }

    /**
     * By the small numbers Android gives each SIM it has seen. Until the phone has [settled] after a restart, or in flight
     * mode, a SIM that is still in it can be off the list. Calling that a swap would tell someone their number was stolen.
     */
    fun sims(before: Set<Int>?, now: Set<Int>, settled: Boolean): SimChange = when {
        !settled && before != now && (before == null || before.containsAll(now)) -> SimChange.NOT_READY
        before == null -> SimChange.NOTHING_TO_COMPARE
        before == now -> SimChange.SAME
        else -> SimChange.CHANGED
    }

    /** Checks that go on showing a change for a while. When that ends, nothing on the phone changed. */
    val REPEATING: Set<String> = setOf("new_biometric", "sim")

    /** Whether [c] ends in "Was it you?", so there is something to say yes to. */
    fun asksWasItYou(c: HealthCheck): Boolean = c.id in REPEATING && c.state == HealthState.LOOK

    /** [report] after the owner said the change in that check was theirs. From the next scan on, the check says so by itself. */
    fun wasMe(report: ScanReport, checkId: String): ScanReport = report.copy(
        health = report.health.map { c ->
            if (c.id != checkId || !asksWasItYou(c)) c
            else c.copy(state = HealthState.GOOD, found = "${c.found}. You said this was you.", meaning = c.meaning.removeSuffix("Was it you?").trim())
        },
    )

    /** Whether a change seen at [changedAtMs] should still be shown. A clock moved back doesn't hide it. */
    fun stillShown(changedAtMs: Long?, nowMs: Long): Boolean = changedAtMs != null && nowMs - changedAtMs < REPEAT_MS
}
