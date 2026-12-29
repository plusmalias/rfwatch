package com.rfwatch.core.cs.spy

import java.text.Normalizer

/**
 * Says what an app is, who makes it, and whether it is dressed up as something else. Everything comes from lists
 * inside the app; see spyware/apps/SOURCES.md.
 *
 * A wrong "this is a fake" does harm, so built-in apps are never called fakes, and a certificate is only called
 * different when we hold every certificate the maker uses.
 */
class AppIdentityDb internal constructor(private val open: (String) -> List<String>) {

    constructor() : this({ name ->
        AppIdentityDb::class.java.getResourceAsStream("/spyware/apps/$name")!!.bufferedReader().use { it.readLines() }
    })

    private class Known(val name: String, val what: String, val maker: String?)
    private class Signers(val certs: Set<String>, val full: Boolean)
    private class Popular(val name: String, val owners: List<String>, val maker: String)

    private val apps = HashMap<String, Known>()
    private val families = ArrayList<Pair<Wildcard, Known>>()
    private val signers = HashMap<String, Signers>()
    private val signerFamilies = ArrayList<Pair<Wildcard, Signers>>()
    private val testKeys = rows("test_keys.txt").map { it[0] }.toSet()
    private val honestNames = rows("honest_names.txt").map { it[0] }.toSet()
    private val looksLike = HashMap<Int, Char>()
    private val popular: List<Popular>

    init {
        rows("apps.tsv").forEach { c ->
            val known = Known(c[1], c[2], c.getOrNull(3)?.takeIf { it.isNotBlank() })
            if ('*' in c[0]) families += Wildcard(c[0]) to known else apps[c[0]] = known
        }
        families.sortByDescending { it.first.weight }
        rows("good_certs.tsv").forEach { c ->
            val s = Signers(c[2].split(',').toSet(), c[1] == "F")
            if ('*' in c[0]) signerFamilies += Wildcard(c[0]) to s else signers[c[0]] = s
        }
        rows("lookalikes.tsv").forEach { c -> c[1].codePoints().forEach { looksLike[it] = c[0][0] } }
        popular = rows("popular.tsv").map { Popular(it[0], it[1].split(','), it[2]) }
    }

    /** Every maker's certificate on our list, whichever app it was listed for. */
    private val makers: Set<String> = (signers.values + signerFamilies.map { it.second }).flatMap { it.certs }.toSet()

    val size: Int get() = apps.size

    /**
     * Certificates of makers we can already place: those of the apps that came with this phone, and of well-known apps from
     * Google Play. An app signed with one of them, such as the add-on a watch app brings along, is from the same maker.
     */
    fun builtInCerts(apps: List<AppProfile>): Set<String> =
        apps.filter { it.isSystem || it.install.source == InstallSource.PLAY && it.packageName in this.apps }.mapNotNull { it.certSha256.firstOrNull() }.toSet() - testKeys

    /** Pass [builtIn] from [builtInCerts] when judging a whole phone: makers install some of their own apps like ordinary ones. */
    fun identify(app: AppProfile, builtIn: Set<String> = emptySet()): AppIdentity {
        val known = apps[app.packageName]
        val family = if (app.isSystem) families.firstOrNull { it.first.matches(app.packageName) }?.second else null
        val cert = checkCert(app, builtIn)
        val knownMaker = fromThisPhone(app, builtIn) || app.certSha256.firstOrNull() in makers || app.certSha1.firstOrNull() in makers
        // Android takes an update only from whoever signed the original, which proves nothing when everyone has the key.
        val openUpdate = app.isUpdatedSystem && app.certSha256.firstOrNull() in testKeys
        val confirmed = known != null && cert != CertCheck.DIFFERENT &&
            (cert == CertCheck.MATCHES || app.isSystem && !openUpdate || app.install.source == InstallSource.PLAY)
        return AppIdentity(
            what = when {
                cert == CertCheck.DIFFERENT -> "Uses the package name of ${known?.name ?: app.packageName}, but someone else signed it."
                else -> known?.what ?: family?.what
            },
            // Naming a maker is a claim about who wrote it, so an app from a file needs more than the right name.
            maker = when {
                cert == CertCheck.DIFFERENT -> null
                confirmed || (known != null && app.install.source == InstallSource.OTHER_STORE) -> known?.maker
                app.isSystem -> family?.maker ?: MAKERS.firstOrNull { app.packageName.startsWith(it.first) }?.second
                else -> null
            },
            cert = cert,
            imitates = if (app.isSystem) null else imitates(app, cert, knownMaker),
            confirmed = confirmed,
            sameMaker = !app.isSystem && knownMaker,
        )
    }

