package com.rfwatch.core.cs.spy

import java.net.IDN
import java.security.MessageDigest

/** The bundled list could not be used. Show "couldn't check", never "nothing found". */
class IndicatorDbException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** [host] is the listed address that matched: the one asked about, or a parent of it. */
data class DomainMatch(val host: String, val family: FamilyInfo, val strength: MatchStrength, val source: String, val seen: String)

/**
 * Known spyware and malware, bundled with the app and read only on the phone. Built by tools/spyware/build_indicators.py.
 *
 * Every call throws [IndicatorDbException] when the list is missing or damaged, except [selfTest], which returns false.
 * The first call reads and checks about 1 to 2 MB, so make it off the main thread. Safe to call from several threads.
 */
object IndicatorDb {
    @Volatile private var loaded: IndicatorStore? = null

    private fun store(): IndicatorStore = loaded ?: synchronized(this) {
        // A failure is not remembered, so a later scan tries again.
        loaded ?: IndicatorStore.open(::resource).also { loaded = it }
    }

    private fun resource(name: String): ByteArray? =
        IndicatorDb::class.java.getResourceAsStream("/spyware/$name")?.use { it.readBytes() }

    /** Everything known about this app's name, certificates and file, strong matches first. An unread file hash is simply not looked up. */
    fun match(app: AppProfile): List<IndicatorMatch> = store().match(app)

    /** What the list holds that can match an app. Internet addresses are counted by [domainCount]. */
    fun info(): DbInfo = store().info

    fun domainCount(): Int = store().domainCount

    /** By name or alias, ignoring case. */
    fun family(name: String): FamilyInfo? = store().family(name)

    /** The family that uses this address or a parent of it. Shared hosts such as firebaseio.com are never in the list themselves. */
    fun matchDomain(host: String): FamilyInfo? = store().domain(host)?.family

    /** Like [matchDomain], with how sure it is: most addresses are old, and old ones get resold to honest people. */
    fun domainMatch(host: String): DomainMatch? = store().domain(host)

    /** Who the entries come from and on what terms, one paragraph each. Several licences ask for this to be shown. */
    fun notices(): List<String> = notices

    private val notices by lazy { resource("NOTICES.txt")?.let { String(it, Charsets.UTF_8).split("\n\n").map(String::trim).filter(String::isNotEmpty) }.orEmpty() }

    /** True when the list is undamaged and a planted record of every kind is found, and an unlisted one is not. */
    fun selfTest(): Boolean = try { store().selfTest() } catch (e: IndicatorDbException) { false }
}

/**
 * The list held as one byte array and searched in place; the format is described in build_indicators.py.
 * Only families are turned into objects, and only when first asked for.
 */
internal class IndicatorStore private constructor(private val bin: ByteArray, familyFile: ByteArray, sourceFile: ByteArray) {

    /** File order, shared with KINDS in build_indicators.py. */
    private enum class Table(val kind: IndicatorKind?, val hexLength: Int) {
        PKG(IndicatorKind.PACKAGE, 0), CERT_SHA1(IndicatorKind.CERT_SHA1, 40), CERT_SHA256(IndicatorKind.CERT_SHA256, 64),
        APK_SHA256(IndicatorKind.APK_SHA256, 64), APK_SHA1(IndicatorKind.APK_SHA1, 40), APK_MD5(IndicatorKind.APK_MD5, 32), DOMAIN(null, 0),
    }

    private class Hit(val family: Int, val source: Int, val strong: Boolean, val planted: Boolean, val seen: String)

    private val starts = IntArray(Table.entries.size)
    private val counts = IntArray(Table.entries.size)
    private val planted = IntArray(Table.entries.size)
    private val familyLines: List<String>
    private val sourceNames: List<String>
    private val builtOn: String

