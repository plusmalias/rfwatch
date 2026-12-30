package com.rfwatch.app.discreet

/** Where [PinGuard] keeps its numbers. [save] writes them together and at once, so ending the app doesn't undo it. */
internal interface PinTries {
    fun get(key: String): Long?
    fun save(values: Map<String, Long>)
}

/**
 * Slows down guessing the PIN. After [FREE] wrong tries each further try has to wait [WAIT_MS], which makes trying all
 * 10,000 four-digit PINs take about a week. The wait never grows and a try during it doesn't extend it, because
 * the lock screen is a calculator: ordinary sums count as wrong tries, and nobody may be kept from their own records
 * for long. Uses a clock that can't be set; a restart of the phone starts the wait again.
 */
internal class PinGuard(private val store: PinTries, private val elapsedMs: () -> Long, private val bootCount: () -> Int) {

    /** How long until a PIN is looked at again; 0 if it is now. */
    fun waitMs(): Long {
        if ((store.get(FAILS) ?: 0L) < FREE) return 0L
        val from = store.get(WAIT_FROM) ?: return 0L
        val now = elapsedMs()
        if (store.get(WAIT_BOOT) != bootCount().toLong() || now < from) {
            store.save(waitFromNow()) // the phone was restarted
            return WAIT_MS
        }
        return (WAIT_MS - (now - from)).coerceAtLeast(0L)
    }

    /** Runs [matches] for [typed] unless it has to wait. Only what could be a PIN counts as a wrong try. */
    fun attempt(typed: String, matches: (String) -> Boolean): Boolean {
        if (waitMs() > 0L) return false
        val fails = store.get(FAILS) ?: 0L
        if (matches(typed)) {
            if (fails > 0L || (store.get(MISSED) ?: 0L) > 0L) store.save(mapOf(FAILS to 0L, MISSED to fails))
            return true
        }
        if (typed.length in PIN_LENGTH) {
            val now = fails + 1
            store.save(mapOf(FAILS to now) + if (now >= FREE) waitFromNow() else emptyMap())
        }
        return false
    }

    /** Wrong tries before the last time the right PIN was typed. */
    fun missedBeforeUnlock(): Int = (store.get(MISSED) ?: 0L).toInt()

    fun reset() = store.save(mapOf(FAILS to 0L, MISSED to 0L))

    private fun waitFromNow() = mapOf(WAIT_FROM to elapsedMs(), WAIT_BOOT to bootCount().toLong())

    companion object {
        const val FREE = 10
        const val WAIT_MS = 60_000L
        val PIN_LENGTH = 4..12
        const val FAILS = "discreet_pin_fails"
        const val MISSED = "discreet_pin_missed"
        const val WAIT_FROM = "discreet_pin_wait_from"
        const val WAIT_BOOT = "discreet_pin_wait_boot"
    }
}

/** What was typed, as the digits 0-9 the calculator has: some keyboards type others, and such a PIN could never be entered. */
internal fun pinDigits(typed: String): String =
    typed.mapNotNull { c -> Character.digit(c, 10).takeIf { it >= 0 } }.joinToString("").take(PinGuard.PIN_LENGTH.last)

/** True for PINs that are tried first, such as 1111, 1234 or 9876. */
internal fun isEasyPin(pin: String): Boolean {
    val steps = pin.zipWithNext { a, b -> b - a }.toSet()
    return pin.length >= 4 && steps.size == 1 && steps.first() in -1..1
}
