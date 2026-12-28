package com.rfwatch.core.cs.trackers

import com.rfwatch.core.cs.BatteryHint
import com.rfwatch.core.cs.BleAdvertisement
import com.rfwatch.core.cs.TrackerMatch
import com.rfwatch.core.cs.TrackerState
import com.rfwatch.core.cs.TrackerType

/**
 * Tracker families and sub-classification added on top of the original [com.rfwatch.core.cs.TrackerParser]
 * branches. [TrackerParser.parse][com.rfwatch.core.cs.TrackerParser.parse] calls [parsePriority] first
 * (payloads we can now decode more precisely) and [parseFallback] last (families that only have a
 * service UUID). Anything both decline falls through to the original code unchanged.
 *
 * Confidence convention: [com.rfwatch.core.cs.TrackerAlertGate] alerts at >= 0.8. Adverts that the
 * protocol itself marks as "owner is nearby" (DULT near-owner bit, Apple short Find My frame from
 * AirPods / iPhones, connected SmartTag) and general-purpose devices (phones) are kept below that so
 * they are listed but don't trigger a tracker alert on their own; the follower scorer still sees them.
 */
object ExtendedTrackers {

    private const val APPLE_COMPANY_ID = 0x004C
    private const val APPLE_TYPE_FIND_MY = 0x12
    private const val APPLE_FIND_MY_LEN_SEPARATED = 0x19

    /** Samsung SmartTag service data UUID (SIG → Samsung Electronics). */
    private const val SAMSUNG_SMARTTAG_UUID = 0xFD5A

    /** Samsung Find My Mobile offline finding (SIG → Samsung Electronics; AirGuard `SamsungFindMyMobile`). */
    const val SAMSUNG_FIND_MY_MOBILE_UUID = 0xFD69

    /**
     * Pebblebee (own-app line, e.g. Clip/Card/Found before the Find Hub / Find My editions).
     * Source: AirGuard `PebbleBee.offlineFindingServiceUUID = 0000FA25-…`. 0xFA25 is not in the SIG
     * member-UUID list, so it is not proof on its own; confidence is reduced accordingly.
     */
    const val PEBBLEBEE_UUID = 0xFA25

    private const val FMDN_UUID = 0xFEAA

    /** AD flags bit 2 = "BR/EDR Not Supported" (Core Spec Supplement Part A §1.3). */
    private const val FLAG_BR_EDR_NOT_SUPPORTED = 0x04

    fun parsePriority(adv: BleAdvertisement): TrackerMatch? =
        appleFindMy(adv) ?: dult(adv) ?: samsungSmartTagState(adv) ?: googleFindHub(adv)

    fun parseFallback(adv: BleAdvertisement): TrackerMatch? =
        pebblebee(adv) ?: samsungFindMyMobile(adv)

    // ---- Apple Find My: sub-type from the status byte --------------------------------------

    /**
     * Walks the Apple Continuity TLVs (type, length, value…) for the Find My (0x12) message so it is
     * found even when it is not the first TLV. The first value byte is the status byte: bits 4-5 are
     * the device type (AirGuard `DeviceManager.calculateDeviceType`: `(status and 0x30) shr 4`;
     * 0 Apple device, 1 AirTag, 2 Find My accessory, 3 AirPods), bits 6-7 battery.
     * Separated (lost) frames are 0x19 = 25 bytes long (Heinrich et al.; Adam Catley AirTag notes).
     */
    internal fun appleFindMy(adv: BleAdvertisement): TrackerMatch? {
        val d = adv.manufacturerData[APPLE_COMPANY_ID] ?: return null
        var i = 0
        while (i + 1 < d.size) {
            val type = d[i].toInt() and 0xFF
            val len = d[i + 1].toInt() and 0xFF
            val off = i + 2
            if (type == APPLE_TYPE_FIND_MY) {
                if (off >= d.size) return null // no status byte: let the original branch decide
                val status = d[off].toInt() and 0xFF
                val separated = len == APPLE_FIND_MY_LEN_SEPARATED
                val family = when ((status and 0x30) shr 4) {
                    1 -> TrackerFamily.AIRTAG
                    2 -> TrackerFamily.APPLE_FIND_MY_ACCESSORY
                    3 -> TrackerFamily.AIRPODS
                    else -> TrackerFamily.APPLE_DEVICE
                }
                val confidence = when {
                    separated -> 0.95
                    family.purposeBuilt -> 0.8
                    else -> 0.5 // AirPods / iPhone next to its owner: not an unwanted-tracker signal
                }
                return TrackerMatch(
                    type = if (family == TrackerFamily.APPLE_FIND_MY_ACCESSORY) TrackerType.APPLE_FIND_MY_ACCESSORY
                    else TrackerType.APPLE_FIND_MY,
                    state = if (separated) TrackerState.SEPARATED else TrackerState.NEARBY,
                    battery = appleBattery(status),
                    registered = null,
                    confidence = confidence,
                    evidence = "Apple 0x004C type 0x12 len=0x${hex(len)} status=0x${hex(status)} (${family.label}" +
                        if (separated) ", separated from owner)" else ", near owner)",
                    family = family,
                    network = FindingNetwork.APPLE_FIND_MY,
                )
            }
            if (len == 0 || off + len > d.size) return null
            i = off + len
        }
        return null
    }

