package com.rfwatch.core.detect

import com.rfwatch.core.cs.BleAdvertisement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleCadenceAnalyzerTest {

    private fun adv(
        addr: String,
        rssi: Int = -60,
        tMs: Long = 1000L,
        mfr: Map<Int, ByteArray> = emptyMap(),
        svc16: Set<Int> = emptySet(),
        sd16: Map<Int, ByteArray> = emptyMap(),
        name: String? = null,
    ) = BleAdvertisement(
        manufacturerData = mfr,
        serviceData16 = sd16,
        serviceUuids16 = svc16,
        address = addr,
        rssi = rssi,
        timestampMs = tMs,
        localName = name,
    )

    @Test
    fun detectsAppleProximityPairingFloodFromRotatingMacs() {
        val a = BleCadenceAnalyzer()
        val applePairing = mapOf(0x004C to byteArrayOf(0x07, 0x19, 0x01, 0x02, 0x20))
        // Routine 12 AirPods 0x07 adverts are dropped unless flooded hard (18+).
        val belowHard = ArrayList<Finding>()
        for (i in 0 until 12) {
            val mac = "42:11:22:33:44:%02X".format(i)
            belowHard += a.observe(mac, 1000L + i * 200L, -58 - (i % 4), adv(mac, -58 - (i % 4), 1000L + i * 200L, mfr = applePairing))
        }
        assertTrue(belowHard.isEmpty())

        val findings = ArrayList<Finding>()
        for (i in 12 until 18) {
            val mac = "42:11:22:33:44:%02X".format(i)
            findings += a.observe(mac, 1000L + i * 200L, -58 - (i % 4), adv(mac, -58 - (i % 4), 1000L + i * 200L, mfr = applePairing))
        }
        assertEquals(1, findings.size)
        val f = findings.first()
        assertEquals("ble_spam", f.kind)
        assertEquals(Tier.LOUD, f.tier)
        assertTrue(f.detail.contains("Apple Proximity Pairing"))
    }

    @Test
    fun ignoresRoutineAppleActionsAndEnforcesFiveMinuteCooldownAndTightRssi() {
        val a = BleCadenceAnalyzer()
        // 0x08 (Wi-Fi password share) is routine ambient noise and must not trigger a flood.
        val wifiShare = mapOf(0x004C to byteArrayOf(0x0F, 0x05, 0xC0.toByte(), 0x08, 0x00, 0x00, 0x00))
        for (i in 0 until 15) {
            val mac = "42:AA:00:00:00:%02X".format(i)
            assertTrue(a.observe(mac, 1000L + i * 200L, -55, adv(mac, -55, 1000L + i * 200L, mfr = wifiShare)).isEmpty())
        }

        // Fast Pair flood requires 12 addresses within 12 dB and respects the 5-minute cooldown.
        val fastPair = mapOf(0xFE2C to byteArrayOf(0x11, 0x22, 0x33))
        val spread = (0 until 12).flatMap { i ->
            val rssi = if (i < 6) -45 else -65 // 20 dB split -> only 6 per cluster
            val mac = "52:AA:00:00:00:%02X".format(i)
            a.observe(mac, 5_000L + i * 200L, rssi, adv(mac, rssi, 5_000L + i * 200L, sd16 = fastPair))
        }
        assertTrue(spread.isEmpty())

        a.clear()
        val first = (0 until 12).flatMap { i ->
            val mac = "52:BB:00:00:00:%02X".format(i)
            a.observe(mac, 10_000L + i * 200L, -55 - (i % 6), adv(mac, -55 - (i % 6), 10_000L + i * 200L, sd16 = fastPair))
        }
        assertEquals(1, first.size)

        // 60 s later: suppressed by 300_000 ms cooldown.
        val tooSoon = (0 until 12).flatMap { i ->
            val mac = "52:CC:00:00:00:%02X".format(i)
            a.observe(mac, 70_000L + i * 200L, -55, adv(mac, -55, 70_000L + i * 200L, sd16 = fastPair))
        }
        assertTrue(tooSoon.isEmpty())

        // 305 s after first alert: fires again.
        val afterCooldown = (0 until 12).flatMap { i ->
            val mac = "52:DD:00:00:00:%02X".format(i)
            a.observe(mac, 320_000L + i * 200L, -55, adv(mac, -55, 320_000L + i * 200L, sd16 = fastPair))
        }
        assertEquals(1, afterCooldown.size)
    }

    @Test
    fun ignoresSpreadOutRssiOrFewAddresses() {
        val a = BleCadenceAnalyzer()
        val fastPair = mapOf(0xFE2C to byteArrayOf(0x11, 0x22, 0x33))
        val findings = ArrayList<Finding>()
        val rssis = listOf(-40, -90, -55, -82, -48, -88) // spread 50 dB -> many separate devices, not one spammer
        for (i in rssis.indices) {
            val mac = "52:00:00:00:00:%02X".format(i)
            findings += a.observe(mac, 1000L + i * 300L, rssis[i], adv(mac, rssis[i], 1000L + i * 300L, sd16 = fastPair))
        }
        assertTrue(findings.isEmpty())
    }

    @Test
    fun detectsAxonActivationBurstWithHonestyCaveat() {
        val a = BleCadenceAnalyzer()
        val mac = "00:25:DF:AA:BB:CC"
        val axonAdv = adv(mac, -62, 1000L, svc16 = setOf(0xFC81), name = "Axon Body 4")
        val findings = ArrayList<Finding>()
        // 32 packets across 1.6 s -> 16 pps over 2 s window (>= 15 pps)
        for (i in 0 until 32) {
            findings += a.observe(mac, 1000L + i * 50L, -62, axonAdv, name = "Axon Body 4", publicAddr = true)
        }
        assertEquals(1, findings.size)
        val f = findings.first()
        assertEquals("police_ble", f.kind)
        assertEquals(Tier.LOUD, f.tier)
        assertTrue(f.detail.contains("Does not prove recording"))
        assertTrue(f.threatFactors.any { it.contains("does not prove") })
    }

    @Test
    fun computesRegularEngineeredBeaconCadence() {
        val a = BleCadenceAnalyzer()
        val mac = "AA:BB:CC:11:22:33"
        val emptyAdv = adv(mac, -70, 0L)
        for (i in 0 until 10) {
            a.observe(mac, 1000L + i * 250L, -70, emptyAdv)
        }
        val stats = a.cadence(mac, 3500L)
        assertNotNull(stats)
        assertTrue(stats!!.engineeredBeacon)
        assertEquals(250.0, stats.meanIntervalMs, 1.0)
        assertTrue(stats.jitterCv < 0.05)
        assertTrue(a.cadenceText(mac, 3500L)!!.contains("regular beacon"))

        // High-jitter bursty device should not be flagged as engineered
        val burstMac = "AA:BB:CC:44:55:66"
        val times = listOf(1000L, 1030L, 1050L, 2800L, 2820L, 5100L)
        for (t in times) a.observe(burstMac, t, -75, adv(burstMac, -75, t))
        val burstStats = a.cadence(burstMac, 5200L)!!
        assertFalse(burstStats.engineeredBeacon)
    }

    private fun flood(mfr: Map<Int, ByteArray>): List<Finding> {
        val a = BleCadenceAnalyzer()
        return (0 until 14).flatMap { i ->
            val mac = "42:CC:00:00:00:%02X".format(i)
            a.observe(mac, 1000L + i * 200L, -58 - (i % 4), adv(mac, -58 - (i % 4), 1000L + i * 200L, mfr = mfr))
        }
    }

    @Test
    fun detectsSamsungWatchPairingFlood() {
        // EasySetup watch pop-up as sent by the Flipper ble_spam app, company ID stripped.
        val watch = byteArrayOf(0x01, 0x00, 0x02, 0x00, 0x01, 0x01, 0xFF.toByte(), 0x00, 0x00, 0x43, 0x1A)
        assertEquals(1, flood(mapOf(0x0075 to watch)).size)
        // Other Samsung manufacturer data of the same length is ordinary phone and TV traffic.
        val other = byteArrayOf(0x01, 0x00, 0x02, 0x00, 0x01, 0x01, 0xFF.toByte(), 0x00, 0x00, 0x10, 0x1A)
        assertTrue(flood(mapOf(0x0075 to other)).isEmpty())
    }

    @Test
    fun detectsEveryAppleActionThatSpamToolsOffer() {
        fun action(a: Int) = mapOf(0x004C to byteArrayOf(0x0F, 0x05, 0xC0.toByte(), a.toByte(), 0x00, 0x00, 0x00))
        val spam = listOf(0x13, 0x24, 0x05, 0x27, 0x20, 0x19, 0x1E, 0x09, 0x2F, 0x02, 0x0B, 0x01, 0x06, 0x0D, 0x2B)
        for (a in spam) assertEquals("action 0x${a.toString(16)}", 1, flood(action(a)).size)
        // Backup, relay, Wi-Fi password, Apple Pay, answered / ended call are routine.
        for (a in listOf(0x04, 0x07, 0x08, 0x0C, 0x0F, 0x10)) assertTrue("action 0x${a.toString(16)}", flood(action(a)).isEmpty())
    }

    @Test
    fun clockSetBackDoesNotSilenceFloodsOrAxonBursts() {
        val a = BleCadenceAnalyzer()
        val pairing = mapOf(0x004C to byteArrayOf(0x0F, 0x05, 0xC1.toByte(), 0x09, 0x01, 0x02, 0x03))
        fun flood(from: Long, tag: Int) = (0 until 14).flatMap { i ->
            val mac = "42:CC:00:00:%02X:%02X".format(tag, i)
            a.observe(mac, from + i * 200L, -58, adv(mac, -58, from + i * 200L, mfr = pairing))
        }
        fun burst(from: Long) = (0 until 40).flatMap { i ->
            a.observe("00:25:DF:00:00:01", from + i * 50L, -58, adv("00:25:DF:00:00:01", -58, from + i * 50L, name = "Axon Body 3"), publicAddr = true)
        }
        val day = 24 * 3_600_000L
        assertEquals(1, flood(10 * day, 1).size)
        assertEquals(1, burst(10 * day).size)
        assertEquals(1, flood(9 * day, 2).size)
        assertEquals(1, burst(9 * day).size)
    }
}
