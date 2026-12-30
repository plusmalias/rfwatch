package com.rfwatch.core.cs.spy

import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The six practice apps of tools/spyware/practice as the scan would see them on an emulator, without the address in one
 * of them: each asks for enough to be pointed at. Keep in step with their manifests.
 */
class PracticeAppsScoreTest {

    private val now = 1_800_000_000_000L

    private fun app(
        name: String, label: String, permissions: String, targetSdk: Int,
        powers: Set<Power> = emptySet(), accessibility: Set<AccessibilityAbility> = emptySet(), icon: IconState = IconState.VISIBLE,
    ): AppProfile {
        val asked = permissions.split(' ').map { "android.permission.$it" }.toSet()
        return AppProfile(
            packageName = "com.rfwatch.practice.$name", label = label, targetSdk = targetSdk, icon = icon,
            install = InstallInfo(source = InstallSource.COMPUTER, firstInstallMs = now - 3600_000),
            certSha256 = listOf("AB".repeat(32)), debugSigned = true, requested = asked, granted = asked,
            powers = powers.associateWith { PowerState.ON }, accessibility = accessibility,
            selfStart = SelfStart(atBoot = "android.permission.RECEIVE_BOOT_COMPLETED" in asked),
        )
    }

    private val apps = listOf(
        app("hidden", "Practice: hidden icon", "ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION READ_SMS READ_CONTACTS RECEIVE_BOOT_COMPLETED", 34, icon = IconState.SWITCHED_OFF),
        app("accessibility", "Practice: screen reader", "ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION RECEIVE_BOOT_COMPLETED REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", 34, powers = setOf(Power.BATTERY_EXEMPT, Power.ACCESSIBILITY), accessibility = setOf(AccessibilityAbility.READS_SCREEN, AccessibilityAbility.SEES_KEYS)),
        app("notifications", "Practice: notification reader", "READ_CONTACTS READ_SMS RECEIVE_BOOT_COMPLETED REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", 34, powers = setOf(Power.BATTERY_EXEMPT, Power.NOTIFICATIONS)),
        app("oldtarget", "Practice: very old app", "ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_SMS RECEIVE_SMS READ_CALL_LOG READ_CONTACTS READ_PHONE_STATE RECORD_AUDIO CAMERA RECEIVE_BOOT_COMPLETED", 22),
        app("address", "Practice: listed address", "ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION READ_SMS READ_CALL_LOG READ_CONTACTS RECEIVE_BOOT_COMPLETED", 34),
        app("copied", "System Service", "ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION READ_SMS READ_CONTACTS RECORD_AUDIO RECEIVE_BOOT_COMPLETED", 34),
    )

    @Test fun eachIsPointedAtAndNoneIsCalledKnownSpyware() {
        val identities = AppIdentityDb()
        apps.forEach { a ->
            val v = SpyScorer.assess(a, emptyList(), identities.identify(a, emptySet()), now)
            println("practice ${a.packageName} ${v.level} ${v.score}")
            assertNotEquals(a.packageName, VerdictLevel.ORDINARY, v.level)
            assertNotEquals(a.packageName, VerdictLevel.KNOWN_SPYWARE, v.level)
        }
    }
}
