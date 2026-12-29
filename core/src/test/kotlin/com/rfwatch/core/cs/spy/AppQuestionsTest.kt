package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppQuestionsTest {
    private fun app(name: String, at: Long, source: InstallSource = InstallSource.PLAY, icon: IconState = IconState.VISIBLE, system: Boolean = false, enabled: Boolean = true) =
        AppProfile(packageName = "x.$name", label = name, install = InstallInfo(source, null, at, at + 999), icon = icon, isSystem = system, enabled = enabled)

    @Test fun installedSinceIsNewestFirstAndLeavesOutBuiltInApps() {
        val r = installedSince(listOf(app("old", 99), app("onTheDay", 100), app("new", 300), app("mid", 200), app("sys", 300, system = true)), 100)
        assertEquals(listOf("new", "mid", "onTheDay"), r.apps.map { it.label })
        assertTrue(r.timeNotRead.isEmpty())
    }

    @Test fun unknownInstallTimesAreSaidNotDropped() {
        val r = installedSince(listOf(app("b", 0), app("a", -5), app("sys", 0, system = true)), 0)
        assertTrue(r.apps.isEmpty())
        assertEquals(listOf("a", "b"), r.timeNotRead.map { it.label })
    }

    @Test fun noIconListPutsAppsFromOutsideAStoreFirst() {
        val apps = listOf(
            app("helper", 900, icon = IconState.NONE), app("side", 100, InstallSource.FILE, IconState.NONE), app("side2", 200, InstallSource.UNKNOWN, IconState.SWITCHED_OFF),
            app("normal", 5), app("sys", 5, icon = IconState.NONE, system = true), app("disabled", 5, InstallSource.FILE, IconState.NONE, enabled = false),
        )
        assertEquals(listOf("side2", "side", "helper"), appsWithNoIcon(apps).map { it.label })
    }

    @Test fun everyPowerHasAPageAndEndsAtTheAppsOwn() {
        for (p in Power.entries) {
            val pages = SettingsPages.forPower(p)
            assertEquals("$p", SettingsPages.APP_INFO, pages.last())
            assertTrue("$p", pages.all { (it.action == null) != (it.component == null) })
            assertEquals("$p", pages.size, pages.toSet().size)
        }
        assertEquals("android.settings.action.MANAGE_OVERLAY_PERMISSION", SettingsPages.forPower(Power.OVERLAY).first().action)
    }
}