    /** Whether an installer that didn't come with the phone really is the store it is named after. True when we hold no certificate to compare. */
    fun isRealStore(pkg: String, certs: Collection<String>): Boolean = signersOf(pkg)?.certs?.any { it in certs } ?: true

    // ---- Certificates ----------------------------------------------------------------------------

    private fun signersOf(pkg: String): Signers? {
        val exact = signers[pkg]
        val family = signerFamilies.filter { it.first.matches(pkg) }.flatMap { it.second.certs }
        return if (exact == null && family.isEmpty()) null else Signers(exact?.certs.orEmpty() + family, exact?.full == true)
    }

    private fun checkCert(app: AppProfile, builtIn: Set<String>): CertCheck {
        val s = signersOf(app.packageName) ?: return CertCheck.NO_RECORD
        // Earlier certificates count: Android has checked that each one handed over to the next.
        if (s.certs.any { it in app.certSha256 || it in app.certSha1 }) return CertCheck.MATCHES
        return when {
            !s.full || app.certSha256.isEmpty() -> CertCheck.NO_RECORD
            // Makers re-sign their own copies, and other stores may carry a separately signed one.
            app.isSystem || fromThisPhone(app, builtIn) || app.install.source in STORES -> CertCheck.NO_RECORD
            else -> CertCheck.DIFFERENT
        }
    }

    /** On a phone built with Android's public test keys, "signed like the phone" proves nothing. */
    private fun fromThisPhone(app: AppProfile, builtIn: Set<String>): Boolean {
        val signer = app.certSha256.firstOrNull() ?: return false
        return signer !in testKeys && (app.signedByPlatform || signer in builtIn)
    }

    // ---- Dressed up as something else ------------------------------------------------------------

    private fun imitates(app: AppProfile, cert: CertCheck, knownMaker: Boolean): String? {
        if (cert == CertCheck.MATCHES || knownMaker) return null
        val labels = (listOf(app.label) + app.iconLabels).filter { it.isNotBlank() && it != app.packageName }
        val fromStore = app.install.source in STORES
        labels.firstNotNullOfOrNull { trickyLetters(it, app.packageName) }?.let { return it }
        // A made-up package name is the plainest sign, and no store hands one out.
        if (!fromStore) copiedPackage(app.packageName)?.let { return it }
        // From here on the package is one we know by name, so its label is expected to sound like this.
        if (app.packageName in apps || app.packageName in honestNames) return null
        labels.firstOrNull { soundsBuiltIn(it, strict = fromStore) && (it == app.label || ' ' in plain(it)) }?.let {
            return "Its name, \"${shown(it)}\", sounds like part of the phone, but it was added later and isn't from the phone's maker or Google."
        }
        if (!fromStore && !isWebsite(app)) labels.forEach { label ->
            popular.firstOrNull { it.name.squeezed() == plain(label).squeezed() && !it.ownedBy(app.packageName) }?.let {
                return "It's called \"${it.name}\", but it isn't the real app from ${it.maker}."
            }
        }
        return null
    }

    private fun copiedPackage(pkg: String): String? {
        val part = when {
            pkg.startsWith("com.android.") || pkg.startsWith("android.") || pkg == "com.android" -> "Android"
            pkg.startsWith("com.google.android.") -> "Google's own apps"
            else -> return null
        }
        if (pkg in honestNames || pkg in ANDROID_SOURCE_APPS) return null
        // Someone may add a real Google app from a file, and we don't hold every Google certificate.
        if (part != "Android" && pkg in apps) return null
        return if (part == "Android") "Its package name, $pkg, is made to look like part of Android, but it was added later and isn't signed by this phone's maker."
        else "Its package name, $pkg, is made to look like Google's, but we couldn't confirm that Google signed it."
    }

