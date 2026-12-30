package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

class IndicatorDbTest {
    private val kinds = listOf("pkg", "cert_sha1", "cert_sha256", "apk_sha256", "apk_sha1", "apk_md5", "domain")
    private val hexLength = mapOf("cert_sha1" to 40, "cert_sha256" to 64, "apk_sha256" to 64, "apk_sha1" to 40, "apk_md5" to 32)

    private class Row(val kind: String, val value: String, val family: Int = 0, val strong: Boolean = true, val year: Int = 2025, val month: Int = 3, val planted: Boolean = false)

    private fun sha(alg: String, b: ByteArray) = MessageDigest.getInstance(alg).digest(b)
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun hash(seed: String, kind: String) = hex(sha("SHA-512", seed.toByteArray())).take(hexLength.getValue(kind))

    private val families = listOf(
        "SpyNote\trat\tSpyMax; CypherRat\tmessages; mic\tHides its icon\tSold online\t2016\thttps://example.org/a https://example.org/b",
        "Watcher\tparental\tSpyNote\t\t\t\t\t",
        "RF Watch self-test\tother\t\t\t\t\t\t",
    ).joinToString("\n", postfix = "\n").toByteArray()
    private val sources = "eset\nself-test\n".toByteArray()

    private val planted = kinds.map { k ->
        val v = when (k) { "pkg" -> IndicatorStore.CANARY_PACKAGE; "domain" -> IndicatorStore.CANARY_DOMAIN; else -> hash("rfwatch self-test $k", k) }
        Row(k, v, 2, planted = true)
    } + Row("pkg", IndicatorStore.CANARY_WEAK, 2, strong = false, planted = true)

