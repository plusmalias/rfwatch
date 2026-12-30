package com.rfwatch.core.cs.spy

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.PriorityQueue

/** Why a dex file couldn't be read to the end. */
enum class DexProblem {
    NOT_DEX,
    /** A dex version newer than this reader knows. */
    NEWER_VERSION,
    /** Offsets, counts or names that can't be right. */
    DAMAGED,
    /** The file ends before its own header says it should. */
    TRUNCATED,
    TOO_BIG,
    /** Fine as a file, but its parts are in an order a stream can't follow. Read it from a buffer instead. */
    OUT_OF_ORDER,
    READ_FAILED,
}

/** [classes] names were handed over before [problem], if any, ended the reading. [dexes] is above 1 for a container (v041). */
data class DexRead(val classes: Int, val dexes: Int, val problem: DexProblem?) {
    /** Bytes of tables and names gone through, so a caller with many files can set a limit on all of them together. */
    var looked: Long = 0
        internal set
}

/**
 * Reads the names of the classes a dex file defines, straight from its tables. No code is loaded or run.
 *
 * App files are untrusted, so every offset and count is checked, work and memory are capped by [Limits], and a bad file ends in a
 * [DexProblem], never an exception. Parts are visited in file order, so a compressed dex can be read as it unpacks: only the name
 * tables (a few MB at most) are held in memory, not the file.
 *
 * Format: https://source.android.com/docs/core/runtime/dex-format . Versions 035 to 041. Version 041 can pack several dex files into
 * one container; its offsets count from the start of the container, and the files in it may share one string table.
 */
object DexClassNames {

    data class Limits(
        /** Largest file, unpacked. Guards against zip bombs; memory use doesn't depend on it. */
        val fileBytes: Long = 512L shl 20,
        /** All name tables of one file together. Real apps need a few MB. */
        val tableBytes: Long = 48L shl 20,
        /** All class names of one file together. */
        val nameBytes: Long = 256L shl 20,
        /** Dex files in one container. */
        val dexes: Int = 1024,
    )

    /**
     * Reads from a stream, front to back. [cheapSkip]: skipping costs nothing, as with a dex stored uncompressed.
     * [checkpoint] is called every 64 KB or so and may throw to stop. The caller closes [input].
     */
    fun read(
        input: InputStream,
        cheapSkip: Boolean = false,
        limits: Limits = Limits(),
        checkpoint: () -> Unit = {},
        onClass: (String) -> Unit,
    ): DexRead = Parser(StreamWindow(input, cheapSkip, checkpoint), limits, onClass).run()

    /** For [DexStrings]: every string instead of the class names. */
    internal fun text(input: InputStream, cheapSkip: Boolean, limits: Limits, checkpoint: () -> Unit, into: DexText): DexRead =
        Parser(StreamWindow(input, cheapSkip, checkpoint), limits, {}, into).run()

    internal fun text(dex: ByteBuffer, limits: Limits, checkpoint: () -> Unit, into: DexText): DexRead =
        Parser(BufferWindow(dex.duplicate(), checkpoint), limits, {}, into).run()

    /** Reads from memory or a mapped file, in any order. [dex] starts at its position 0; its position isn't moved. */
    fun read(
        dex: ByteBuffer,
        limits: Limits = Limits(),
        checkpoint: () -> Unit = {},
        onClass: (String) -> Unit,
    ): DexRead = Parser(BufferWindow(dex.duplicate(), checkpoint), limits, onClass).run()

    private const val WINDOW = 1 shl 16
    /** Far beyond any real class name, and well under [WINDOW]. */
    private const val MAX_NAME = 4096
    private const val HEADER = 0x70
    private const val HEADER_V41 = 0x78
    private const val LITTLE_ENDIAN = 0x12345678

    private class Stop(val why: DexProblem) : Exception(null, null, false, false)

    /** A sliding view of the file. */
    private abstract class Window(val checkpoint: () -> Unit) {
        val buf = ByteArray(WINDOW)
        var start = 0L
        var len = 0

        /** Index in [buf] of [pos], with [n] bytes following it. */
        fun need(pos: Long, n: Int): Int {
            if (reach(pos, n) < n) throw Stop(DexProblem.TRUNCATED)
            return (pos - start).toInt()
        }

