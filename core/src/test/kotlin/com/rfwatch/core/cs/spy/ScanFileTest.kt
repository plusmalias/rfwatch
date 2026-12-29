package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanFileTest {
    private val t0 = 1_760_000_000_000L
    private val day = 24 * 3600_000L
    private val app = AppProfile(
        packageName = "com.example.app", label = "Exámple \"App\" 日本", versionCode = 7, certSha256 = listOf("aa11"),
        install = InstallInfo(InstallSource.FILE, "installer", t0, t0), requested = setOf("android.permission.CAMERA"),
        granted = setOf("android.permission.CAMERA"), powers = Power.entries.associateWith { PowerState.OFF } + (Power.VPN to PowerState.ON),
        hashes = Reading.Read(ApkHashes("SECRETHASH", "SECRETHASH", "SECRETHASH")), apkPaths = listOf("/data/app/secret"),
    )
    private val snapshot = ScanSnapshot.of(listOf(app), listOf(HealthCheck("adb", "USB debugging", HealthState.LOOK, "On", "")), t0, 4, "build")
    private fun change(type: ChangeType = ChangeType.POWER_ON, level: ChangeLevel = ChangeLevel.LOOK_NOW, at: Long = t0, pkg: String = app.packageName) =
        AppChange(pkg, "A", type, null, "x", level, at)

    private fun decoded(text: String) = (ScanFile.decode(text) as Reading.Read).value
    private fun failure(text: String) = ScanFile.decode(text) as Reading.NotRead

    @Test fun roundTrip() {
        val file = ScanFile(snapshot, listOf(TrustMark("a.b", "AA11")), listOf(SavedChange.of(change())))
        assertEquals(file, decoded(file.encode()))
        assertEquals(ScanFile(), decoded(ScanFile().encode()))
        assertEquals(change(), file.changes.single().toChange())
    }

    @Test fun keepsOnlyWhatComparingNeeds() {
        val text = ScanFile(snapshot).encode()
        assertFalse("file hashes", "SECRETHASH" in text)
        assertFalse("paths", "/data/app" in text)
        assertEquals(setOf(Power.VPN), snapshot.apps.single().on)
        assertEquals(setOf(SensitiveAccess.CAMERA), snapshot.apps.single().access)
    }

    @Test fun whatTheWriterLookedAtIsAlwaysWrittenOut() {
        // Left out, a later version would read its own longer list here and call every old answer a "no".
        val text = ScanFile(snapshot).encode()
        assertTrue("powersKnown" in text && "accessKnown" in text)
        assertEquals(setOf(Power.VPN), decoded(ScanFile(snapshot.copy(powersKnown = setOf(Power.VPN))).encode()).last!!.powersKnown)
    }

    @Test fun aNewerVersionIsNamedAsSuch() {
        val newer = ScanFile(snapshot).encode().replaceFirst("\"version\":${ScanFile.VERSION}", "\"version\":${ScanFile.VERSION + 1}")
        assertEquals(Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, ScanFile.FROM_NEWER), failure(newer))
        assertEquals("even when nothing else in it makes sense", ScanFile.FROM_NEWER, failure("""{"version":99,"blob":[1,2]}""").detail)
    }

    @Test fun damagedFilesFailClearly() {
        val good = ScanFile(snapshot).encode()
        val bad = listOf(
            "", " ", "null", "[]", "7", "{}", "not json", "\u0000\u0001", good.dropLast(1), good.take(good.length / 2), good + "}",
            """{"version":0,"data":{}}""", """{"version":"x","data":{}}""", """{"version":1}""", """{"version":1,"data":[]}""", """{"version":[1],"data":{}}""",
            good.replace("\"VPN\"", "\"NOT_A_POWER\""), good.replace("\"atMs\":$t0", "\"atMs\":\"soon\""),
        )
        for (text in bad) assertEquals(text.take(60), Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, ScanFile.DAMAGED), ScanFile.decode(text))
    }

    @Test fun extraFieldsAreIgnored() {
        val text = ScanFile(snapshot).encode().replaceFirst("\"label\"", "\"later\":1,\"label\"")
        assertEquals(snapshot, decoded(text).last)
    }

    // ---- After a scan ----

    @Test fun changesPileUpNewestFirstAndAgeOut() {
        val old = ScanFile(snapshot, changes = listOf(SavedChange.of(change(at = t0 - day)), SavedChange.of(change(at = t0 - 100 * day))))
        val after = old.afterScan(snapshot, ChangeReport(t0 - day, listOf(change(at = t0))))
        assertEquals(listOf(t0, t0 - day), after.changes.map { it.atMs })
        assertEquals(snapshot, after.last)
        assertEquals("a second scan straight away loses nothing", after.changes, after.afterScan(snapshot, ChangeReport(t0, emptyList())).changes)
    }

    @Test fun aSystemUpdateDoesNotPushOutWhatMatters() {
        val old = ScanFile(snapshot, changes = listOf(SavedChange.of(change(at = t0 - 10 * day))))
        val flood = (1..500).map { change(ChangeType.PERMISSION_OFF, ChangeLevel.LISTED, pkg = "com.android.part$it") }
        val after = old.afterScan(snapshot, ChangeReport(t0, flood))
        assertEquals(ScanFile.MAX_CHANGES, after.changes.size)
        assertEquals("still there, still in date order", t0 - 10 * day, after.changes.last().atMs)
    }

    // ---- "It's mine" ----

    private fun report(level: VerdictLevel, a: AppProfile = app) = AppReport(a, AppIdentity(), emptyList(), SpyVerdict(level, 0, "", emptyList()))

    @Test fun trustIsTiedToTheCertificate() {
        val mark = ScanFile().marking(app.packageName, "aa11", true).mine.single()
        assertTrue(mark.quiets(report(VerdictLevel.LOOK)))
        assertTrue("a key change signed off by the old key", mark.covers(app.copy(certSha256 = listOf("BB22", "AA11"))))
        assertFalse(mark.covers(app.copy(certSha256 = listOf("BB22"))))
        assertFalse("not read", mark.covers(app.copy(certSha256 = emptyList())))
        assertFalse("other app, same maker", mark.covers(app.copy(packageName = "com.example.other")))
        assertFalse(TrustMark(app.packageName, "").covers(app.copy(certSha256 = listOf(""))))
    }

    @Test fun trustNeverHidesKnownSpyware() {
        val mark = TrustMark(app.packageName, "AA11")
        assertFalse(mark.quiets(report(VerdictLevel.KNOWN_SPYWARE)))
        for (l in VerdictLevel.entries - VerdictLevel.KNOWN_SPYWARE) assertTrue(mark.quiets(report(l)))
    }

    @Test fun markingTwiceKeepsOneAndUnmarkingRemovesIt() {
        val f = ScanFile().marking("a.b", "AA", true).marking("a.b", "BB", true)
        assertEquals(listOf(TrustMark("a.b", "BB")), f.mine)
        assertEquals(emptyList<TrustMark>(), f.marking("a.b", "", false).mine)
    }

    @Test fun marksDropWhenTheAppIsNoLongerTheOneMarked() {
        fun kept(now: AppProfile?, vararg changes: AppChange): Boolean {
            val snap = ScanSnapshot.of(listOfNotNull(now), emptyList(), t0)
            return ScanFile(mine = listOf(TrustMark(app.packageName, "AA11"))).afterScan(snap, ChangeReport(t0, changes.toList())).mine.isNotEmpty()
        }
        assertTrue(kept(app))
        assertTrue("certificate not read this time", kept(app.copy(certSha256 = emptyList())))
        assertFalse("different certificate", kept(app.copy(certSha256 = listOf("BB22"))))
        assertFalse("removed", kept(null))
        assertFalse("removed and put back, perhaps by someone else", kept(app, change(ChangeType.REINSTALLED)))
    }
}
