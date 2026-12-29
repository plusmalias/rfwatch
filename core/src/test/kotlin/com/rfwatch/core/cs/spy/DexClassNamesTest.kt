package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

class DexClassNamesTest {

    private fun stream(bytes: ByteArray, limits: DexClassNames.Limits = DexClassNames.Limits()): Pair<DexRead, List<String>> {
        val names = ArrayList<String>()
        return DexClassNames.read(ByteArrayInputStream(bytes), limits = limits) { names += it } to names
    }

    private fun buffer(bytes: ByteArray): Pair<DexRead, List<String>> {
        val names = ArrayList<String>()
        return DexClassNames.read(ByteBuffer.wrap(bytes)) { names += it } to names
    }

    private fun both(bytes: ByteArray): Pair<DexRead, List<String>> =
        stream(bytes).also { assertEquals(it, buffer(bytes)) }

    private fun ByteArray.with(at: Int, value: Int) = copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(at, value) }

    @Test fun readsEveryVersionInUse() {
        for (v in listOf("035", "037", "038", "039", "040", "041")) {
            val (result, names) = both(TinyDex.of("com.foo.Bar", "com.foo.Bar\$Inner", "a", version = v))
            assertEquals(v, DexRead(3, 1, null), result)
            assertEquals(setOf("com.foo.Bar", "com.foo.Bar\$Inner", "a"), names.toSet())
        }
    }

    @Test fun readsFilesMadeByD8() {
        val expected = setOf("com.mixpanel.android.Mp", "com.mixpanel.android.sessionreplay.Rec", "demo.Main", "demo.Main\$Inner")
        val (old, oldNames) = both(TinyDex.FROM_D8_035)
        assertEquals(null, old.problem)
        assertEquals(expected, oldNames.toSet())
        val (container, names) = both(TinyDex.FROM_D8_041)
        assertEquals(null, container.problem)
        assertEquals(expected + "demo.Main\$Größe", names.toSet())
    }

    @Test fun readsAllDexFilesInAContainer() {
        val (result, names) = both(TinyDex.container(listOf(listOf("a.A", "a.B"), listOf("b.C"), listOf("c.D", "c.E"))))
        assertEquals(DexRead(5, 3, null), result)
        assertEquals(setOf("a.A", "a.B", "b.C", "c.D", "c.E"), names.toSet())
    }

    @Test fun aStreamSaysWhenItNeedsABuffer() {
        val shared = TinyDex.container(listOf(listOf("a.A"), listOf("b.B")), stringsInFirst = true)
        // Small files fit in one window, so push the parts further apart than that.
        val far = TinyDex.build(List(4000) { TinyDex.descriptor("com.example.name$it") }, dataFirst = true).bytes
        assertEquals(DexProblem.OUT_OF_ORDER, stream(far).first.problem)
        assertEquals(DexRead(4000, 1, null), buffer(far).first)
        assertEquals(DexRead(2, 2, null), buffer(shared).first)
    }

    @Test fun manyClassesCrossTheWindow() {
        val names = List(20_000) { "com.example.pack${it / 50}.SomeLongerClassName$it" }
        for (cheapSkip in listOf(false, true)) {
            val got = ArrayList<String>()
            val r = DexClassNames.read(ByteArrayInputStream(TinyDex.of(*names.toTypedArray())), cheapSkip) { got += it }
            assertEquals(DexRead(20_000, 1, null), r)
            assertEquals(names, got)
        }
    }

    @Test fun aStreamThatGivesOneByteAtATimeIsFine() {
        val slow = object : InputStream() {
            val inner = ByteArrayInputStream(TinyDex.of("com.foo.Bar", "x.Y"))
            override fun read() = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, minOf(1, len))
        }
        val names = ArrayList<String>()
        assertEquals(null, DexClassNames.read(slow) { names += it }.problem)
        assertEquals(listOf("com.foo.Bar", "x.Y"), names)
    }

    @Test fun modifiedUtf8() {
        fun name(vararg bytes: Int): Pair<DexRead, List<String>> =
            both(TinyDex.build(listOf("La/".toByteArray() + ByteArray(bytes.size) { bytes[it].toByte() } + ';'.code.toByte())).bytes)
        assertEquals(listOf("a.é"), name(0xC3, 0xA9).second)
        assertEquals(listOf("a.中"), name(0xE4, 0xB8, 0xAD).second)
        // A character outside the basic plane is two surrogates of three bytes each.
        assertEquals(listOf("a.\uD83D\uDE00"), name(0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x80).second)
        // Ordinary UTF-8's four-byte form, a stray tail, a cut-off pair and an encoded zero aren't names.
        for (bad in listOf(intArrayOf(0xF0, 0x9F, 0x98, 0x80), intArrayOf(0x80), intArrayOf(0xC3), intArrayOf(0xC0, 0x80))) {
            assertEquals(DexRead(0, 1, DexProblem.DAMAGED), name(*bad).first)
        }
    }

    @Test fun oneBadNameDoesNotHideTheOthers() {
        val bytes = TinyDex.build(listOf(TinyDex.descriptor("a.A"), "[I".toByteArray(), "Lb.B;".toByteArray(), TinyDex.descriptor("c.C"))).bytes
        val (result, names) = both(bytes)
        assertEquals(DexRead(2, 1, DexProblem.DAMAGED), result)
        assertEquals(listOf("a.A", "c.C"), names)
    }

    @Test fun badIndexesAndOffsetsAreSkipped() {
        val dex = TinyDex.build(listOf("a.A", "b.B").map(TinyDex::descriptor))
        for (at in listOf(dex.classDefs, dex.typeIds, dex.stringIds)) for (value in listOf(-1, 2, Int.MAX_VALUE, Int.MIN_VALUE)) {
            // String 2 doesn't exist, and offset 2 is inside the file's header, where there is no name.
            assertEquals("$at=$value", DexRead(1, 1, DexProblem.DAMAGED), both(dex.bytes.with(at, value)).first)
        }
    }

    @Test fun badHeaders() {
        val dex = TinyDex.of("a.A", "b.B")
        assertEquals(DexProblem.NOT_DEX, both(ByteArray(0)).first.problem)
        assertEquals(DexProblem.NOT_DEX, both("PK\u0003\u0004 not a dex file, just text that goes on".toByteArray()).first.problem)
        assertEquals(DexProblem.NOT_DEX, both(TinyDex.of("a.A", version = "0x5")).first.problem)
        assertEquals(DexProblem.NOT_DEX, both(TinyDex.of("a.A", version = "009")).first.problem)
        assertEquals(DexProblem.NEWER_VERSION, both(TinyDex.of("a.A", version = "042")).first.problem)
        assertEquals("swapped byte order", DexProblem.DAMAGED, both(dex.with(40, 0x78563412)).first.problem)
        // Counts and offsets of the string, type and class tables.
        for (field in listOf(56, 60, 64, 68, 96, 100)) for (value in listOf(-1, Int.MAX_VALUE, 0x40000000)) {
            assertEquals("$field=$value", DexProblem.DAMAGED, both(dex.with(field, value)).first.problem)
        }
        assertEquals("more classes than types", DexProblem.DAMAGED, both(dex.with(64, 1)).first.problem)
        assertEquals("no classes", DexRead(0, 1, null), both(dex.with(96, 0)).first)
    }

    @Test fun aFileCutAnywhereNeverReadsAsWhole() {
        for (whole in listOf(TinyDex.of("com.foo.Bar", "com.foo.Baz"), TinyDex.container(listOf(listOf("a.A"), listOf("b.B"))))) {
            for (n in 0 until whole.size) {
                val problem = both(whole.copyOf(n)).first.problem
                assertTrue("cut at $n: $problem", problem == DexProblem.TRUNCATED || problem == DexProblem.NOT_DEX && n < 8)
            }
        }
    }

    @Test fun hugeClaimsInTinyFilesCostNothing() {
        // Says it is 500 MB with 12 million strings and 65,535 classes, and is 200 bytes long.
        val lie = TinyDex.of("a.A").copyOf(200).with(32, 500 shl 20).with(56, 12_000_000).with(64, 0xFFFF).with(96, 0xFFFF)
        assertEquals(DexProblem.TRUNCATED, both(lie).first.problem)
        assertEquals("over 512 MB", DexProblem.TOO_BIG, both(lie.with(32, 600 shl 20)).first.problem)
        assertEquals("over 48 MB of tables", DexProblem.TOO_BIG, both(lie.with(56, 13_000_000)).first.problem)
    }

    @Test fun limitsHold() {
        val names = Array(3000) { "com.example.Name$it" }
        fun problem(l: DexClassNames.Limits) = stream(TinyDex.of(*names), l).first.problem
        assertEquals(null, problem(DexClassNames.Limits()))
        assertEquals(DexProblem.TOO_BIG, problem(DexClassNames.Limits(tableBytes = 100_000)))
        assertEquals(DexProblem.TOO_BIG, problem(DexClassNames.Limits(nameBytes = 10_000)))
        assertEquals(DexProblem.TOO_BIG, problem(DexClassNames.Limits(fileBytes = 1000)))
        val many = TinyDex.container(List(20) { listOf("a.A$it") })
        assertEquals(DexProblem.TOO_BIG, stream(many, DexClassNames.Limits(dexes = 10)).first.problem)
    }

    @Test fun dexFilesThatShareOneTableStillCountTowardsMemory() {
        val dexes = List(20) { listOf("a.A$it") } + listOf(List(2000) { "com.example.Name$it" })
        val bytes = TinyDex.container(dexes)
        val last = 20 * (0x78 + 36)
        // Every dex says the last one's types and classes are its own.
        for (i in 0 until 20) for (field in listOf(64, 68, 96, 100)) bytes.copyInto(bytes, i * (0x78 + 36) + field, last + field, last + field + 4)
        assertEquals(null, stream(bytes, DexClassNames.Limits(tableBytes = 300_000)).first.problem)
        assertEquals(DexProblem.TOO_BIG, stream(bytes, DexClassNames.Limits(tableBytes = 150_000)).first.problem)
    }

    @Test fun aContainerThatPointsAtItselfEnds() {
        val two = TinyDex.container(listOf(listOf("a.A"), listOf("b.B")))
        assertEquals("a size of nothing would loop for ever", DexProblem.DAMAGED, both(two.with(32, 0)).first.problem)
        assertEquals("a header that isn't where it says", DexProblem.DAMAGED, both(two.with(0x78 + 36 + 116, 0)).first.problem)
    }

    @Test fun overlongNamesAreSkipped() {
        val long = "a." + "x".repeat(5000)
        assertEquals(DexRead(1, 1, DexProblem.DAMAGED), both(TinyDex.of(long, "b.B")).first)
        val ok = "a." + "x".repeat(4000)
        assertEquals(listOf(ok), both(TinyDex.of(ok)).second)
    }

    @Test fun randomDamageNeverThrows() {
        val random = Random(7)
        val sources = listOf(TinyDex.FROM_D8_035, TinyDex.FROM_D8_041, TinyDex.container(listOf(listOf("a.A", "a.B"), listOf("b.C"))))
        repeat(20_000) {
            val bytes = sources[it % sources.size].copyOf()
            repeat(1 + random.nextInt(6)) { bytes[8 + random.nextInt(bytes.size - 8)] = random.nextInt(256).toByte() }
            val b = buffer(bytes)
            val s = stream(bytes)
            // A stream may give up where a buffer can go on, but never the other way round.
            if (s.first.problem != DexProblem.OUT_OF_ORDER) assertEquals(b.first.problem, s.first.problem)
        }
    }

    @Test fun readErrorsAreReportedAndStoppingIsNot() {
        val broken = object : InputStream() { override fun read(): Int = throw IOException("bad block") }
        assertEquals(DexRead(0, 0, DexProblem.READ_FAILED), DexClassNames.read(broken) {})
        class Cancelled : RuntimeException()
        val stopped = runCatching { DexClassNames.read(ByteArrayInputStream(TinyDex.of("a.A")), checkpoint = { throw Cancelled() }) {} }
        assertTrue(stopped.exceptionOrNull() is Cancelled)
    }
}