        /** Tries to have [want] bytes from [pos] on; returns how many there are. Fewer only at the end of the file. */
        fun reach(pos: Long, want: Int): Int {
            if (pos < start || pos + want > start + len) { checkpoint(); move(pos) }
            return (start + len - pos).coerceIn(0, WINDOW.toLong()).toInt()
        }

        /** Makes the window start at [pos] and fills it. */
        protected abstract fun move(pos: Long)

        fun int(at: Int): Int =
            (buf[at].toInt() and 0xFF) or ((buf[at + 1].toInt() and 0xFF) shl 8) or
                ((buf[at + 2].toInt() and 0xFF) shl 16) or (buf[at + 3].toInt() shl 24)
    }

    private class BufferWindow(val file: ByteBuffer, checkpoint: () -> Unit) : Window(checkpoint) {
        override fun move(pos: Long) {
            start = pos
            len = (file.limit() - pos).coerceIn(0, WINDOW.toLong()).toInt()
            if (len > 0) { file.position(pos.toInt()); file.get(buf, 0, len) }
        }
    }

    private class StreamWindow(val input: InputStream, val cheapSkip: Boolean, checkpoint: () -> Unit) : Window(checkpoint) {
        override fun move(pos: Long) {
            if (pos < start) throw Stop(DexProblem.OUT_OF_ORDER)
            val end = start + len
            if (pos < end) {
                val from = (pos - start).toInt()
                buf.copyInto(buf, 0, from, len)
                len -= from
                start = pos
            } else {
                skip(pos - end)
                start = pos
                len = 0
            }
            while (len < buf.size) {
                val n = input.read(buf, len, buf.size - len)
                if (n <= 0) break
                len += n
            }
        }

        private fun skip(count: Long) {
            var left = count
            while (left > 0 && cheapSkip) { val n = input.skip(left); if (n <= 0) break; left -= n }
            // Unpacking in big pieces is much quicker than InflaterInputStream.skip, which goes 512 bytes at a time.
            while (left > 0) {
                checkpoint()
                val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (n <= 0) throw Stop(DexProblem.TRUNCATED)
                left -= n
            }
        }
    }

    /** Something to do once the reading reaches [at]. */
    private class Task(val at: Long, val run: () -> Unit)

    /** A table that may be shared by several dex files in a container, so it is read once. */
    private class Table { var ints: IntArray? = null; val waiting = ArrayList<(IntArray) -> Unit>() }

    /** [text]: when given, all strings go there and the classes aren't looked at. */
    private class Parser(val file: Window, val limits: Limits, val onClass: (String) -> Unit, val text: DexText? = null) {
        private val queue = PriorityQueue<Task>(compareBy { it.at })
        private val tables = HashMap<Triple<Long, Int, Int>, Table>()
        private val scanned = HashSet<Pair<Long, Int>>()
        private val name = CharArray(MAX_NAME)
        private var end = 0L
        private var tableBytes = 0L
        private var nameBytes = 0L
        private var classes = 0
        private var dexes = 0
        private var bad = false

        fun run(): DexRead {
            val problem = try {
                header(0)
                while (true) (queue.poll() ?: break).run()
                if (bad) DexProblem.DAMAGED else null
            } catch (e: Stop) {
                e.why
            } catch (e: IOException) {
                // Also what a corrupt zip entry gives.
                DexProblem.READ_FAILED
            }
            return DexRead(classes, dexes, problem).also { it.looked = tableBytes + nameBytes }
        }

