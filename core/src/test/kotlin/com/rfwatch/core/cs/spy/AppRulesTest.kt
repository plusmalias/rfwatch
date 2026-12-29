package com.rfwatch.core.cs.spy

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppRulesTest {
    private fun source(initiating: String?, installing: String? = initiating, kind: Int = 0, system: Boolean = false) =
        AppRules.installSource(InstallFacts(system, initiating, installing, kind))

    @Test fun `who started the install decides, not the name the computer gave`() {
        assertEquals(InstallSource.PLAY, source("com.android.vending"))
        assertEquals(InstallSource.COMPUTER, source("com.android.shell", "com.android.vending"))
        assertEquals(InstallSource.OTHER_STORE, source("com.aurora.store"))
        assertEquals(InstallSource.FILE, source("com.google.android.packageinstaller"))
        assertEquals(InstallSource.FILE, source("com.android.chrome", kind = 4))
        // Some other app, such as a dropper, put it there.
        assertEquals(InstallSource.FILE, source("com.flashlight.free"))
    }

    @Test fun `before Android 11 only the installer name exists`() {
        assertEquals(InstallSource.PLAY, source(null, "com.android.vending"))
        assertEquals(InstallSource.UNKNOWN, source(null, null))
        assertEquals(InstallSource.UNKNOWN, source("", " "))
    }

    @Test fun `an installer that has since been removed still leaves the file mark`() {
        assertEquals(InstallSource.FILE, source(null, null, kind = 4))
    }

    @Test fun `built in stays built in after a Play update`() {
        assertEquals(InstallSource.BUILT_IN, source("com.android.vending", system = true))
    }

    @Test fun `apps copied from an old phone have no known origin`() {
        assertEquals(InstallSource.UNKNOWN, source("com.sec.android.easyMover"))
    }

    @Test fun `an app that borrows a store's name is not a store`() {
        val facts = InstallFacts(false, "org.fdroid.fdroid", "org.fdroid.fdroid")
        assertEquals(InstallSource.FILE, AppRules.installSource(facts) { false })
        assertEquals(InstallSource.OTHER_STORE, AppRules.installSource(facts) { true })
    }

    @Test fun `the installer named is the one that put it there`() {
        assertEquals("com.android.shell", AppRules.installer(InstallFacts(false, "com.android.shell", "com.android.vending")))
        assertEquals("com.android.vending", AppRules.installer(InstallFacts(false, " ", "com.android.vending")))
        assertNull(AppRules.installer(InstallFacts(false, "", null)))
    }

    @Test fun `before Android 10 an app that may see the location may follow it`() {
        val asks = listOf("FINE", "BACKGROUND").map { "android.permission.ACCESS_${it}_LOCATION" }
        val fine = asks.take(1).toSet()
        assertEquals(asks.toSet(), AppRules.granted(asks, fine, 28))
        assertEquals(fine, AppRules.granted(asks, fine, 29))
        assertEquals(fine, AppRules.granted(asks.take(1), fine, 28))
        assertEquals(emptySet(), AppRules.granted(asks, emptySet(), 28))
    }

    @Test fun `a name is short, on one line and never blank`() {
        assertEquals("My App", AppRules.name(" My App ", "com.a"))
        assertEquals("Two lines", AppRules.name("Two\n\u0000 lines", "com.a"))
        for (blank in listOf(null, "", " ", "\u200B", "\u3164", "\u2800 \u00AD", "\u0007")) assertEquals("com.a", AppRules.name(blank, "com.a"))
        assertEquals(80, AppRules.name("x".repeat(5_000_000), "com.a").length)
        // Half of an emoji is not a letter.
        assertEquals("x".repeat(79), AppRules.name("x".repeat(79) + "\uD83D\uDE00", "com.a"))
        // This would turn the words after it backwards. Hidden letters stay, because they give a copycat away.
        assertEquals("elgooG", AppRules.name("\u202EelgooG", "com.a"))
        assertEquals("What\u200BsApp", AppRules.name("What\u200BsApp", "com.a"))
    }

    @Test fun `icon switched off is not the same as never having one`() {
        assertEquals(IconState.VISIBLE, AppRules.icon(listOf(IconPart(true, false), IconPart(false, true)), true))
        assertEquals(IconState.SWITCHED_OFF, AppRules.icon(listOf(IconPart(false, true)), true))
        // A spare icon that ships switched off and was never used.
        assertEquals(IconState.NONE, AppRules.icon(listOf(IconPart(false, false)), true))
        assertEquals(IconState.NONE, AppRules.icon(emptyList(), true))
        // The owner disabled the whole app: it isn't hiding.
        assertEquals(IconState.VISIBLE, AppRules.icon(listOf(IconPart(false, false)), false))
        // It hid its icon first, and was disabled later.
        assertEquals(IconState.SWITCHED_OFF, AppRules.icon(listOf(IconPart(false, true)), false))
    }

    @Test fun `current signer comes first, then earlier ones newest first`() {
        assertEquals(listOf("now", "mid", "old"), AppRules.signers(listOf("now"), listOf("old", "mid", "now")))
        assertEquals(listOf("a", "b"), AppRules.signers(listOf("a", "b"), emptyList()))
    }

    @Test fun `service types use the manifest words and ignore bits we don't know`() {
        assertEquals(setOf("location", "microphone"), AppRules.serviceTypes(8 or 128 or 4096))
        assertEquals(setOf("specialUse"), AppRules.serviceTypes(1 shl 30))
        assertEquals(emptySet(), AppRules.serviceTypes(0))
    }

    @Test fun `a short or filtered list is a failure, not a quiet phone`() {
        val phone = (1..200).map { "com.example.a$it" } + listOf("android", "me")
        assertNull(AppRules.listProblem(phone, 150, "me"))
        assertNotNull(AppRules.listProblem(emptyList(), 0, "me"))
        assertNotNull(AppRules.listProblem(listOf("android", "me", "com.example.a1"), 1, "me"))
        assertNotNull(AppRules.listProblem(phone - "android", 150, "me"))
        assertNotNull(AppRules.listProblem(phone, 0, "me"))
    }

    @Test fun `hashes match known values and can be stopped`() {
        val h = ApkHasher.hash("abc".byteInputStream())
        assertEquals("BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD", h.sha256)
        assertEquals("A9993E364706816ABA3E25717850C26C9CD0D89D", h.sha1)
        assertEquals("900150983CD24FB0D6963F7D28E17F72", h.md5)
        assertFailsWith<IllegalStateException> { ApkHasher.hash("abc".byteInputStream()) { error("stopped") } }
    }

    @Test fun `cache survives a restart, drops apps that are gone and shrugs off damage`() {
        val file = File.createTempFile("hashes", ".tsv").apply { deleteOnExit() }
        val h = ApkHasher.hash("abc".byteInputStream())
        val first = ApkHashCache(file)
        val a = first.key("/data/app/a/base.apk", 3, 1000, "b1")
        val b = first.key("/data/app/b/base.apk", 3, 1000, "b1")
        first.put(a, h, first.ticket); first.put(b, h, first.ticket); first.save(complete = true, first.ticket)
        val second = ApkHashCache(file)
        assertEquals(h, second.get(a))
        // Stopped part way: what wasn't reached yet is kept.
        second.save(complete = false, second.ticket)
        assertEquals(h, ApkHashCache(file).get(b))
        ApkHashCache(file).run { get(a); save(complete = true, ticket) }
        assertNull(ApkHashCache(file).get(b))
        // Same size and date after a system update is still a different file.
        assertNull(second.get(second.key("/data/app/a/base.apk", 3, 1000, "b2")))
        file.writeText("rfwatch-apk-hashes 1\nnot a row\n$a\tshort\n")
        assertNull(ApkHashCache(file).get(a))
        ApkHashCache(file).wipe()
        assertEquals(false, file.exists())
    }

    @Test fun `a scan that was running during a wipe writes nothing back`() {
        val file = File.createTempFile("hashes", ".tsv").apply { deleteOnExit() }
        val h = ApkHasher.hash("abc".byteInputStream())
        val (a, b, c) = listOf("A", "B", "C").map { it.repeat(32) }
        val cache = ApkHashCache(file)
        val before = cache.ticket
        cache.put(a, h, before)
        cache.wipe()
        cache.put(b, h, before)
        cache.save(complete = true, before)
        assertEquals(false, file.exists())
        // The next scan saves as usual, even if the old one ends after it began.
        cache.put(c, h, cache.ticket)
        cache.save(complete = true, before)
        cache.save(complete = true, cache.ticket)
        val saved = ApkHashCache(file)
        assertEquals(listOf(null, null, h), listOf(a, b, c).map(saved::get))
    }
}
