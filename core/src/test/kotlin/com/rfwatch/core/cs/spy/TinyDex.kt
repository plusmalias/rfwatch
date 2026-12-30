package com.rfwatch.core.cs.spy

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** Makes small dex files by hand, with only the tables the reader looks at. */
internal object TinyDex {
    class Built(val bytes: ByteArray, val stringIds: Int, val typeIds: Int, val classDefs: Int, val data: Int)

    fun descriptor(name: String) = ("L" + name.replace('.', '/') + ";").toByteArray()

    fun of(vararg names: String, version: String = "035") = build(names.map(::descriptor), version).bytes

    /** A dex with these strings and no classes at all. */
    fun text(vararg strings: String): ByteArray {
        val data = stringData(strings.map { it.toByteArray() })
        val at = 0x70 + 4 * strings.size
        val b = ByteBuffer.allocate(at + data.bytes.size).order(ByteOrder.LITTLE_ENDIAN)
        header(b, 0, "035", b.capacity(), 0x70, strings.size, 0x70, 0, 0, 0, 0, 0)
        data.offsets.forEachIndexed { i, o -> b.putInt(0x70 + 4 * i, at + o) }
        b.position(at); b.put(data.bytes)
        return b.array()
    }

    /** [dataFirst]: string data ahead of the class table, which a stream can't follow. */
    fun build(descriptors: List<ByteArray>, version: String = "035", dataFirst: Boolean = false): Built {
        val n = descriptors.size
        val header = if (version == "041") 0x78 else 0x70
        val data = stringData(descriptors)
        val strings = header
        val types = strings + 4 * n
        val dataAt = if (dataFirst) types + 4 * n else types + 36 * n
        val classes = if (dataFirst) dataAt + data.bytes.size else types + 4 * n
        val size = types + 36 * n + data.bytes.size
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        header(b, 0, version, size, header, n, strings, n, types, n, classes, size)
        for (i in 0 until n) {
            b.putInt(strings + 4 * i, dataAt + data.offsets[i])
            b.putInt(types + 4 * i, i)
            b.putInt(classes + 32 * i, i)
        }
        b.position(dataAt); b.put(data.bytes)
        return Built(b.array(), strings, types, classes, dataAt)
    }

    /**
     * Version 041 as R8 writes it: each dex has its own types and classes, and all share the string table and text of the last one
     * (or of the first, which no stream can follow).
     */
    fun container(dexes: List<List<String>>, stringsInFirst: Boolean = false): ByteArray {
        val all = dexes.flatten()
        val data = stringData(all.map(::descriptor))
        val shared = 4 * all.size + data.bytes.size
        val holder = if (stringsInFirst) 0 else dexes.lastIndex
        val sizes = dexes.mapIndexed { i, d -> 0x78 + 36 * d.size + if (i == holder) shared else 0 }
        val bases = sizes.runningFold(0, Int::plus)
        val total = bases.last()
        val b = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        val strings = bases[holder] + 0x78 + 36 * dexes[holder].size
        for (i in all.indices) b.putInt(strings + 4 * i, strings + 4 * all.size + data.offsets[i])
        b.position(strings + 4 * all.size); b.put(data.bytes)
        var string = 0
        dexes.forEachIndexed { d, names ->
            val types = bases[d] + 0x78
            val classes = types + 4 * names.size
            header(b, bases[d], "041", sizes[d], 0x78, all.size, strings, names.size, types, names.size, classes, total)
            for (i in names.indices) { b.putInt(types + 4 * i, string++); b.putInt(classes + 32 * i, i) }
        }
        return b.array()
    }

    private class Text(val bytes: ByteArray, val offsets: List<Int>)

    private fun stringData(items: List<ByteArray>): Text {
        val out = ByteArrayOutputStream()
        val at = items.map { s ->
            out.size().also {
                var n = s.size
                while (n > 0x7F) { out.write(n and 0x7F or 0x80); n = n ushr 7 }
                out.write(n); out.write(s); out.write(0)
            }
        }
        return Text(out.toByteArray(), at)
    }

    private fun header(
        b: ByteBuffer, base: Int, version: String, size: Int, header: Int,
        strings: Int, stringsAt: Int, types: Int, typesAt: Int, classes: Int, classesAt: Int, container: Int,
    ) {
        "dex\n$version\u0000".toByteArray().forEachIndexed { i, c -> b.put(base + i, c) }
        b.putInt(base + 32, size); b.putInt(base + 36, header); b.putInt(base + 40, 0x12345678)
        b.putInt(base + 56, strings); b.putInt(base + 60, stringsAt)
        b.putInt(base + 64, types); b.putInt(base + 68, typesAt)
        b.putInt(base + 96, classes); b.putInt(base + 100, classesAt)
        if (version == "041") { b.putInt(base + 112, container); b.putInt(base + 116, base) }
    }