        private fun header(base: Long) {
            if (file.reach(base, 8) < 8) throw Stop(if (base == 0L) DexProblem.NOT_DEX else DexProblem.TRUNCATED)
            val version = version((base - file.start).toInt()) ?: throw Stop(DexProblem.NOT_DEX)
            if (version < 35) throw Stop(DexProblem.NOT_DEX)
            if (version > 41) throw Stop(DexProblem.NEWER_VERSION)
            val container = version == 41
            val h = file.need(base, if (container) HEADER_V41 else HEADER)
            fun field(at: Int) = file.int(h + at)
            fun offset(at: Int) = field(at).toLong() and 0xFFFFFFFFL
            fun count(at: Int) = field(at).also { if (it < 0) throw Stop(DexProblem.DAMAGED) }

            val size = offset(32)
            if (field(40) != LITTLE_ENDIAN || offset(36) < (if (container) HEADER_V41 else HEADER) || size < offset(36)) throw Stop(DexProblem.DAMAGED)
            if (base == 0L) {
                end = if (container) offset(112) else size
                if (end > minOf(limits.fileBytes, Int.MAX_VALUE.toLong())) throw Stop(DexProblem.TOO_BIG)
            }
            if (container && offset(116) != base || base + size > end) throw Stop(DexProblem.DAMAGED)
            if (++dexes > limits.dexes) throw Stop(DexProblem.TOO_BIG)
            val next = base + size
            if (container && next < end) queue += Task(next) { header(next) }

            if (text != null) {
                val at = offset(60)
                val strings = count(56)
                // The dex files in a container share one table, which needs reading only once.
                if (strings > 0 && scanned.add(at to strings)) table(at, strings, 4) { sortStrings(it, text) }
                return
            }
            val types = count(64)
            val defined = count(96)
            // A class is a type and is defined once, and the format allows 65,535 types.
            if (types > 0xFFFF || defined > types) throw Stop(DexProblem.DAMAGED)
            if (defined == 0) return
            val dex = Dex()
            table(offset(60), count(56), 4) { dex.strings = it; resolve(dex) }
            table(offset(68), types, 4) { dex.types = it; resolve(dex) }
            table(offset(100), defined, 32) { dex.classes = it; resolve(dex) }
        }

        private fun version(at: Int): Int? {
            val b = file.buf
            if (b[at] != 'd'.code.toByte() || b[at + 1] != 'e'.code.toByte() || b[at + 2] != 'x'.code.toByte() ||
                b[at + 3] != '\n'.code.toByte() || b[at + 7] != 0.toByte()
            ) return null
            var v = 0
            for (i in 4..6) { val d = b[at + i] - '0'.code; if (d !in 0..9) return null; v = v * 10 + d }
            return v
        }

        private class Dex { var strings: IntArray? = null; var types: IntArray? = null; var classes: IntArray? = null }

        /** Queues the reading of the first int of each [stride]-byte row. */
        private fun table(offset: Long, count: Int, stride: Int, use: (IntArray) -> Unit) {
            if (offset + count.toLong() * stride > end) throw Stop(DexProblem.DAMAGED)
            val table = tables.getOrPut(Triple(offset, count, stride)) {
                Table().also { t ->
                    queue += Task(offset) {
                        val ints = ints(offset, count, stride)
                        t.ints = ints
                        t.waiting.forEach { it(ints) }
                        t.waiting.clear()
                    }
                }
            }
            table.ints?.let(use) ?: table.waiting.add(use)
        }

        private fun charge(bytes: Long) {
            tableBytes += bytes
            if (tableBytes > limits.tableBytes) throw Stop(DexProblem.TOO_BIG)
        }

        private fun ints(offset: Long, count: Int, stride: Int): IntArray {
            charge(count.toLong() * stride)
            // Grows as the data turns up, so a huge count in a tiny file costs nothing.
            var out = IntArray(minOf(count, 4096))
            for (i in 0 until count) {
                if (i == out.size) out = out.copyOf(minOf(count.toLong(), out.size * 2L).toInt())
                out[i] = file.int(file.need(offset + i.toLong() * stride, 4))
            }
            return out
        }

        /** Class to type to string, once all three tables are in. */
        private fun resolve(dex: Dex) {
            val strings = dex.strings ?: return
            val types = dex.types ?: return
            val defined = dex.classes ?: return
            // Counted as well: a thousand dex files in a container can share one table, but each needs a list of its own.
            charge(defined.size * 4L)
            val offsets = IntArray(defined.size)
            var n = 0
            for (type in defined) {
                val string = if (type in types.indices) types[type] else -1
                val offset = if (string in strings.indices) strings[string] else -1
                // Offsets fit in an Int because the file is under 2 GB.
                if (offset in 0 until end) offsets[n++] = offset else bad = true
            }
            offsets.sort(0, n)
            if (n > 0) queue += Task(offsets[0].toLong()) { names(offsets, n, 0) }
        }

        /** Sorts a copy, because the class names look strings up by their place in the table. */
        private fun sortStrings(table: IntArray, into: DexText) {
            charge(table.size * 4L)
            val offsets = IntArray(table.size)
            var n = 0
            for (offset in table) if (offset in 0 until end) offsets[n++] = offset else bad = true
            offsets.sort(0, n)
            if (n > 0) queue += Task(offsets[0].toLong()) { strings(offsets, n, 0, into) }
        }

