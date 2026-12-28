package com.rfwatch.core.id

import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.BatteryHint
import com.rfwatch.core.cs.TrackerParser
import com.rfwatch.core.cs.TrackerState
import com.rfwatch.core.cs.TrackerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** One regression test per bug found by [ParserFuzzTest] or by checking the decoders against their specs. */
class ParserRegressionTest {

    private fun adv(hex: String) = AdvParser.fromRawAdvBytes(AdvParser.hex(hex), "AA:BB:CC:DD:EE:FF", -60, 0)

    // ---- crashes / robustness ----------------------------------------------------------------------------------

    @Test fun ipv4NegativeOffsetIsNullNotAioobe() {
        assertNull(BleFingerprinter.ipv4(ByteArray(27), -1))
        assertNull(BleFingerprinter.ipv4(ByteArray(3), 0))
        assertEquals("192.168.0.1", BleFingerprinter.ipv4(byteArrayOf(0, 0, 192.toByte(), 168.toByte(), 0, 1), 2))
    }

    @Test fun remoteIdParseMessageNegativeOffsetIsNull() {
        assertNull(RemoteIdParser.parseMessage(byteArrayOf(0x12), -1))
        assertNull(RemoteIdParser.parseMessage(ByteArray(30), -5))
    }

    @Test fun hexRejectsNonHexInsteadOfReturningGarbage() {
        try {
            AdvParser.hex("0G")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertNull(AdvParser.hexOrNull("zz"))
        assertNull(AdvParser.hexOrNull("abc"))
        assertEquals(2, AdvParser.hexOrNull("0a ff")!!.size)
    }

    // ---- attacker-controlled text ------------------------------------------------------------------------------

    @Test fun localNameDropsControlAndBidiCharacters() {
        // "Air\nTag" + RLO + "x" + ESC
        val name = "Air\nTag\u202Ex\u001B".toByteArray()
        val a = AdvParser.fromRawAdvBytes(byteArrayOf((name.size + 1).toByte(), 0x09) + name, "AA", -1, 0)
        assertEquals("AirTagx", a.localName)
    }

    @Test fun localNameStopsAtNulAndSurvivesMalformedUtf8() {
        val a = adv("0B09" + "426F62" + "00" + "4A554E4B" + "C328")   // "Bob\0JUNK" + truncated 2-byte sequence
        assertEquals("Bob", a.localName)
        val b = adv("0409C328FF")                                      // malformed UTF-8 only
        assertEquals("\uFFFD(\uFFFD", b.localName)
        assertNull(adv("030900 00".replace(" ", "")).localName)       // all-NUL name is no name
        // The Advert Inspector line uses the same cleaning.
        assertEquals("Name \"AB\"", AdvDecoder.describe(AdvParser.hex("0509410A4200")).single().text)
    }

    @Test fun wpsTextWithDelIsRejected() {
        // Fuzz find: WPS manufacturer "ACM\u007F_" — DEL (0x7F) is a control character the old `code >= 0x20` check let through.
        val info = WifiIes.parse(listOf(221 to AdvParser.hex("0050F2041021000541434D7F5F")))
        assertNull(info.wps?.manufacturer)
        val ok = WifiIes.parse(listOf(221 to AdvParser.hex("0050F20410210004 41434D45".replace(" ", ""))))
        assertEquals("ACME", ok.wps?.manufacturer)
    }

    // ---- BleAdvertMerger ---------------------------------------------------------------------------------------

    @Test fun mergerDropsTruncatedStructInsteadOfLettingItSwallowLaterOnes() {
        val m = BleAdvertMerger()
        m.merge("AA:BB:CC:DD:EE:01", AdvParser.hex("05FF4C00"), -60, 0)          // length 5, only 3 bytes follow
        val merged = m.merge("AA:BB:CC:DD:EE:01", AdvParser.hex("0201060303EDFE"), -60, 10)
        assertEquals(0x06, merged.adv.flags)
        assertTrue(0xFEED in merged.adv.serviceUuids16)
        assertEquals("0201060303EDFE", com.rfwatch.core.math.Hex.upper(merged.rawBytes))
    }

    @Test fun mergerBoundsWhatOneAddressAccumulates() {
        val m = BleAdvertMerger()
        var last: BleAdvertMerger.MergedAdvert? = null
        for (n in 0 until 2_000) {
            // Each packet: a different complete 16-bit service list → a distinct merge key every time.
            last = m.merge("AA:BB:CC:DD:EE:02", byteArrayOf(0x05, 0x03, n.toByte(), (n ushr 8).toByte(), 0x0F, 0x18), -60, n.toLong())
        }
        assertTrue(last!!.rawBytes.size <= BleAdvertMerger.MAX_MERGED_BYTES)
        assertTrue(last.adv.serviceUuids16.size <= 2 * BleAdvertMerger.MAX_STRUCTS)
        // The newest packet always survives eviction.
        assertTrue(1999 in last.adv.serviceUuids16)
    }

    // ---- Apple Find My (TrackerParser) -------------------------------------------------------------------------

    @Test fun appleFindMyFoundWhenNotTheFirstContinuityMessage() {
        // Nearby Info (0x10, len 2) first, then Find My 0x12 len 0x19 (separated), status 0x80 (battery low).
        val body = "1002" + "0B1C" + "1219" + "80" + "00".repeat(24)
        val raw = "%02X".format(body.length / 2 + 3) + "FF4C00" + body
        val m = TrackerParser.parse(adv(raw))
        assertNotNull(m)
        assertEquals(TrackerType.APPLE_FIND_MY, m!!.type)
        assertEquals(TrackerState.SEPARATED, m.state)
        assertEquals(BatteryHint.LOW, m.battery)
    }

    @Test fun appleFindMyWithoutStatusByteHasUnknownBattery() {
        val m = TrackerParser.parse(adv("05FF4C001202"))
        assertEquals(TrackerType.APPLE_FIND_MY, m!!.type)
        assertEquals(TrackerState.NEARBY, m.state)
        assertEquals(BatteryHint.UNKNOWN, m.battery)
    }

    // ---- ASTM F3411 Remote ID field scaling ------------------------------------------------------------------

    private fun location(flags: Int, speed: Int, vs: Int, ts: Int = 0xFFFF) = ByteArray(25).also { m ->
        m[0] = 0x12
        m[1] = flags.toByte()
        m[2] = 10
        m[3] = speed.toByte()
        m[4] = vs.toByte()
        m[21] = ts.toByte(); m[22] = (ts ushr 8).toByte()
    }

    private fun rid(msg: ByteArray) = RemoteIdParser.parseBleServiceData(byteArrayOf(0x0D, 0x00) + msg)!!

    @Test fun remoteIdVerticalSpeedUnknownIs126Not63() {
        assertEquals(31.5, rid(location(0x20, 20, 63)).verticalSpeedMps!!, 1e-9)   // raw 63 is a real +31.5 m/s climb
        assertNull(rid(location(0x20, 20, 126)).verticalSpeedMps)                   // 63 m/s = "unknown"
        assertEquals(-62.0, rid(location(0x20, 20, -124)).verticalSpeedMps!!, 1e-9)
    }

    @Test fun remoteIdHorizontalSpeedMultiplier() {
        assertEquals(63.75, rid(location(0x20, 255, 0)).speedMps!!, 1e-9)           // mult 0: raw 255 is 63.75 m/s
        assertEquals(64.5, rid(location(0x21, 1, 0)).speedMps!!, 1e-9)              // mult 1: 1 × 0.75 + 63.75
        assertNull(rid(location(0x21, 254, 0)).speedMps)                            // mult 1 + 254 = unknown (255 m/s)
    }

    @Test fun remoteIdTimestampZeroIsTopOfHour() {
        assertEquals(0.0, rid(location(0x20, 0, 0, ts = 0)).timestampS!!, 1e-9)
        assertEquals(3600.0, rid(location(0x20, 0, 0, ts = 36_000)).timestampS!!, 1e-9)
        assertNull(rid(location(0x20, 0, 0, ts = 0xFFFF)).timestampS)
        assertNull(rid(location(0x20, 0, 0, ts = 36_001)).timestampS)
    }

    @Test fun remoteIdUtmUuidIsHexNotFilteredAscii() {
        val m = ByteArray(25).also { b ->
            b[0] = 0x02
            b[1] = ((3 shl 4) or 2).toByte()                 // ID type 3 = UTM-assigned UUID
            for (i in 0 until 16) b[2 + i] = (0xA0 + i).toByte()
        }
        assertEquals("A0A1A2A3A4A5A6A7A8A9AAABACADAEAF", rid(m).serial)
    }

    @Test fun frenchDroneIdHeightIsAboveTakeoffAndZeroLengthTlvIsSkipped() {
        val body = RemoteIdParser.FRENCH_OUI + byteArrayOf(0x01) +
            byteArrayOf(0x01, 0x00) +                                   // zero-length TLV must not end parsing
            byteArrayOf(0x07, 0x02, 0x00, 0x2A) +                      // height 42 m
            byteArrayOf(0x0A, 0x01, 0x07)                              // speed 7 m/s
        val info = RemoteIdParser.parseFrenchWifiElement(body)!!
        assertEquals(42.0, info.heightAglM!!, 1e-9)
        assertEquals("Above Takeoff", info.heightRef)
        assertEquals(7.0, info.speedMps!!, 1e-9)
    }
}
