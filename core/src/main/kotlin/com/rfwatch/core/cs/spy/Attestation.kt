package com.rfwatch.core.cs.spy

import java.security.MessageDigest
import java.security.cert.X509Certificate

/** How the phone's security chip says the system started. */
enum class BootState {
    /** The maker's own system, checked at start-up. */
    VERIFIED,
    /** A different system, checked against a key someone installed. */
    SELF_SIGNED,
    /** Not checked: the phone will start anything. */
    UNVERIFIED,
    /** Checked, and it didn't pass. */
    FAILED,
}

/** [bootKey] is upper-case hex. [patchLevel] is yyyymm, or null when the chip didn't say. */
data class BootReport(val state: BootState, val locked: Boolean, val bootKey: String, val patchLevel: Int? = null)

/**
 * Reads what the phone's security chip signed about how the phone started ("key attestation"). Fully offline.
 *
 * Google advises checking this on a different device: a system that was replaced can lie about it, and we can't look up
 * withdrawn keys without internet. So a bad answer means something and a good one is only a strong hint.
 *
 * Format: https://source.android.com/docs/security/features/keystore/attestation
 */
object Attestation {

    private const val OID = "1.3.6.1.4.1.11129.2.1.17"
    private const val ROOT_OF_TRUST = 704
    private const val OS_PATCH_LEVEL = 706

    /**
     * SHA-256 of the public keys of Google's three attestation roots: RSA, elliptic curve (2025) and post-quantum (2026).
     * From https://android.googleapis.com/attestation/root, fetched 2026-12-29. The RSA key is the one used since Android 7.
     */
    val GOOGLE_ROOTS: Set<String> = setOf(
        "feb2ea7551ee316ed4bb443c8293b884dbfdea40b603ee3e4f4a897e4580fbae",
        "3ee44512a1af2beb39c889490c60ea3f82e43f5d5a5532f5ab9419f676cd07ec",
        "448683040b314116a2de8d318812da1d14ee2102a661859d8a8750ab1e4234c1",
    )

    /** [chain] starts with the new key's certificate and ends with the root, as the Keystore returns it. */
    fun read(chain: List<X509Certificate>, challenge: ByteArray, roots: Set<String> = GOOGLE_ROOTS): Reading<BootReport> {
        if (chain.isEmpty()) return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "no certificates")
        val rootKey = MessageDigest.getInstance("SHA-256").digest(chain.last().publicKey.encoded).joinToString("") { "%02x".format(it) }
        // Emulators and older phones sign with a key anyone can copy, which proves nothing either way.
        if (rootKey !in roots) return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "not signed by Google's root")
        for (i in 0 until chain.lastIndex) {
            if (quietly { chain[i].verify(chain[i + 1].publicKey); true } != true) return Reading.NotRead(WhyNot.FAILED, "signature $i")
        }
        // Nearest the root: a key this chip vouched for could itself sign a made-up report further down.
        val raw = chain.asReversed().firstNotNullOfOrNull { it.getExtensionValue(OID) }
            ?: return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "no report")
        return quietly { parse(raw, challenge) } ?: Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED)
    }

    private fun parse(raw: ByteArray, challenge: ByteArray): Reading<BootReport> {
        // The extension is an OCTET STRING around the report.
        val f = Der(Der(raw).next().body).next().children()
        val securityLevel = f[1].int()
        // An old report handed back to us would carry someone else's challenge.
        if (!f[4].body.contentEquals(challenge)) return Reading.NotRead(WhyNot.FAILED, "wrong challenge")
        if (securityLevel == 0) return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "software only")
        val hardware = f[7].children()
        val root = hardware.firstOrNull { it.tag == ROOT_OF_TRUST }?.children()?.single()?.children()
            ?: return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE, "no boot report")
        val state = BootState.entries.getOrNull(root[2].int()) ?: return Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED)
        return Reading.Read(
            BootReport(
                state = state,
                locked = root[1].bool(),
                bootKey = root[0].body.joinToString("") { "%02X".format(it) },
                patchLevel = hardware.firstOrNull { it.tag == OS_PATCH_LEVEL }?.children()?.single()?.int(),
            ),
        )
    }

    /** Just enough DER for this one structure. Anything odd throws, and the caller reports it as unreadable. */
    private class Der(private val b: ByteArray, private var at: Int = 0) {

        class Item(val tag: Int, val body: ByteArray) {
            fun children(): List<Item> = Der(body).let { d -> buildList { while (d.hasMore()) add(d.next()) } }
            fun int(): Int { require(body.size in 1..4); return body.fold(if (body[0] < 0) -1 else 0) { v, x -> (v shl 8) or (x.toInt() and 0xff) } }
            fun bool(): Boolean { require(tag == 1 && body.size == 1 && (body[0].toInt() == 0 || body[0].toInt() == -1)); return body[0].toInt() != 0 }
        }

        fun hasMore() = at < b.size

        fun next(): Item {
            val first = byte()
            var tag = first and 0x1f
            if (tag == 0x1f) {
                tag = 0
                do { val x = byte(); require(tag < 1 shl 20); tag = (tag shl 7) or (x and 0x7f) } while (x and 0x80 != 0)
            }
            var length = byte()
            if (length and 0x80 != 0) {
                val n = length and 0x7f
                require(n in 1..4)
                length = (0 until n).fold(0) { v, _ -> (v shl 8) or byte() }
            }
            require(length >= 0 && length <= b.size - at)
            return Item(tag, b.copyOfRange(at, at + length)).also { at += length }
        }

        private fun byte(): Int { require(at < b.size); return b[at++].toInt() and 0xff }
    }
}