        /** Hands over strings until something else in the file comes first. */
        private fun strings(offsets: IntArray, count: Int, from: Int, into: DexText) {
            var done = -1L
            for (i in from until count) {
                val at = offsets[i].toLong()
                // Strings never overlap in a real file. Going over the same bytes again and again could take for ever.
                if (at < done) continue
                if (i > from && (queue.peek()?.at ?: Long.MAX_VALUE) < at) {
                    queue += Task(at) { strings(offsets, count, i, into) }
                    return
                }
                done = string(at, into)
            }
        }

        /** Passes on the string at [at] piece by piece, so a long one takes no memory. Returns where it ends. */
        private fun string(at: Long, into: DexText): Long {
            val have = file.reach(at, 5)
            var pos = at
            // The length in characters: a ULEB128 of up to five bytes, which could pass for letters of the text.
            val first = (at - file.start).toInt()
            while (true) {
                val n = (pos - at).toInt()
                if (n >= have) throw Stop(DexProblem.TRUNCATED)
                pos++
                if (file.buf[first + n] >= 0 || n == 4) break
            }
            into.begin()
            while (true) {
                if (file.reach(pos, 1) == 0) throw Stop(DexProblem.TRUNCATED)
                val start = (pos - file.start).toInt()
                var p = start
                while (p < file.len && file.buf[p] != 0.toByte()) p++
                if (p > start) into.bytes(file.buf, start, p)
                nameBytes += p - start + 1
                if (nameBytes > limits.nameBytes) throw Stop(DexProblem.TOO_BIG)
                pos += p - start
                if (p < file.len) break
            }
            into.end()
            return pos + 1
        }

        /** Hands over names until something else in the file comes first. */
        private fun names(offsets: IntArray, count: Int, from: Int) {
            var i = from
            while (i < count) {
                val at = offsets[i].toLong()
                if (i > from && (queue.peek()?.at ?: Long.MAX_VALUE) < at) {
                    val rest = i
                    queue += Task(at) { names(offsets, count, rest) }
                    return
                }
                if (i == 0 || offsets[i] != offsets[i - 1]) {
                    val text = name(at)
                    if (text == null) bad = true else { classes++; onClass(text) }
                }
                i++
            }
        }

        /** "Lcom/foo/Bar;" in modified UTF-8 at [at], as "com.foo.Bar". Null when it isn't a class name. */
        private fun name(at: Long): String? {
            val have = file.reach(at, MAX_NAME + 8)
            val b = file.buf
            var p = (at - file.start).toInt()
            val stop = p + minOf(have, MAX_NAME + 8)
            val first = p
            // Skip the length in characters: a ULEB128 of up to five bytes.
            while (p < stop && b[p] < 0 && p - first < 4) p++
            p++
            var n = 0
            var ok = true
            while (true) {
                if (p >= stop) { if (have < MAX_NAME + 8) throw Stop(DexProblem.TRUNCATED); ok = false; break }
                val c = b[p].toInt() and 0xFF
                if (c == 0) break
                val char: Int
                if (c < 0x80) { char = c; p++ }
                else if (c and 0xE0 == 0xC0 && p + 1 < stop && isTail(b[p + 1])) {
                    char = (c and 0x1F shl 6) or (b[p + 1].toInt() and 0x3F); p += 2
                } else if (c and 0xF0 == 0xE0 && p + 2 < stop && isTail(b[p + 1]) && isTail(b[p + 2])) {
                    char = (c and 0x0F shl 12) or (b[p + 1].toInt() and 0x3F shl 6) or (b[p + 2].toInt() and 0x3F); p += 3
                } else { ok = false; break }
                if (n == MAX_NAME) { ok = false; break }
                name[n++] = when (char) { '/'.code -> '.'; '.'.code, 0 -> { ok = false; '?' }; else -> char.toChar() }
            }
            nameBytes += p - first
            if (nameBytes > limits.nameBytes) throw Stop(DexProblem.TOO_BIG)
            return if (ok && n > 2 && name[0] == 'L' && name[n - 1] == ';') String(name, 1, n - 2) else null
        }

        private fun isTail(b: Byte) = b.toInt() and 0xC0 == 0x80
    }
}