    /** Made by d8 from four empty classes written for this test. */
    val FROM_D8_035: ByteArray = Base64.getDecoder().decode(
        "ZGV4CjAzNQCJ6XRTt5nyHAAa4bhACP2K0fHm3IHxfCicBQAAcAAAAHhWNBIAAAAAAAAAAOQEAAAZAAAAcAAAAAwAAADUAAAAAgAAAAQBAAACAAAAHAEAAAYA" +
        "AAAsAQAABAAAAFwBAADAAwAA3AEAAFgCAABgAgAAYwIAAGoCAABtAgAAiAIAALICAADWAgAA9gIAABkDAAAuAwAAQQMAAE4DAABiAwAAdgMAAIEDAACKAwAA" +
        "lAMAAJcDAACkAwAAsAMAALYDAAC5AwAAwAMAAMMDAAABAAAABAAAAAUAAAAGAAAABwAAAAgAAAAJAAAACgAAAAsAAAAMAAAADQAAABEAAAADAAAACgAAAAAA" +
        "AAARAAAACwAAAAAAAAABAAAAFwAAAAIAAAAXAAAAAQABAAAAAAACAAEAAAAAAAcAAQAAAAAACAABAAAAAAAIAAAAFQAAAAkAAQAAAAAAAQAAAAEAAAAJAAAA" +
        "AAAAAA8AAAAAAAAAfQQAAAAAAAACAAAAAQAAAAkAAAAAAAAAEAAAAAAAAACJBAAAAAAAAAcAAAAAAAAACQAAAAAAAAAOAAAAxAQAAJUEAAAAAAAACAAAAAEA" +
        "AAAJAAAAAAAAAA4AAADUBAAAnwQAAAAAAAABAAEAAQAAAFQCAAAEAAAAcBAFAAAADgABAAEAAQAAAFQCAAAEAAAAcBAFAAAADgABAAEAAQAAAFQCAAAEAAAA" +
        "cBAFAAAADgACAAEAAAAAAAAAAAADAAAAGgATABEAAAABAAEAAQAAAFQCAAAEAAAAcBAFAAAADgABAA4ABjxpbml0PgABSQAFSW5uZXIAAUwAGUxjb20vbWl4" +
        "cGFuZWwvYW5kcm9pZC9NcDsAKExjb20vbWl4cGFuZWwvYW5kcm9pZC9zZXNzaW9ucmVwbGF5L1JlYzsAIkxkYWx2aWsvYW5ub3RhdGlvbi9FbmNsb3NpbmdD" +
        "bGFzczsAHkxkYWx2aWsvYW5ub3RhdGlvbi9Jbm5lckNsYXNzOwAhTGRhbHZpay9hbm5vdGF0aW9uL01lbWJlckNsYXNzZXM7ABFMZGVtby9NYWluJEdyw7bD" +
        "n2U7ABFMZGVtby9NYWluJElubmVyOwALTGRlbW8vTWFpbjsAEkxqYXZhL2xhbmcvT2JqZWN0OwASTGphdmEvbGFuZy9TdHJpbmc7AAlNYWluLmphdmEAB01w" +
        "LmphdmEACFJlYy5qYXZhAAFWAAthY2Nlc3NGbGFncwAIY2Fmw6kgwIAgeAAEbmFtZQABcwAFdmFsdWUAAXgAngF+fkQ4eyJiYWNrZW5kIjoiZGV4IiwiY29t" +
        "cGlsYXRpb24tbW9kZSI6InJlbGVhc2UiLCJoYXMtY2hlY2tzdW1zIjpmYWxzZSwibWluLWFwaSI6MjEsInNoYS0xIjoiZmFjZWRmNDFiYmQyOGI1NjNkMWU5" +
        "ZTA5YzVmNzJkN2M1Y2E1OThkNSIsInZlcnNpb24iOiI4LjIuMi1kZXYifQACAwEWGAgCBAISBAgUFwICBQEWHAIYBhgHAAEBAAAAAIGABNwDAAEBAAEAAYGA" +
        "BPQDAAABAAKAgASMBAAAAQEDgYAEvAQEAaQEAAAAAgAAAGQEAABqBAAAAQAAAHMEAACwBAAAAAAAAAAAAAAAAAAAvAQAAAAAAAAAAAAAAAAAAA8AAAAAAAAA" +
        "AQAAAAAAAAABAAAAGQAAAHAAAAACAAAADAAAANQAAAADAAAAAgAAAAQBAAAEAAAAAgAAABwBAAAFAAAABgAAACwBAAAGAAAABAAAAFwBAAABIAAABQAAANwB" +
        "AAADIAAAAQAAAFQCAAACIAAAGQAAAFgCAAAEIAAAAwAAAGQEAAAAIAAABAAAAH0EAAADEAAAAgAAALAEAAAGIAAAAgAAAMQEAAAAEAAAAQAAAOQEAAA=",
    )

