package com.rfwatch.core.cs.spy

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** What came of looking through an app's files. [readFiles] and [unread] count dex files, or whole APKs that wouldn't open. */
data class TrackerFileRead(val classes: Int, val readFiles: Int, val unread: Int, val problem: DexProblem?)

/** Feeds the class and native library names in APK files to a [TrackerDb.Matcher]. Nothing is unpacked to storage or run. */
object TrackerFiles {
    private val DEX = Regex("classes([2-9]|[1-9][0-9]{1,3})?\\.dex")
    private const val MAX_DEX = 1000

    /**
     * Never throws for a bad file. [checkpoint] may throw to stop, and is called often. [memoryBytes]: the most memory one dex may
     * take, for its name tables or, in the rare case where it can't be streamed, for the whole file.
     */
    fun read(apks: List<File>, into: TrackerDb.Matcher, memoryBytes: Int = 32 shl 20, checkpoint: () -> Unit = {}): TrackerFileRead {
        var classes = 0; var read = 0; var unread = 0; var problem: DexProblem? = null
        fun failed(why: DexProblem) { unread++; if (problem == null) problem = why }
        for (apk in apks) {
            checkpoint()
            val zip = try { ZipFile(apk) } catch (_: IOException) { failed(DexProblem.READ_FAILED); continue }
            zip.use {
                val dexes = ArrayList<ZipEntry>()
                try {
                    for (entry in zip.entries()) {
                        val name = entry.name
                        if (name.startsWith("lib/") && name.endsWith(".so")) into.nativeLib(name.substringAfterLast('/'))
                        else if (DEX.matches(name)) dexes += entry
                    }
                } catch (_: IllegalArgumentException) {
                    // An entry name that isn't text.
                    failed(DexProblem.DAMAGED); return@use
                }
                if (dexes.size > MAX_DEX) { failed(DexProblem.TOO_BIG); return@use }
                for (entry in dexes) {
                    checkpoint()
                    val result = dex(zip, entry, into, memoryBytes, checkpoint)
                    classes += result.classes
                    if (result.problem == null) read++ else failed(result.problem)
                }
            }
        }
        return TrackerFileRead(classes, read, unread, problem)
    }

    private fun dex(zip: ZipFile, entry: ZipEntry, into: TrackerDb.Matcher, memoryBytes: Int, checkpoint: () -> Unit): DexRead {
        val limits = DexClassNames.Limits(tableBytes = memoryBytes.toLong())
        try {
            val first = zip.getInputStream(entry).use {
                DexClassNames.read(it, cheapSkip = entry.method == ZipEntry.STORED, limits = limits, checkpoint = checkpoint, onClass = into::className)
            }
            if (first.problem != DexProblem.OUT_OF_ORDER) return first
            if (entry.size !in 0..memoryBytes.toLong()) return first.copy(problem = DexProblem.TOO_BIG)
            val bytes = ByteArray(entry.size.toInt())
            var n = 0
            zip.getInputStream(entry).use {
                while (n < bytes.size) { checkpoint(); val got = it.read(bytes, n, minOf(bytes.size - n, 1 shl 16)); if (got <= 0) break; n += got }
            }
            return DexClassNames.read(ByteBuffer.wrap(bytes, 0, n), limits, checkpoint = checkpoint, onClass = into::className)
        } catch (_: IOException) {
            return DexRead(0, 0, DexProblem.READ_FAILED)
        } catch (_: OutOfMemoryError) {
            return DexRead(0, 0, DexProblem.TOO_BIG)
        }
    }

    /**
     * The answer for one app. Tracking code that was found is reported even if part of the app couldn't be read; finding nothing
     * counts only when every part was read. [hasCode]: the app says it has code, which some phones keep outside the APK.
     */
    fun answer(hits: List<TrackerHit>, files: TrackerFileRead, hasCode: Boolean): Reading<List<TrackerHit>> = when {
        hits.isNotEmpty() -> Reading.Read(hits)
        files.problem == DexProblem.READ_FAILED -> Reading.NotRead(WhyNot.FAILED, "The app's file couldn't be opened.")
        files.problem == DexProblem.TOO_BIG -> Reading.NotRead(WhyNot.FAILED, "The app's code is too big to read on this phone.")
        files.problem != null -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, "The app's code is packed in a way RF Watch can't read.")
        files.readFiles == 0 && hasCode -> Reading.NotRead(WhyNot.ANDROID_HIDES_IT, "This phone keeps the app's code outside its app file.")
        else -> Reading.Read(hits)
    }
}
