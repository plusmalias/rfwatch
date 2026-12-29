package com.rfwatch.core.cs.spy

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** The three fingerprints published lists use, worked out in one pass over the file. */
object ApkHasher {
    /** [keepGoing] is asked between blocks and should throw to stop: app files can be gigabytes. */
    fun hash(input: InputStream, keepGoing: () -> Unit = {}): ApkHashes {
        val digests = listOf("SHA-256", "SHA-1", "MD5").map { MessageDigest.getInstance(it) }
        val buffer = ByteArray(1 shl 18)
        while (true) {
            keepGoing()
            val n = input.read(buffer)
            if (n < 0) break
            digests.forEach { it.update(buffer, 0, n) }
        }
        return digests.map { hex(it.digest()) }.let { (sha256, sha1, md5) -> ApkHashes(sha256, sha1, md5) }
    }

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) { append(DIGITS[b.toInt() shr 4 and 15]); append(DIGITS[b.toInt() and 15]) }
    }

    private const val DIGITS = "0123456789ABCDEF"
}

/**
 * Remembers app file fingerprints between scans, because reading every app takes a while. Losing it only costs time,
 * so any trouble with the file means starting again. Holds no app names: keys are a hash of path, size and date.
 */
class ApkHashCache(private val file: File) {
    private var saved: Map<String, ApkHashes>? = null
    private val used = HashMap<String, ApkHashes>()
    private var wipes = 0

    /** Take one before reading, and hand it back to [put] and [save]: a scan still running during a wipe must not write its results back. */
    val ticket: Int @Synchronized get() = wipes

    /** [build]: changes with a system update. Built-in files all carry the same made-up date, so date alone can't show a change. */
    fun key(path: String, size: Long, modifiedMs: Long, build: String): String =
        ApkHasher.hex(MessageDigest.getInstance("SHA-256").digest("$path|$size|$modifiedMs|$build".toByteArray())).take(32)

    @Synchronized fun get(key: String): ApkHashes? {
        val known = saved ?: load().also { saved = it }
        return (used[key] ?: known[key])?.also { used[key] = it }
    }

    @Synchronized fun put(key: String, hashes: ApkHashes, ticket: Int) { if (ticket == wipes) used[key] = hashes }

    /** [complete]: every app was looked up, so anything unused belongs to an app that is gone. */
    @Synchronized fun save(complete: Boolean, ticket: Int) {
        if (ticket != wipes) return
        val keep = if (complete) used else (saved.orEmpty() + used)
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".new")
            temp.bufferedWriter().use { w ->
                w.write(HEADER + "\n")
                keep.forEach { (k, h) -> w.write("$k\t${h.sha256}\t${h.sha1}\t${h.md5}\n") }
            }
            if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
        }
        saved = keep.toMap()
        used.clear()
    }

    @Synchronized fun wipe() {
        wipes++
        saved = emptyMap(); used.clear()
        file.delete(); File(file.path + ".new").delete()
    }

    private fun load(): Map<String, ApkHashes> = runCatching {
        file.useLines { lines ->
            val rows = lines.iterator()
            if (!rows.hasNext() || rows.next() != HEADER) return@useLines emptyMap()
            buildMap {
                for (line in rows) {
                    val c = line.split('\t')
                    if (c.size == 4 && c[0].length == 32 && c[1].length == 64 && c[2].length == 40 && c[3].length == 32) put(c[0], ApkHashes(c[1], c[2], c[3]))
                }
            }
        }
    }.getOrDefault(emptyMap())

    private companion object { const val HEADER = "rfwatch-apk-hashes 1" }
}