    /** Writes the file from the description in build_indicators.py, separately from the Python that ships. */
    private fun encode(rows: List<Row>, fam: ByteArray = families, src: ByteArray = sources): ByteArray {
        val bytes = ByteArrayOutputStream()
        val o = DataOutputStream(bytes)
        o.write("RFWSPY1\n".toByteArray()); o.writeByte(10); o.writeByte(15); o.writeShort(7); o.write("2026-12-29".toByteArray())
        o.write(sha("SHA-256", fam)); o.write(sha("SHA-256", src))
        val all = rows + planted
        kinds.forEach { k -> o.writeInt(all.count { it.kind == k }); o.writeInt(all.count { it.kind == k && it.planted }) }
        kinds.forEach { k ->
            all.filter { it.kind == k }.map { r ->
                val key = if (k in hexLength) r.value.chunked(2).map { it.toInt(16).toByte() }.toByteArray() else sha("SHA-256", r.value.toByteArray())
                hex(key).take(20) to r
            }.sortedBy { it.first }.forEach { (key, r) ->
                o.write(key.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
                o.writeShort(r.family); o.writeByte(if (r.planted) 1 else 0)
                val seen = if (r.planted) 0 else ((r.year - 2000) shl 4) or r.month
                o.writeShort((if (r.strong) 0x8000 else 0) or (if (r.planted) 0x4000 else 0) or seen)
            }
        }
        o.write(sha("SHA-256", bytes.toByteArray()))
        return bytes.toByteArray()
    }

    private fun open(bin: ByteArray?, fam: ByteArray? = families, src: ByteArray? = sources) =
        IndicatorStore.open { mapOf("indicators.bin" to bin, "families.tsv" to fam, "sources.tsv" to src)[it] }

    private fun app(pkg: String = "org.example.none", sha256: String = "0".repeat(64), sha1: String = "0".repeat(40), md5: String = "0".repeat(32), c1: String? = null, c256: String? = null) =
        AppProfile(pkg, "x", certSha1 = listOfNotNull(c1), certSha256 = listOfNotNull(c256), hashes = Reading.Read(ApkHashes(sha256, sha1, md5)))

    private val sample = listOf(
        Row("pkg", "com.spy.One"), Row("pkg", "com.example.app", family = 1, strong = false, month = 0),
        Row("cert_sha1", hash("a", "cert_sha1")), Row("cert_sha256", hash("a", "cert_sha256")), Row("apk_sha256", hash("a", "apk_sha256")),
        Row("apk_sha1", hash("a", "apk_sha1")), Row("apk_md5", hash("a", "apk_md5")),
        Row("domain", "evil.example"), Row("domain", "bad-default-rtdb.firebaseio.com", strong = false),
    )

    @Test fun `finds every kind, whatever the case of the hash`() {
        val db = open(encode(sample))
        val m = db.match(app("com.spy.One", hash("a", "apk_sha256").uppercase(), hash("a", "apk_sha1"), hash("a", "apk_md5").uppercase(), hash("a", "cert_sha1").uppercase(), hash("a", "cert_sha256").uppercase()))
        assertEquals(IndicatorKind.entries.toSet(), m.map { it.kind }.toSet())
        assertTrue(m.all { it.strength == MatchStrength.STRONG && it.family.name == "SpyNote" && it.source == "eset" && it.seen == "2025-03" })
    }

    @Test fun `accepts hashes written with colons`() {
        val c = hash("a", "cert_sha256").uppercase().chunked(2).joinToString(":")
        assertEquals(1, open(encode(sample)).match(app(c256 = c)).size)
    }

    @Test fun `a weak row stays weak and comes after a strong one`() {
        val m = open(encode(sample)).match(app("com.example.app", sha256 = hash("a", "apk_sha256")))
        assertEquals(listOf(MatchStrength.STRONG, MatchStrength.WEAK), m.map { it.strength })
        assertEquals("2025", m[1].seen)
        assertEquals(ThreatCategory.PARENTAL, m[1].family.category)
    }

    @Test fun `package names are case sensitive, as on Android`() = assertTrue(open(encode(sample)).match(app("com.spy.one")).isEmpty())

    @Test fun `first, last and only records are found, and near misses are not`() {
        val low = "00000000000000000001" + "a".repeat(44)
        val high = "ffffffffffffffffffff" + "b".repeat(44)
        val many = List(501) { Row("apk_sha256", hash("n$it", "apk_sha256")) }
        val db = open(encode(many + Row("apk_sha256", low) + Row("apk_sha256", high) + Row("apk_md5", "f".repeat(31) + "e")))
        (many.map { it.value } + low + high).forEach { assertEquals(it, 1, db.match(app(sha256 = it)).size) }
        assertEquals(1, db.match(app(md5 = "f".repeat(31) + "e")).size)
        assertTrue(db.match(app(sha256 = "00000000000000000002" + "a".repeat(44))).isEmpty())
        assertTrue(db.match(app(sha256 = "fffffffffffffffffffe" + "b".repeat(44))).isEmpty())
        assertTrue(db.match(app(sha1 = "f".repeat(40))).isEmpty())
    }

    @Test fun `an earlier signer counts as well as the current one`() {
        val db = open(encode(sample))
        val a = AppProfile("org.example.none", "x", certSha256 = listOf(hash("new", "cert_sha256"), hash("a", "cert_sha256")), certSha1 = listOf(hash("new", "cert_sha1"), hash("a", "cert_sha1")))
        assertEquals(listOf(IndicatorKind.CERT_SHA256 to hash("a", "cert_sha256"), IndicatorKind.CERT_SHA1 to hash("a", "cert_sha1")), db.match(a).map { it.kind to it.value })
    }

    @Test fun `an unread file is not looked up but the rest still is`() {
        val a = AppProfile("com.spy.One", "x", hashes = Reading.NotRead(WhyNot.FAILED))
        assertEquals(listOf(IndicatorKind.PACKAGE), open(encode(sample)).match(a).map { it.kind })
    }

    @Test fun `a hash of the wrong length is an error, not a miss`() {
        val db = open(encode(sample))
        assertThrows(IllegalArgumentException::class.java) { db.match(app(c1 = "abc")) }
        assertThrows(IllegalArgumentException::class.java) { db.match(app(c256 = "g".repeat(64))) }
    }

    @Test fun `domains match exactly or by parent, never sideways or upwards`() {
        val db = open(encode(sample))
        assertEquals("evil.example", db.domain("a.b.EVIL.example.")?.host)
        // Pasted from Chinese or Japanese text: browsers read these full stops as dots.
        for (h in listOf("evil.example\u3002", "www\uFF0Eevil\u3002example", "evil.example\uFF61")) assertEquals(h, "evil.example", db.domain(h)?.host)
        assertNull(db.domain("notevil.example"))
        assertNull(db.domain("example"))
        assertNotNull(db.domain("bad-default-rtdb.firebaseio.com"))
        assertNull(db.domain("firebaseio.com"))
        assertNull(db.domain("other.firebaseio.com"))
        for (odd in listOf("", ".", "...", "1.2.3.4", "ex ample.com", "xn--", "ü".repeat(300) + ".com", IndicatorStore.CANARY_DOMAIN)) assertNull(odd, db.domain(odd))
    }

    @Test fun `families are found by name first, then alias`() {
        val db = open(encode(sample))
        val f = db.family(" spynote ")!!
        assertEquals(ThreatCategory.RAT, f.category)
        assertEquals(listOf("messages", "mic"), f.does)
        assertEquals(2, f.refs.size)
        assertEquals("SpyNote", db.family("CYPHERRAT")?.name)
        assertEquals(emptyList<String>(), db.family("Watcher")!!.does)
        assertNull(db.family("RF Watch self-test"))
        assertNull(db.family("nope"))
    }

    @Test fun `planted records pass the self-test but never show up in a scan or the counts`() {
        val db = open(encode(sample))
        assertTrue(db.selfTest())
        assertTrue(db.match(app(IndicatorStore.CANARY_PACKAGE, sha256 = hash("rfwatch self-test apk_sha256", "apk_sha256"))).isEmpty())
        assertEquals(7, db.info.total)
        assertEquals(2, db.domainCount)
        assertEquals(2, db.info.families)
        assertEquals("2026-12-29", db.info.builtOn)
    }

    @Test fun `any damaged byte is noticed`() {
        val good = encode(sample)
        for (i in good.indices) {
            val b = good.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertThrows("byte $i", IndicatorDbException::class.java) { open(b) }
        }
    }

    @Test fun `missing, short, empty and mixed-up files are failures`() {
        val good = encode(sample)
        val broken = listOf<() -> Any>(
            { open(null) }, { open(good, fam = null) }, { open(good, src = null) }, { open(ByteArray(0)) },
            { open(good.copyOf(good.size - 15)) }, { open(good + ByteArray(15)) }, { open(good, fam = "SpyNote\trat\n".toByteArray()) },
            { open(good, src = "other\n".toByteArray()) }, { open(encode(emptyList())) },
            { IndicatorStore.open { throw java.io.IOException("disk") } },
        )
        broken.forEachIndexed { i, f -> assertThrows("case $i", IndicatorDbException::class.java) { f() } }
    }

    // ---- the list that ships ----

    @Test fun `the shipped list opens, passes its self-test and holds every main kind`() {
        assertTrue(IndicatorDb.selfTest())
        val i = IndicatorDb.info()
        for (k in listOf(IndicatorKind.PACKAGE, IndicatorKind.CERT_SHA1, IndicatorKind.APK_SHA256)) assertTrue("$k", i.counts.getValue(k) > 500)
        assertTrue(i.total > 20_000 && IndicatorDb.domainCount() > 20_000 && i.families > 300)
        assertTrue(Regex("20\\d\\d-\\d\\d-\\d\\d").matches(i.builtOn))
    }

    @Test fun `the shipped list knows a published sample and leaves honest names alone`() {
        // Avast's UltimaSMS report, October 2021.
        val hash = "3ABE3B8B1FCD9649FB990988705AB03D7377F6006691D4CD29AF7E105FB8F22A"
        assertEquals("UltimaSMS", IndicatorDb.match(app(sha256 = hash)).single().family.name)
        for (p in listOf("com.whatsapp", "com.android.chrome", "org.thoughtcrime.securesms", "com.google.android.gms", "com.rfwatch.app")) {
            assertFalse(p, IndicatorDb.match(app(p)).any { it.strength == MatchStrength.STRONG })
        }
        for (h in listOf("google.com", "firebaseio.com", "github.io", "ddns.net", "co.uk", "play.google.com", "x.com", "raw.githubusercontent.com", "www.threatfabric.com")) assertNull(h, IndicatorDb.matchDomain(h))
    }

    /** The builder drops these by rule. A failure here means the bundled files are older than build_indicators.py: run it again. */
    @Test fun `hosts that strangers share point to nobody in the shipped list`() {
        for (h in listOf("in1.localto.net", "us4.localto.net", "ewr1.vultrobjects.com", "shop.ewr1.vultrobjects.com", "tcp.cloudpub.ru", "181.ip.ply.gg", "meek.azureedge.net")) assertNull(h, IndicatorDb.matchDomain(h))
    }

    @Test fun `every source in the shipped list is credited`() {
        val sources = IndicatorDb::class.java.getResourceAsStream("/spyware/sources.tsv")!!.use { String(it.readBytes()) }.lines().filter { it.isNotEmpty() && it != "self-test" }
        val notices = IndicatorDb.notices()
        assertTrue(sources.size > 40)
        for (s in sources) assertEquals(s, 1, notices.count { it.startsWith("[$s] ") && "https://" in it })
        for (licence in listOf("MIT", "BSD 2-Clause")) assertTrue(licence, notices.any { it.startsWith("For each source above marked $licence") })
    }

    @Test fun `500 apps are looked up in well under a second, from several threads`() {
        val apps = List(500) { app("com.app.n$it", hash("s$it", "apk_sha256"), hash("s$it", "apk_sha1"), hash("s$it", "apk_md5"), hash("c$it", "cert_sha1"), hash("c$it", "cert_sha256")) }
        val t0 = System.nanoTime()
        val db = IndicatorStore.open { n -> IndicatorDb::class.java.getResourceAsStream("/spyware/$n")!!.use { it.readBytes() } }
        val t1 = System.nanoTime()
        assertEquals(0, apps.sumOf { db.match(it).size })
        val t2 = System.nanoTime()
        println("IndicatorDb: open ${(t1 - t0) / 1_000_000.0} ms, 500 apps ${(t2 - t1) / 1_000_000.0} ms")
        assertTrue((t2 - t1) < 1_000_000_000)
        val hits = java.util.concurrent.atomic.AtomicInteger()
        val threads = List(8) { Thread { if (IndicatorDb.selfTest() && apps.all { a -> IndicatorDb.match(a).isEmpty() }) hits.incrementAndGet() } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(8, hits.get())
    }

    @Test fun `an add-on file that matches is never a sure match`() {
        val hash = "3ABE3B8B1FCD9649FB990988705AB03D7377F6006691D4CD29AF7E105FB8F22A"
        val a = app("com.example.app").copy(addOnHashes = Reading.Read(listOf(ApkHashes(hash, "0".repeat(40), "0".repeat(32)))))
        val m = IndicatorDb.match(a).single()
        assertEquals("UltimaSMS", m.family.name)
        assertTrue(m.addOn && m.strength == MatchStrength.WEAK)
        assertFalse(IndicatorDb.match(app(sha256 = hash)).single().addOn)
        assertTrue(IndicatorDb.match(a.copy(addOnHashes = Reading.NotRead(WhyNot.FAILED))).isEmpty())
    }
}