    private fun appleBattery(status: Int): BatteryHint = when ((status ushr 6) and 0x03) {
        0 -> BatteryHint.FULL
        1 -> BatteryHint.MEDIUM
        2 -> BatteryHint.LOW
        else -> BatteryHint.CRITICAL
    }

    // ---- DULT 0xFCB2 ------------------------------------------------------------------------

    internal fun dult(adv: BleAdvertisement): TrackerMatch? {
        val d = DultParser.parse(adv) ?: return null
        val type = when (d.network) {
            FindingNetwork.APPLE_FIND_MY -> TrackerType.APPLE_FIND_MY_ACCESSORY
            FindingNetwork.GOOGLE_FIND_HUB -> TrackerType.GOOGLE_FIND_MY
            FindingNetwork.SAMSUNG_FIND -> TrackerType.SAMSUNG_SMARTTAG
            else -> TrackerType.DULT_GENERIC
        }
        val (state, confidence) = when (d.nearOwner) {
            false -> TrackerState.SEPARATED to 0.95
            true -> TrackerState.NEARBY to 0.6 // draft: the near-owner bit exists to suppress alerts
            null -> TrackerState.UNKNOWN to 0.8
        }
        val networkName = if (d.network == FindingNetwork.UNKNOWN) "unregistered network" else d.network.label
        return TrackerMatch(
            type = type,
            state = state,
            battery = BatteryHint.UNKNOWN,
            registered = true, // DULT location-enabled adverts are only sent by owner-paired accessories
            confidence = confidence,
            evidence = "DULT 0xFCB2 network=0x${hex(d.networkId)} ($networkName) " +
                when (d.nearOwner) { true -> "near-owner"; false -> "separated"; null -> "no near-owner byte" },
            family = TrackerFamily.DULT_ACCESSORY,
            network = d.network,
        )
    }

    // ---- Samsung SmartTag state -------------------------------------------------------------

    /**
     * SmartTag 0xFD5A service data, first byte: AirGuard's scan filter requires
     * `(b0 and 0xF8) == 0x10`; the low three bits are the connection state (AirGuard
     * `SamsungTracker.getConnectionState`, bits 5-7 read as 2,1,0): 0b011 overmature offline,
     * 0b010 offline, 0b001 premature offline, anything else connected. Only decoded when the
     * header matches; other FD5A payloads keep the original "registered SmartTag" branch.
     * Ref also Yu et al., "Security and Privacy Analysis of Samsung's Crowd-Sourced Bluetooth
     * Location Tracking System", arXiv:2210.14702.
     */
    internal fun samsungSmartTagState(adv: BleAdvertisement): TrackerMatch? {
        val sd = adv.serviceData16[SAMSUNG_SMARTTAG_UUID] ?: return null
        if (sd.isEmpty()) return null
        val b0 = sd[0].toInt() and 0xFF
        if ((b0 and 0xF8) != 0x10) return null
        val (state, confidence, what) = when (b0 and 0x07) {
            0b011 -> Triple(TrackerState.SEPARATED, 0.95, "overmature offline")
            0b010 -> Triple(TrackerState.SEPARATED, 0.85, "offline")
            0b001 -> Triple(TrackerState.UNKNOWN, 0.6, "premature offline")
            else -> Triple(TrackerState.NEARBY, 0.5, "connected to owner")
        }
        return TrackerMatch(
            TrackerType.SAMSUNG_SMARTTAG, state, BatteryHint.UNKNOWN, true, confidence,
            "Samsung 0xFD5A state=0x${hex(b0)} ($what)",
            family = TrackerFamily.SAMSUNG_SMARTTAG, network = FindingNetwork.SAMSUNG_FIND,
        )
    }

