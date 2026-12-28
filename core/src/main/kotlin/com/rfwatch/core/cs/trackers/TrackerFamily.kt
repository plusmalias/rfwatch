package com.rfwatch.core.cs.trackers

/**
 * Crowd-sourced finding network a tracker reports into.
 *
 * [dultNetworkId] is the 1-byte Network ID from the DULT "Finding Network Registry"
 * (draft-ledvina-apple-google-unwanted-trackers-03, Table 31: 0x01 Apple Inc., 0x02 Google LLC,
 * 0x03 Samsung Electronics, 0x04 Amazon; 0x00 and 0xFF reserved). Networks that have no
 * registered DULT ID (Tile, Chipolo's own app, Pebblebee's own app) carry null.
 */
enum class FindingNetwork(val label: String, val dultNetworkId: Int?) {
    APPLE_FIND_MY("Apple Find My", 0x01),
    GOOGLE_FIND_HUB("Google Find Hub", 0x02),
    SAMSUNG_FIND("Samsung SmartThings Find", 0x03),
    AMAZON("Amazon", 0x04),
    TILE("Tile", null),
    CHIPOLO("Chipolo", null),
    PEBBLEBEE("Pebblebee", null),
    UNKNOWN("Unknown network", null);

    companion object {
        /** Maps a DULT Network ID byte to a network; unregistered/reserved values → [UNKNOWN]. */
        fun fromDultId(id: Int): FindingNetwork =
            entries.firstOrNull { it.dultNetworkId != null && it.dultNetworkId == id } ?: UNKNOWN
    }
}

/**
 * Finer-grained tracker family than [com.rfwatch.core.cs.TrackerType]. TrackerType is kept stable
 * because the :app layer switches on it exhaustively; new families are exposed here instead.
 *
 * [purposeBuilt] is false for devices whose main job is not location tracking (phones, earbuds):
 * they still matter (AirGuard alerts on separated AirPods) but should not be presented as a
 * "tracker tag".
 */
enum class TrackerFamily(
    val label: String,
    val brand: String?,
    val network: FindingNetwork,
    val purposeBuilt: Boolean,
) {
    /** Apple status byte device type 1 (AirGuard `AirTag.statusByteDeviceType = 1`). */
    AIRTAG("AirTag", "Apple", FindingNetwork.APPLE_FIND_MY, true),

    /**
     * Apple status byte device type 2 (AirGuard `AppleFindMy.statusByteDeviceType = 2`): third-party
     * "Works with Apple Find My" accessories, e.g. eufy SmartTrack Link (eufy.com/products/t87b0011:
     * "pairs with the Apple Find My app", "not compatible with ... Google's Find My Device network").
     */
    APPLE_FIND_MY_ACCESSORY("Find My accessory", null, FindingNetwork.APPLE_FIND_MY, true),

    /** Apple status byte device type 3 (AirGuard `AirPods.statusByteDeviceType = 3`). */
    AIRPODS("AirPods", "Apple", FindingNetwork.APPLE_FIND_MY, false),

    /** Apple status byte device type 0 (AirGuard `AppleDevice`): iPhone / iPad / Mac / Watch. */
    APPLE_DEVICE("Apple device", "Apple", FindingNetwork.APPLE_FIND_MY, false),

    /** Service data 0xFD5A (SIG → Samsung Electronics); AirGuard `SamsungTracker`. */
    SAMSUNG_SMARTTAG("Galaxy SmartTag", "Samsung", FindingNetwork.SAMSUNG_FIND, true),

    /**
     * Service UUID 0xFD69 (SIG → Samsung Electronics); AirGuard `SamsungFindMyMobile`: Galaxy
     * phones, watches and buds in SmartThings Find offline-finding mode.
     */
    SAMSUNG_FIND_MY_MOBILE("Samsung Galaxy device (offline finding)", "Samsung", FindingNetwork.SAMSUNG_FIND, false),

    TILE("Tile", "Tile", FindingNetwork.TILE, true),
    CHIPOLO("Chipolo", "Chipolo", FindingNetwork.CHIPOLO, true),

    /** Service UUID 0xFA25 (AirGuard `PebbleBee.offlineFindingServiceUUID`; not in the SIG member list). */
    PEBBLEBEE("Pebblebee", "Pebblebee", FindingNetwork.PEBBLEBEE, true),

    /**
     * FMDN frame from a tag (AD flags say LE-only — AirGuard `GoogleFindMyNetwork.getSubType`, flags
     * 0x06 → TAG). Find Hub tags do not advertise their maker; android.com/learn-find-hub/compatible-devices
     * lists e.g. Google Pixel Tag, Motorola Moto Tag / Moto Tag 2, Pebblebee Clip 5 / Card 5 / Halo,
     * Chipolo LOOP / CARD / POP, UGREEN FineTrack, Rolling Square AirCard Pro Dual.
     */
    GOOGLE_FIND_HUB_TAG("Find Hub tag", null, FindingNetwork.GOOGLE_FIND_HUB, true),

    /** FMDN frame with BR/EDR-capable AD flags (AirGuard flags 0x02 → SMARTPHONE). */
    GOOGLE_FIND_HUB_PHONE("Android device (Find Hub)", null, FindingNetwork.GOOGLE_FIND_HUB, false),

    /** DULT 0xFCB2 location-enabled advertisement; the maker is only known via its network. */
    DULT_ACCESSORY("DULT tracker", null, FindingNetwork.UNKNOWN, true),
}
