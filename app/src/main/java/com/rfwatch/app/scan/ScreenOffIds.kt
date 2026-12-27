package com.rfwatch.app.scan

/**
 * Identifiers the BLE scanner asks for while the screen is off, when Android delivers nothing to an
 * unfiltered scan. Anything the tracker parser, an alerting rule or an ALERT row of the fingerprint
 * database recognises by company ID or service UUID must be listed, or it is never heard with the phone
 * in a pocket (ScreenOffIdsTest checks this). Matches by name or address prefix cannot be asked for.
 * Android matches a listed service UUID and service data separately, so every UUID is asked for both ways.
 */
internal object ScreenOffIds {
    /** Item trackers: first in the list, and all that is left when a controller refuses more. */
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
        0x04EB, 0x05A1, 0x075D, 0x07B3, 0x0B20, 0x0C19, 0x0E18, // camera
        0x0D53, 0x0FB2, 0x10F9, // camera glasses
        0x09F3, // drone
        0x0019, 0x0ACF, 0x0BBE, // military
        0x025F, // police
        0x0308, 0x04CA, 0x0AF0, 0x0B17, // public safety
    )

    val coreServices = listOf(
        0xFFFA, // drone Remote ID
        0xFE22, // ZOLL defibrillator
    )

    val extraServices = listOf(
        0xFC81, 0xFE6B, 0xFE6C, // Axon / TASER
        0xFD8E, 0xFE04, // Motorola Solutions
        0xFE23, // ZOLL secondary
        0xFC6E, // Stryker EMS
        0xFCDA, // Dräger SCBA
        0xFC2C, 0xFD3A, 0xFD3B, 0xFD7B, // security-camera brands
        0xFC86, 0xFC87, 0xFCE4, 0xFCE5, 0xFE9B, // vehicle GPS trackers
        0xFCE7, 0xFDA9, // camera
        0xFCF9, 0xFCFA, // public safety
        0x3100, 0x3200, 0x3300, 0x3400, 0x3500, // gunshot sensor (needs two of these together)
    )

    val extraServices128 = listOf(
        "00002760-08c2-11e1-9073-0e8ac72e0000", // Even Realities G2 smart glasses
        "00002760-08c2-11e1-9073-0e8ac72e0001", // Even Realities G1 smart glasses
        "03d5d5c4-a86c-11ee-9d89-8f2089a49e7e", // Bee Pioneer AI recording pendant
        "19b10000-e8f2-537e-4f6c-d104768a1214", // Omi AI recording pendant
        "1a3fd0e7-b1f3-ac9e-2e49-b647b2c4f8da", // Friend AI recording pendant
        "23ba7924-0000-1000-7450-346eac492e92", // Omi / OpenGlass AI wearable
        "632de001-604c-446b-a80f-7963e950f3fb", // Limitless AI recording pendant
        "7905fff0-b5ce-4e99-a40f-4b1e122d00d0", // HeyCyan smart AI glasses
        "7a230001-5475-a6a4-654c-8431f6ad49c4", // Brilliant Labs Frame / Halo camera glasses
    )

    /** All that the last fallback asks for: item trackers, which announce themselves by company ID or UUID. */
    val trackerCompanies = listOf(0x004C, 0x0075)
}
