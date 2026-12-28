package com.rfwatch.app.scan

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Streaming SHA-256 of APK files with a (path, size, mtime) cache, pure JVM.
 *
 * - Reads in 64 KiB chunks, so a 2 GB game APK never lands in memory.
 * - Files larger than [maxBytes] are skipped (returns null): stalkerware APKs are a few MB, and
 *   hashing every multi-GB game on each scan would take minutes. The signer-certificate check
 *   still covers those packages.
 * - Unchanged files are served from the cache on re-scans.
 * Must be called off the main thread (AppScanner is invoked on Dispatchers.IO).
 */
class ApkHasher(private val maxBytes: Long = DEFAULT_MAX_BYTES) {
    private data class Key(val path: String, val size: Long, val mtime: Long)
    private val cache = ConcurrentHashMap<Key, String>()

    fun sha256(path: String?): String? {
        if (path.isNullOrEmpty()) return null
        val f = File(path)
        val size = f.length()
        if (size <= 0L || size > maxBytes || !f.canRead()) return null
        val key = Key(path, size, f.lastModified())
        cache[key]?.let { return it }
        val hex = runCatching { f.inputStream().use { sha256(it) } }.getOrNull() ?: return null
        cache[key] = hex
        return hex
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 512L * 1024 * 1024

        fun sha256(input: InputStream): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) md.update(buf, 0, n)
            }
            return toHex(md.digest())
        }

        fun toHex(bytes: ByteArray, upper: Boolean = false): String {
            val digits = if (upper) "0123456789ABCDEF" else "0123456789abcdef"
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) { val v = b.toInt() and 0xFF; sb.append(digits[v ushr 4]).append(digits[v and 0x0F]) }
            return sb.toString()
        }
    }
}

/** CellInfo sentinel handling (pure). CellInfo reports Integer.MAX_VALUE / Long.MAX_VALUE for unknown fields. */
object CellValues {
    const val UNAVAILABLE_INT = Int.MAX_VALUE
    const val UNAVAILABLE_LONG = Long.MAX_VALUE

    /**
     * Placeholder used when the modem reports no signal strength. [com.rfwatch.core.cs.cell.CellObservation.signalDbm]
     * is non-null, and passing Int.MAX_VALUE through made StingrayDetector flag the cell as
     * "implausibly strong" (a false IMSI-catcher alert). -140 dBm is below any usable cell signal,
     * so it can never trip the strong-signal heuristic.
     */
    const val UNKNOWN_DBM = -140

    fun int(v: Int): Int? = if (v == UNAVAILABLE_INT) null else v
    fun long(v: Long): Long? = if (v == UNAVAILABLE_LONG) null else v
    /** Int cell IDs (LTE CI, GSM/WCDMA CID) must be checked BEFORE widening to Long. */
    fun intAsLong(v: Int): Long? = int(v)?.toLong()
    fun dbm(v: Int): Int = if (v == UNAVAILABLE_INT || v == Int.MIN_VALUE || v > 0) UNKNOWN_DBM else v
}