    /** Letters from other alphabets, digits for letters, or hidden characters that turn a name into one people trust. */
    private fun trickyLetters(label: String, pkg: String): String? {
        val seen = plain(label)
        val hidden = label.any { Character.getType(it) == Character.FORMAT.toInt() } && seen.any { it.isLetter() } && seen.filter { it.isLetter() }.all { it.code < 0x250 }
        val brand = popular.firstOrNull { !it.ownedBy(pkg) && skeleton(seen) == skeleton(it.name) }
        if (brand != null && (hidden || !seen.equals(brand.name, ignoreCase = true)))
            return "Its name is written to look like \"${brand.name}\", with look-alike letters or hidden characters."
        val latin = foldLetters(seen)
        if ((hidden || latin != Normalizer.normalize(seen, Normalizer.Form.NFKC)) && pkg !in apps && soundsBuiltIn(latin, strict = false))
            return "Its name is written to look like \"$latin\", with look-alike letters or hidden characters."
        return null
    }

    private fun String.squeezed() = filter { !it.isWhitespace() }.lowercase()

    private fun Popular.ownedBy(pkg: String) = owners.any { Wildcard(it).matches(pkg) }

    /** Websites pinned to the home screen use the site's own name. They hold no real permissions. */
    private fun isWebsite(app: AppProfile) = app.packageName.startsWith("org.chromium.webapk.") && app.requested.size <= 5

    /** Drops hidden characters and doubled spaces. */
    private fun plain(label: String): String =
        label.filter { Character.getType(it) != Character.FORMAT.toInt() }.replace(SPACES, " ").trim()

    private fun shown(label: String) = plain(label).take(40)

    private fun foldLetters(s: String): String {
        val out = StringBuilder()
        Normalizer.normalize(s, Normalizer.Form.NFKC).codePoints().forEach { c ->
            val twin = looksLike[c]
            if (twin != null) out.append(twin) else out.appendCodePoint(c)
        }
        return out.toString()
    }

    /** Two names with the same skeleton look the same at a glance: capital i, small L and 1 are one shape, so are O and 0, m and rn. */
    private fun skeleton(s: String): String = foldLetters(s).map { c ->
        when (c) { 'I', '|', '1' -> 'l'; '0' -> 'o'; else -> c.lowercaseChar() }
    }.joinToString("").replace("rn", "m").replace("vv", "w")

