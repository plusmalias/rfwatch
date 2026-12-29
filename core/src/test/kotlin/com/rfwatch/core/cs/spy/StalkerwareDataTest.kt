package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks the bundled list, not the code that reads it: an honest app must never be called spyware because of its name or a shared key,
 * and the best known stalkerware must still be recognised.
 */
class StalkerwareDataTest {
    private fun byName(pkg: String) = IndicatorDb.match(AppProfile(packageName = pkg, label = "x"))
    private fun byCert(sha1: String) = IndicatorDb.match(AppProfile(packageName = "au.example.nothing", label = "x", certSha1 = listOf(sha1)))
    private fun byFile(sha256: String = "0".repeat(64), sha1: String = "0".repeat(40), md5: String = "0".repeat(32)) =
        IndicatorDb.match(AppProfile(packageName = "au.example.nothing", label = "x", hashes = Reading.Read(ApkHashes(sha256, sha1, md5))))

    /** Openly sold or free apps that can be misused: name them, but as what they are. */
    private val dualUse = mapOf(
        "com.life360.android.safetymapd" to ThreatCategory.TRACKING,
        "com.qustodio.qustodioapp" to ThreatCategory.PARENTAL,
        "com.microsoft.familysafety" to ThreatCategory.PARENTAL,
        "com.kaspersky.safekids" to ThreatCategory.PARENTAL,
        "com.google.android.apps.kids.familylink" to ThreatCategory.PARENTAL,
        "net.kidlogger.kidlogger" to ThreatCategory.PARENTAL,
        "com.mspy.lite" to ThreatCategory.PARENTAL,
        "org.traccar.client" to ThreatCategory.TRACKING,
        "net.majorkernelpanic.spydroid" to ThreatCategory.TRACKING,
        "com.lsdroid.cerberus" to ThreatCategory.TRACKING,
        "net.cybrook.trackview" to ThreatCategory.TRACKING,
        "com.teamviewer.quicksupport.market" to ThreatCategory.REMOTE_ACCESS,
        "com.anydesk.anydeskandroid" to ThreatCategory.REMOTE_ACCESS,
        "com.carriez.flutter_hbb" to ThreatCategory.REMOTE_ACCESS,
    )

    @Test fun `honest apps are named for what they are and only weakly`() {
        for ((pkg, category) in dualUse) {
            val m = byName(pkg)
            assertEquals(pkg, 1, m.size)
            assertEquals(pkg, category, m[0].family.category)
            assertTrue(pkg, m[0].family.category.honest)
            assertEquals(pkg, MatchStrength.WEAK, m[0].strength)
        }
    }

    @Test fun `everyday apps are not listed as anything strong`() {
        val everyday = listOf(
            "com.whatsapp", "com.android.chrome", "com.google.android.gms", "com.android.vending", "com.google.android.apps.adm",
            "com.android.settings", "com.android.phone", "com.android.systemui", "com.sec.android.app.launcher", "com.facebook.katana",
            "org.thoughtcrime.securesms", "org.telegram.messenger", "com.commbank.netbank", "au.gov.my.medicare", "org.fdroid.fdroid",
        )
        for (pkg in everyday) assertTrue(pkg, byName(pkg).none { it.strength == MatchStrength.STRONG })
        // These only control another computer. They can't watch the phone they are on.
        for (pkg in listOf("com.microsoft.rdc.android", "com.realvnc.viewer.android")) assertTrue(pkg, byName(pkg).isEmpty())
        assertTrue("Google's own finder is on most phones", byName("com.google.android.apps.adm").isEmpty())
    }

    @Test fun `names that sound like part of Android are never enough alone`() {
        for (pkg in listOf("com.android.services", "com.android.system.app", "com.android.settings.app", "com.google.android.safe", "com.sec.android.as")) {
            assertTrue(pkg, byName(pkg).isNotEmpty())
            assertTrue(pkg, byName(pkg).all { it.strength == MatchStrength.WEAK })
        }
    }

