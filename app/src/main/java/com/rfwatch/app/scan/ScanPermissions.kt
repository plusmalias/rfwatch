package com.rfwatch.app.scan

/**
 * Pure (Android-free) table of the runtime permissions each radio/sensor operation needs on a
 * given API level. Kept free of `android.*` so it is unit-testable on the JVM; the Android side
 * ([ScanEnvironment]) supplies the `isGranted` predicate.
 *
 * Requirements are expressed as a list of *groups*: every group must be satisfied, and a group is
 * satisfied when ANY permission in it is granted (e.g. coarse OR fine location on API ≤ 28).
 *
 * Notes on the choices (AOSP / developer.android.com behaviour):
 *  - BLE scan / Classic discovery on 31+: BLUETOOTH_SCAN. RFWatch's manifest does NOT assert
 *    `neverForLocation` on BLUETOOTH_SCAN (it derives location from scans), so the stack only
 *    delivers results when ACCESS_FINE_LOCATION is also held.
 *  - BLE scan on 29–30: ACCESS_FINE_LOCATION. On ≤ 28 coarse is enough.
 *  - GATT connect on 31+: BLUETOOTH_CONNECT (legacy BLUETOOTH is install-time on ≤ 30).
 *  - Wi-Fi `startScan()` / `getScanResults()`: ACCESS_FINE_LOCATION on 29+ — this is still true on
 *    33+; NEARBY_WIFI_DEVICES does NOT replace location for these two calls.
 *  - Wi-Fi RTT `startRanging()`: fine location, plus NEARBY_WIFI_DEVICES on 33+.
 *  - Cell info (`getAllCellInfo` / `requestCellInfoUpdate`): fine location on 29+. Neither call
 *    needs READ_PHONE_STATE.
 */
object ScanPermissions {
    const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val ACCESS_COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION"
    const val NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES"

    private const val S = 31        // Android 12
    private const val Q = 29        // Android 10
    private const val TIRAMISU = 33 // Android 13

    enum class Operation { BLE_SCAN, CLASSIC_DISCOVERY, BLE_CONNECT, WIFI_SCAN, WIFI_RTT, CELL_INFO, LOCATION, GNSS_STATUS }

    /** Groups of alternatives; all groups are required. */
    fun requirements(op: Operation, sdkInt: Int): List<Set<String>> {
        val fineOnly = setOf(ACCESS_FINE_LOCATION)
        val coarseOrFine = setOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
        val scanLocation = if (sdkInt >= Q) fineOnly else coarseOrFine
        return when (op) {
            Operation.BLE_SCAN, Operation.CLASSIC_DISCOVERY ->
                if (sdkInt >= S) listOf(setOf(BLUETOOTH_SCAN), fineOnly) else listOf(scanLocation)
            Operation.BLE_CONNECT -> if (sdkInt >= S) listOf(setOf(BLUETOOTH_CONNECT)) else emptyList()
            Operation.WIFI_SCAN -> listOf(scanLocation)
            Operation.WIFI_RTT -> if (sdkInt >= TIRAMISU) listOf(fineOnly, setOf(NEARBY_WIFI_DEVICES)) else listOf(fineOnly)
            Operation.CELL_INFO -> listOf(scanLocation)
            Operation.LOCATION -> listOf(coarseOrFine)
            Operation.GNSS_STATUS -> listOf(fineOnly)
        }
    }

    /**
     * Unsatisfied groups, each reduced to the permission that should be requested (the first of
     * the group, i.e. the strongest). Empty when the operation may proceed.
     */
    fun missing(op: Operation, sdkInt: Int, isGranted: (String) -> Boolean): List<String> =
        requirements(op, sdkInt).filter { group -> group.none(isGranted) }.map { group ->
            if (ACCESS_FINE_LOCATION in group) ACCESS_FINE_LOCATION else group.first()
        }.distinct()
}
