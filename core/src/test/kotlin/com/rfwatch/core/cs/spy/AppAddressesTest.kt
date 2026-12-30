package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AppAddressesTest {

    @get:Rule val dir = TemporaryFolder()

    private fun apk(vararg entries: Pair<String, ByteArray>): File = dir.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b) } }
    }

    private val asked = ArrayList<String>()
    private fun hit(host: String, family: String, seen: String = "2026-01", strong: Boolean = true) =
        DomainMatch(host, FamilyInfo(family, ThreatCategory.STALKERWARE), if (strong) MatchStrength.STRONG else MatchStrength.WEAK, "test", seen)
    private val list = listOf(
        hit("evil.example", "Evil"), hit("older.example", "Evil", "2019"), hit("weak.example", "Evil", "2026-05", strong = false), hit("android.evil.so", "So"),
        hit("undated.example", "Undated", ""), hit("com.odd.example", "Odd"),
    ).associateBy { it.host }
    private fun look(h: String): DomainMatch? { asked += h; return h.lowercase().split('.').let { p -> p.indices.firstNotNullOfOrNull { list[p.drop(it).joinToString(".")] } } }

    private fun hosts(vararg text: String): List<String> = AppAddresses(::look).also { a ->
        assertEquals(null, DexStrings.read(java.nio.ByteBuffer.wrap(TinyDex.text(*text)), into = a).problem)
    }.hosts

    // ---- The real list

    @Test fun aListedAddressInAnAppFileIsFound() {
        for (text in listOf("https://everspy.xyz/api/v1", "everspy.xyz", "wss://push.EVERSPY.xyz:8443", "{\"a\":1,\"host\":\"everspy.xyz\"}", "x".repeat(70_000) + " everspy.xyz " + "y".repeat(70_000))) {
            val a = AppAddresses()
            val r = TrackerFiles.readText(listOf(apk("classes.dex" to TinyDex.of("com.example.Main"), "classes2.dex" to TinyDex.text("hello", text))), a)
            assertEquals(TrackerFileRead(0, 2, 0, null), r)
            assertEquals(text.take(40), listOf("everspy.xyz"), a.hosts)
        }
        val m = AppAddresses.matches(listOf("everspy.xyz"))!!.single()
        assertEquals("Everspy", m.family.name)
        assertEquals(MatchStrength.STRONG, m.strength)
        assertEquals(2026, m.lastSeenYear)
        assertEquals(false, m.veryOld)
        assertEquals(1, m.familiesInApp)
    }

    /** A limit we accept and say: only whole addresses in the code are seen, so an app that hides its address isn't cleared. */
    @Test fun anAddressThatIsSplitOrScrambledIsNotFound() {
        assertEquals(emptyList<String>(), AppAddresses().also {
            DexStrings.read(java.nio.ByteBuffer.wrap(TinyDex.text("everspy", ".xyz", "zyx.ypsreve", "ZXZlcnNweS54eXo=", "everspy%2Exyz")), into = it)
        }.hosts)
        val a = AppAddresses()
        TrackerFiles.readText(listOf(apk("classes.dex" to TinyDex.of("a.A"), "assets/c.txt" to "https://everspy.xyz".toByteArray(), "lib/arm64-v8a/libx.so" to "everspy.xyz".toByteArray())), a)
        assertEquals("not in the code", emptyList<String>(), a.hosts)
    }

    // ---- What counts as an address

    @Test fun findsAddressesInAnyText() {
        assertEquals(listOf("evil.example"), hosts("mail me@evil.example."))
        assertEquals(listOf("evil.example"), hosts("..evil.example-"))
        assertEquals(listOf("evil.example"), hosts("é evil.example中"))
        assertEquals("the end of a real address", listOf("android.evil.so"), hosts("android.evil.so"))
        assertEquals(emptyList<String>(), hosts("notevil.example", "example", "evil", "a".repeat(300) + ".evil.example", "evil.example.net"))
    }

    @Test fun anAddressAcrossTwoPiecesIsWhole() {
        val text = "see https://evil.example/x".toByteArray()
        for (cut in 0..text.size) {
            val a = AppAddresses(::look)
            a.begin(); a.bytes(text, 0, cut); a.bytes(text, cut, text.size); a.end()
            assertEquals("cut at $cut", listOf("evil.example"), a.hosts)
        }
        val broken = AppAddresses(::look)
        broken.begin(); broken.bytes("evil.exam".toByteArray(), 0, 9); broken.begin(); broken.bytes("ple".toByteArray(), 0, 3); broken.end()
        assertEquals("a string the file cut short isn't joined to the next", emptyList<String>(), broken.hosts)
    }

    @Test fun namesOfCodeAndFilesAreNotLookedUp() {
        hosts("com.odd.example", "java.lang.String", "androidx.core.app", "android.permission.CAMERA", "res/layout/main.xml", "data.json", "evil.example", "evil.example", "1.0")
        assertEquals("once each", listOf("evil.example"), asked)
        asked.clear()
        assertEquals("a full address is always looked up", listOf("com.odd.example"), hosts("https://com.odd.example/a.json"))
        asked.clear()
        hosts("android.hardware.camera", "google.odd.example")
        assertEquals("listed addresses can start like these", listOf("android.hardware.camera", "google.odd.example"), asked)
    }

    // ---- What is said about it

    @Test fun oneAddressPerFamilyStrongestAndNewestFirst() {
        assertEquals(listOf("evil.example", "undated.example"), hosts("older.example", "weak.example", "undated.example", "evil.example"))
        val m = AppAddresses.matches(listOf("undated.example", "older.example"), "2026-12-01", ::look)!!
        assertEquals(listOf("older.example" to 2019, "undated.example" to null), m.map { it.host to it.lastSeenYear })
        assertTrue(m.all { it.veryOld && it.familiesInApp == 2 })
        assertEquals("five years is not yet very old", false, AppAddresses.matches(listOf("older.example"), "2024-12-01", ::look)!!.single().veryOld)
        assertNull("no longer listed", AppAddresses.matches(listOf("evil.example", "gone.example"), "2026-12-01", ::look))
        assertEquals(emptyList<AddressMatch>(), AppAddresses.matches(emptyList()))
    }

    @Test fun badFilesSayWhy() {
        fun why(vararg f: File, appBytes: Long = 1L shl 30) = AppAddresses().let { TrackerFiles.notRead(TrackerFiles.readText(f.toList(), it, appBytes = appBytes), hasCode = true)?.why }
        assertEquals(WhyNot.FAILED, why(dir.newFile().apply { writeText("not a zip") }))
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, why(apk("classes.dex" to "packed by someone".toByteArray())))
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, why(apk("classes.dex" to TinyDex.text("a", "b").copyOf(124))))
        assertEquals(WhyNot.FAILED, why(apk("classes.dex" to TinyDex.text("x".repeat(500_000))), appBytes = 100_000))
        assertEquals("kept elsewhere by the phone", WhyNot.ANDROID_HIDES_IT, why(apk("resources.arsc" to ByteArray(4))))
        assertEquals(null, why(apk("classes.dex" to TinyDex.text("fine"))))
    }
}