    /** [strict]: for apps from a store, where only a name no honest app would pick counts. */
    private fun soundsBuiltIn(label: String, strict: Boolean): Boolean {
        val words = plain(label).replace(CAMEL, " ").lowercase().replace(WIFI, "wifi").replace("one plus", "oneplus").split(NOT_WORD).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 6) return false
        val text = words.joinToString(" ")
        if (strict) return text in ALWAYS_BUILT_IN
        if (words.size == 1) return text in SINGLE_WORDS
        return words.all { it in PHONE_WORDS } && words.any { it in PHONE_NOUNS }
    }

    private fun rows(name: String): List<List<String>> = open(name).filter { it.isNotEmpty() && it[0] != '#' }.map { it.split('\t') }

    /** A package pattern where * stands for anything. */
    internal class Wildcard(pattern: String) {
        private val parts = pattern.split('*')
        val weight = pattern.length - (parts.size - 1)
        fun matches(s: String): Boolean {
            if (parts.size == 1) return s == parts[0]
            if (!s.startsWith(parts.first()) || !s.endsWith(parts.last()) || s.length < weight) return false
            var at = parts.first().length
            for (i in 1 until parts.size - 1) {
                val next = s.indexOf(parts[i], at)
                if (next < 0) return false
                at = next + parts[i].length
            }
            return at <= s.length - parts.last().length
        }
    }

    private companion object {
        val STORES = setOf(InstallSource.PLAY, InstallSource.OTHER_STORE)
        val SPACES = Regex("[\\s\\p{Z}]+")
        val CAMEL = Regex("(?<=\\p{Ll})(?=\\p{Lu}\\p{Ll})")
        val WIFI = Regex("wi[\\s\\-\\u2010-\\u2015]?fi")
        val NOT_WORD = Regex("[^\\p{L}\\p{M}\\p{N}]+")

        /** Android's own example apps, which people do build and install themselves. */
        val ANDROID_SOURCE_APPS = setOf(
            "calculator2", "calendar", "camera", "camera2", "contacts", "deskclock", "dialer", "email", "gallery3d", "launcher", "launcher3",
            "messaging", "mms", "music", "soundrecorder", "inputmethod.latin", "browser", "chrome", "vending", "webview", "documentsui",
        ).map { "com.android.$it" }.toSet()

        val MAKERS = listOf(
            "com.google." to "Google", "com.samsung." to "Samsung", "com.sec." to "Samsung", "com.miui." to "Xiaomi", "com.xiaomi." to "Xiaomi",
            "com.oplus." to "OPPO, realme or OnePlus", "com.coloros." to "OPPO, realme or OnePlus", "com.heytap." to "OPPO, realme or OnePlus",
            "com.oppo." to "OPPO", "com.oneplus." to "OnePlus", "com.motorola." to "Motorola", "com.huawei." to "Huawei", "com.hihonor." to "Honor",
            "com.vivo." to "vivo", "com.bbk." to "vivo", "com.nothing." to "Nothing", "com.sonymobile." to "Sony", "com.sonyericsson." to "Sony",
            "com.qualcomm." to "Qualcomm", "com.qti." to "Qualcomm", "vendor.qti." to "Qualcomm", "com.mediatek." to "MediaTek",
            "com.fairphone." to "Fairphone", "com.asus." to "ASUS", "com.lge." to "LG", "com.hmdglobal." to "HMD (Nokia)", "com.evenwell." to "HMD (Nokia)",
            "com.transsion." to "Transsion (Tecno, Infinix, itel)", "org.lineageos." to "LineageOS", "app.grapheneos." to "GrapheneOS",
        )

        val ALWAYS_BUILT_IN = setOf(
            "system service", "system services", "android service", "android services", "android system", "android system service", "google service",
            "google services", "google play service", "google play services", "play services", "google system service", "google system services",
            "system framework", "android framework", "google services framework", "wifi service", "wifi services", "sync service", "sync services",
            "google play protect", "device health service", "device health services", "system process", "android core", "system core",
        )
        val SINGLE_WORDS = setOf(
            "system", "android", "google", "settings", "service", "services", "wifi", "internet", "framework", "update", "updates",
            "sistema", "servicio", "servicios", "ajustes", "configuración", "configuracion", "system-dienst", "einstellungen", "paramètres", "parametres",
            "система", "настройки", "系统", "设置", "服务",
        )
        /** At least one of these has to be there: they name a part of the phone rather than a job an app might do. */
        val PHONE_NOUNS = setOf(
            "system", "android", "google", "service", "services", "settings", "setting", "framework", "device", "samsung", "xiaomi", "huawei",
            "pixel", "honor", "oneplus", "oppo", "realme", "vivo", "motorola", "firmware", "software", "sim", "carrier", "update", "updater", "updates",
            "sistema", "servicio", "servicios", "servico", "serviço", "ajustes", "configuración", "configuracion", "configurações", "configuracoes",
            "dienst", "dienste", "systemdienst", "systemdienste", "einstellungen", "système", "systeme", "paramètres", "parametres",
            "система", "системы", "служба", "службы", "настройки", "系统", "服务", "设置", "系统服务", "系统更新",
        )
        val PHONE_WORDS = PHONE_NOUNS + setOf(
            "wifi", "sync", "play", "health", "manager", "management", "security", "secure", "process", "core", "provider", "helper", "agent", "network", "internet",
            "bluetooth", "battery", "phone", "mobile", "wireless", "server", "support", "admin", "administrator", "protect", "store", "utility", "component",
            "components", "ui", "toolkit", "data", "location", "main", "module", "sys", "accessibility", "connectivity", "essential", "essentials", "s", "for", "the", "of",
            "actualización", "actualizacion", "atualização", "atualizacao", "seguridad", "segurança", "dispositivo", "del", "de", "do", "la", "el", "du",
            "aktualisierung", "mise", "à", "jour", "gerät", "обновление", "безопасность", "更新", "安全",
        )
    }
}
