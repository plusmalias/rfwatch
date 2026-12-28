package com.rfwatch.core.cs.trackers

import com.rfwatch.core.cs.BleAdvertisement

/**
 * Decoded DULT (Detecting Unwanted Location Trackers) location-enabled advertisement.
 *
 * Format (draft-ietf-dult-accessory-protocol-01 §"Location-enabled advertisement payload format",
 * identical in draft-ledvina-apple-google-unwanted-trackers-03 Table 1):
 *
 *   bytes 9-12  Service Data TLV; length, type 0x16, UUID 0xFCB2   REQUIRED
 *   byte  13    Network ID                                         REQUIRED
 *   byte  14    Near-owner bit (LSB) + 7 reserved bits             REQUIRED
 *   bytes 15-36 Proprietary company payload                        OPTIONAL
 *
 * So the service data *value* (UUID stripped) is `[networkId, nearOwnerByte, proprietary…]`.
 * Near-owner bit: 1 = near-owner mode, 0 = separated mode ("MUST be the least significant bit").
 * 0xFCB2 is registered to Apple Inc. in the Bluetooth SIG member-UUID list
 * (bitbucket.org/bluetooth-SIG/public assigned_numbers/uuids/member_uuids.yaml) and is the one UUID
 * every DULT-conformant network uses, whoever made the tag.
 */
data class DultAdvertisement(
    val networkId: Int,
    val network: FindingNetwork,
    /** null when the advert is too short to carry the near-owner byte (malformed per the draft). */
    val nearOwner: Boolean?,
    val proprietaryLength: Int,
)

object DultParser {
    /** DULT location-enabled advertisement service-data UUID (SIG → Apple Inc.). */
    const val DULT_SERVICE_UUID = 0xFCB2

    /** Draft: the proprietary company payload occupies bytes 15-36, i.e. at most 22 bytes. */
    private const val MAX_PROPRIETARY = 22

    fun parse(adv: BleAdvertisement): DultAdvertisement? {
        val sd = adv.serviceData16[DULT_SERVICE_UUID] ?: return null
        if (sd.isEmpty()) return null
        val networkId = sd[0].toInt() and 0xFF
        // 0x00 and 0xFF are reserved in the Finding Network Registry: a payload starting with them
        // is not a conformant DULT advertisement (most likely junk / a collision), so ignore it.
        if (networkId == 0x00 || networkId == 0xFF) return null
        val nearOwner = if (sd.size >= 2) (sd[1].toInt() and 0x01) == 1 else null
        val proprietary = (sd.size - 2).coerceAtLeast(0)
        if (proprietary > MAX_PROPRIETARY) return null
        return DultAdvertisement(networkId, FindingNetwork.fromDultId(networkId), nearOwner, proprietary)
    }
}
