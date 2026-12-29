package com.rfwatch.core.cs.spy

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkFileTest {
    @get:Rule val folder = TemporaryFolder()

    private val p = "android.permission."
    private val mb = 1024L * 1024
    private val hashes = Reading.Read(ApkHashes("0".repeat(64), "0".repeat(40), "0".repeat(32)))

    private fun zip(vararg names: String): File = folder.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z -> names.forEach { z.putNextEntry(ZipEntry(it)); z.write(1); z.closeEntry() } }
    }

    // ---- Size and copying

    /** The app that holds the file doesn't have to say how big it is. */
    @Test fun aFileOfUnknownSizeCannotFillThePhone() {
        val mb = 1024L * 1024
        assertNull(ApkFile.refuse(null, 60 * mb))
        assertEquals(10 * mb, ApkFile.limit(60 * mb))
        assertEquals(ApkFile.NO_ROOM, ApkFile.overLimit(ApkFile.limit(60 * mb)))
        assertEquals(ApkFile.TOO_BIG, ApkFile.overLimit(ApkFile.limit(5_000 * mb)))
    }

    @Test fun refusesAFileThatSaysItIsTooBig() {
        assertNull(ApkFile.refuse(500 * mb, 5000 * mb))
        assertSame(ApkFile.TOO_BIG, ApkFile.refuse(500 * mb + 1, 5000 * mb))
    }

    @Test fun refusesWhenTheCopyWouldFillThePhone() {
        assertSame(ApkFile.NO_ROOM, ApkFile.refuse(100 * mb, 120 * mb))
        assertNull(ApkFile.refuse(100 * mb, 160 * mb))
        assertSame(ApkFile.NO_ROOM, ApkFile.refuse(null, 10 * mb))
        assertNull(ApkFile.refuse(-1, 60 * mb))
    }

    @Test fun copiesEveryByteUpToTheLimit() {
        val data = ByteArray(200_000) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(200_000L, ApkFile.copy(ByteArrayInputStream(data), out, limit = 200_000))
        assertArrayEquals(data, out.toByteArray())
    }

    @Test fun stopsAtTheLimitWhateverSizeWasClaimed() {
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        val out = ByteArrayOutputStream()
        assertNull(ApkFile.copy(endless, out, limit = 1_000_000))
        assertTrue(out.size() <= 1_000_000)
    }

    @Test fun copyingStopsWhenAsked() {
        var blocks = 0
        assertThrows(IllegalStateException::class.java) {
            ApkFile.copy(ByteArrayInputStream(ByteArray(1_000_000)), ByteArrayOutputStream()) { check(++blocks < 3) }
        }
        assertEquals(3, blocks)
    }

    // ---- Why a file was refused

    @Test fun tellsRefusedFilesApart() {
        assertSame(ApkFile.UNREADABLE, ApkFile.whyRefused(zip("AndroidManifest.xml", "classes.dex")))
        assertSame(ApkFile.IN_PIECES, ApkFile.whyRefused(zip("manifest.json", "base.apk", "config.arm64_v8a.APK")))
        assertSame(ApkFile.NOT_AN_APP, ApkFile.whyRefused(zip("word/document.xml")))
        assertSame(ApkFile.NOT_AN_APP, ApkFile.whyRefused(folder.newFile().apply { writeText("%PDF-1.7") }))
        assertSame(ApkFile.UNREADABLE, ApkFile.whyRefused(folder.newFile().apply { writeText("PK and then rubbish") }))
        assertSame(ApkFile.NOT_AN_APP, ApkFile.whyRefused(File(folder.root, "gone.apk")))
    }

    // ---- The profile

    @Test fun nothingInAFileIsEverOnOrGranted() {
        val a = ApkFile.profile(
            ApkFacts(
                "com.example.spy", label = "Sync", requested = listOf(p + "RECORD_AUDIO", p + "PACKAGE_USAGE_STATS", p + "SYSTEM_ALERT_WINDOW", " "),
                services = listOf(DeclaredService(p + "BIND_ACCESSIBILITY_SERVICE"), DeclaredService(p + "BIND_NOTIFICATION_LISTENER_SERVICE"), DeclaredService(null)),
                receiverPermissions = setOf(p + "BIND_DEVICE_ADMIN"),
            ),
            hashes,
        )
        assertEquals(emptySet<String>(), a.granted)
        assertEquals(setOf(p + "RECORD_AUDIO", p + "PACKAGE_USAGE_STATS", p + "SYSTEM_ALERT_WINDOW"), a.requested)
        assertEquals(Power.entries.toSet(), a.powers.keys)
        assertEquals(
            setOf(Power.ACCESSIBILITY, Power.NOTIFICATIONS, Power.DEVICE_ADMIN, Power.USAGE_ACCESS, Power.OVERLAY),
            a.powers.filterValues { it == PowerState.AVAILABLE }.keys,
        )
        assertTrue(a.powers.values.none { it == PowerState.ON || it == PowerState.UNKNOWN })
        assertEquals(InstallSource.FILE, a.install.source)
        assertEquals("Sync", a.label)
        assertEquals(hashes, a.hashes)
    }

    @Test fun fingerprintsCertificatesTheWayListsWriteThem() {
        val a = ApkFile.profile(ApkFacts("a.b", signers = listOf("abc".toByteArray(), ByteArray(0))), hashes)
        assertEquals("BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD", a.certSha256.first())
        assertEquals("A9993E364706816ABA3E25717850C26C9CD0D89D", a.certSha1.first())
        assertEquals(2, a.certSha256.size)
    }

    @Test fun aLabelCannotPlayTricks() {
        fun label(raw: String?) = ApkFile.profile(ApkFacts("a.b", label = raw), hashes).label
        assertEquals("a.b", label(null))
        assertEquals("a.b", label(" \u200B\n "))
        assertEquals("gpj.exe", label("\u202Egpj.exe\u0000"))
        assertEquals(80, label("x".repeat(5000)).length)
        assertEquals("a" + "\u0301".repeat(8) + "b", label("a" + "\u0301".repeat(70) + "b"))
        assertEquals("กี่ บั๊ก नमस्ते", label("กี่ บั๊ก नमस्ते"))
    }

    @Test fun startingWithThePhoneNeedsBothThePermissionAndTheReceiver() {
        val boot = walk("receiver" to null, "intent-filter" to null, "action" to "android.intent.action.BOOT_COMPLETED")
        val asks = listOf(p + "RECEIVE_BOOT_COMPLETED")
        fun atBoot(requested: List<String>, w: ManifestWalk?) = ApkFile.profile(ApkFacts("a.b", requested = requested, manifest = w), hashes).selfStart.atBoot
        assertTrue(atBoot(asks, boot))
        assertTrue(!atBoot(emptyList(), boot))
        assertTrue(!atBoot(asks, ManifestWalk()))
        assertTrue(atBoot(asks, null)) // manifest not walked: the permission is all there is to go on
    }

    @Test fun readsServiceTypesAndJobs() {
        val s = ApkFile.profile(ApkFacts("a.b", services = listOf(DeclaredService(p + "BIND_JOB_SERVICE", 8), DeclaredService(null, 128))), hashes).selfStart
        assertEquals(setOf("location", "microphone"), s.serviceTypes)
        assertTrue(s.declaresJobs)
    }

    @Test fun theBundledListAndTheScorerCanJudgeAPickedFile() {
        fun matches(f: ApkFacts) = IndicatorDb.match(ApkFile.profile(f, hashes))
        fun verdict(f: ApkFacts) = SpyScorer.assess(ApkFile.profile(f, hashes), matches(f), AppIdentity(), nowMs = 0)
        val asks = listOf(p + "INTERNET", p + "RECORD_AUDIO", p + "READ_SMS")
        val listed = ApkFacts("com.serv.services", requested = asks, manifest = ManifestWalk())
        assertEquals("NoviSpy", matches(listed).first().family.name)
        assertEquals(VerdictLevel.KNOWN_SPYWARE, verdict(listed).level)
        // Nothing is switched on in a file, so the scorer has little to go on and the page has to say so itself.
        assertTrue(verdict(ApkFacts("com.example.unlisted", requested = asks)).level != VerdictLevel.KNOWN_SPYWARE)
    }

    @Test fun pastedLinksAreCheckedAgainstTheBundledList() {
        val r = LinkCheck.check("Parcel held: hxxps://example[.]com/a", IndicatorDb::matchDomain)
        assertEquals(LinkVerdict.NOT_LISTED, r.links.single().verdict)
    }

    // ---- Icons

    /** Opens the tags inside each other, then closes them. */
    private fun ManifestWalk.nest(vararg tags: Pair<String, String?>, enabled: Boolean = true) = apply {
        val open = ArrayList<String>()
        for ((tag, name) in tags) {
            open(tag, name, enabled)
            if (tag == "action" || tag == "category") close(tag) else open += tag
        }
        open.reversed().forEach(::close)
    }

    private fun walk(vararg tags: Pair<String, String?>, enabled: Boolean = true) = ManifestWalk().nest(*tags, enabled = enabled)

    private val main = "action" to "android.intent.action.MAIN"
    private val launcher = "category" to "android.intent.category.LAUNCHER"

    @Test fun findsAnIcon() {
        assertEquals(IconState.VISIBLE, walk("activity" to ".Main", "intent-filter" to null, main, launcher).icon)
        assertEquals(IconState.VISIBLE, walk("activity-alias" to ".Alias", "intent-filter" to null, main, launcher).icon)
    }

    @Test fun noIconWhenTheManifestHasNone() {
        assertEquals(IconState.NONE, ManifestWalk().icon)
        assertEquals(IconState.NONE, walk("activity" to ".Main", "intent-filter" to null, main).icon)
        assertEquals(IconState.NONE, walk("activity" to ".Main", "intent-filter" to null, main, launcher, enabled = false).icon)
        // A television icon shows nowhere on a phone.
        assertEquals(IconState.NONE, walk("activity" to ".Main", "intent-filter" to null, main, "category" to "android.intent.category.LEANBACK_LAUNCHER").icon)
        // <queries> names other apps' icons, not its own.
        assertEquals(IconState.NONE, walk("queries" to null, "intent" to null, main, launcher).icon)
    }

    @Test fun mainAndLauncherMustBeInOneFilter() {
        val w = ManifestWalk()
        w.open("activity", ".Main")
        w.nest("intent-filter" to null, main)
        w.nest("intent-filter" to null, launcher)
        w.close("activity")
        assertEquals(IconState.NONE, w.icon)
    }

    @Test fun anUnreadableManifestIsNotCalledHidden() {
        assertEquals(IconState.VISIBLE, ApkFile.profile(ApkFacts("a.b", manifest = null), hashes).icon)
        assertEquals(IconState.NONE, ApkFile.profile(ApkFacts("a.b", manifest = ManifestWalk()), hashes).icon)
    }
}
