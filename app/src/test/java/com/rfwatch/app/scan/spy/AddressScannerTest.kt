package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.AddressMatch
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.DomainMatch
import com.rfwatch.core.cs.spy.FamilyInfo
import com.rfwatch.core.cs.spy.InstallInfo
import com.rfwatch.core.cs.spy.LeftBehind
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ThreatCategory
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AddressScannerTest {

    @get:Rule val dir = TemporaryFolder()
    private val saved by lazy { File(dir.root, "addresses") }

    /** Turns the bytes round, so that a plain file would show. The real encryption is tested in ScanMemoryTest. */
    private val seal = object : Seal {
        private fun turn(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x55).toByte() }
        override fun seal(plain: ByteArray) = turn(plain)
        override fun open(sealed: ByteArray) = turn(sealed)
        override fun forget() = Unit
        override fun isTransient(e: Throwable) = false
    }
    private fun savedText() = if (saved.exists()) seal.open(saved.readBytes()).decodeToString() else ""

    /** Files opened, counted by the question asked for each of them. */
    private val reads = AtomicInteger()
    private val lookUps = AtomicInteger()
    private var remember = true
    private var strong = true
    private fun list(builtOn: String = "2026-12-01", counts: String = "1") = AddressList(builtOn, counts) { h ->
        lookUps.incrementAndGet()
        if (h == "evil.example") DomainMatch(h, FamilyInfo("Evil", ThreatCategory.STALKERWARE), if (strong) MatchStrength.STRONG else MatchStrength.WEAK, "test", "2026") else null
    }

    private fun scanner(list: AddressList = list(), limitMs: Long = 60_000, nanoTime: () -> Long = { 0 }, hasCode: (String) -> Boolean? = { true }) =
        AddressScanner(SealedFile({ saved }, seal, sleep = {}), { remember }, { reads.incrementAndGet(); hasCode(it) }, { list }, nanoTime, limitMs)

    /** A dex with these strings and no classes. */
    private fun dex(vararg text: String): ByteArray {
        val data = ByteArrayOutputStream()
        val at = text.map { s -> data.size().also { data.write(s.length); data.write(s.toByteArray()); data.write(0) } }
        val start = 0x70 + 4 * text.size
        return ByteBuffer.allocate(start + data.size()).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("dex\n035\u0000".toByteArray()); putInt(32, capacity()); putInt(36, 0x70); putInt(40, 0x12345678); putInt(56, text.size); putInt(60, 0x70)
            at.forEachIndexed { i, o -> putInt(0x70 + 4 * i, start + o) }
            position(start); put(data.toByteArray())
        }.array()
    }

    private fun apk(name: String, vararg entries: Pair<String, ByteArray>) = File(dir.root, name).also { f ->
        ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (path, bytes) -> z.putNextEntry(ZipEntry(path)); z.write(bytes) } }
    }

    private val bad by lazy { apk("bad.apk", "classes.dex" to dex("https://evil.example/in")) }
    private val fine by lazy { apk("fine.apk", "classes.dex" to dex("https://good.example/in/and/on/and/on")) }
    private fun app(name: String, vararg apks: File, version: Long = 1, updated: Long = 1000) =
        AppProfile("com.$name", name, versionCode = version, install = InstallInfo(lastUpdateMs = updated), apkPaths = apks.map { it.path })

    private fun hosts(r: Reading<List<AddressMatch>>?) = (r as Reading.Read).value.map { it.host }
    private fun why(r: Reading<List<AddressMatch>>?) = (r as Reading.NotRead).why
    private fun AddressScanner.one(a: AppProfile) = runBlocking { scanAll(listOf(a)) }[a.packageName]

    @Test fun findsAddressesAndRemembersThem() {
        val a = app("a", bad); val b = app("b", fine)
        runBlocking { scanner().scanAll(listOf(a, b)) }.let { assertEquals(listOf("evil.example"), hosts(it["com.a"])); assertEquals(emptyList<String>(), hosts(it["com.b"])) }
        assertEquals(2, reads.get())
        assertFalse("sealed", "com.a" in saved.readText())
        assertTrue("only the address", savedText().endsWith("com.a\t1\t1000\t${bad.length()}\tevil.example") || "\tevil.example\n" in savedText())
        assertFalse("what it means isn't saved", "Evil" in savedText())
        runBlocking { scanner().scanAll(listOf(a, b)) }.let { assertEquals(listOf("evil.example"), hosts(it["com.a"])); assertEquals(emptyList<String>(), hosts(it["com.b"])) }
        assertEquals("nothing read again", 2, reads.get())
    }

    @Test fun aNewVersionIsReadAgain() {
        scanner().one(app("a", fine))
        assertEquals(listOf("evil.example"), hosts(scanner().one(app("a", bad))))
        scanner().one(app("a", bad, version = 2))
        scanner().one(app("a", bad, version = 2, updated = 2000))
        assertEquals(4, reads.get())
        repeat(2) { scanner().one(app("a", bad, updated = 0)) }
        assertEquals("no date, so no telling", 6, reads.get())
    }

    @Test fun aNewListDropsWhatWasSaved() {
        val a = app("a", bad)
        scanner().one(a)
        scanner(list(builtOn = "2027-01-01")).one(a)
        scanner(list(builtOn = "2027-01-01", counts = "2")).one(a)
        assertEquals(3, reads.get())
        assertEquals("evil.example is off the list", emptyList<String>(), hosts(scanner(AddressList("2027-01-01", "2") { null }).one(a)))
        assertEquals(4, reads.get())
    }

    @Test fun appsThatAreGoneAreForgotten() {
        runBlocking { scanner().scanAll(listOf(app("a", bad), app("b", fine))) }
        scanner().one(app("a", bad))
        assertFalse("com.b" in savedText())
    }

    @Test fun nothingIsSavedWhenRememberingIsOff() {
        remember = false
        val s = scanner()
        repeat(2) { assertEquals(listOf("evil.example"), hosts(s.one(app("a", bad)))) }
        assertFalse(saved.exists())
        assertEquals("nor kept in memory", 2, reads.get())
        remember = true
        s.one(app("a", bad))
        assertTrue(saved.exists())
        val t = scanner { remember = false; true }
        t.one(app("b", bad))
        assertFalse("switched off during the scan", "com.b" in savedText())
    }

    @Test fun aWipeDuringAScanSticks() {
        lateinit var s: AddressScanner
        s = scanner { s.wipe(); true }
        assertEquals(listOf("evil.example"), hosts(s.one(app("a", bad))))
        assertFalse(saved.exists())
        val plain = scanner()
        plain.one(app("a", bad))
        assertTrue(saved.exists())
        plain.wipe()
        assertFalse(saved.exists())
    }

    @Test fun badFilesAreNotReadAndDontStopTheRest() {
        val cut = File(dir.root, "cut.apk").apply { writeBytes(bad.readBytes().copyOf(60)) }
        val apps = listOf(
            app("cut", cut), app("gone", File(dir.root, "gone.apk")), app("packed", apk("p.apk", "classes.dex" to ByteArray(60) { 7 })),
            app("noPath"), app("throws", bad), app("half", apk("h.apk", "classes.dex" to dex("evil.example"), "classes2.dex" to ByteArray(9))), app("last", bad),
        )
        val r = runBlocking { scanner { if (it == "com.throws") throw InternalError("jzentry == 0") else true }.scanAll(apps) }
        assertEquals(WhyNot.FAILED, why(r["com.cut"]))
        assertEquals(WhyNot.FAILED, why(r["com.gone"]))
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, why(r["com.packed"]))
        assertEquals("not a failure of the scan", WhyNot.NOT_ON_THIS_PHONE, why(r["com.noPath"]))
        assertEquals(WhyNot.FAILED, why(r["com.throws"]))
        assertEquals("what was found still counts", listOf("evil.example"), hosts(r["com.half"]))
        assertEquals(listOf("evil.example"), hosts(r["com.last"]))
        assertEquals("only what was read whole is saved", listOf("com.last"), savedText().split('\n').drop(1).map { it.substringBefore('\t') })
        strong = false
        assertEquals("a weak one doesn't hide that the rest wasn't read", WhyNot.FORMAT_NOT_RECOGNISED, why(scanner().one(app("half", File(dir.root, "h.apk")))))
    }

    @Test fun ordinaryAppsWithoutCodeAreNotFailures() {
        val icons = app("icons", apk("i.apk", "resources.arsc" to ByteArray(5)))
        assertEquals(emptyList<String>(), hosts(scanner { false }.one(icons)))
        assertEquals("the phone keeps the code elsewhere", WhyNot.ANDROID_HIDES_IT, why(scanner { true }.one(app("moved", File(dir.root, "i.apk")))))
        assertEquals("code in the main file, none in the add-on", emptyList<String>(), hosts(scanner().one(app("split", fine, File(dir.root, "i.apk")))))
    }

    @Test fun removedAppsAreSkippedAndAddedOnesComeFirst() {
        val seen = java.util.Collections.synchronizedList(ArrayList<String>())
        val old = app("removed", bad).copy(leftBehind = LeftBehind.REMOVED)
        val system = (1..6).map { app("system$it", fine).copy(isSystem = true) }
        val progress = java.util.Collections.synchronizedList(ArrayList<Int>())
        // Two are read at a time, and either may be done first. So both wait here until the other has been started too.
        val firstTwo = CountDownLatch(2)
        val r = runBlocking { scanner { seen += it; firstTwo.countDown(); firstTwo.await(); true }.scanAll(system + app("updated", fine).copy(isSystem = true, isUpdatedSystem = true) + old + app("mine", bad)) { d, t -> assertEquals(8, t); progress += d } }
        assertFalse("com.removed" in r)
        assertEquals(8, r.size)
        assertEquals((1..8).toList(), progress.sorted())
        assertEquals(setOf("com.mine", "com.updated"), seen.take(2).toSet())
    }

    @Test fun appsItHasNoTimeForSaySo() {
        // The clock jumps past the limit as soon as the first two apps are done.
        val done = AtomicInteger()
        val apps = List(6) { app("a$it", bad) }
        val r = runBlocking { scanner(limitMs = 1000, nanoTime = { if (done.get() < 2) 0 else 2_000_000_000 }) { done.incrementAndGet(); true }.scanAll(apps) }
        assertEquals(6, r.size)
        assertTrue(r.values.any { it is Reading.Read })
        assertTrue(r.values.filterIsInstance<Reading.NotRead>().let { n -> n.size >= 3 && n.all { it.why == WhyNot.TIMED_OUT } })
        val before = reads.get()
        val again = runBlocking { scanner().scanAll(apps) }
        assertTrue("the next scan goes on from there", again.values.all { it is Reading.Read } && reads.get() - before == r.values.count { it is Reading.NotRead })
    }

    /** Two are read at a time. They must be the first two, so that a run that is cut short has done the ones that matter. */
    @Test fun theFirstAppsAreReadFirst() = runBlocking {
        repeat(20) { round ->
            val asked = java.util.Collections.synchronizedSet(HashSet<String>())
            val both = CountDownLatch(2); val goOn = CountDownLatch(1)
            val s = scanner { asked += it; both.countDown(); goOn.await(); true }
            val job = async(Dispatchers.Default) { s.scanAll(List(20) { app("r${round}x$it", bad) }) }
            both.await()
            val first = asked.toSet()
            goOn.countDown(); job.await()
            assertEquals(setOf("com.r${round}x0", "com.r${round}x1"), first)
        }
    }

    @Test fun stoppingSavesWhatWasDone() = runBlocking {
        val reached = CountDownLatch(1); val stopped = CountDownLatch(1); val firstDone = CountDownLatch(1)
        val s = scanner { if (it != "com.first") { reached.countDown(); stopped.await() }; true }
        val job = async(Dispatchers.Default) { s.scanAll(listOf(app("first", bad)) + List(20) { app("a$it", bad) }) { _, _ -> firstDone.countDown() } }
        reached.await()
        // Only the first app can finish: the others wait.
        firstDone.await()
        job.cancel(); stopped.countDown(); job.cancelAndJoin()
        assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
        assertTrue("com.first" in savedText())
        assertTrue("the rest weren't started", reads.get() <= 4)
    }

    @Test fun aSavedFileThatCantBeUsedIsReadAsNothing() {
        saved.writeBytes(ByteArray(300) { it.toByte() })
        assertEquals(listOf("evil.example"), hosts(scanner().one(app("a", bad))))
        assertTrue("com.a" in savedText())
    }
}
