package com.rfwatch.app.scan

/**
 * Identifiers the BLE scanner asks for while the screen is off, when Android delivers nothing to an
 * unfiltered scan. Anything the tracker parser or an alerting rule recognises by company ID or 16-bit
 * UUID must be listed, or it is never heard with the phone in a pocket (ScreenOffIdsTest checks this).
 * Android matches a listed service UUID and service data separately, so UUIDs that may be sent either
 * way are asked for both ways.
 */
internal object ScreenOffIds {
    /** Item trackers: first in the list, and always asked for as service UUID and service data. */
    val trackerUuids = listOf(
        0xFD5A, 0xFD59, // Samsung SmartTag
        0xFD44, // Apple Find My accessory
        0xFEAA, // Google Find My / Eddystone
        0xFCB2, // DULT unwanted tracking
        0xFEED, 0xFEEC, 0xFD84, // Tile
        0xFE33, 0xFE65, // Chipolo
    )

    val coreCompanies = listOf(
        0x004C, // Apple Find My / Continuity
        0x0075, // Samsung SmartTag / Galaxy
        0x034D, // Axon / TASER
        0x04EC, // Motorola Solutions
        0x088F, // Tait Communications
        0x01A4, // MSA Safety SCBA
        0x04BC, // Dräger SCBA
        0x0A5F, // Stryker EMS
        0x104F, // Safety Lighting Research
        0x08AA, // DJI
    )

    val extraCompanies = listOf(
        0xFC81, // Axon
        0x0388, // traffic enforcement cameras
        0x01CA, // Laerdal Medical
        0x0B47, // Gentex / Ops-Core
        0x0D46, // Thales
        0x0CCC, // Kord Defence
        0x0E29, // Flipper Zero
        0x0E25, // Hikvision
        0x0D5B, 0x0870, 0x03D5, // security-camera brands
        0x0275, 0x089A, 0x0B6B, 0x0E5F, 0x0E61, 0x0FC3, 0x0FC1, // vehicle GPS trackers
    )

    /** Remote ID is only ever service data. */
    const val REMOTE_ID = 0xFFFA

    val coreServices = listOf(0xFE22) // ZOLL defibrillator

    val extraServices = listOf(
        0xFC81, 0xFE6B, 0xFE6C, // Axon / TASER
        0xFD8E, 0xFE04, // Motorola Solutions
        0xFE23, // ZOLL secondary
        0xFC6E, // Stryker EMS
        0xFCDA, // Dräger SCBA
        0xFC2C, 0xFD3A, 0xFD3B, 0xFD7B, // security-camera brands
        0xFC86, 0xFC87, 0xFCE4, 0xFCE5, 0xFE9B, // vehicle GPS trackers
    )
}