    /** The same with d8's container format switched on, and a class with letters outside ASCII. */
    val FROM_D8_041: ByteArray = Base64.getDecoder().decode(
        "ZGV4CjA0MQAc9kCpc6PqGUqM1w5c0xkDndxhsigMerk8BgAAeAAAAHhWNBIAAAAAAAAAAHgFAAAeAAAAeAAAAA0AAADwAAAAAwAAACQBAAADAAAASAEAAAcA" +
        "AABgAQAABQAAAJgBAAAAAAAAAAAAADwGAAAAAAAAlgIAAJ4CAACnAgAAqgIAALECAAC0AgAAzwIAAPkCAAAdAwAAPQMAAGADAACGAwAAmwMAAK4DAAC7AwAA" +
        "zwMAAOMDAADuAwAA9wMAAAEEAAAEBAAACAQAABUEAAAhBAAAJwQAAC4EAAAxBAAAOQQAAEAEAABDBAAAAgAAAAUAAAAGAAAABwAAAAgAAAAJAAAACgAAAAsA" +
        "AAAMAAAADQAAAA4AAAAPAAAAEwAAAAQAAAALAAAAAAAAABMAAAAMAAAAAAAAABQAAAAMAAAAkAIAAAEAAAAcAAAAAgAAABwAAAAHAAkAGgAAAAEAAQAAAAAA" +
        "AgABAAAAAAAHAAIAAAAAAAgAAQAAAAAACQABAAAAAAAJAAAAGQAAAAoAAQAAAAAAAQAAAAEAAAAKAAAAAAAAABEAAAAAAAAA2wQAAAAAAAACAAAAAQAAAAoA" +
        "AAAAAAAAEgAAAAAAAADnBAAAAAAAAAcAAAAAAAAACgAAAAAAAAAQAAAAQAUAAPMEAAAAAAAACAAAAAAAAAAKAAAAAAAAABAAAABYBQAAAAUAAAAAAAAJAAAA" +
        "AQAAAAoAAAAAAAAAEAAAAGgFAAAKBQAAAAAAAAIAAgABAAAAhAIAAAYAAABbAQIAcBAGAAAADgACAAEAAAAAAIkCAAADAAAAGgAWABEAAAABAAEAAQAAAIkC" +
        "AAAEAAAAcBAGAAAADgABAQAOAAEADgAAAAABAAAACQAGPGluaXQ+AAVHcsO2w59lAAFJAAVJbm5lcgABTAAZTGNvbS9taXhwYW5lbC9hbmRyb2lkL01wOwAo" +
        "TGNvbS9taXhwYW5lbC9hbmRyb2lkL3Nlc3Npb25yZXBsYXkvUmVjOwAiTGRhbHZpay9hbm5vdGF0aW9uL0VuY2xvc2luZ0NsYXNzOwAeTGRhbHZpay9hbm5v" +
        "dGF0aW9uL0lubmVyQ2xhc3M7ACFMZGFsdmlrL2Fubm90YXRpb24vTWVtYmVyQ2xhc3NlczsAJExkYWx2aWsvYW5ub3RhdGlvbi9NZXRob2RQYXJhbWV0ZXJz" +
        "OwARTGRlbW8vTWFpbiRHcsO2w59lOwARTGRlbW8vTWFpbiRJbm5lcjsAC0xkZW1vL01haW47ABJMamF2YS9sYW5nL09iamVjdDsAEkxqYXZhL2xhbmcvU3Ry" +
        "aW5nOwAJTWFpbi5qYXZhAAdNcC5qYXZhAAhSZWMuamF2YQABVgACVkwAC2FjY2Vzc0ZsYWdzAAhjYWbDqSDAgCB4AARuYW1lAAVuYW1lcwABcwAGdGhpcyQw" +
        "AAV2YWx1ZQABeABmfn5EOHsiYmFja2VuZCI6ImRleCIsImNvbXBpbGF0aW9uLW1vZGUiOiJkZWJ1ZyIsImhhcy1jaGVja3N1bXMiOmZhbHNlLCJtaW4tYXBp" +
        "IjozNCwidmVyc2lvbiI6IjguMi4zMyJ9AAIGAhUcAUQQgAAYHAEeAgMBGxgJAgQCFQQAFxcBAgQCFQQIFxcDAgUBGxwCGAcYCAABAQAAAACBgATsBAABAQAB" +
        "AAGBgATsBAABAQACkCACgIAEuAQAAAEAA4CABOwEAAABAQSBgATsBAUB1AQBAAAAqwQAAAIAAAC5BAAAvwQAAAIAAAC5BAAAyAQAAAEAAADRBAAAIAUAAAAA" +
        "AAABAAAAAAAAAAIAAAAYBQAALAUAAAAAAAAAAAAAAAAAADgFAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAEAAAAAAAAAAQAAAB4AAAB4AAAAAgAAAA0AAADwAAAA" +
        "AwAAAAMAAAAkAQAABAAAAAMAAABIAQAABQAAAAcAAABgAQAABgAAAAUAAACYAQAAASAAAAMAAAA4AgAAAyAAAAIAAACEAgAAARAAAAEAAACQAgAAAiAAAB4A" +
        "AACWAgAABCAAAAUAAACrBAAAACAAAAUAAADbBAAAAxAAAAQAAAAYBQAABiAAAAMAAABABQAAABAAAAEAAAB4BQAA",
    )
}
