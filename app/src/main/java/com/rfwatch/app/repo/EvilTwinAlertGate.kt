package com.rfwatch.app.repo

/**
 * How much noise a fake Wi-Fi finding makes. The detector reports each address only once, so nothing may be lost here:
 * the caller always saves the alert, and this decides only about the sound and the event log. A lost password is never
 * held back by a weaker finding.
 */
internal class EvilTwinAlertGate(private val sameNameMs: Long = 5 * 60_000L, private val anyMs: Long = 60_000L) {
    /** [log]: also gets an event with the place. [loud]: also notifies. */
    data class Decision(val log: Boolean, val loud: Boolean)

    private class Last(val ms: Long, val securityDropped: Boolean)

    private val byName = HashMap<String, Last>()
    private var lastLoud: Last? = null

    fun decide(ssid: String, securityDropped: Boolean, nowMs: Long): Decision {
        fun holds(last: Last?, periodMs: Long) =
            last != null && !cooledDown(nowMs, last.ms, periodMs) && (last.securityDropped || !securityDropped)
        val name = ssid.lowercase()
        if (holds(byName[name], sameNameMs)) return Decision(log = false, loud = false)
        byName[name] = Last(nowMs, securityDropped)
        if (holds(lastLoud, anyMs)) return Decision(log = true, loud = false)
        lastLoud = byName[name]
        return Decision(log = true, loud = true)
    }

    fun reset() { byName.clear(); lastLoud = null }
}
