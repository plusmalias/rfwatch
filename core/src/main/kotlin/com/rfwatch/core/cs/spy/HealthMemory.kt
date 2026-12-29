package com.rfwatch.core.cs.spy

/** The tripwire key: made with the fingerprints and faces of that moment, and destroyed by Android when they change. */
enum class TripwireKey { WORKS, DESTROYED, MISSING }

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
        else -> Reading.Read(BiometricState.CHANGED)
    }

    /** Whether a change seen at [changedAtMs] should still be shown. A clock moved back doesn't hide it. */
    fun stillShown(changedAtMs: Long?, nowMs: Long): Boolean = changedAtMs != null && nowMs - changedAtMs < REPEAT_MS
}
