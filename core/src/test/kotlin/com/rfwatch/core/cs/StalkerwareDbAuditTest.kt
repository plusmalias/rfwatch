package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StalkerwareDbAuditTest {

    private fun keys(file: String) = StalkerwareDb::class.java.getResourceAsStream("/stalkerware/$file")!!
        .bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t')[0].trim() }

    @Test
    fun everyIndicatorLineIsLoadedAndDeduplicated() {
        val certKeys = (keys("certificates.tsv") + keys("sample_certificates.tsv")).map { it.uppercase() }.toSet()
        assertEquals(certKeys.size, StalkerwareDb.certificateCount)
        assertEquals(keys("apk_sha256.tsv").map { it.lowercase() }.toSet().size, StalkerwareDb.apkHashCount)
        // Android package names cannot contain '-'; such an entry can never match and is dropped.
        val pkgKeys = (keys("packages.tsv") + keys("spyware_packages.tsv")).filter { '-' !in it }.toSet()
        assertEquals(pkgKeys.size, StalkerwareDb.packageCount)
    }

    @Test
    fun curatedFamilyNameWinsOverGenericLabel() {
        // Listed in both spyware_packages.tsv (generic MVT label) and packages.tsv (curated family).
        val fam = StalkerwareDb.byPackage("com.gcm_call_sms_tracker.updated")
        assertNotEquals("Known stalkerware (MVT / Echap indicator list)", fam?.name)
        assertEquals("stalkerware", fam?.type)
    }

    @Test
    fun digestsMatchInAnyCommonFormat() {
        val sha1 = "31A6ECECD97CF39BC4126B8745CD94A7C30BF81C"
        val colon = sha1.chunked(2).joinToString(":")
        assertEquals("TheTruthSpy", StalkerwareDb.byCertSha1(colon.lowercase())?.name)
        assertEquals("TheTruthSpy", StalkerwareDb.byCertSha1(" $sha1 ")?.name)
        val h = keys("apk_sha256.tsv").first()
        val fam = StalkerwareDb.byApkSha256(h)
        assertEquals(fam, StalkerwareDb.byApkSha256(h.uppercase()))
        assertEquals(fam, StalkerwareDb.byApkSha256(h.chunked(2).joinToString(":")))
        // Wrong length (e.g. a SHA-256 cert digest passed as SHA-1) never matches by accident.
        assertNull(StalkerwareDb.byCertSha1(h))
        assertNull(StalkerwareDb.byApkSha256(sha1))
        assertNull(StalkerwareDb.byPackage("COM.THETRUTH"))
    }

    @Test
    fun publicAospKeyWithSeparatorsIsStillExempt() {
        val testkey = "61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81".chunked(2).joinToString(":").lowercase()
        if (StalkerwareDb.byCertSha1(testkey) == null) return // not in the bundled list: nothing to exempt
        val a = StalkerwareScorer.assess(
            AppFacts("com.example.rom.part", "Gallery", certSha1 = listOf(testkey), installer = "com.android.vending"), 0,
        )
        assertNull(a.family)
    }
}
