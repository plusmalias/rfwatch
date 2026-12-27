package com.rfwatch.core.id

import com.rfwatch.core.cs.AdvParser
import com.rfwatch.core.cs.TrackerParser
import com.rfwatch.core.detect.BleCadenceAnalyzer
import org.junit.Test
import java.util.Random

/** Any nearby radio can send any bytes: no parser may throw on truncated, oversized or random payloads. */
class HostilePayloadTest {

    private val companies = intArrayOf(0x004C, 0x0006, 0x0075, 0x00E0, 0x034D, 0x0499, 0x02E1, 0x0969, 0x08AA, 0x0001, 0xEC88, 0x0100)
    private val services = intArrayOf(
        0xFCB2, 0xFD5A, 0xFD59, 0xFE33, 0xFEAA, 0xFE2C, 0xFFFA, 0xFE95, 0x181A, 0xFCD2, 0xFD3D, 0x180F, 0xFD44, 0xFEED,
    )

    private fun ad(r: Random): ByteArray {
        val body = ByteArray(r.nextInt(28)).also { r.nextBytes(it) }
        val head = when (r.nextInt(4)) {
            0 -> { val c = companies[r.nextInt(companies.size)]; byteArrayOf(0xFF.toByte(), c.toByte(), (c shr 8).toByte()) }
            1, 2 -> { val s = services[r.nextInt(services.size)]; byteArrayOf(0x16, s.toByte(), (s shr 8).toByte()) }
            else -> byteArrayOf(r.nextInt(256).toByte())
        }
        if (head.size == 3 && body.isNotEmpty() && r.nextBoolean()) {
            body[0] = intArrayOf(0x07, 0x0F, 0x10, 0x12, 0x06, 0x0E, 0x40, 0x41, 0x0D, 0x13, 0x20, 0x00)[r.nextInt(12)].toByte()
        }
        val len = if (r.nextInt(6) == 0) r.nextInt(256) else head.size + body.size
        return byteArrayOf(len.toByte()) + head + body
    }

    private fun check(what: String, bytes: ByteArray, fn: () -> Unit) {
        try { fn() } catch (e: Throwable) {
            throw AssertionError("$what threw $e on ${bytes.joinToString("") { "%02x".format(it) }}", e)
        }
    }

    @Test
    fun bleParsersNeverThrow() {
        val r = Random(42)
        val cadence = BleCadenceAnalyzer()
        val merger = BleAdvertMerger()
        repeat(60_000) { n ->
            var raw = ByteArray(0)
            repeat(1 + r.nextInt(3)) { raw += ad(r) }
            if (r.nextInt(4) == 0) raw = raw.copyOf(r.nextInt(raw.size + 1))
            val mac = "%02X:11:22:33:44:%02X".format(r.nextInt(256), n and 0xFF)
            check("BLE parsing", raw) {
                val adv = AdvParser.fromRawAdvBytes(raw, mac, -60, n * 10L)
                TrackerParser.parse(adv)
                Makers.ble(adv, mac, adv.localName, false)
                Makers.phoneHint(adv)
                Makers.identity(adv)
                BleFingerprinter.fingerprint(adv, adv.localName)
                AdvDecoder.describe(raw, -60)
                AdvDecoder.structuralFingerprint(adv)
                adv.serviceData16.values.forEach { RemoteIdParser.parseBleServiceData(it) }
                cadence.observe(mac, n * 10L, -60, adv)
                merger.merge(mac, raw, -60, n * 10L)
            }
        }
    }

    @Test
    fun wifiAndRemoteIdParsersNeverThrow() {
        val r = Random(43)
        repeat(60_000) {
            val b = ByteArray(r.nextInt(120)).also { x -> r.nextBytes(x) }
            if (b.size > 5 && r.nextBoolean()) b[r.nextInt(5)] = 0x0D
            check("Wi-Fi / Remote ID parsing", b) {
                RemoteIdParser.parseBleServiceData(b)
                RemoteIdParser.parseWifiVendorElement(b)
                RemoteIdParser.parseFrenchWifiElement(b)
                RemoteIdParser.parseDjiWifiElement(b)
                WifiIes.parse(listOf(intArrayOf(0, 1, 7, 11, 45, 48, 61, 127, 191, 192, 221, 255)[r.nextInt(12)] to b))
                PayloadText.find(b)
            }
        }
    }
}
