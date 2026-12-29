package com.rfwatch.core.cs.spy

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PowerRulesTest {
    private val usage = "android.permission.PACKAGE_USAGE_STATS"

    private fun facts(sdk: Int, on: Map<Power, Reading<Set<String>>> = emptyMap(), offered: Map<Power, Set<String>> = emptyMap()) =
        PowerFacts(sdk, on, offered)

    private fun PowerFacts.ask(
        requested: Set<String> = emptySet(),
        modes: Map<String, Int?> = emptyMap(),
        granted: Set<String> = emptySet(),
        holds: Set<Power>? = emptySet(),
        pkg: String = "com.a",
    ) = powersOf(pkg, requested, { modes.getOrDefault(it, PowerRules.IGNORED) }, { it in granted }, { p -> holds?.let { p in it } })

    @Test fun usageAccessTurnedOnInSettingsIsSeenThoughThePermissionIsNotGranted() {
        val p = facts(34).ask(setOf(usage), mapOf("android:get_usage_stats" to PowerRules.ALLOWED))
        assertEquals(PowerState.ON, p[Power.USAGE_ACCESS])
    }

    @Test fun defaultModeFollowsThePermission() {
        val modes = mapOf("android:get_usage_stats" to PowerRules.DEFAULT)
        assertEquals(PowerState.AVAILABLE, facts(34).ask(setOf(usage), modes)[Power.USAGE_ACCESS])
        assertEquals(PowerState.ON, facts(34).ask(setOf(usage), modes, granted = setOf(usage))[Power.USAGE_ACCESS])
        assertEquals(PowerState.OFF, facts(34).ask(emptySet(), modes)[Power.USAGE_ACCESS])
    }

    @Test fun switchedOffBeatsAGrantedPermission() {
        val p = facts(34).ask(setOf(usage), mapOf("android:get_usage_stats" to PowerRules.IGNORED), granted = setOf(usage))
        assertEquals(PowerState.AVAILABLE, p[Power.USAGE_ACCESS])
    }

    @Test fun allowedFromAComputerCountsEvenIfTheAppNeverAsked() {
        val p = facts(33).ask(emptySet(), mapOf("android:project_media" to PowerRules.ALLOWED, "android:get_usage_stats" to PowerRules.ALLOWED))
        assertEquals(PowerState.ON, p[Power.SILENT_SCREEN_CAPTURE])
        assertEquals(PowerState.ON, p[Power.USAGE_ACCESS])
    }

    @Test fun refusedOrUnheardOfModeIsUnknownNotOff() {
        assertEquals(PowerState.UNKNOWN, facts(34).ask(setOf(usage), mapOf("android:get_usage_stats" to null))[Power.USAGE_ACCESS])
        assertEquals(PowerState.UNKNOWN, facts(34).ask(setOf(usage), mapOf("android:get_usage_stats" to 99))[Power.USAGE_ACCESS])
        val throwing = facts(34).powersOf("com.a", setOf(usage), { throw SecurityException() }, { false }, { throw SecurityException() })
        assertEquals(PowerState.UNKNOWN, throwing[Power.USAGE_ACCESS])
        assertEquals(PowerState.UNKNOWN, throwing[Power.DEVICE_OWNER])
    }

    @Test fun permissionThatCouldNotBeReadIsUnknownNotOff() {
        fun ask(mode: Int) = facts(34).powersOf("com.a", setOf(usage), { mode }, { error("package manager died") }, { false })[Power.USAGE_ACCESS]
        // "No choice recorded" hands the question to the permission, and that wasn't answered.
        assertEquals(PowerState.UNKNOWN, ask(PowerRules.DEFAULT))
        assertEquals(PowerState.ON, ask(PowerRules.ALLOWED))
        assertEquals(PowerState.AVAILABLE, ask(PowerRules.IGNORED))
    }

    @Test fun cancellationIsNotSwallowed() {
        assertFailsWith<CancellationException> {
            facts(34).powersOf("com.a", emptySet(), { throw CancellationException("stop") }, { false }, { false })
        }
    }

    @Test fun android8To10SayUnknownWithAReason() {
        for (sdk in 26..29) {
            val f = facts(sdk, offered = mapOf(Power.VPN to setOf("com.a")))
            // Whatever the op seems to say, it is not asked on these versions.
            val p = f.powersOf("com.a", setOf(usage), { error("must not be asked") }, { true }, { false })
            assertEquals(PowerState.UNKNOWN, p[Power.USAGE_ACCESS])
            assertEquals(PowerState.UNKNOWN, p[Power.VPN])
            assertEquals(PowerState.UNKNOWN, p[Power.SILENT_SCREEN_CAPTURE])
            // Never asked for, so nobody can have switched it on; and all-files access did not exist yet.
            assertEquals(PowerState.OFF, p[Power.OVERLAY])
            assertEquals(PowerState.OFF, p[Power.ALL_FILES])
            val gap = f.gaps().first()
            assertEquals(WhyNot.ANDROID_TOO_OLD, gap.why)
            assertTrue("usage access" in gap.what)
            assertFalse("all files" in gap.what)
            assertFalse(gap.isFailure)
        }
    }

    @Test fun eitherKindOfVpnApprovalCounts() {
        val f = facts(34, offered = mapOf(Power.VPN to setOf("com.a")))
        assertEquals(PowerState.ON, f.ask(modes = mapOf("android:activate_platform_vpn" to PowerRules.ALLOWED))[Power.VPN])
        assertEquals(PowerState.AVAILABLE, f.ask()[Power.VPN])
        assertEquals(PowerState.OFF, f.ask(pkg = "com.b")[Power.VPN])
        assertEquals(PowerState.UNKNOWN, f.ask(modes = mapOf("android:activate_vpn" to null))[Power.VPN])
        assertEquals(PowerState.ON, f.ask(modes = mapOf("android:activate_vpn" to null, "android:activate_platform_vpn" to PowerRules.ALLOWED))[Power.VPN])
    }

    @Test fun listedPowers() {
        val f = facts(
            34,
            on = mapOf(Power.ACCESSIBILITY to Reading.Read(setOf("com.a")), Power.CALL_SCREENING to Reading.NotRead(WhyNot.ANDROID_HIDES_IT)),
            offered = mapOf(Power.ACCESSIBILITY to setOf("com.a", "com.b"), Power.CALL_SCREENING to setOf("com.b")),
        )
        assertEquals(PowerState.ON, f.ask()[Power.ACCESSIBILITY])
        assertEquals(PowerState.AVAILABLE, f.ask(pkg = "com.b")[Power.ACCESSIBILITY])
        assertEquals(PowerState.OFF, f.ask(pkg = "com.a.b")[Power.ACCESSIBILITY])
        // Can't read who screens calls, but an app without the service can't be it.
        assertEquals(PowerState.UNKNOWN, f.ask(pkg = "com.b")[Power.CALL_SCREENING])
        assertEquals(PowerState.OFF, f.ask()[Power.CALL_SCREENING])
        // Never read at all: unknown, and named as a gap.
        assertEquals(PowerState.UNKNOWN, f.ask()[Power.DEFAULT_SMS])
        assertTrue(f.gaps().any { it.what == "Your default SMS app" && it.isFailure })
        assertTrue(f.gaps().any { it.what == "Your call screening app" && !it.isFailure })
    }

    @Test fun everyPowerGetsAnAnswerAndEveryListedOneHasAName() {
        assertEquals(Power.entries.toSet(), facts(36).ask().keys)
        assertEquals(Power.entries.size - PowerRules.OP_POWERS.size - PowerRules.ASKED_PER_APP.size, facts(36).gaps().size)
    }

    @Test fun batteryExemption() {
        val asks = setOf("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")
        assertEquals(PowerState.ON, facts(34).ask(holds = setOf(Power.BATTERY_EXEMPT))[Power.BATTERY_EXEMPT])
        assertEquals(PowerState.AVAILABLE, facts(34).ask(asks)[Power.BATTERY_EXEMPT])
        assertEquals(PowerState.OFF, facts(34).ask()[Power.BATTERY_EXEMPT])
        assertEquals(PowerState.UNKNOWN, facts(34).ask(asks, holds = null)[Power.BATTERY_EXEMPT])
    }

    @Test fun componentLists() {
        assertEquals(setOf("com.a", "com.b"), PowerRules.packagesIn("com.a/.Svc:com.b/com.b.Other:com.a/.Two"))
        assertEquals(emptySet(), PowerRules.packagesIn(null))
        assertEquals(emptySet(), PowerRules.packagesIn("::junk:/x"))
        assertEquals("com.a", PowerRules.packageIn("com.a/.Svc"))
        assertEquals("com.a", PowerRules.packageIn("com.a"))
        assertEquals(null, PowerRules.packageIn(""))
        assertEquals(null, PowerRules.packageIn("null"))
    }

    @Test fun abilities() {
        assertEquals(emptySet(), PowerRules.abilities(0, 0x20))
        assertEquals(setOf(AccessibilityAbility.READS_SCREEN, AccessibilityAbility.TAPS_FOR_YOU), PowerRules.abilities(1 or 32, 0))
        assertEquals(setOf(AccessibilityAbility.SEES_KEYS), PowerRules.abilities(8, 0))
        // Told about text changes: sees typing without either flag.
        assertEquals(setOf(AccessibilityAbility.SEES_KEYS), PowerRules.abilities(0, 0x10))
        assertEquals(AccessibilityAbility.entries.toSet(), PowerRules.abilities(1 or 8 or 32 or 128, -1))
    }
}
