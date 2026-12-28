package com.rfwatch.core.id

import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.BleAdvertisement
import com.rfwatch.core.cs.TrackerParser
import com.rfwatch.core.math.Hex
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * Deterministic fuzz / property test over every parser that sees attacker-controlled bytes
 * (BLE advertising data, Wi-Fi information elements, Remote ID frames, advertised names).
 * A throw from any of these kills the scanning service, so the property is simply: never throw,
 * return within bounds, return quickly. Seeds are fixed so a failure is reproducible; the failing
 * input is printed as hex.
 */
class ParserFuzzTest {

    private val rnd = Random(System.getenv("RFW_FUZZ_SEED")?.toLongOrNull() ?: 0x5EED_F00DL)

    private val fixtures: List<ByteArray> by lazy {
        val dir = listOf("src/test/resources/trackers", "core/src/test/resources/trackers").map(::File).firstOrNull { it.isDirectory }
        val fromFiles = dir?.listFiles { f -> f.name.endsWith(".hex") }.orEmpty().sortedBy { it.name }
            .map { AdvParser.hex(it.readText()) }
        fromFiles + FIXTURE_HEX.map(AdvParser::hex)
    }

    // ---- generators ---------------------------------------------------------------------------------------------

    private fun bytes(n: Int) = ByteArray(n).also(rnd::nextBytes)