    init {
        fun bad(why: String): Nothing = throw IndicatorDbException("The bundled spyware list is damaged: $why")
        if (bin.size < HEADER + DIGEST || !bin.startsWith(MAGIC)) bad("not a list file")
        if (!sha256(bin, bin.size - DIGEST).contentEquals(bin.copyOfRange(bin.size - DIGEST, bin.size))) bad("checksum")
        if (u8(8) != KEY || u8(9) != RECORD || u16(10) != Table.entries.size) bad("unknown layout")
        builtOn = String(bin, 12, 10, Charsets.US_ASCII)
        if (!sha256(familyFile).contentEquals(bin.copyOfRange(22, 54))) bad("family list")
        if (!sha256(sourceFile).contentEquals(bin.copyOfRange(54, 86))) bad("source list")
        var at = HEADER
        for (t in Table.entries) {
            counts[t.ordinal] = i32(86 + t.ordinal * 8)
            planted[t.ordinal] = i32(90 + t.ordinal * 8)
            starts[t.ordinal] = at
            if (counts[t.ordinal] !in 0..(bin.size / RECORD) || planted[t.ordinal] !in 0..counts[t.ordinal]) bad("counts")
            at += counts[t.ordinal] * RECORD
        }
        if (at != bin.size - DIGEST) bad("length")
        familyLines = String(familyFile, Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        sourceNames = String(sourceFile, Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        if (counts.sum() - planted.sum() == 0) bad("empty")
    }

    private val families: List<FamilyInfo> by lazy {
        familyLines.map { line ->
            val c = line.split('\t')
            if (c.size != 8) throw IndicatorDbException("The bundled spyware list is damaged: family line")
            FamilyInfo(
                name = c[0],
                category = ThreatCategory.entries.firstOrNull { it.name.equals(c[1], true) } ?: ThreatCategory.OTHER,
                aliases = c[2].parts("; "), does = c[3].parts("; "), hides = c[4], soldAs = c[5], seen = c[6], refs = c[7].parts(" "),
            )
        }
    }

    /** First by real name, then by alias, so an alias never hides a family of that name. The planted family stays out. */
    private val byName: Map<String, FamilyInfo> by lazy {
        val out = HashMap<String, FamilyInfo>()
        val real = families.dropLast(1)
        real.forEach { out.putIfAbsent(it.name.lowercase(), it) }
        real.forEach { f -> f.aliases.forEach { out.putIfAbsent(it.lowercase(), f) } }
        out
    }

    val info: DbInfo by lazy {
        DbInfo(builtOn, Table.entries.filter { it.kind != null }.associate { it.kind!! to real(it) }, families.dropLast(1).distinctBy { it.name.lowercase() }.size)
    }
    val domainCount: Int get() = real(Table.DOMAIN)

    private fun real(t: Table) = counts[t.ordinal] - planted[t.ordinal]

    fun family(name: String): FamilyInfo? = byName[name.trim().lowercase()]

    fun match(app: AppProfile): List<IndicatorMatch> {
        val out = ArrayList<IndicatorMatch>()
        fun look(t: Table, value: String, addOn: Boolean = false) {
            val h = (if (t.hexLength == 0) find(t, nameKey(value)) else find(t, hexKey(value, t.hexLength))) ?: return
            if (!h.planted) out += IndicatorMatch(t.kind!!, value, families[h.family], if (h.strong && !addOn) MatchStrength.STRONG else MatchStrength.WEAK, sourceNames[h.source], h.seen, addOn)
        }
        fun files(h: ApkHashes, addOn: Boolean) {
            look(Table.APK_SHA256, h.sha256, addOn)
            look(Table.APK_SHA1, h.sha1, addOn)
            look(Table.APK_MD5, h.md5, addOn)
        }
        look(Table.PKG, app.packageName)
        app.certSha256.forEach { look(Table.CERT_SHA256, it) }
        app.certSha1.forEach { look(Table.CERT_SHA1, it) }
        app.hashes.valueOrNull()?.let { files(it, addOn = false) }
        // An add-on file can be a language pack or a shared library that honest apps carry too, so it is never enough alone.
        app.addOnHashes.valueOrNull().orEmpty().forEach { files(it, addOn = true) }
        return out.sortedBy { it.strength }
    }

    fun domain(host: String): DomainMatch? {
        var h = host.trim()
        // Addresses are listed in ASCII; one that can't be written that way can't be in the list. This also turns the full stops of other scripts into dots.
        if (h.any { it.code > 127 }) h = try { IDN.toASCII(h) } catch (e: IllegalArgumentException) { return null }
        h = h.trimEnd('.').lowercase()
        while ('.' in h) {
            val hit = find(Table.DOMAIN, nameKey(h))
            if (hit != null && !hit.planted) return DomainMatch(h, families[hit.family], if (hit.strong) MatchStrength.STRONG else MatchStrength.WEAK, sourceNames[hit.source], hit.seen)
            h = h.substringAfter('.')
        }
        return null
    }

    fun selfTest(): Boolean {
        if (!sha256(bin, bin.size - DIGEST).contentEquals(bin.copyOfRange(bin.size - DIGEST, bin.size))) return false
        val own = familyLines.lastIndex
        return Table.entries.all { t ->
            val value = when (t) {
                Table.PKG -> CANARY_PACKAGE
                Table.DOMAIN -> CANARY_DOMAIN
                else -> hex(MessageDigest.getInstance("SHA-512").digest("rfwatch self-test ${t.name.lowercase()}".toByteArray())).take(t.hexLength)
            }
            val key = if (t.hexLength == 0) nameKey(value) else hexKey(value.uppercase(), t.hexLength)
            val hit = find(t, key)
            val absent = key.copyOf().also { it[KEY - 1] = (it[KEY - 1] + 1).toByte() }
            hit != null && hit.planted && hit.strong && hit.family == own && find(t, absent) == null
        } && find(Table.PKG, nameKey(CANARY_WEAK))?.let { it.planted && !it.strong } == true
    }

    private fun find(t: Table, key: ByteArray): Hit? {
        var lo = 0
        var hi = counts[t.ordinal] - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val at = starts[t.ordinal] + mid * RECORD
            val c = compare(at, key)
            if (c == 0) {
                val bits = u16(at + KEY + 3)
                val year = bits shr 4 and 0x1FF
                val month = bits and 0xF
                val seen = if (year == 0) "" else "${2000 + year}" + if (month == 0) "" else "-" + month.toString().padStart(2, '0')
                val family = u16(at + KEY)
                val source = u8(at + KEY + 2)
                if (family >= familyLines.size || source >= sourceNames.size) throw IndicatorDbException("The bundled spyware list is damaged: record")
                return Hit(family, source, bits and 0x8000 != 0, bits and 0x4000 != 0, seen)
            }
            if (c < 0) lo = mid + 1 else hi = mid - 1
        }
        return null
    }

    private fun compare(at: Int, key: ByteArray): Int {
        for (i in 0 until KEY) {
            val d = u8(at + i) - (key[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return 0
    }

    private fun u8(at: Int) = bin[at].toInt() and 0xFF
    private fun u16(at: Int) = (u8(at) shl 8) or u8(at + 1)
    private fun i32(at: Int) = (u16(at) shl 16) or u16(at + 2)

    companion object {
        const val KEY = 10
        const val RECORD = 15
        private const val DIGEST = 32
        private const val HEADER = 86 + 7 * 8
        private val MAGIC = "RFWSPY1\n".toByteArray()
        const val CANARY_PACKAGE = "com.rfwatch.selftest.canary"
        const val CANARY_WEAK = "com.rfwatch.selftest.weak"
        const val CANARY_DOMAIN = "canary.selftest.invalid"

        fun open(read: (String) -> ByteArray?): IndicatorStore {
            fun file(name: String) = try { read(name) } catch (e: java.io.IOException) {
                throw IndicatorDbException("The bundled spyware list could not be read: $name", e)
            } ?: throw IndicatorDbException("The bundled spyware list is missing: $name")
            return IndicatorStore(file("indicators.bin"), file("families.tsv"), file("sources.tsv"))
        }

        private fun nameKey(name: String) = sha256(name.toByteArray()).copyOf(KEY)

        /** Upper or lower case, with or without colons. A hash of the wrong length is a bug in the reader, not "no match". */
        private fun hexKey(value: String, length: Int): ByteArray {
            val h = if (':' in value) value.replace(":", "") else value
            require(h.length == length && h.all { Character.digit(it, 16) >= 0 }) { "Not a $length digit hash" }
            return ByteArray(KEY) { ((Character.digit(h[it * 2], 16) shl 4) or Character.digit(h[it * 2 + 1], 16)).toByte() }
        }

        private fun sha256(bytes: ByteArray, length: Int = bytes.size): ByteArray =
            MessageDigest.getInstance("SHA-256").run { update(bytes, 0, length); digest() }

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        private fun ByteArray.startsWith(p: ByteArray) = size >= p.size && p.indices.all { this[it] == p[it] }
        private fun String.parts(sep: String) = if (isEmpty()) emptyList() else split(sep)
    }
}
