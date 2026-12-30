package com.rfwatch.app.scan.spy

import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.app.RfWatchApp
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.VerdictLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole scan against the six practice apps, on an emulator that has them: see tools/spyware/practice/README.md,
 * including what has to be switched on. Skipped anywhere else.
 */
@RunWith(AndroidJUnit4::class)
class PracticeAppsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val practice = listOf("hidden", "accessibility", "notifications", "oldtarget", "address", "copied")
        .map { "com.rfwatch.practice.$it" }

    private fun installed(pkg: String) = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    @Test fun practiceAppsArePointedAtAndBuiltInAppsAreNot() = runBlocking {
        // Before anything else: a scan is saved, and these apps have no place on a real phone.
        assumeTrue("Skipped: this is not an emulator", Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val missing = practice.filterNot(::installed)
        assumeTrue("Skipped: practice apps not installed (or this edition can't see them): $missing", missing.isEmpty())

        val scanner = (context.applicationContext as RfWatchApp).container.spyware.parts.scanner
        val result = scanner.scan { _, _, _ -> }
        assertTrue("$result", result is Reading.Read)
        val apps = (result as Reading.Read).value.apps
        val pointedAt = apps.filter { it.verdict.level != VerdictLevel.ORDINARY }
        assertEquals("practice apps not pointed at", emptyList<String>(), practice - pointedAt.map { it.app.packageName }.toSet())
        assertEquals("built-in apps pointed at", emptyList<String>(), pointedAt.filter { it.app.isSystem }.map { "${it.app.packageName}: ${it.verdict.headline}" })
    }
}
