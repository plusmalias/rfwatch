package com.rfwatch.app.scan

/**
 * Decides whether to offer "Play sound" for a BLE device (pure, JVM-testable).
 *
 * Ringing WRITES a GATT characteristic on a device the user does not own, so it is only offered
 * for location-tracker protocols that define a *non-owner* sound command for exactly this
 * anti-stalking purpose (IETF DULT / Google FMDN / Apple Find My network accessories, as used by
 * AirGuard / Android's built-in unknown-tracker alerts). The advertisement is parsed into AD
 * structures instead of substring-matching hex, so a random payload that happens to contain
 * "FD44" at an odd nibble offset no longer qualifies.
 */
object TrackerRingPolicy {
    private const val AD_UUID16_INCOMPLETE = 0x02
    private const val AD_UUID16_COMPLETE = 0x03
    private const val AD_SERVICE_DATA_16 = 0x16
    private const val AD_MANUFACTURER = 0xFF

    const val UUID_DULT = 0xFCB2
    const val UUID_FINDMY_ACCESSORY = 0xFD44
    const val UUID_GOOGLE_FMDN = 0xFEAA
    private const val APPLE_CID = 0x004C
    private const val APPLE_OFFLINE_FINDING = 0x12
    private val FMDN_FRAME_TYPES = setOf(0x40, 0x41)

    private val LABEL_HINTS = listOf("airtag", "find my", "chipolo", "pebblebee", "moto tag")

    fun supportsRing(isTracker: Boolean, label: String, rawAdvHex: String?): Boolean {
        if (isTracker) return true
        if (rawAdvHex != null && advertisesRingableTracker(hexToBytes(rawAdvHex))) return true
        val l = label.lowercase()
        return LABEL_HINTS.any { it in l }
    }

    /** True when the advertisement carries a DULT / Find My / Google FMDN tracker signature. */
    fun advertisesRingableTracker(adv: ByteArray?): Boolean {
        if (adv == null) return false
        var i = 0
        while (i < adv.size) {
            val len = adv[i].toInt() and 0xFF
            if (len == 0) break
            // Structure spans bytes i..i+len (length byte + len bytes of type+data).
            if (i + len >= adv.size) break // truncated structure
            val type = adv[i + 1].toInt() and 0xFF
            val dataStart = i + 2
            val dataEnd = i + 1 + len // exclusive
            when (type) {
                AD_UUID16_INCOMPLETE, AD_UUID16_COMPLETE -> {
                    var j = dataStart
                    while (j + 1 < dataEnd) {
                        val u = u16le(adv, j)
                        if (u == UUID_DULT || u == UUID_FINDMY_ACCESSORY) return true
                        j += 2
                    }
                }
                AD_SERVICE_DATA_16 -> if (dataEnd - dataStart >= 2) {
                    val u = u16le(adv, dataStart)
                    if (u == UUID_DULT || u == UUID_FINDMY_ACCESSORY) return true
                    if (u == UUID_GOOGLE_FMDN && dataEnd - dataStart >= 3 &&
                        (adv[dataStart + 2].toInt() and 0xFF) in FMDN_FRAME_TYPES
                    ) return true
                }
                AD_MANUFACTURER -> if (dataEnd - dataStart >= 3) {
                    if (u16le(adv, dataStart) == APPLE_CID && (adv[dataStart + 2].toInt() and 0xFF) == APPLE_OFFLINE_FINDING) return true
                }
            }
            i += len + 1
        }
        return false
    }

    private fun u16le(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    /** Lenient hex decoder (ignores separators); returns null on odd length / bad digits. */
    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.filter { !it.isWhitespace() && it != ':' && it != '-' }
        if (clean.length % 2 != 0) return null
        val out = ByteArray(clean.length / 2)
        for (k in out.indices) {
            val hi = Character.digit(clean[2 * k], 16)
            val lo = Character.digit(clean[2 * k + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[k] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
