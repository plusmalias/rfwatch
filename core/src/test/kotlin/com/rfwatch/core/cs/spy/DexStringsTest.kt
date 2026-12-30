package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

class DexStringsTest {

    private class Collect : DexText {
        val all = ArrayList<String>()
        private var now = ByteArrayOutputStream()
        override fun begin() { now = ByteArrayOutputStream() }
        override fun bytes(buf: ByteArray, from: Int, to: Int) = now.write(buf, from, to - from)
        override fun end() { all += now.toString("UTF-8") }
    }

    private fun stream(bytes: ByteArray, limits: DexClassNames.Limits = DexClassNames.Limits()) =
        Collect().let { DexStrings.read(ByteArrayInputStream(bytes), limits = limits, into = it) to it.all }

    private fun buffer(bytes: ByteArray) = Collect().let { DexStrings.read(ByteBuffer.wrap(bytes), into = it) to it.all }
    private fun both(bytes: ByteArray) = stream(bytes).also { assertEquals(it, buffer(bytes)) }
    private fun ByteArray.with(at: Int, value: Int) = copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(at, value) }

    @Test fun readsStringsOfADexWithoutClasses() {
        val text = arrayOf("https://evil.example/x", "", "é", "z".repeat(200_000) + " end.example")
        val (r, got) = both(TinyDex.text(*text))
        assertEquals(DexRead(0, 1, null), r)
        assertEquals(text.toList(), got)
        assertEquals("the class names of the same file", DexRead(0, 1, null), DexClassNames.read(ByteBuffer.wrap(TinyDex.text(*text))) {})
    }

    @Test fun aLengthThatIsALetterIsNotPartOfTheText() {
        for (n in listOf('a'.code, 'Z'.code, '0'.code, '.'.code)) assertEquals(listOf("x".repeat(n)), both(TinyDex.text("x".repeat(n))).second)
    }

    @Test fun readsRealFilesAndSharedTablesOnce() {
        val (old, text) = both(TinyDex.FROM_D8_035)
        assertEquals(null, old.problem)
        assertEquals(25, text.size)
        assertTrue("Ldemo/Main;" in text && "accessFlags" in text)
        assertEquals(null, both(TinyDex.FROM_D8_041).first.problem)
        val (c, shared) = both(TinyDex.container(listOf(listOf("a.A", "a.B"), listOf("b.C"), listOf("c.D"))))
        assertEquals(DexRead(0, 3, null), c)
        assertEquals(listOf("La/A;", "La/B;", "Lb/C;", "Lc/D;"), shared)
    }

    @Test fun aTableInAnyOrderIsRead() {
        val dex = TinyDex.text("one", "two", "three")
        val b = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
        val first = b.getInt(0x70); val last = b.getInt(0x78)
        assertEquals(listOf("one", "two", "three"), both(dex.with(0x70, last).with(0x78, first)).second)
    }

    @Test fun badFilesEndInAProblem() {
        val dex = TinyDex.text("one.example", "two.example")
        assertEquals(DexRead(0, 1, DexProblem.DAMAGED), both(dex.with(0x70, -1)).first)
        assertEquals(listOf("two.example"), both(dex.with(0x70, -1)).second)
        for (n in 0 until dex.size) assertTrue("cut at $n", both(dex.copyOf(n)).first.problem != null)
        assertEquals(DexProblem.TOO_BIG, stream(TinyDex.text("x".repeat(5000)), DexClassNames.Limits(nameBytes = 1000)).first.problem)
        assertEquals(DexProblem.TOO_BIG, stream(TinyDex.text(*Array(1000) { "x" }), DexClassNames.Limits(tableBytes = 5000)).first.problem)
    }

    @Test fun stringsInsideEachOtherAreNotReadOverAndOver() {
        // 5,000 entries that each start one byte further into the same long string.
        val n = 5000
        val dex = TinyDex.text(*Array(n) { if (it == n - 1) "y".repeat(100_000) else "" })
        val b = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
        val long = b.getInt(0x70 + 4 * (n - 1))
        for (i in 0 until n) b.putInt(0x70 + 4 * i, long + i)
        val (r, got) = both(dex)
        assertEquals(null, r.problem)
        assertEquals(1, got.size)
    }

    @Test fun randomDamageNeverThrows() {
        val random = Random(11)
        val sources = listOf(TinyDex.FROM_D8_035, TinyDex.FROM_D8_041, TinyDex.container(listOf(listOf("a.A", "a.B"), listOf("b.C"))), TinyDex.text("a.b", "c.d"))
        repeat(20_000) {
            val bytes = sources[it % sources.size].copyOf()
            repeat(1 + random.nextInt(6)) { bytes[8 + random.nextInt(bytes.size - 8)] = random.nextInt(256).toByte() }
            val s = stream(bytes).first
            val b = buffer(bytes).first
            if (s.problem != DexProblem.OUT_OF_ORDER) assertEquals(b.problem, s.problem)
        }
    }
}
