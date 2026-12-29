package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotCheckedTest {
    private fun app(pkg: String, powers: Map<Power, PowerState> = emptyMap(), hashes: Reading<ApkHashes> = Reading.Read(ApkHashes("", "", ""))) =
        AppReport(AppProfile(pkg, pkg, powers = powers, hashes = hashes), AppIdentity(), emptyList(), SpyVerdict(VerdictLevel.ORDINARY, 0, "", emptyList()))

    private fun report(
        apps: List<AppReport> = listOf(app("a")), gaps: List<Gap> = emptyList(), health: List<HealthCheck> = emptyList(),
        background: Reading<BackgroundReport> = Reading.Read(BackgroundReport(0, 1, emptyList())),
        deep: Reading<DeepReport> = Reading.Read(DeepReport(Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()), Reading.Read(emptyList()))),
        changes: Reading<ChangeReport> = Reading.Read(ChangeReport(null, emptyList())),
    ) = ScanReport(0, DbInfo("2026-12-28", mapOf(IndicatorKind.PACKAGE to 1), 1), apps, health, background, deep, changes, gaps)

    private fun what(r: ScanReport) = NotChecked.all(r).map { it.what }

    @Test fun optionalPartsThatAreOffAreCounted() {
        val r = report(background = Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS), deep = Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN))
        assertEquals(listOf(NotChecked.BACKGROUND, NotChecked.DEEP), what(r))
        assertEquals(2, SpywareLog.read(SpywareLog.line(r))!!.gaps)
        // Off by choice is not a failure.
        assertTrue(!r.partlyChecked)
    }

    @Test fun aFailedPartIsCountedOnce() {
        val r = report(background = Reading.NotRead(WhyNot.FAILED), gaps = listOf(Gap(NotChecked.BACKGROUND, WhyNot.FAILED)))
        assertEquals(listOf(NotChecked.BACKGROUND), what(r))
    }

    @Test fun aLockedPhoneIsSaidButRememberingSwitchedOffIsNot() {
        assertEquals(listOf(NotChecked.CHANGES), what(report(changes = Reading.NotRead(WhyNot.PHONE_LOCKED))))
        assertEquals(emptyList<String>(), what(report(changes = Reading.NotRead(WhyNot.NEEDS_PERMISSION))))
        assertEquals(emptyList<String>(), what(report(changes = Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED))))
    }

    /** The real reader and the real health checks: one refused list, and an old Android that hides several. */
    @Test fun aPowerThatWasntReadIsNotCountedAgainByItsHealthCheck() {
        for (sdk in listOf(29, 34)) {
            val facts = PowerFacts(sdk, Power.entries.associateWith { p -> if (p == Power.ACCESSIBILITY) Reading.NotRead(WhyNot.ANDROID_HIDES_IT) else Reading.Read(emptySet()) })
            val asks = setOf("android.permission.SYSTEM_ALERT_WINDOW", "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.PACKAGE_USAGE_STATS")
            val app = app("a", facts.powersOf("a", asks, opMode = { 1 }, granted = { false }, holds = { false }))
            val health = PhoneHealth.checks(PhoneReadings(sdk, 0), listOf(app.app)).filter { it.id in setOf("accessibility", "usage_access", "overlay", "install_apps", "screen_lock") }
            assertTrue(health.count { it.state == HealthState.COULD_NOT_CHECK } >= if (sdk < 30) 5 else 2)
            val counted = what(report(apps = listOf(app), gaps = facts.gaps(), health = health))
            assertEquals(facts.gaps().map { it.what } + "Screen lock", counted)
        }
    }

    @Test fun aHealthCheckOnAPowerCountsWhenNothingElseSaysIt() {
        val check = HealthCheck("accessibility", "Accessibility access", HealthState.COULD_NOT_CHECK, "", "", WhyNot.FAILED)
        assertEquals(listOf("Accessibility access"), what(report(health = listOf(check))))
    }

    @Test fun aFileAndroidWouldntOpenIsSaid() {
        val r = report(apps = listOf(app("a", hashes = Reading.NotRead(WhyNot.ANDROID_HIDES_IT)), app("b")))
        assertEquals(listOf(Gap(NotChecked.APP_FILES, WhyNot.ANDROID_HIDES_IT, listOf("a"))), NotChecked.all(r))
    }

    @Test fun anAppListThatMayBeShortIsAlwaysPartlyChecked() {
        val r = report(gaps = listOf(Gap("Apps this phone may be keeping off the list", WhyNot.NEEDS_PERMISSION, hidesApps = true)))
        assertTrue(r.partlyChecked)
        assertTrue(SpywareLog.read(SpywareLog.line(r))!!.partly)
    }
}