    private fun pick(vararg v: Int) = v[rnd.nextInt(v.size)]

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())

    /** Payload bodies biased toward the shapes decoders key on (Apple TLV, iBeacon, Eddystone, Remote ID, …). */
    private fun body(): ByteArray = when (rnd.nextInt(8)) {
        0 -> { // Apple Continuity TLV stream with (sometimes lying) lengths
            val out = ArrayList<Byte>()
            repeat(1 + rnd.nextInt(4)) {
                out += pick(0x01, 0x02, 0x03, 0x05, 0x06, 0x07, 0x09, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x12, 0x16, rnd.nextInt(256)).toByte()
                val len = if (rnd.nextInt(4) == 0) rnd.nextInt(256) else rnd.nextInt(30)
                out += len.toByte()
                out += bytes(rnd.nextInt(minOf(len, 30) + 2)).toList()
            }
            out.toByteArray()
        }
        1 -> byteArrayOf(pick(0x02, 0xBE, 0x01, 0x03, 0x05, 0x10).toByte(), pick(0x15, 0xAC, 0x12, 0x00).toByte()) + bytes(rnd.nextInt(30))
        2 -> byteArrayOf(pick(0x00, 0x10, 0x20, 0x30, 0x40, 0x41).toByte()) + bytes(rnd.nextInt(30))
        3 -> remoteIdBle()
        else -> bytes(rnd.nextInt(if (rnd.nextInt(10) == 0) 260 else 32))
    }

    private fun remoteIdBle(): ByteArray {
        val msg = if (rnd.nextBoolean()) {
            byteArrayOf(((rnd.nextInt(6) shl 4) or 2).toByte()) + bytes(24)
        } else {
            val n = rnd.nextInt(12)
            byteArrayOf(0xF2.toByte(), pick(25, 25, 25, rnd.nextInt(256)).toByte(), n.toByte()) +
                ByteArray(0).let { acc -> var a = acc; repeat(rnd.nextInt(n + 1)) { a += byteArrayOf(((rnd.nextInt(7) shl 4) or 2).toByte()) + bytes(24) }; a }
        }
        val full = byteArrayOf(0x0D, rnd.nextInt(256).toByte()) + msg
        return if (rnd.nextInt(4) == 0) full.copyOf(rnd.nextInt(full.size + 1)) else full
    }

    private fun adStruct(): ByteArray {
        val type = pick(0x01, 0x02, 0x03, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x14, 0x15, 0x16, 0x19, 0x21, 0xFF, 0xFF, 0xFF, 0x16, rnd.nextInt(256))
        val data: ByteArray = when (type) {
            0xFF -> le16(pick(*COMPANIES, rnd.nextInt(0x10000))) + body()
            0x16 -> le16(pick(*SERVICES, rnd.nextInt(0x10000))) + (if (rnd.nextInt(3) == 0) remoteIdBle() else body())
            0x08, 0x09 -> name().toByteArray()
            else -> bytes(rnd.nextInt(40))
        }
        val len = when (rnd.nextInt(20)) {
            0 -> 0
            1 -> rnd.nextInt(256)   // lies about its length
            2 -> data.size + 2      // overruns by one
            else -> data.size + 1
        }
        return byteArrayOf(len.toByte(), type.toByte()) + data
    }

    private fun advBytes(): ByteArray = when (rnd.nextInt(5)) {
        0 -> bytes(rnd.nextInt(64))
        1 -> mutate(fixtures[rnd.nextInt(fixtures.size)])
        else -> { var a = ByteArray(0); repeat(1 + rnd.nextInt(5)) { a += adStruct() }; a }
    }

    private fun mutate(src: ByteArray): ByteArray {
        var b = src.copyOf()
        repeat(1 + rnd.nextInt(4)) {
            when (rnd.nextInt(5)) {
                0 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = rnd.nextInt(256).toByte()
                1 -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = (b[rnd.nextInt(b.size)].toInt() xor (1 shl rnd.nextInt(8))).toByte()
                2 -> b = b.copyOf(rnd.nextInt(b.size + 1))
                3 -> b += bytes(rnd.nextInt(8))
                else -> if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = pick(0x00, 0x01, 0x7F, 0x80, 0xFF).toByte()
            }
        }
        return b
    }

    private fun name(): String = when (rnd.nextInt(6)) {
        0 -> String(bytes(rnd.nextInt(40)), Charsets.UTF_8)                            // malformed UTF-8
        1 -> String(CharArray(rnd.nextInt(40)) { (0x20 + rnd.nextInt(0x5F)).toChar() })
        2 -> NAME_SEEDS[rnd.nextInt(NAME_SEEDS.size)] + " " + String(CharArray(rnd.nextInt(8)) { (0x30 + rnd.nextInt(40)).toChar() })
        3 -> "a".repeat(rnd.nextInt(300)) + "!"                                        // backtracking bait
        4 -> " ".repeat(rnd.nextInt(200)) + "Inc" + " ".repeat(rnd.nextInt(50)) + "x"
        else -> String(CharArray(rnd.nextInt(30)) { rnd.nextInt(0x3000).toChar() })    // incl. lone surrogates, controls, bidi
    }

    private fun mac(): String = (0 until 6).joinToString(":") { "%02X".format(rnd.nextInt(256)) }

    private fun wifiElements(): List<Pair<Int, ByteArray>> = List(rnd.nextInt(6)) {
        val id = pick(221, 221, 221, 0, 48, rnd.nextInt(256))
        val b = when (rnd.nextInt(6)) {
            0 -> byteArrayOf(0x00, 0x50, 0xF2.toByte(), 0x04) + wpsTlvs()
            1 -> RemoteIdParser.WIFI_OUI + byteArrayOf(0x0D, rnd.nextInt(256).toByte()) + remoteIdBle().drop(2).toByteArray()
            2 -> RemoteIdParser.FRENCH_OUI + byteArrayOf(0x01) + frenchTlvs()
            3 -> RemoteIdParser.DJI_OUI + (if (rnd.nextBoolean()) byteArrayOf(0x58, 0x62, 0x13) else ByteArray(0)) +
                byteArrayOf(0x10, pick(1, 2).toByte()) + bytes(rnd.nextInt(90))
            4 -> mutate(byteArrayOf(0x00, 0x50, 0xF2.toByte(), 0x04, 0x10, 0x21, 0x00, 0x04) + "ACME".toByteArray())
            else -> bytes(rnd.nextInt(40))
        }
        id to b
    }

    private fun wpsTlvs(): ByteArray {
        var a = ByteArray(0)
        repeat(rnd.nextInt(6)) {
            val t = pick(0x1021, 0x1023, 0x1024, 0x1011, 0x1054, rnd.nextInt(0x10000))
            val v = if (rnd.nextBoolean()) name().toByteArray() else bytes(rnd.nextInt(12))
            val len = if (rnd.nextInt(8) == 0) rnd.nextInt(0x10000) else v.size
            a += byteArrayOf((t ushr 8).toByte(), t.toByte(), (len ushr 8).toByte(), len.toByte()) + v
        }
        return a
    }

    private fun frenchTlvs(): ByteArray {
        var a = ByteArray(0)
        repeat(rnd.nextInt(12)) {
            val t = rnd.nextInt(13)
            val len = pick(0, 1, 2, 4, 30, rnd.nextInt(256))
            a += byteArrayOf(t.toByte(), len.toByte()) + bytes(minOf(len, rnd.nextInt(40)))
        }
        return a
    }

    // ---- harness ------------------------------------------------------------------------------------------------

    private val failures = LinkedHashMap<String, String>()

    private fun assertNoFailures() {
        if (failures.isNotEmpty()) fail(failures.entries.joinToString("\n\n") { "${it.key}: ${it.value}" })
    }

    private var slowest = 0L
    private var slowestInput = ""

    private inline fun check(label: String, input: () -> String, block: () -> Unit) {
        val t0 = System.nanoTime()
        try {
            block()
        } catch (t: Throwable) {
            // Collect one example per distinct (entry point, exception, throw site) so a run reports every bug at once.
            val site = t.stackTrace.firstOrNull { it.className.startsWith("com.rfwatch") }?.toString() ?: "?"
            failures.getOrPut("$label ${t::class.java.simpleName} @ $site") {
                "${t.message}\n    input: ${input()}\n    ${t.stackTrace.take(5).joinToString("\n    ")}"
            }
        }
        val dt = System.nanoTime() - t0
        if (dt > slowest) { slowest = dt; slowestInput = "$label ${input()}" }
    }

    private fun checkBounded(s: String?, what: String) {
        if (s != null) assertTrue("$what too long (${s.length})", s.length < 8192)
    }

    private fun checkCoord(lat: Double?, lon: Double?, what: String) {
        lat?.let { assertTrue("$what lat $it", it in -90.0..90.0) }
        lon?.let { assertTrue("$what lon $it", it in -180.0..180.0) }
    }

    private fun checkRid(info: RemoteIdInfo?) {
        if (info == null) return
        checkCoord(info.lat, info.lon, "drone")
        checkCoord(info.operatorLat, info.operatorLon, "operator")
        checkCoord(info.homeLat, info.homeLon, "home")
        info.headingDeg?.let { assertTrue("heading $it", it >= 0.0 && it < 360.0) }
        info.speedMps?.let { assertTrue("speed $it", it >= 0.0 && it.isFinite()) }
        checkBounded(info.summary(), "rid summary")
        info.telemetryLines().forEach { (k, v) -> checkBounded(k + v, "rid line") }
        RemoteId.fromInfo(info).let { checkBounded(it.title + it.detail, "rid title") }
    }

    private fun exerciseAdv(raw: ByteArray, name: String?) {
        val hex = { Hex.upper(raw) + " name=" + name?.let { "\"${it.take(80)}\"" } }
        lateinit var adv: BleAdvertisement
        check("AdvParser.fromRawAdvBytes", hex) { adv = AdvParser.fromRawAdvBytes(raw, mac(), -60, 0L) }
        adv.localName?.let { n -> assertTrue("control char in localName", n.none { it.isISOControl() }) }
        check("TrackerParser.parse", hex) { TrackerParser.parse(adv)?.let { checkBounded(it.evidence, "tracker evidence") } }
        check("AdvDecoder.describe", hex) {
            val lines = AdvDecoder.describe(raw, -70)
            assertTrue(lines.size <= raw.size / 2 + 1)
            lines.forEach { checkBounded(it.text, "describe line") }
        }
        check("AdvDecoder.calibratedTxPower1m", hex) {
            AdvDecoder.calibratedTxPower1m(adv)?.let { assertTrue(it in -95..-25) }
        }
        check("AdvDecoder.structuralFingerprint", hex) { checkBounded(AdvDecoder.structuralFingerprint(adv).summary, "fp") }
        check("BleFingerprinter.fingerprint", hex) {
            val fp = BleFingerprinter.fingerprint(adv, name)
            checkBounded(fp.evidence, "evidence"); checkBounded(fp.model, "model"); checkBounded(fp.name, "name")
        }
        check("Makers.ble", hex) {
            Makers.ble(adv, adv.address, name, rnd.nextBoolean())
            Makers.phoneHint(adv); Makers.identity(adv)
        }
        check("RemoteId.parse", hex) { adv.serviceData16[0xFFFA]?.let { RemoteIdParser.parseBleServiceData(it) }?.let(::checkRid) }
        for (body in adv.manufacturerData.values + adv.serviceData16.values) {
            val bh = { Hex.upper(body) }
            val decoders: List<Pair<String, () -> Unit>> = listOf(
                "appleMessages" to { BleFingerprinter.appleMessages(body); Unit },
                "decodeAppleProximity" to { BleFingerprinter.decodeAppleProximity(body); Unit },
                "decodeAppleTethering" to { BleFingerprinter.decodeAppleTethering(body); Unit },
                "decodeAppleNearbyFlags" to { BleFingerprinter.decodeAppleNearbyFlags(body); Unit },
                "decodeAppleHomeKit" to { BleFingerprinter.decodeAppleHomeKit(body); Unit },
                "podBattery" to { BleFingerprinter.podBattery(body); Unit },
                "ipv4" to { for (at in -1..body.size) BleFingerprinter.ipv4(body, at) },
                "decodeRuuviRawV2" to { BleFingerprinter.decodeRuuviRawV2(body); Unit },
                "decodeXiaomiMiBeacon" to { BleFingerprinter.decodeXiaomiMiBeacon(body); Unit },
                "decodeAtcPvvx" to { BleFingerprinter.decodeAtcPvvx(body); Unit },
                "decodeBthomeV2" to { BleFingerprinter.decodeBthomeV2(body); Unit },
                "decodeSwitchBot" to { BleFingerprinter.decodeSwitchBot(body); Unit },
                "decodeVictron" to { BleFingerprinter.decodeVictron(body); Unit },
                "decodeGovee" to { BleFingerprinter.decodeGovee(body); Unit },
                "decodeTpms" to { BleFingerprinter.decodeTpms(body); Unit },
                "decodeGattBattery" to { BleFingerprinter.decodeGattBattery(body); Unit },
                "decodeFastPairBattery" to { BleFingerprinter.decodeFastPairBattery(body); Unit },
                "decodeEddystoneUrl" to { BleFingerprinter.decodeEddystoneUrl(body)?.let { checkBounded(it, "url") }; Unit },
                "decodeEddystoneTlm" to { BleFingerprinter.decodeEddystoneTlm(body); Unit },
                "djiOsmoModel" to { BleFingerprinter.djiOsmoModel(body); Unit },
                "PayloadText.find" to { PayloadText.find(body).forEach { assertTrue(it.length <= body.size) } },
                "parseBleServiceData" to { checkRid(RemoteIdParser.parseBleServiceData(body)) },
                "parseMessage" to { for (off in -1..body.size + 1) checkRid(RemoteIdParser.parseMessage(body, off)) },
                "parseWifiVendorElement" to { checkRid(RemoteIdParser.parseWifiVendorElement(body)) },
            )
            for ((label, fn) in decoders) check(label, bh) { fn() }
        }
    }

    @Test fun advertisementParsersNeverThrow() {
        val merger = BleAdvertMerger(windowMs = 30_000, maxEntries = 16)
        val t0 = System.nanoTime()
        repeat(ITERATIONS) { n ->
            val raw = advBytes()
            val name = if (rnd.nextBoolean()) name() else null
            exerciseAdv(raw, name)
            check("BleAdvertMerger.merge", { Hex.upper(raw) }) {
                val m = merger.merge("AA:BB:CC:00:00:%02X".format(rnd.nextInt(24)), raw, -60, n * 100L)
                assertTrue("merged payload grew unbounded: ${m.rawBytes.size}", m.rawBytes.size <= BleAdvertMerger.MAX_MERGED_BYTES)
                exerciseAdv(m.rawBytes, null)
            }
        }
        assertNoFailures()
        val totalMs = (System.nanoTime() - t0) / 1_000_000
        println("ParserFuzzTest: $ITERATIONS adverts in $totalMs ms; slowest call ${slowest / 1_000_000} ms: ${slowestInput.take(200)}")
        assertTrue("a single parse took ${slowest / 1_000_000} ms: $slowestInput", slowest < 2_000_000_000L)
    }

    @Test fun wifiAndRemoteIdParsersNeverThrow() {
        repeat(ITERATIONS / 2) {
            val els = wifiElements()
            val desc = { els.joinToString { (id, b) -> "$id:${Hex.upper(b)}" } }
            check("WifiIes.parse", desc) {
                val info = WifiIes.parse(els)
                info.wps?.let { w ->
                    listOfNotNull(w.manufacturer, w.modelName, w.modelNumber, w.deviceName).forEach {
                        assertTrue("control char in WPS text", it.none(Char::isISOControl))
                    }
                    WifiIes.modelLabel(w); WifiIes.kindFor(w)
                }
                val ssid = if (rnd.nextBoolean()) name() else null
                WifiFingerprinter.fingerprint(ssid, mac(), info)
                ssid?.let { s -> NameHints.wifi(s, rnd.nextBoolean()); Makers.wifi(s, mac()) }
            }
            for ((_, b) in els) check("RemoteIdParser wifi", { Hex.upper(b) }) {
                checkRid(RemoteIdParser.parseWifiVendorElement(b))
                checkRid(RemoteIdParser.parseFrenchWifiElement(b))
                checkRid(RemoteIdParser.parseDjiWifiElement(b))
                RemoteId.fromWifiIe(b)
            }
        }
        assertNoFailures()
    }

    @Test fun nameAndTextParsersNeverThrow() {
        repeat(ITERATIONS / 2) {
            val s = name()
            check("names", { "\"$s\"" }) {
                NameHints.ble(s); NameHints.wifi(s, true); NameHints.company(s)
                VendorDb.shortName(s); VendorDb.ouiVendor(s); Vendors.ouiName(s)
                Vendors.isPublicWifi(s); Vendors.maybePublic(s)
                AdvDecoder.classifyAddress(s, listOf(true, false, null)[rnd.nextInt(3)])
                BrandDb.match(name = s, vendor = s)
                BrandDb.splitWords(s); BrandDb.splitCamelWords(s)
                WifiFingerprinter.security(s)
                runCatching { AdvParser.hex(s) }.exceptionOrNull()?.let { assertTrue(it is IllegalArgumentException) }
            }
        }
        check("band", { "" }) { for (f in -10..8000 step 7) WifiFingerprinter.band(f) }
        assertNoFailures()
    }

    companion object {
        private val ITERATIONS = System.getenv("RFW_FUZZ_ITERATIONS")?.toIntOrNull() ?: 50_000

        private val COMPANIES = intArrayOf(
            0x004C, 0x0006, 0x0075, 0x00E0, 0x0499, 0xEC88, 0x0100, 0x08AA, 0x02E1, 0x0059, 0x4C00, 0x0087, 0x0157,
            0x038F, 0x0D53, 0x0FB2, 0x0001, 0x000F, 0x0131,
        )
        private val SERVICES = intArrayOf(
            0xFEAA, 0xFE2C, 0x180F, 0xFFFA, 0xFCD2, 0x181A, 0xFE95, 0xFD3D, 0xFD5A, 0xFD59, 0xFD44, 0xFEED, 0xFE33,
            0xFCB2, 0xFE9F, 0x3081, 0xFD6F, 0x180D,
        )
        private val NAME_SEEDS = listOf(
            "AirPods Pro", "Galaxy Buds2", "Tile", "DJI-Mavic", "Axon Body 3", "[TV] Samsung", "LE-Bose", "Flipper", "iPhone",
            "OBDII", "Ray-Ban Meta", "ESP32", "HC-05", "Pixel 8", "MiBand", "Govee_H5075", "ATC_123456",
        )
        private val FIXTURE_HEX = listOf(
            "0201041AFF004C02151F2E3D4C5B6A7988010203040506070800010000C9",
            "0201061916F7FD015C07A1B2C3D44CBFB2D13CA2ADF340BE0000000003030378FE06FF650001C901",
            "0201061BFF4C0003161100000277C0A8010A000000000000000000000000C9",
            "02011A1BFF4C000719010E20000000000000000000000000000000000000000000",
            "02011A020A0C0CFF4C0010073E1F0A1BCC2D450909426F622773205456",
            "02011A0BFF4C0009060100000000000000",
            "02011A17FF4C00090813BFC0A800141B58160800A1B2C3D4E5F607",
            "02011A1BFF750001126FB0E2B3000000000254A1B2C301014A6F27732047611EFF750001126C6178792041353273",
            "1BFF750042040180A1B2C3D4E5F6F1F6EDFAE6EF70013D1035EFD5B4",
            "1EFF0600010F200200000000000000000000000000000000000000000000",
            "1E16F3FE9C1723A7B6C54A1132B4D11977E54EF0550BC3AF37866301C3365F",
            "07FF4C0012020001",
            "1EFF4C00121900112233445566778899AABBCCDDEEFF00112233445566",
        )
    }
}