    @Test fun `a key that several products share is weak`() {
        val shared = listOf(
            "61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81", // Android's public test key
            "09DCEB70D91DE79335B6C143D05F9A6B6DE9E59C", // on two unrelated products
            "219D542F901D8DB85C729B0F7AE32410096077CB", // Catwatchful and SpyNote
            "9B48840CBF93379410172B4B85989624D2B33D59", // WiseMo and Find My Kids
        )
        for (cert in shared) {
            assertEquals(cert, 1, byCert(cert).size)
            assertEquals(cert, MatchStrength.WEAK, byCert(cert)[0].strength)
        }
    }

    @Test fun `iPhone app ids are not in the list`() {
        for (id in listOf("com.life360.safetymap", "com.qustodio.mdm.app.family.pro", "com.wheremychildren.ios")) assertTrue(id, byName(id).isEmpty())
    }

    @Test fun `known stalkerware is found by name, key and file`() {
        val finds = listOf(
            byName("com.apspy.app"),
            byCert("31A6ECECD97CF39BC4126B8745CD94A7C30BF81C"),
            byFile(sha256 = "00b776ef565563d510b9eb428d7dddd52e8edf3bd3c38947a88cd9d7d637c874"),
            byFile(sha1 = "1ad88067787408e4db7760fabc80c23dbf7af7b7"),
            byFile(md5 = "a20911f85741ed0f96cb4b075b7a32c1"),
        )
        for (m in finds) {
            assertEquals(1, m.size)
            assertEquals("TheTruthSpy", m[0].family.name)
            assertEquals(ThreatCategory.STALKERWARE, m[0].family.category)
            assertEquals(MatchStrength.STRONG, m[0].strength)
        }
        for (pkg in listOf("com.duiyun.cocospy", "com.lsdroid.cerberuss", "com.wifiset.service", "com.android.core.mntan", "phone.monitor2026")) {
            assertTrue(pkg, byName(pkg).any { it.strength == MatchStrength.STRONG && it.family.category == ThreatCategory.STALKERWARE })
        }
    }

    @Test fun `the two products called Cerberus stay apart`() {
        assertEquals(ThreatCategory.TRACKING, IndicatorDb.family("Cerberus Anti-theft")?.category)
        assertEquals("Cerberus Anti-theft (hidden editions)", byName("com.lsdroid.cerberuss").single().family.name)
        assertFalse(IndicatorDb.family("Cerberus")?.category?.honest ?: false)
    }

    @Test fun `the best documented families say what they take and how they hide`() {
        for (name in listOf("TheTruthSpy", "Cocospy", "Catwatchful", "Spyhide", "mSpy", "XNSPY", "FlexiSPY", "Hoverwatch", "Mobile Tracker Free", "iKeyMonitor", "KidsProtect")) {
            val f = IndicatorDb.family(name)
            assertNotNull(name, f)
            assertTrue(name, f!!.does.size >= 3 && f.hides.isNotEmpty() && f.soldAs.isNotEmpty() && f.seen.isNotEmpty() && f.refs.isNotEmpty())
        }
        assertEquals("Cocospy", IndicatorDb.family("spyzie")?.name)
        assertTrue(IndicatorDb.family("Catwatchful")!!.hides.contains("543210"))
    }

    @Test fun `family text uses plain words and links`() {
        val banned = Regex("\\b(clean|protected|all clear|infected|hacked|threats?)\\b|\u2014", RegexOption.IGNORE_CASE)
        for (name in listOf("TheTruthSpy", "Cocospy", "mSpy", "Life360", "Traccar", "Call recorder apps", "SpyNote", "TrackView", "KidLogger")) {
            val f = IndicatorDb.family(name)!!
            assertNull(name, banned.find((f.does + f.hides + f.soldAs).joinToString(" ")))
            assertTrue(name, f.refs.isNotEmpty() && f.refs.size <= 2 && f.refs.all { it.startsWith("https://") })
        }
    }

    @Test fun `shared internet hosts point to nobody`() {
        for (host in listOf("firebaseio.com", "appspot.com", "cloudfront.net", "amazonaws.com", "alog.umeng.com", "apprtc.appspot.com")) assertNull(host, IndicatorDb.matchDomain(host))
        assertEquals("TheTruthSpy", IndicatorDb.matchDomain("www.thetruthspy.com")?.name)
    }
}
