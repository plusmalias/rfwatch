package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.InstallInfo
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.TrackerDb
import com.rfwatch.core.cs.spy.TrackerHit
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TrackerScannerTest {

    @get:Rule val dir = TemporaryFolder()
    private val cacheFile by lazy { File(dir.root, "cache.tsv") }
    private val manifestReads = AtomicInteger()

    private fun scanner(
        lists: () -> TrackerDb = { TrackerDb.bundled },
        isInstalled: (String) -> Boolean = { true },
        manifest: (String) -> ManifestNames? = { ManifestNames(emptyList(), emptyList(), hasCode = true) },
    ) = TrackerScanner(cacheFile, { manifestReads.incrementAndGet(); manifest(it) }, isInstalled, lists)

    /** com.mixpanel.android.Mp, com.mixpanel.android.sessionreplay.Rec and two others, made by d8 from empty classes. */
    private val dex = Base64.getDecoder().decode(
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

    /** A dex with a header and no classes. */
    private val emptyDex = java.nio.ByteBuffer.allocate(0x70).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
        put("dex\n035\u0000".toByteArray()); putInt(32, 0x70); putInt(36, 0x70); putInt(40, 0x12345678)
    }.array()

    private fun apk(name: String, vararg entries: Pair<String, ByteArray>) = File(dir.root, name).also { f ->
        ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (path, bytes) -> z.putNextEntry(ZipEntry(path)); z.write(bytes) } }
    }

    private fun app(name: String, vararg apks: File, version: Long = 1, updated: Long = 1000) =
        AppProfile("com.$name", name, versionCode = version, install = InstallInfo(lastUpdateMs = updated), apkPaths = apks.map { it.path })

    private fun names(r: Reading<List<TrackerHit>>?) = (r as Reading.Read).value.map { it.id }.toSet()
    private val mixpanel = setOf("exodus-118", "rfw-mixpanel-replay")

    @Test fun findsTrackersAndRemembersThem() = runBlocking {
        val app = app("a", apk("a.apk", "classes.dex" to dex))
        assertEquals(mixpanel, names(scanner().scan(app)))
        assertEquals("a second scanner reads the saved result", mixpanel, names(scanner().scan(app)))
        assertEquals(1, manifestReads.get())
        scanner().scan(app.copy(versionCode = 2))
        assertEquals("an updated app is read again", 2, manifestReads.get())
        scanner().run { wipe(); assertFalse(cacheFile.exists()); scan(app) }
        assertEquals("so is everything after a wipe", 3, manifestReads.get())
    }

    @Test fun oneBadAppDoesNotAffectTheOthers() = runBlocking {
        val good = app("good", apk("good.apk", "classes.dex" to dex))
        val apps = listOf(
            good, app("gone", File(dir.root, "gone.apk")), app("noPath"), app("throws", apk("t.apk", "classes.dex" to dex)),
            app("broken", apk("b.apk", "classes.dex" to dex)),
            app("packed", apk("p.apk", "classes.dex" to ByteArray(50))), app("last", apk("l.apk", "classes.dex" to dex)),
        )
        val progress = java.util.Collections.synchronizedList(ArrayList<Int>())
        val result = scanner { if (it == "com.throws") error("Android fell over") else if (it == "com.broken") throw InternalError("jzentry == 0") else null }.scanAll(apps) { done, total -> assertEquals(7, total); progress += done }
        assertEquals(apps.map { it.packageName }, result.keys.toList())
        assertEquals((1..7).toList(), progress.sorted())
        assertEquals(mixpanel, names(result["com.good"]))
        assertEquals(mixpanel, names(result["com.last"]))
        fun why(name: String) = (result["com.$name"] as Reading.NotRead).why
        assertEquals(WhyNot.FAILED, why("gone"))
        assertEquals(WhyNot.FAILED, why("noPath"))
        assertEquals(WhyNot.FAILED, why("throws"))
        assertEquals("an Error, as Android 8 to 10 give for a damaged zip", WhyNot.FAILED, why("broken"))
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, why("packed"))
        assertTrue("failures aren't saved", !cacheFile.exists() || cacheFile.readText().let { "com.packed" !in it && "com.gone" !in it })
    }

    @Test fun anAppThatHidesItsCodeIsNotTrackerFree() = runBlocking {
        // One starter class in the open; the rest is unpacked when the app starts.
        val shell = app("shell", apk("s.apk", "classes.dex" to emptyDex))
        val parts = listOf("com.shell.Main", "com.shell.Settings", "com.shell.Sync")
        val r = scanner { ManifestNames(parts, emptyList(), hasCode = true) }.scan(shell)
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, (r as Reading.NotRead).why)
        assertFalse(cacheFile.exists() && "com.shell" in cacheFile.readText())
    }

    @Test fun findingNoneWithoutTheManifestProvesNothing() = runBlocking {
        val app = app("a", apk("a.apk", "classes.dex" to emptyDex))
        assertEquals(WhyNot.FAILED, (scanner { null }.scan(app) as Reading.NotRead).why)
        assertEquals(emptySet<String>(), names(scanner().scan(app)))
        // What was found still counts, but isn't kept: the next look may see more.
        val found = app("b", apk("b.apk", "classes.dex" to dex))
        assertEquals(mixpanel, names(scanner { null }.scan(found)))
        assertFalse("com.b" in cacheFile.readText())
    }

    @Test fun manifestHelpsWhenTheCodeIsPacked() = runBlocking {
        val names = ManifestNames(listOf("com.gimbal.android.BootReceiver"), listOf("com.google.android.gms.ads.APPLICATION_ID"), hasCode = true)
        val packed = app("p", apk("p.apk", "classes.dex" to ByteArray(50)))
        assertEquals(setOf("exodus-201", "exodus-312"), names(scanner { names }.scan(packed)))
        assertFalse("read only in part, so not saved", cacheFile.exists() && "com.p" in cacheFile.readText())
    }

    @Test fun anAppWithoutCode() = runBlocking {
        val icons = app("icons", apk("i.apk", "resources.arsc" to ByteArray(5)))
        assertEquals(emptySet<String>(), names(scanner { ManifestNames(emptyList(), emptyList(), hasCode = false) }.scan(icons)))
        assertEquals(WhyNot.ANDROID_HIDES_IT, (scanner().scan(icons.copy(packageName = "com.other")) as Reading.NotRead).why)
    }

    @Test fun aMissingListIsNeverNoneFound() = runBlocking {
        val broken = scanner(lists = { error("missing") })
        assertEquals(WhyNot.FAILED, (broken.scan(app("a", apk("a.apk", "classes.dex" to dex))) as Reading.NotRead).why)
        broken.wipe()
    }

    @Test fun aRemovedAppIsNotAFailure() = runBlocking {
        val gone = app("gone").copy(leftBehind = com.rfwatch.core.cs.spy.LeftBehind.REMOVED)
        assertEquals(WhyNot.NOT_ON_THIS_PHONE, (scanner().scan(gone) as Reading.NotRead).why)
    }

    @Test fun noUpdateTimeMeansNoSaving() = runBlocking {
        val app = app("a", apk("a.apk", "classes.dex" to dex), updated = 0)
        repeat(2) { assertEquals(mixpanel, names(scanner().scan(app))) }
        assertEquals(2, manifestReads.get())
    }

    @Test fun removedAppsAreForgotten() = runBlocking {
        val apk = apk("a.apk", "classes.dex" to dex)
        scanner().scanAll(listOf(app("a", apk), app("b", apk)))
        assertTrue("com.b" in cacheFile.readText())
        scanner(isInstalled = { it != "com.b" }).scan(app("a", apk))
        assertFalse("com.b" in cacheFile.readText())
    }

    @Test fun stoppingEndsTheScanAndSavesNothing() = runBlocking {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val apk = apk("a.apk", "classes.dex" to dex)
        val scanner = scanner { started.countDown(); stopped.await(); null }
        val job = async(kotlinx.coroutines.Dispatchers.Default) { scanner.scanAll(List(20) { app("a$it", apk) }) }
        started.await()
        job.cancel()
        stopped.countDown()
        job.cancelAndJoin()
        assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
        assertTrue("the rest weren't started", manifestReads.get() <= 2)
        assertFalse(cacheFile.exists())
    }

    @Test fun aWipeDuringAScanSticks() = runBlocking {
        val apk = apk("a.apk", "classes.dex" to dex)
        lateinit var scanner: TrackerScanner
        scanner = scanner { scanner.wipe(); null }
        assertEquals(mixpanel, names(scanner.scan(app("a", apk))))
        assertFalse(cacheFile.exists())
    }
}
