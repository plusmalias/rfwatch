package com.rfwatch.app.scan.spy

import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.HealthState
import com.rfwatch.core.cs.spy.PhoneHealth
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.PowerRules
import com.rfwatch.core.cs.spy.PowerState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Run on a test phone or emulator over adb, where debugging is certainly on. Prints check ids, states and app counts
 * under the tag RFWatchHealthTest, never app names.
 */
@RunWith(AndroidJUnit4::class)
class PhoneHealthDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun shell(cmd: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { s -> s.readBytes().decodeToString().trim() } }

    @Suppress("DEPRECATION")
    private fun apps(snap: PowerSnapshot) = context.packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS).mapNotNull { p ->
        val a = p.applicationInfo ?: return@mapNotNull null
        AppProfile(p.packageName, p.packageName, uid = a.uid, isSystem = a.flags and 1 != 0,
            powers = snap.powersOf(p.packageName, a.uid, p.requestedPermissions.orEmpty().toSet()))
    }

    @Test fun everyCheckAnswersAndDebuggingIsNeverCalledGood() = runBlocking {
        val checks = PhoneHealthReader(context).read(apps(PowerReader(context).snapshot()))
        checks.forEach { Log.i(TAG, "${it.id} ${it.state} ${it.why ?: ""} ${it.packages.size}") }
        assertEquals(PhoneHealth.IDS, checks.map { it.id })
        assertNotEquals("adb is on right now", HealthState.GOOD, checks.single { it.id == "debugging" }.state)
    }

    @Test fun usageAccessGivenThroughAppOpsIsSeen() {
        val me = context.packageName
        val before = PowerReader(context).snapshot()
        before.gaps.forEach { Log.i(TAG, "gap ${it.why} ${it.packages.size} ${it.what}") }
        val state = { PowerReader(context).snapshot().powersOf(me, context.applicationInfo.uid, setOf("android.permission.PACKAGE_USAGE_STATS"))[Power.USAGE_ACCESS] }
        if (Build.VERSION.SDK_INT < 30) return assertEquals(PowerState.UNKNOWN, state())
        shell("appops set $me GET_USAGE_STATS allow")
        try {
            assertEquals(PowerState.ON, state())
        } finally {
            shell("appops set $me GET_USAGE_STATS default")
        }
        assertEquals(PowerState.AVAILABLE, state())
    }

    @Test fun anotherAppsPowersCanBeRead() {
        if (Build.VERSION.SDK_INT < 30) return
        val snap = PowerReader(context).snapshot()
        val all = apps(snap)
        assertTrue(all.any { it.uid != context.applicationInfo.uid })
        val unknown = all.count { a -> PowerRules.OP_POWERS.any { a.powers[it.power] == PowerState.UNKNOWN } }
        Log.i(TAG, "apps ${all.size}, with something unknown $unknown")
        assertEquals(0, unknown)
    }

    @Test fun accessibilitySettingIsReadable() {
        Log.i(TAG, "accessibility set: ${!Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).isNullOrEmpty()}")
        assertTrue(PowerReader(context).snapshot().gaps.none { it.what == "Apps with accessibility access" })
    }

    private companion object { const val TAG = "RFWatchHealthTest" }
}