    // ---- Google Find Hub (FMDN) -------------------------------------------------------------

    /**
     * FMDN service data 0xFEAA, frame 0x40 (normal) / 0x41 (unwanted-tracking-protection: not seen by
     * its owner for > 4 h — AirGuard `GoogleFindMyNetwork.getConnectionState`, bit 0 of byte 0).
     * Third-party Find Hub tags (Moto Tag, Pebblebee Clip 5, Chipolo LOOP/CARD/POP, …) all use this
     * frame and don't advertise their maker, so they are all [TrackerFamily.GOOGLE_FIND_HUB_TAG].
     * Phones also join Find Hub; AirGuard separates them by AD flags (0x02 smartphone, 0x06 tag), i.e.
     * the BR/EDR-not-supported bit. Legacy Eddystone frames (0x00/0x10/0x20/0x30) never match.
     */
    internal fun googleFindHub(adv: BleAdvertisement): TrackerMatch? {
        val sd = adv.serviceData16[FMDN_UUID] ?: return null
        if (sd.isEmpty()) return null
        val frame = sd[0].toInt() and 0xFF
        if ((frame and 0xFE) != 0x40) return null
        val utp = (frame and 0x01) == 1
        val flags = adv.flags
        val phone = flags != null && (flags and FLAG_BR_EDR_NOT_SUPPORTED) == 0
        val family = if (phone) TrackerFamily.GOOGLE_FIND_HUB_PHONE else TrackerFamily.GOOGLE_FIND_HUB_TAG
        return TrackerMatch(
            type = TrackerType.GOOGLE_FIND_MY,
            state = if (utp) TrackerState.SEPARATED else TrackerState.UNKNOWN,
            battery = BatteryHint.UNKNOWN,
            registered = null,
            confidence = if (phone) 0.6 else 0.85,
            evidence = "FMDN 0xFEAA frame=0x${hex(frame)}" +
                (if (utp) " (unwanted-tracking-protection)" else "") +
                (if (phone) " from a BR/EDR-capable device (phone/tablet)" else ""),
            family = family,
            network = FindingNetwork.GOOGLE_FIND_HUB,
        )
    }

    // ---- UUID-only families -----------------------------------------------------------------

    internal fun pebblebee(adv: BleAdvertisement): TrackerMatch? {
        if (PEBBLEBEE_UUID !in adv.serviceUuids16 && PEBBLEBEE_UUID !in adv.serviceData16) return null
        return TrackerMatch(
            TrackerType.DULT_GENERIC, TrackerState.UNKNOWN, BatteryHint.UNKNOWN, null, 0.8,
            "service UUID 0xFA25 (Pebblebee)",
            family = TrackerFamily.PEBBLEBEE, network = FindingNetwork.PEBBLEBEE,
        )
    }

    /**
     * Galaxy phones / watches / buds in SmartThings Find offline mode. AirGuard reports these as
     * overmature-offline unconditionally; we mark them separated but keep them under the alert gate
     * because they are personal devices, not tags.
     */
    internal fun samsungFindMyMobile(adv: BleAdvertisement): TrackerMatch? {
        if (SAMSUNG_FIND_MY_MOBILE_UUID !in adv.serviceData16 && SAMSUNG_FIND_MY_MOBILE_UUID !in adv.serviceUuids16) return null
        return TrackerMatch(
            TrackerType.SAMSUNG_SMARTTAG, TrackerState.SEPARATED, BatteryHint.UNKNOWN, true, 0.7,
            "service UUID 0xFD69 (Samsung Find My Mobile offline finding)",
            family = TrackerFamily.SAMSUNG_FIND_MY_MOBILE, network = FindingNetwork.SAMSUNG_FIND,
        )
    }

    private fun hex(v: Int) = v.toString(16)
}
