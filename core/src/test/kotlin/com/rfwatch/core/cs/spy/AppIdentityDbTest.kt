package com.rfwatch.core.cs.spy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppIdentityDbTest {
    private val db = AppIdentityDb()
    private val stranger = "AB".repeat(32)
    private val phoneMaker = "CD".repeat(32)
    private val googleKey = "F0FD6C5B410F25CB25C3B53346C8972FAE30F8EE7411DF910480AD6B2D60DB83"
    private val whatsAppKey = "3987D043D10AEFAF5A8710B3671418FE57E0E19B653C9DF82558FEB5FFCE5D44"
    private val aospTestKey = "A40DA80A59D170CAA950CF15C18C454D47A39B26989D8B640ECD745BA71BF5DC"

    private fun app(
        pkg: String, label: String, source: InstallSource = InstallSource.FILE, cert: String = stranger, icon: String? = null,
        platform: Boolean = false, requested: Set<String> = emptySet(),
    ) = AppProfile(
        packageName = pkg, label = label, isSystem = source == InstallSource.BUILT_IN, signedByPlatform = platform, install = InstallInfo(source),
        certSha256 = listOf(cert), iconLabels = listOfNotNull(icon), requested = requested,
    )

    private fun fake(pkg: String, label: String, source: InstallSource = InstallSource.FILE, icon: String? = null) =
        assertNotNull(db.identify(app(pkg, label, source, icon = icon)).imitates, "$pkg \"$label\" from $source should be called out")

    private fun honest(a: AppProfile, builtIn: Set<String> = emptySet()) = db.identify(a, builtIn).let {
        assertNull(it.imitates, "${a.packageName} \"${a.label}\" from ${a.install.source}")
        assertTrue(it.cert != CertCheck.DIFFERENT, a.packageName)
    }

    private fun rows(file: String) = javaClass.getResourceAsStream("/spyware/apps/$file")!!.bufferedReader().readLines()
        .filter { it.isNotEmpty() && it[0] != '#' }.map { it.split('\t') }

    // ---- Fakes -----------------------------------------------------------------------------------

    @Test fun `spy apps that copy Android's package names are called out`() {
        assertTrue("com.android.core.mntan" in fake("com.android.core.mntan", "System Service", icon = "Clock"))
        fake("com.android.core.mngam", "Android Monitor", icon = "Calendar")
        fake("com.android.internet.a20251031", "Notes")
        fake("com.google.android.sync.helper", "Backup", InstallSource.UNKNOWN)
    }

    @Test fun `names that sound like part of the phone are called out`() {
        for (name in listOf(
            "System Service", "Wi-Fi Service", "WiFi", "Wi‑Fi", "Google Settings", "Sync Services", "Device Health", "Google System Service", "Update Service",
            "Software Update Utility", "OnePlus Sync Services", "HONOR Core", "Settings", "SystemUpdate", "Sistema", "Atualização do sistema", "Служба системы",
        )) fake("phone.monitor2026", name)
        fake("org.signal.plugin", "Signal Encryption Plugin", icon = "Play Services")
    }

    @Test fun `from a store only names no honest app picks are called out`() {
        fake("phone.monitor2026", "Wi-Fi Service", InstallSource.PLAY)
        honest(app("com.example.wifi", "WiFi Settings", InstallSource.PLAY))
        honest(app("com.example.update", "Software Update", InstallSource.OTHER_STORE))
    }

    @Test fun `look-alike letters and hidden characters are called out wherever the app came from`() {
        for (source in listOf(InstallSource.PLAY, InstallSource.FILE)) {
            assertTrue("WhatsApp" in fake("com.wa.chat", "Whаtsаpp", source)) // Cyrillic a, twice
            assertTrue("Instagram" in fake("com.pics", "lnstagram", source))
            assertTrue("LinkedIn" in fake("com.linkedln.service", "Linkedln", source))
            assertTrue("Security Setting" in fake("com.heron.rhyme", "Sec\u00adurity Sett\u00ading", source))
        }
    }

    @Test fun `a popular app's name on someone else's package is called out only from a file`() {
        assertTrue("YouTube" in fake("com.unpublished.app", "YouTube"))
        honest(app("com.example.signal", "Signal", InstallSource.PLAY))
        honest(app("org.chromium.webapk.a1b2", "YouTube", InstallSource.UNKNOWN))
        assertNotNull(db.identify(app("org.chromium.webapk.a1b2", "YouTube", requested = (1..20).map { "p$it" }.toSet())).imitates)
    }

    // ---- Certificates ----------------------------------------------------------------------------

    @Test fun `certificates`() {
        val real = db.identify(app("com.whatsapp", "WhatsApp", cert = whatsAppKey))
        assertEquals(CertCheck.MATCHES, real.cert)
        assertTrue(real.confirmed)
        assertEquals("WhatsApp (Meta)", real.maker)
        assertNull(real.imitates)

        val copy = db.identify(app("com.whatsapp", "WhatsApp"))
        assertEquals(CertCheck.DIFFERENT, copy.cert)
        assertFalse(copy.confirmed)
        assertNull(copy.maker)
        assertTrue("someone else signed it" in copy.what!!)

        // A changed key still counts when Android has the hand-over on record.
        val moved = app("com.whatsapp", "WhatsApp").copy(certSha256 = listOf(stranger, whatsAppKey))
        assertEquals(CertCheck.MATCHES, db.identify(moved).cert)
    }

    @Test fun `a different certificate is never held against stores, phone makers or an unread certificate`() {
        for (source in listOf(InstallSource.PLAY, InstallSource.OTHER_STORE, InstallSource.BUILT_IN))
            assertEquals(CertCheck.NO_RECORD, db.identify(app("com.whatsapp", "WhatsApp", source)).cert)
        assertEquals(CertCheck.NO_RECORD, db.identify(app("com.whatsapp", "WhatsApp").copy(certSha256 = emptyList())).cert)
        assertEquals(CertCheck.NO_RECORD, db.identify(app("com.whatsapp", "WhatsApp", cert = phoneMaker), setOf(phoneMaker)).cert)
        // F-Droid builds and signs its own Telegram, microG its own Play services: we hold no full record for those names.
        assertEquals(CertCheck.NO_RECORD, db.identify(app("org.telegram.messenger", "Telegram")).cert)
        assertEquals(CertCheck.NO_RECORD, db.identify(app("com.google.android.gms", "microG Services")).cert)
    }

    @Test fun `Android's public test keys prove nothing`() {
        val phone = AppProfile("android", "Android System", isSystem = true, certSha256 = listOf(aospTestKey))
        assertTrue(db.builtInCerts(listOf(phone)).isEmpty())
        assertNotNull(db.identify(app("com.android.core.mntan", "System Service", cert = aospTestKey, platform = true)).imitates)
    }

    @Test fun `an update signed with a public test key confirms nothing`() {
        fun talkBack(key: String, updated: Boolean) = db.identify(app("com.google.android.marvin.talkback", "TalkBack", InstallSource.BUILT_IN, key).copy(isUpdatedSystem = updated)).confirmed
        assertTrue(talkBack(aospTestKey, updated = false))
        assertTrue(talkBack(stranger, updated = true)) // Android takes an update only from whoever signed the original.
        assertFalse(talkBack(aospTestKey, updated = true)) // Unless everyone has the key.
    }

    @Test fun `a store's name without its certificate is not a store`() {
        assertTrue(db.isRealStore("com.android.vending", listOf(googleKey)))
        assertFalse(db.isRealStore("com.android.vending", listOf(stranger)))
        assertFalse(db.isRealStore("org.fdroid.fdroid", listOf(stranger)))
        assertTrue(db.isRealStore("com.example.store", listOf(stranger)))
    }

    // ---- Ordinary phones -------------------------------------------------------------------------

    @Test fun `nothing on an ordinary Pixel is called a fake`() {
        val pixel = rows("pixel_9_pro.txt").map { app(it[0], it[0], InstallSource.BUILT_IN, googleKey) }
        assertEquals(69, pixel.size)
        pixel.forEach { honest(it) }
        val unknown = pixel.filter { db.identify(it).what == null }
        assertTrue(unknown.isEmpty(), "no description: ${unknown.map { it.packageName }}")
        // Parts Google adds or updates later through Play.
        for ((pkg, name) in listOf(
            "com.google.android.safetycore" to "Android System SafetyCore", "com.google.android.contactkeys" to "Android System Key Verifier",
            "com.google.ar.core" to "Google Play Services for AR", "com.google.android.apps.work.clouddpc" to "Android Device Policy",
            "com.google.android.marvin.talkback" to "Android Accessibility Suite", "com.google.android.apps.wellbeing" to "Digital Wellbeing",
            "com.google.android.projection.gearhead" to "Android Auto", "com.google.android.as" to "Android System Intelligence",
        )) for (source in listOf(InstallSource.PLAY, InstallSource.BUILT_IN)) {
            val a = app(pkg, name, source)
            honest(a)
            assertTrue(db.identify(a).confirmed, pkg)
            assertEquals("Google", db.identify(a).maker, pkg)
        }
    }

    @Test fun `every app on our list is left alone when it came with the phone or from a store`() {
        for ((pkg, name) in rows("apps.tsv").filter { '*' !in it[0] })
            for (source in listOf(InstallSource.BUILT_IN, InstallSource.PLAY, InstallSource.OTHER_STORE)) honest(app(pkg, name, source))
    }

    @Test fun `a phone maker's own apps are left alone when they arrive like ordinary ones`() {
        val phone = listOf(AppProfile("com.sec.android.app.launcher", "One UI Home", isSystem = true, certSha256 = listOf(phoneMaker)))
        val certs = db.builtInCerts(phone)
        for ((pkg, name) in listOf(
            "com.samsung.android.newpart" to "Device Services", "com.sec.android.app.camera.shootingmode.food" to "Food", "com.samsung.android.app.updatecenter" to "Software Update",
            "com.android.samsungpart" to "Samsung Core Services",
        )) honest(app(pkg, name, InstallSource.UNKNOWN, phoneMaker), certs)
    }

    @Test fun `a maker is known by its certificate, on any phone`() {
        val samsungKey = "34DF0E7A9F1CF1892E45C056B4973CD81CCF148A4050D11AEA4AC5A65F900A42"
        assertTrue(db.identify(app("com.samsung.android.waterplugin", "Watch Plugin", InstallSource.UNKNOWN, samsungKey)).sameMaker)
        assertFalse(db.identify(app("com.samsung.android.waterplugin", "Watch Plugin", InstallSource.UNKNOWN)).sameMaker)
        assertFalse(db.identify(app("com.example.a", "A", cert = aospTestKey, platform = true)).sameMaker)
        // The maker of a well-known app from Google Play counts too, but not the maker of just any app there.
        assertEquals(setOf("11".repeat(32)), db.builtInCerts(listOf(app("com.spotify.music", "Spotify", InstallSource.PLAY, "11".repeat(32)), app("com.example.b", "B", InstallSource.PLAY, "22".repeat(32)))))
    }

    @Test fun `honest apps from outside Play are left alone`() {
        for ((pkg, name) in listOf(
            "com.android.keepass" to "KeePassDroid", "org.fossify.phone" to "Phone", "org.fossify.messages" to "Messages", "org.fossify.calendar" to "Calendar",
            "com.google.android.stardroid" to "Sky Map", "com.google.android.gms" to "microG Services", "com.huawei.health" to "Huawei Health",
            "com.huawei.hwid" to "HMS Core", "app.revanced.android.youtube" to "YouTube ReVanced", "com.android.launcher3" to "Launcher3",
            "org.secuso.privacyfriendlywifimanager" to "WiFi Manager", "de.mangelow.syncwifi" to "SyncWifi", "nl.syncthing" to "Syncthing", "com.livechart" to "Live Service Chart",
            "com.example.arabic" to "\u200fواتساب مساعد", "org.schabi.newpipe" to "NewPipe", "com.android.vending" to "Google Play Store",
            "com.google.android.apps.photos" to "Photos", "com.example.keys" to "My Keyboard",
        )) for (source in listOf(InstallSource.FILE, InstallSource.OTHER_STORE)) honest(app(pkg, name, source))
        // A second icon called "Settings" is common and says nothing.
        honest(app("com.example.keyboard", "My Keyboard", icon = "Settings"))
        // A label Android couldn't read falls back to the package name.
        honest(app("core.update.service", "core.update.service"))
    }

    // ---- What an app is --------------------------------------------------------------------------

    @Test fun `descriptions`() {
        val known = db.identify(app("com.google.android.apps.maps", "Maps", InstallSource.BUILT_IN))
        assertNotNull(known.what)
        assertEquals("Google", known.maker)
        val family = db.identify(app("com.google.android.overlay.modules.newthing", "Overlay", InstallSource.BUILT_IN))
        assertNotNull(family.what)
        assertFalse(family.confirmed)
        // Family rules describe built-in parts. A user-installed app doesn't get to borrow one.
        assertNull(db.identify(app("com.google.android.overlay.modules.newthing", "Overlay")).what)
        val part = db.identify(app("com.samsung.android.neverheardof", "X", InstallSource.BUILT_IN))
        assertNull(part.what)
        assertEquals("Samsung", part.maker)
        assertNull(db.identify(app("com.samsung.android.neverheardof", "X")).maker)
    }

    // ---- The lists themselves --------------------------------------------------------------------

    @Test fun `the lists are well formed`() {
        val apps = rows("apps.tsv")
        assertTrue(db.size > 1200)
        assertEquals(apps.size, apps.map { it[0] }.distinct().size, "duplicates")
        val banned = Regex("\\b(safe|clean|protected|infected|hacked|threat|all clear)\\b|\u2014", RegexOption.IGNORE_CASE)
        for (r in apps) {
            assertEquals(4, r.size, r[0])
            assertTrue(r[2].endsWith("."), r[0])
            assertFalse(banned.containsMatchIn(r[2]), "${r[0]}: ${r[2]}")
        }
        val testKeys = rows("test_keys.txt").map { it[0] }.toSet()
        val certs = rows("good_certs.tsv")
        assertEquals(certs.size, certs.map { it[0] }.distinct().size, "duplicates")
        for (r in certs) for (c in r[2].split(',')) {
            assertTrue(Regex("[0-9A-F]{40}|[0-9A-F]{64}").matches(c), "${r[0]} $c")
            assertFalse(c in testKeys, r[0])
        }
        assertTrue(certs.all { it[3].isNotBlank() }, "every certificate names its source")
        for ((letter, twins) in rows("lookalikes.tsv")) assertTrue(letter.length == 1 && twins.none { it.code < 0x80 }, letter)
    }

    @Test fun `patterns`() {
        fun m(p: String, s: String) = AppIdentityDb.Wildcard(p).matches(s)
        assertTrue(m("com.google.*", "com.google.android.gm"))
        assertFalse(m("com.google.*", "com.googler.app"))
        assertTrue(m("*.overlay20*", "com.google.android.overlay2021"))
        assertTrue(m("a.*.b", "a.x.b"))
        assertFalse(m("a.*.b", "a.b"))
        assertTrue(m("com.whatsapp", "com.whatsapp"))
        assertFalse(m("com.whatsapp", "com.whatsapp.w4b"))
    }
}