/**
 * Keys of systems people choose to install and lock on purpose. From GrapheneOS Auditor, MIT licence, copyright
 * 2018-2026 GrapheneOS (AttestationProtocol.java, fetched 2026-12-29). A phone in this list newer than ours just reads
 * as "a different system" until the list is updated.
 */
object KnownSystems {
    fun name(bootKey: String): String? = if (bootKey.uppercase() in GRAPHENEOS) "GrapheneOS" else null

    /** Pixel 6 to Pixel 11, the key GrapheneOS installs on each. */
    internal val GRAPHENEOS: Set<String> = setOf(
        "F0A890375D1405E62EBFD87E8D3F475F948EF031BBF9DDD516D5F600A23677E8",
        "439B76524D94C40652CE1BF0D8243773C634D2F99BA3160D8D02AA5E29FF925C",
        "08C860350A9600692D10C8512F7B8E80707757468E8FBFEEA2A870C0A83D6031",
        "3EFE5392BE3AC38AFB894D13DE639E521675E62571A8A9B3EF9FC8C44FD17FA1",
        "BC1C0DD95664604382BB888412026422742EB333071EA0B2D19036217D49182F",
        "508D75DEA10C5CBC3E7632260FC0B59F6055A8A49DD84E693B6D8899EDBB01E4",
        "94DF136E6C6AA08DC26580AF46F36419B5F9BAF46039DB076F5295B91AAFF230",
        "EE0C9DFEF6F55A878538B0DBF7E78E3BC3F1A13C8C44839B095FE26DD5FE2842",
        "CD7479653AA88208F9F03034810EF9B7B0AF8A9D41E2000E458AC403A2ACB233",
        "896DB2D09D84E1D6BB747002B8A114950B946E5825772A9D48BA7EB01D118C1C",
        "096B8BD6D44527A24AC1564B308839F67E78202185CBFF9CFDCB10E63250BC5E",
        "9E6A8F3E0D761A780179F93ACD5721BA1AB7C8C537C7761073C0A754B0E932DE",
        "F729CAB861DA1B83FDFAB402FC9480758F2AE78EE0B61C1F2137DD1AB7076E86",
        "55D3C2323DB91BB91F20D38D015E85112D038F6B6B5738FE352C1A80DBA57023",
        "AF4D2C6E62BE0FEC54F0271B9776FF061DD8392D9F51CF6AB1551D346679E24C",
        "0508DE44EE00BFB49ECE32C418AF1896391ABDE0F05B64F41BC9A2DFB589445B",
        "3F7415EA26F5DF5B14EA6D153256071A7A1AF9CE7B0970B7311CC463C7EA02C7",
        "4E8EE8F717754052198CA6D2D3AAA232E2461B4293C0D6F297E519CC778DE093",
        "141D7FC32AF7958A416F2661B37CF6F27BFB376FB5CE616AEAA27A82C7A04F74",
        "55A2D44103E56D5EC65496399C417987BA77730E6488FC60BA058D09FC3CAEE3",
        "D8F879D10419EDDC9FCDA6280718BE763F6BF12299E1F72DF3EA8AD8A8EB7F80",
        "3D107A0D540A4BC50C2F20835138D00B7E9738AD29B09C95D9A26F18E8A8AEB1",
        "56593D128A1B547B22F325AC8C032CFC14DEFAAF60D27D5FCF002496A8E80D14",
        "304C28314919ED32BF0AACCBE20B1C4AB88F5A46B3585EE09825946C8E74EF24",
        "A9C30AAD5ED07DBC8B0B0D2ACBA0285C511BDC86830AB78D49334FCFD15AD43A",
    )
}
