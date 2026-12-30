package com.rfwatch.core.cs.spy

/**
 * Everything one scan didn't check, each thing once. The tab, the event log and the Protect page all count with this, so
 * they never give different numbers. The same trouble can reach a report by three ways: the scan's own list, a part that
 * wasn't read, and a phone health check that needed the same answer.
 */
object NotChecked {
    const val BACKGROUND = "What ran in the background"
    const val DEEP = "The deep scan"
    const val CHANGES = "What changed since the last scan"
    const val HEALTH = "Phone health"
    const val ADDRESSES = "Internet addresses inside these apps"
    const val PAIRED = "Paired Bluetooth devices"
    const val APP_FILES = "Files of these apps"

    /** Health checks that only repeat who holds a power. When the power wasn't read, the scan's own list has it already. */
    private val POWERS = mapOf(
        "accessibility" to setOf(Power.ACCESSIBILITY), "notifications" to setOf(Power.NOTIFICATIONS), "usage_access" to setOf(Power.USAGE_ACCESS),
        "screen_capture" to setOf(Power.SILENT_SCREEN_CAPTURE), "device_admin" to setOf(Power.DEVICE_ADMIN), "install_apps" to setOf(Power.INSTALL_APPS),
        "overlay" to setOf(Power.OVERLAY), "vpn" to setOf(Power.VPN), "all_files" to setOf(Power.ALL_FILES), "always_run" to setOf(Power.BATTERY_EXEMPT),
        "mock_location" to setOf(Power.MOCK_LOCATION), "managed" to setOf(Power.DEVICE_OWNER, Power.PROFILE_OWNER), "keyboard" to setOf(Power.KEYBOARD),
        "default_apps" to setOf(Power.DEFAULT_SMS, Power.DEFAULT_PHONE, Power.LAUNCHER, Power.BROWSER, Power.ASSISTANT, Power.AUTOFILL),
    )

    fun all(report: ScanReport): List<Gap> {
        val gaps = LinkedHashSet(report.gaps)
        fun listed(what: String) = gaps.any { it.what.equals(what, ignoreCase = true) }
        fun part(what: String, r: Reading<*>) { if (r is Reading.NotRead && !listed(what)) gaps += Gap(what, r.why) }
        part(BACKGROUND, report.background)
        part(DEEP, report.deep)
        report.paired?.let { part(PAIRED, it) }
        // Remembering is the owner's choice, and a record that was replaced says so on its own page. A locked phone is neither.
        if ((report.changes as? Reading.NotRead)?.why == WhyNot.PHONE_LOCKED) part(CHANGES, report.changes)

        val hidden = report.apps.filter { (it.app.hashes as? Reading.NotRead)?.why == WhyNot.ANDROID_HIDES_IT }.map { it.app.packageName }
        if (hidden.isNotEmpty()) gaps += Gap(APP_FILES, WhyNot.ANDROID_HIDES_IT, hidden)

        val powers = gaps.flatMapTo(HashSet()) { PowerFacts.powersIn(it) }
        report.health.filter { it.state == HealthState.COULD_NOT_CHECK && !listed(it.title) && POWERS[it.id].orEmpty().none(powers::contains) }
            .mapTo(gaps) { Gap(it.title, it.why ?: WhyNot.FAILED) }
        return gaps.toList()
    }
}
