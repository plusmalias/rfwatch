package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TrackerFilesTest {

    @get:Rule val dir = TemporaryFolder()

    private fun apk(name: String, vararg entries: Pair<String, ByteArray>, stored: Boolean = false): File = dir.newFile(name).also { f ->
        ZipOutputStream(f.outputStream()).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path).apply {
                    if (stored) { method = ZipEntry.STORED; size = bytes.size.toLong(); crc = CRC32().run { update(bytes); value } }
                })
                zip.write(bytes)
            }
        }
    }

    private val gimbal = "com.gimbal.android.Beacon"
    private val clean = TinyDex.of("com.example.Main")

    private fun scan(vararg apks: File, hasCode: Boolean = true): Pair<TrackerFileRead, Reading<List<TrackerHit>>> {
        val m = TrackerDb.bundled.matcher("com.example")
        val r = TrackerFiles.read(apks.toList(), m)
        return r to TrackerFiles.answer(m.hits(), r, hasCode)
    }

    private fun names(r: Reading<List<TrackerHit>>) = (r as Reading.Read).value.map { it.name }

    @Test fun looksInEveryDexOfEverySplit() {
        for (stored in listOf(false, true)) {
            val base = apk("base$stored.apk", "classes.dex" to clean, "classes2.dex" to TinyDex.of(gimbal), "classes10.dex" to clean, stored = stored)
            val split = apk("split$stored.apk", "classes.dex" to TinyDex.of("com.cuebiq.cuebiqsdk.model.Collector"), "lib/arm64-v8a/libsentry.so" to ByteArray(3), stored = stored)
            val (read, answer) = scan(base, split)
            assertEquals(TrackerFileRead(4, 4, 0, null), read)
            assertEquals(listOf("Cuebiq", "Gimbal", "Sentry"), names(answer))
        }
    }

    @Test fun onlyRealCodeFilesAreRead() {
        val dex = TinyDex.of(gimbal)
        val (read, answer) = scan(apk("a.apk", "classes.dex" to clean, "assets/classes.dex" to dex, "classes1.dex" to dex, "classes02.dex" to dex, "xclasses.dex" to dex))
        assertEquals(1, read.readFiles)
        assertEquals(emptyList<String>(), names(answer))
    }

    @Test fun nothingFoundCountsOnlyWhenEverythingWasRead() {
        val (read, answer) = scan(apk("a.apk", "classes.dex" to clean, "classes2.dex" to "encrypted by a packer".toByteArray()))
        assertEquals(TrackerFileRead(1, 1, 1, DexProblem.NOT_DEX), read)
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, (answer as Reading.NotRead).why)
        // What was found still counts.
        val (_, partly) = scan(apk("b.apk", "classes.dex" to TinyDex.of(gimbal), "classes2.dex" to "encrypted".toByteArray()))
        assertEquals(listOf("Gimbal"), names(partly))
    }

    @Test fun codeKeptOutOfSightIsNotNothingFound() {
        val parts = List(8) { "com.example.Part$it" }
        fun answer(vararg classes: String, hasCode: Boolean = true): Reading<List<TrackerHit>> {
            val m = TrackerDb.bundled.matcher("com.example")
            parts.forEach(m::component)
            val r = TrackerFiles.read(listOf(apk("${classes.contentHashCode()}$hasCode.apk", "classes.dex" to TinyDex.of(*classes))), m)
            return TrackerFiles.answer(m.hits(), r, hasCode, m.codeIsElsewhere)
        }
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, (answer("com.example.Starter", "com.example.Part0") as Reading.NotRead).why)
        assertEquals("some may be old entries or features not downloaded", emptyList<String>(), names(answer("com.example.Part0", "com.example.Part1")))
        assertEquals("what was found still counts", listOf("Gimbal"), names(answer("com.example.Starter", gimbal)))
        assertEquals(emptyList<String>(), names(answer("com.example.Starter", hasCode = false)))
    }

    @Test fun filesThatWontOpen() {
        val notZip = dir.newFile("c.apk").apply { writeText("not a zip") }
        assertEquals(WhyNot.FAILED, (scan(notZip).second as Reading.NotRead).why)
        assertEquals(WhyNot.FAILED, (scan(File(dir.root, "gone.apk")).second as Reading.NotRead).why)
        // The bytes of the compressed dex are damaged, but the zip's own list is fine.
        val whole = apk("d.apk", "classes.dex" to TinyDex.of(*Array(500) { "com.example.Name$it" }))
        val bytes = whole.readBytes().also { for (i in 60..200) it[i] = 0x55 }
        val hurt = dir.newFile("e.apk").apply { writeBytes(bytes) }
        assertTrue(scan(hurt).second is Reading.NotRead)
    }

    @Test fun anAppWithoutCodeIsNotAFailure() {
        val icons = apk("a.apk", "resources.arsc" to ByteArray(10))
        assertEquals(emptyList<String>(), names(scan(icons, hasCode = false).second))
        assertEquals(WhyNot.ANDROID_HIDES_IT, (scan(icons, hasCode = true).second as Reading.NotRead).why)
    }

    @Test fun aDexThatCantBeStreamedIsReadFromMemory() {
        val names = List(4000) { TinyDex.descriptor("com.example.name$it") } + TinyDex.descriptor(gimbal)
        val apk = apk("a.apk", "classes.dex" to TinyDex.build(names, dataFirst = true).bytes)
        assertEquals(listOf("Gimbal"), names(scan(apk).second))
        val m = TrackerDb.bundled.matcher()
        assertEquals("but not past the memory limit", DexProblem.TOO_BIG, TrackerFiles.read(listOf(apk), m, memoryBytes = 200_000).problem)
        assertEquals("nor when only its tables are too big", DexProblem.TOO_BIG, TrackerFiles.read(listOf(apk), m, memoryBytes = 1000).problem)
    }

    @Test fun manyDexFilesCannotKeepThePhoneBusy() {
        val dex = TinyDex.of(*Array(2000) { "com.example.Name$it" })
        for (stored in listOf(false, true)) {
            val apk = apk("many$stored.apk", *Array(20) { "classes${if (it == 0) "" else "${it + 1}"}.dex" to dex }, stored = stored)
            fun read(appBytes: Long) = TrackerFiles.read(listOf(apk, apk), TrackerDb.bundled.matcher(), appBytes = appBytes)
            assertEquals(TrackerFileRead(80_000, 40, 0, null), read(100L * dex.size))
            val short = read(8L * dex.size)
            assertEquals("the limit is for all files of the app together", DexProblem.TOO_BIG, short.problem)
            assertTrue("$short", short.readFiles in 3..8)
        }
    }

    @Test fun namesThatOverlapCountEveryTime() {
        // 60 KB of text read as 2,000 names of up to 4,096 letters each: little to unpack, a lot to go through.
        val dex = TinyDex.build(List(2000) { "L$it;".toByteArray() } + ByteArray(60_000) { 'L'.code.toByte() }).let { d ->
            val b = java.nio.ByteBuffer.wrap(d.bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val long = b.getInt(d.stringIds + 4 * 2000)
            for (i in 0 until 2000) b.putInt(d.stringIds + 4 * i, long + 10 + i)
            d.bytes
        }
        val apk = apk("overlap.apk", *Array(20) { "classes${if (it == 0) "" else "${it + 1}"}.dex" to dex })
        val r = TrackerFiles.read(listOf(apk), TrackerDb.bundled.matcher(), appBytes = 20_000_000)
        assertEquals("each of the 20 holds 8 MB of names", DexProblem.TOO_BIG, TrackerFiles.read(listOf(apk), TrackerDb.bundled.matcher(), appBytes = 1_000_000).problem)
        assertTrue("$r", r.unread == 20)
    }

    @Test fun stopsWhenAsked() {
        class Cancelled : RuntimeException()
        var calls = 0
        val apk = apk("a.apk", "classes.dex" to clean, "classes2.dex" to clean)
        val r = runCatching { TrackerFiles.read(listOf(apk), TrackerDb.bundled.matcher()) { if (++calls == 3) throw Cancelled() } }
        assertTrue(r.exceptionOrNull() is Cancelled)
    }

    // ---- Cache ----

    private val db = TrackerDb.bundled
    private val copy = AppCopy("com.example", 7, 1_700_000_000_000, 1234)
    private val hits get() = listOf(db.byId("exodus-57")!!, db.byId("exodus-12")!!)

    @Test fun cacheRemembersOneCopyOfAnApp() {
        val file = File(dir.root, "cache.tsv")
        TrackerCache(file, db).apply { put(copy, hits, ticket); put(copy.copy(packageName = "com.none"), emptyList(), ticket); save() }
        val again = TrackerCache(file, db)
        assertEquals(hits, again.get(copy))
        assertEquals("nothing found is remembered too", emptyList<TrackerHit>(), again.get(copy.copy(packageName = "com.none")))
        for (other in listOf(copy.copy(versionCode = 8), copy.copy(updatedMs = 1), copy.copy(bytes = 1), copy.copy(packageName = "com.other"))) {
            assertEquals(null, again.get(other))
        }
    }

    @Test fun cacheIsDroppedWhenTheListsChange() {
        val file = File(dir.root, "cache.tsv")
        TrackerCache(file, db).apply { put(copy, hits, ticket); save() }
        val newer = TrackerDb.of(listOf("exodus-57\tCuebiq\tCuebiq\tlocation_broker\t5\tcom.cuebiq.\t\t\tSells.\tx".toByteArray()))
        assertEquals(null, TrackerCache(file, newer).get(copy))
    }

    @Test fun damagedCacheIsIgnored() {
        val file = File(dir.root, "cache.tsv")
        TrackerCache(file, db).apply { put(copy, hits, ticket); save() }
        file.appendText("com.half\t3\ncom.bad\tx\ty\tz\t\ncom.unknown\t1\t1\t1\tno-such-id\n")
        val again = TrackerCache(file, db)
        assertEquals(hits, again.get(copy))
        assertEquals("an id we don't know means scan again", null, again.get(AppCopy("com.unknown", 1, 1, 1)))
        file.writeBytes(ByteArray(500) { it.toByte() })
        assertEquals(null, TrackerCache(file, db).get(copy))
    }

    @Test fun wipeClearsEverythingEvenDuringAScan() {
        val file = File(dir.root, "cache.tsv")
        val cache = TrackerCache(file, db).apply { put(copy, hits, ticket); save() }
        val before = cache.ticket
        cache.wipe()
        assertEquals(false, file.exists())
        cache.put(copy, hits, before)
        cache.save()
        assertEquals("a scan that was still running writes nothing back", false, file.exists())
        assertEquals(null, cache.get(copy))
        cache.put(copy, hits, cache.ticket); cache.save()
        assertEquals(hits, TrackerCache(file, db).get(copy))
    }

    @Test fun uninstalledAppsAreForgotten() {
        val file = File(dir.root, "cache.tsv")
        TrackerCache(file, db).apply { put(copy, hits, ticket); put(copy.copy(packageName = "com.gone"), hits, ticket); keepOnly { it == "com.example" }; save() }
        assertTrue("com.gone" !in file.readText() && "com.example" in file.readText())
    }
}
