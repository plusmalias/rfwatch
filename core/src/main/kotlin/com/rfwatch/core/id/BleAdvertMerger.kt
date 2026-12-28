package com.rfwatch.core.id

import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.BleAdvertisement
import com.rfwatch.core.math.Hex

import java.io.ByteArrayOutputStream

/**
 * Merges split BLE advertising packets (e.g. HackRF [ADV_IND] + [SCAN_RSP]) seen for the same
 * address within [windowMs] into one combined AD payload + [BleAdvertisement].
 *
 * Phone BLE controllers combine ADV_IND and SCAN_RSP before delivering a ScanResult, whereas
 * passive SDR reception (HackRF [BleRx]) delivers each over-the-air PDU separately. Without
 * merging, a SCAN_RSP carrying only a Local Name or 128-bit UUID loses the Company ID / 16-bit
 * Service UUID from ADV_IND (and vice versa), breaking fingerprinting and the Advert Inspector.
 */
class BleAdvertMerger(
    private val windowMs: Long = 30_000L,
    private val maxEntries: Int = 1024,
) {
    data class MergedAdvert(val adv: BleAdvertisement, val rawBytes: ByteArray)

    private class Entry(
        var lastSeenMs: Long,
        /** Keyed by AD structure key so distinct CIDs / services / names combine cleanly without duplicates. */
        val structs: LinkedHashMap<String, ByteArray> = LinkedHashMap(),
    )

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun merge(address: String, rawBytes: ByteArray, rssi: Int, nowMs: Long): MergedAdvert {
        val key = address.uppercase()
        // Remove + re-insert keeps the map's insertion order equal to recency, so eviction below drops the idlest.
        var entry = entries.remove(key)
        if (entry == null || nowMs - entry.lastSeenMs > windowMs) {
            entry = Entry(nowMs)
        } else {
            entry.lastSeenMs = nowMs
        }
        entries[key] = entry

        // Parse AD structures from this packet and merge by semantic key.
        var i = 0
        while (i < rawBytes.size) {
            val len = rawBytes[i].toInt() and 0xFF
            if (len == 0 || i + 1 >= rawBytes.size) break
            val end = i + 1 + len
            // A truncated structure (length byte overruns the packet) must not be stored: re-emitted with its
            // original length byte it would swallow every structure merged after it. Core Spec Vol 3 Part C §11.
            if (end > rawBytes.size) break
            val type = rawBytes[i + 1].toInt() and 0xFF
            val struct = rawBytes.copyOfRange(i, end)
            val structKey = adKey(type, struct)
            // Keep complete local name (0x09) over short name (0x08).
            if (type == 0x08 && "09" in entry.structs) {
                // Don't overwrite a complete local name with a shorter name.
            } else {
                if (type == 0x09) entry.structs.remove("08")
                entry.structs.remove(structKey) // re-insert so the newest copy is last (LRU order)
                entry.structs[structKey] = struct
            }
            i += len + 1
        }

        // Bound what one address can accumulate: an advertiser rotating service lists / payloads every packet
        // (each a distinct key) would otherwise grow the merged payload, and every parse of it, without limit.
        var total = entry.structs.values.sumOf { it.size }
        val oldest = entry.structs.entries.iterator()
        while ((entry.structs.size > MAX_STRUCTS || total > MAX_MERGED_BYTES) && oldest.hasNext()) {
            total -= oldest.next().value.size
            oldest.remove()
        }

        if (entries.size > maxEntries) {
            val cutoff = nowMs - windowMs
            val it = entries.entries.iterator()
            while (it.hasNext() && entries.size > maxEntries) {
                val e = it.next()
                if (e.key != key && (e.value.lastSeenMs < cutoff || entries.size > maxEntries)) it.remove()
            }
        }

        val combined = if (entry.structs.isEmpty()) rawBytes.copyOf(minOf(rawBytes.size, MAX_MERGED_BYTES)) else {
            val baos = ByteArrayOutputStream(64)
            for (s in entry.structs.values) baos.write(s)
            baos.toByteArray()
        }
        return MergedAdvert(AdvParser.fromRawAdvBytes(combined, address, rssi, nowMs), combined)
    }

    @Synchronized
    fun clear() = entries.clear()

    companion object {
        /** Max AD structures kept per address (a real ADV_IND + SCAN_RSP pair carries well under 16). */
        const val MAX_STRUCTS = 32
        /** Max merged payload: one extended advertising report (Core Spec Vol 4 Part E §7.7.65.13) is ≤ 1650 bytes. */
        const val MAX_MERGED_BYTES = 1650
    }

    private fun adKey(type: Int, struct: ByteArray): String = when (type) {
        0xFF -> if (struct.size >= 4) {
            val cid = (struct[2].toInt() and 0xFF) or ((struct[3].toInt() and 0xFF) shl 8)
            "FF:%04X".format(cid)
        } else "FF"
        0x16 -> if (struct.size >= 4) {
            val u16 = (struct[2].toInt() and 0xFF) or ((struct[3].toInt() and 0xFF) shl 8)
            "16:%04X".format(u16)
        } else "16"
        0x21 -> if (struct.size >= 18) {
            "21:${AdvParser.uuid128Le(struct, 2)}"
        } else "21"
        0x02, 0x03, 0x14 -> "S16:%02X:%s".format(type, Hex.upper(struct))
        0x06, 0x07, 0x15 -> "S128:%02X:%s".format(type, Hex.upper(struct))
        else -> "%02X".format(type)
    }
}
