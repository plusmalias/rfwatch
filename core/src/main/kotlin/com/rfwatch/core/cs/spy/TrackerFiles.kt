package com.rfwatch.core.cs.spy

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** What came of looking through an app's files. [readFiles] and [unread] count dex files, or whole APKs that wouldn't open. */
data class TrackerFileRead(val classes: Int, val readFiles: Int, val unread: Int, val problem: DexProblem?)

/**
 * Feeds the class and native library names in APK files to a [TrackerDb.Matcher], or the strings in their code to a [DexText].
 * Nothing is unpacked to storage or run.
 */
object TrackerFiles {
    private val DEX = Regex("classes([2-9]|[1-9][0-9]{1,3})?\\.dex")
    private const val MAX_DEX = 1000

    private val PACKED = Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, "The app's code is packed in a way RF Watch can't read.")

    /** All code of one app, unpacked. The biggest real apps have a few hundred MB. */
    private const val APP_BYTES = 1L shl 30

    /**
     * Never throws for a bad file. [checkpoint] may throw to stop, and is called often. [memoryBytes]: the most memory one dex may
     * take, for its name tables or, in the rare case where it can't be streamed, for the whole file. [appBytes]: the most to go
     * through for the whole app, because a small APK can unpack to hundreds of dex files that would keep a phone busy for an hour.
     */
    fun read(
        apks: List<File>, into: TrackerDb.Matcher, memoryBytes: Int = 32 shl 20, appBytes: Long = APP_BYTES, checkpoint: () -> Unit = {},
    ): TrackerFileRead = walk(apks, Names(into), memoryBytes, appBytes, checkpoint)

    /** The same for every string in the code. [TrackerFileRead.classes] stays 0. */
    fun readText(
        apks: List<File>, into: DexText, memoryBytes: Int = 32 shl 20, appBytes: Long = APP_BYTES, checkpoint: () -> Unit = {},
    ): TrackerFileRead = walk(apks, Strings(into), memoryBytes, appBytes, checkpoint)

    /** What is wanted from each dex, from a stream or, when its parts are out of order, from memory. */
    private interface Wanted {
        fun nativeLib(name: String) {}
        fun read(input: InputStream, cheapSkip: Boolean, limits: DexClassNames.Limits, checkpoint: () -> Unit): DexRead
        fun read(dex: ByteBuffer, limits: DexClassNames.Limits, checkpoint: () -> Unit): DexRead
    }

    private class Names(val into: TrackerDb.Matcher) : Wanted {
        override fun nativeLib(name: String) = into.nativeLib(name)
        override fun read(input: InputStream, cheapSkip: Boolean, limits: DexClassNames.Limits, checkpoint: () -> Unit) =
            DexClassNames.read(input, cheapSkip, limits, checkpoint, into::className)
        override fun read(dex: ByteBuffer, limits: DexClassNames.Limits, checkpoint: () -> Unit) = DexClassNames.read(dex, limits, checkpoint, into::className)
    }

    private class Strings(val into: DexText) : Wanted {
        override fun read(input: InputStream, cheapSkip: Boolean, limits: DexClassNames.Limits, checkpoint: () -> Unit) =
            DexStrings.read(input, cheapSkip, limits, checkpoint, into)
        override fun read(dex: ByteBuffer, limits: DexClassNames.Limits, checkpoint: () -> Unit) = DexStrings.read(dex, limits, checkpoint, into)
    }

    private fun walk(apks: List<File>, into: Wanted, memoryBytes: Int, appBytes: Long, checkpoint: () -> Unit): TrackerFileRead {
        var classes = 0; var read = 0; var unread = 0; var problem: DexProblem? = null
        val budget = Budget(appBytes)
        fun failed(why: DexProblem) { unread++; if (problem == null) problem = why }
        for (apk in apks) {
            checkpoint()
            val zip = try { ZipFile(apk) } catch (_: IOException) { failed(DexProblem.READ_FAILED); continue }
            zip.use {
                val dexes = ArrayList<ZipEntry>()
                try {
                    var n = 0
                    for (entry in zip.entries()) {
                        if (++n % 1024 == 0) checkpoint()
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
                    val result = dex(zip, entry, into, memoryBytes, budget, checkpoint)
                    classes += result.classes
                    if (result.problem == null) read++ else failed(result.problem)
                }
            }
        }
        return TrackerFileRead(classes, read, unread, problem)
    }

    private class Budget(var left: Long)

    /** Takes what is really unpacked off the [budget]. Skipping in an uncompressed file is free. */
    private class Counted(input: InputStream, val budget: Budget) : FilterInputStream(input) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) budget.left -= it }
    }

    private fun dex(zip: ZipFile, entry: ZipEntry, into: Wanted, memoryBytes: Int, budget: Budget, checkpoint: () -> Unit): DexRead {
        val whole = DexClassNames.Limits()
        fun limits() = budget.left.coerceAtLeast(0).let {
            whole.copy(fileBytes = minOf(whole.fileBytes, it), tableBytes = minOf(memoryBytes.toLong(), it), nameBytes = minOf(whole.nameBytes, it))
        }
        fun open() = Counted(zip.getInputStream(entry) ?: throw IOException("no data"), budget)
        try {
            val first = open().use {
                into.read(it, entry.method == ZipEntry.STORED, limits(), checkpoint)
            }
            budget.left -= first.looked
            if (first.problem != DexProblem.OUT_OF_ORDER) return first
            if (entry.size !in 0..minOf(memoryBytes.toLong(), budget.left)) return first.copy(problem = DexProblem.TOO_BIG)
            val bytes = ByteArray(entry.size.toInt())
            var n = 0
            open().use {
                while (n < bytes.size) { checkpoint(); val got = it.read(bytes, n, minOf(bytes.size - n, 1 shl 16)); if (got <= 0) break; n += got }
            }
            return into.read(ByteBuffer.wrap(bytes, 0, n), limits(), checkpoint)
                .also { budget.left -= it.looked }
        } catch (_: IOException) {
            return DexRead(0, 0, DexProblem.READ_FAILED)
        } catch (_: OutOfMemoryError) {
            return DexRead(0, 0, DexProblem.TOO_BIG)
        }
    }

    /**
     * The answer for one app. Tracking code that was found is reported even if part of the app couldn't be read; finding nothing
     * counts only when every part was read. [hasCode]: the app says it has code, which some phones keep outside the APK.
     * [codeIsElsewhere]: see [TrackerDb.Matcher.codeIsElsewhere].
     */
    fun answer(hits: List<TrackerHit>, files: TrackerFileRead, hasCode: Boolean, codeIsElsewhere: Boolean = false): Reading<List<TrackerHit>> =
        if (hits.isNotEmpty()) Reading.Read(hits) else notRead(files, hasCode, codeIsElsewhere) ?: Reading.Read(hits)

    /** Why these files don't show the whole app, or null when they do. */
    fun notRead(files: TrackerFileRead, hasCode: Boolean, codeIsElsewhere: Boolean = false): Reading.NotRead? = when {
        files.problem == DexProblem.READ_FAILED -> Reading.NotRead(WhyNot.FAILED, "The app's file couldn't be opened.")
        files.problem == DexProblem.TOO_BIG -> Reading.NotRead(WhyNot.FAILED, "The app's code is too big to read on this phone.")
        files.problem != null -> PACKED
        files.readFiles == 0 && hasCode -> Reading.NotRead(WhyNot.ANDROID_HIDES_IT, "This phone keeps the app's code outside its app file.")
        hasCode && codeIsElsewhere -> PACKED
        else -> null
    }
}
