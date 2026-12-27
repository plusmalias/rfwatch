package com.rfwatch.app

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MonitoringPermissionsTest {

    @Test
    fun `precise location is always requested together with approximate`() {
        for (sdk in 26..36) {
            val asked = runtimePermissions(sdk)
            assertTrue(ACCESS_FINE_LOCATION in asked && ACCESS_COARSE_LOCATION in asked, "API $sdk: $asked")
        }
    }

    @Test
    fun `permissions newer than the phone are not requested`() {
        assertFalse(BLUETOOTH_SCAN in runtimePermissions(30))
        assertTrue(BLUETOOTH_SCAN in runtimePermissions(31))
        assertFalse(POST_NOTIFICATIONS in runtimePermissions(32))
        assertTrue(POST_NOTIFICATIONS in runtimePermissions(33))
    }

    @Test
    fun `monitoring needs precise location, whatever else was granted`() {
        val everythingElse = runtimePermissions(36) - ACCESS_FINE_LOCATION
        assertFalse(canMonitor { it in everythingElse })
        assertFalse(canMonitor { it == POST_NOTIFICATIONS })
        assertTrue(canMonitor { it in setOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, BLUETOOTH_SCAN, BLUETOOTH_CONNECT) })
    }
}
