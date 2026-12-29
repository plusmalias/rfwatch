package com.rfwatch.core.cs.spy

import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class AttestationTest {
    /** Some files have a comment before, or text between, the certificates. */
    private fun chain(name: String): List<X509Certificate> {
        val text = javaClass.getResource("/attestation/$name.pem")!!.readText()
        val f = CertificateFactory.getInstance("X.509")
        return Regex("-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL).findAll(text)
            .map { f.generateCertificate(it.value.byteInputStream()) as X509Certificate }.toList()
    }

    private fun read(name: String, challengeBase64: String) = Attestation.read(chain(name), Base64.getDecoder().decode(challengeBase64))
    private fun Reading<BootReport>.boot() = assertIs<Reading.Read<BootReport>>(this, toString()).value
    private fun Reading<BootReport>.why() = assertIs<Reading.NotRead>(this, toString()).why

    @Test fun realPixelOnAndroid16() {
        val r = read("caiman_sdk36_TEE_EC_RKP", "ZDY4OGQ3NjMtNjExOC00Y2E2LTk0YjItZTZjZDllZDdlNGU0").boot()
        assertEquals(BootReport(BootState.VERIFIED, true, "00".repeat(32), 202511), r)
    }

    @Test fun realPixelOnAndroid17WithThe2025Root() {
        val r = read("frankel_sdk37_TEE_EC_2026", "MTQ2YWFmMTYtNzgxNC00ZTQ0LWFjZGItZTVkNjUyYTdiNjAy").boot()
        assertEquals(BootState.VERIFIED to true, r.state to r.locked)
        assertEquals("757C626A2A91FE852536546048D7CA3F50DF6C745C026DB9FF89CC4703C59481", r.bootKey)
        assertNull(KnownSystems.name(r.bootKey))
    }

    @Test fun otherMakersAndOldAndroid() {
        val sony = read("sony-xperia10-iii_sdk33_TEE_EC", "Pq/k1d0AkN5aQrQytCSBr1zimWNlayWExZpJLeFtAMk=").boot()
        assertEquals(BootState.VERIFIED to true, sony.state to sony.locked)
        val old = read("walleye_sdk27_TEE_EC_NONE", "OTEyODk1ZTAtM2UxOS00MzI3LWEwZmItOTFlMmYzZjQ2Y2Ri").boot()
        assertEquals(BootState.UNVERIFIED to false, old.state to old.locked)
        assertEquals(201807, old.patchLevel)
    }

    @Test fun postQuantumKeyStillReads() {
        val r = read("tokay_sdk37_TEE_MLDSA_RKP", "Y2hhbGxlbmdl").boot()
        assertEquals(BootState.UNVERIFIED to false, r.state to r.locked)
    }

    @Test fun softwareOnlyProvesNothing() {
        assertEquals(WhyNot.NOT_ON_THIS_PHONE, read("marlin_sdk29_TEE_EC_NONE", "Y2hhbGxlbmdl").why())
        // The same chain, even if its root were trusted.
        val c = chain("marlin_sdk29_TEE_EC_NONE")
        assertEquals(WhyNot.NOT_ON_THIS_PHONE, Attestation.read(c, "challenge".toByteArray(), setOf(rootOf(c))).why())
    }

    @Test fun damagedReportIsNotAnAnswer() {
        val c = chain("invalid_malformed_rot_device_locked")
        val r = Attestation.read(c, challengeOf(c), setOf(rootOf(c)))
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, r.why())
    }

    @Test fun anotherPhonesReportIsRefused() {
        assertEquals(WhyNot.FAILED, read("caiman_sdk36_TEE_EC_RKP", "Y2hhbGxlbmdl").why())
    }

    @Test fun brokenChainIsRefused() {
        val good = chain("caiman_sdk36_TEE_EC_RKP")
        val other = chain("sony-xperia10-iii_sdk33_TEE_EC")
        val challenge = Base64.getDecoder().decode("ZDY4OGQ3NjMtNjExOC00Y2E2LTk0YjItZTZjZDllZDdlNGU0")
        assertEquals(WhyNot.FAILED, Attestation.read(listOf(good.first()) + other.drop(1), challenge).why())
        assertEquals(WhyNot.FAILED, Attestation.read(good - good[2], challenge).why())
        assertEquals(WhyNot.NOT_ON_THIS_PHONE, Attestation.read(good.dropLast(1), challenge).why())
        assertEquals(WhyNot.NOT_ON_THIS_PHONE, Attestation.read(emptyList(), challenge).why())
    }

    @Test fun grapheneOsIsRecognised() {
        val c = chain("made_up_self_signed")
        val r = Attestation.read(c, "challenge".toByteArray(), setOf(rootOf(c))).boot()
        assertEquals(BootState.SELF_SIGNED to true, r.state to r.locked)
        assertEquals("GrapheneOS", KnownSystems.name(r.bootKey))
        assertEquals("GrapheneOS", KnownSystems.name(r.bootKey.lowercase()))
        assertEquals(WhyNot.NOT_ON_THIS_PHONE, Attestation.read(c, "challenge".toByteArray()).why())
        assertEquals(25, KnownSystems.GRAPHENEOS.size)
    }

    @Test fun failedStartIsRead() {
        val c = chain("made_up_failed")
        assertEquals(BootState.FAILED, Attestation.read(c, "challenge".toByteArray(), setOf(rootOf(c))).boot().state)
    }

    @Test fun reportSignedByAnAttestedKeyIsRefused() {
        // The leaf claims "original and locked" with our challenge; the certificate above it is the chip's real report.
        val c = chain("made_up_forged_leaf")
        assertEquals(WhyNot.FAILED, Attestation.read(c, "challenge".toByteArray(), setOf(rootOf(c))).why())
    }

    private fun rootOf(c: List<X509Certificate>) =
        MessageDigest.getInstance("SHA-256").digest(c.last().publicKey.encoded).joinToString("") { "%02x".format(it) }

    /** Tag 0x04 right after the two version and level pairs. */
    private fun challengeOf(c: List<X509Certificate>): ByteArray {
        val b = c.asReversed().firstNotNullOf { it.getExtensionValue("1.3.6.1.4.1.11129.2.1.17") }
        var at = (3 until b.size - 1).first { b[it - 3].toInt() == 0x0a && b[it - 2].toInt() == 1 && b[it].toInt() == 0x04 }
        val n = b[++at].toInt()
        return b.copyOfRange(at + 1, at + 1 + n)
    }
}
