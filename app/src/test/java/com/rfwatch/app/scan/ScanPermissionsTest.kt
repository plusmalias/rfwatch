package com.rfwatch.app.scan

import com.rfwatch.app.scan.ScanPermissions.ACCESS_COARSE_LOCATION
import com.rfwatch.app.scan.ScanPermissions.ACCESS_FINE_LOCATION
import com.rfwatch.app.scan.ScanPermissions.BLUETOOTH_CONNECT
import com.rfwatch.app.scan.ScanPermissions.BLUETOOTH_SCAN
import com.rfwatch.app.scan.ScanPermissions.NEARBY_WIFI_DEVICES
import com.rfwatch.app.scan.ScanPermissions.Operation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPermissionsTest {

    private fun missing(op: Operation, sdk: Int, vararg granted: String) =
        ScanPermissions.missing(op, sdk) { it in granted }

    @Test fun bleScanOn31NeedsScanAndFineLocation() {
        assertEquals(listOf(BLUETOOTH_SCAN, ACCESS_FINE_LOCATION), missing(Operation.BLE_SCAN, 31))
        assertEquals(listOf(ACCESS_FINE_LOCATION), missing(Operation.BLE_SCAN, 34, BLUETOOTH_SCAN))
        assertEquals(listOf(ACCESS_FINE_LOCATION), missing(Operation.BLE_SCAN, 34, BLUETOOTH_SCAN, ACCESS_COARSE_LOCATION))
        assertTrue(missing(Operation.BLE_SCAN, 35, BLUETOOTH_SCAN, ACCESS_FINE_LOCATION).isEmpty())
    }

    @Test fun bleScanLegacyUsesLocationOnly() {
        assertEquals(listOf(ACCESS_FINE_LOCATION), missing(Operation.BLE_SCAN, 30, BLUETOOTH_SCAN))
        assertTrue(missing(Operation.BLE_SCAN, 29, ACCESS_FINE_LOCATION).isEmpty())
        assertTrue(missing(Operation.BLE_SCAN, 28, ACCESS_COARSE_LOCATION).isEmpty())
        assertEquals(listOf(ACCESS_FINE_LOCATION), missing(Operation.BLE_SCAN, 26))
    }

    @Test fun connectOnlyNeedsRuntimePermissionOn31Plus() {
        assertTrue(missing(Operation.BLE_CONNECT, 30).isEmpty())
        assertEquals(listOf(BLUETOOTH_CONNECT), missing(Operation.BLE_CONNECT, 31))
        assertTrue(missing(Operation.BLE_CONNECT, 33, BLUETOOTH_CONNECT).isEmpty())
    }

    @Test fun wifiScanStillNeedsFineLocationOn33() {
        assertEquals(listOf(ACCESS_FINE_LOCATION), missing(Operation.WIFI_SCAN, 33, NEARBY_WIFI_DEVICES))
        assertTrue(missing(Operation.WIFI_SCAN, 33, ACCESS_FINE_LOCATION).isEmpty())
        assertTrue(missing(Operation.WIFI_SCAN, 28, ACCESS_COARSE_LOCATION).isEmpty())
    }

    @Test fun rttNeedsNearbyWifiOn33() {
        assertEquals(listOf(NEARBY_WIFI_DEVICES), missing(Operation.WIFI_RTT, 33, ACCESS_FINE_LOCATION))
        assertTrue(missing(Operation.WIFI_RTT, 32, ACCESS_FINE_LOCATION).isEmpty())
        assertTrue(missing(Operation.WIFI_RTT, 34, ACCESS_FINE_LOCATION, NEARBY_WIFI_DEVICES).isEmpty())
    }

    @Test fun cellAndLocation() {
        assertEquals(listOf(ACCESS_FINE_LOCATION), missing(Operation.CELL_INFO, 29, ACCESS_COARSE_LOCATION))
        assertTrue(missing(Operation.LOCATION, 34, ACCESS_COARSE_LOCATION).isEmpty())
        assertEquals(listOf(ACCESS_FINE_LOCATION), missing(Operation.GNSS_STATUS, 34, ACCESS_COARSE_LOCATION))
    }
}
