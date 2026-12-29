package com.rfwatch.core.cs.spy

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** One service in an app's manifest. [permission]: what a caller needs, which tells what kind of service it is. */
data class DeclaredService(val permission: String?, val typeBits: Int = 0)

/** What Android read out of an app file nobody has installed. */
data class ApkFacts(
    val packageName: String,
    val label: String? = null,
    val versionName: String? = null,
    val versionCode: Long = 0,
    val targetSdk: Int = 0,
    val requested: List<String> = emptyList(),
    val services: List<DeclaredService> = emptyList(),
    /** Permissions that guard its broadcast receivers. */
    val receiverPermissions: Set<String> = emptySet(),
    /** Encoded certificates, current signer first. Empty when Android couldn't read or didn't accept the signature. */
    val signers: List<ByteArray> = emptyList(),
    /** Null when the manifest itself couldn't be walked. */
    val manifest: ManifestWalk? = null,
)

/** The parts of "check a file before you install it" that need no Android. The file is only ever read, never run. */
object ApkFile {
    const val MAX_BYTES = 500L * 1024 * 1024
    /** Left free so a check can't fill the phone. */
    private const val SPARE_BYTES = 50L * 1024 * 1024
    private const val MAX_LABEL = 80

    /**
     * For a file with no match. The scorer's own words suit an installed app: here "nothing unusual" would only mean that
     * nothing has been switched on yet.
     */
    const val NOT_LISTED = "Not on our list. That doesn't make it OK to install."

    val TOO_BIG = Reading.NotRead(WhyNot.FAILED, "This file is bigger than 500 MB, so it wasn't checked.")
    val NO_ROOM = Reading.NotRead(WhyNot.FAILED, "There isn't enough free space on this phone to check this file.")
    val EMPTY = Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, "This file is empty.")
    val IN_PIECES = Reading.NotRead(
        WhyNot.FORMAT_NOT_RECOGNISED, "This file holds an app in several pieces. Only single app files (APK) can be checked.",
    )
    val NOT_AN_APP = Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, "This isn't an Android app file.")
    val UNREADABLE = Reading.NotRead(
        WhyNot.FORMAT_NOT_RECOGNISED, "Android couldn't read this app file. It may be damaged, or made for a newer version of Android.",
    )

    /** [size]: what the app that holds the file says, or null. It can be wrong, so [copy] counts for itself as well. */
    fun refuse(size: Long?, freeBytes: Long): Reading.NotRead? = when {
        size != null && size > MAX_BYTES -> TOO_BIG
        freeBytes < (size ?: 0).coerceAtLeast(0) + SPARE_BYTES -> NO_ROOM
        else -> null
    }

    /** How much may be copied. A file whose size isn't known in advance must not fill the phone either. */
    fun limit(freeBytes: Long): Long = (freeBytes - SPARE_BYTES).coerceIn(0, MAX_BYTES)

    /** Why [copy] stopped at [limit]. */
    fun overLimit(limit: Long): Reading.NotRead = if (limit < MAX_BYTES) NO_ROOM else TOO_BIG

    /** Returns the bytes copied, or null as soon as there are more than [limit]. [keepGoing] should throw to stop. */
    fun copy(from: InputStream, to: OutputStream, limit: Long = MAX_BYTES, keepGoing: () -> Unit = {}): Long? {
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            keepGoing()
            val n = from.read(buffer)
            if (n < 0) return total
            total += n
            if (total > limit) return null
            to.write(buffer, 0, n)
        }
    }

    /**
     * Why Android's own reader refused [file]. Only asked after a refusal: some malware ships a damaged zip that
     * ordinary tools reject and Android accepts, so this must never decide whether to try.
     */
    fun whyRefused(file: File): Reading.NotRead {
        val names = try {
            ZipFile(file).use { zip -> zip.entries().asSequence().take(MAX_ENTRIES).map { it.name }.toList() }
        } catch (_: Exception) {
            return if (startsLikeZip(file)) UNREADABLE else NOT_AN_APP
        }
        return when {
            "AndroidManifest.xml" in names -> UNREADABLE
            names.any { it.endsWith(".apk", ignoreCase = true) } -> IN_PIECES
            else -> NOT_AN_APP
        }
    }

    private fun startsLikeZip(file: File): Boolean = try {
        file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
    } catch (_: Exception) {
        false
    }

    /**
     * Nothing is granted or switched on yet, so every power is either one the app could ask for or one it can't. The
     * profile says what the file is, not what an installed copy of the same app is doing.
     */
    fun profile(f: ApkFacts, hashes: Reading<ApkHashes>): AppProfile {
        val requested = f.requested.filter { it.isNotBlank() }.toSet()
        fun digest(algorithm: String) = f.signers.map { ApkHasher.hex(MessageDigest.getInstance(algorithm).digest(it)) }
        return AppProfile(
            packageName = f.packageName,
            label = label(f.label) ?: f.packageName,
            versionName = f.versionName,
            versionCode = f.versionCode,
            targetSdk = f.targetSdk,
            icon = f.manifest?.icon ?: IconState.VISIBLE, // not known: say nothing, as for installed apps
            install = InstallInfo(InstallSource.FILE),
            certSha256 = digest("SHA-256"),
            certSha1 = digest("SHA-1"),
            hashes = hashes,
            requested = requested,
            powers = powers(requested, f.services, f.receiverPermissions),
            selfStart = SelfStart(
                atBoot = BOOT_PERMISSION in requested && f.manifest?.startsAtBoot != false,
                serviceTypes = AppRules.serviceTypes(f.services.fold(0) { bits, s -> bits or s.typeBits }),
                declaresJobs = f.services.any { it.permission == P + "BIND_JOB_SERVICE" },
            ),
        )
    }

    private fun powers(requested: Set<String>, services: List<DeclaredService>, receivers: Set<String>): Map<Power, PowerState> {
        val could = buildSet {
            services.forEach { s -> SERVICE_POWERS[s.permission]?.let(::add) }
            if (P + "BIND_DEVICE_ADMIN" in receivers) add(Power.DEVICE_ADMIN)
            PowerRules.OP_POWERS.forEach { if (it.permission != null && it.permission in requested) add(it.power) }
            if (P + "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" in requested) add(Power.BATTERY_EXEMPT)
        }
        return Power.entries.associateWith { if (it in could) PowerState.AVAILABLE else PowerState.OFF }
    }

    /** The file's maker chose this text, so it can't be allowed to fill the screen or turn the words around it backwards. */
    private fun label(raw: String?): String? = raw.orEmpty()
        .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.replace(STACKED, "$1").trim().take(MAX_LABEL).takeIf { it.isNotEmpty() }

    /** Marks piled on one letter are drawn over the lines above it. */
    private val STACKED = Regex("(\\p{Mn}{8})\\p{Mn}+")
    private const val MAX_ENTRIES = 100_000
    private const val P = "android.permission."
    private const val BOOT_PERMISSION = P + "RECEIVE_BOOT_COMPLETED"
    private val SERVICE_POWERS = mapOf(
        P + "BIND_ACCESSIBILITY_SERVICE" to Power.ACCESSIBILITY,
        P + "BIND_NOTIFICATION_LISTENER_SERVICE" to Power.NOTIFICATIONS,
        P + "BIND_INPUT_METHOD" to Power.KEYBOARD,
        P + "BIND_VPN_SERVICE" to Power.VPN,
        P + "BIND_VOICE_INTERACTION" to Power.ASSISTANT,
        P + "BIND_SCREENING_SERVICE" to Power.CALL_SCREENING,
        P + "BIND_AUTOFILL_SERVICE" to Power.AUTOFILL,
        P + "BIND_AUTOFILL" to Power.AUTOFILL,
    )
}

/**
 * Follows a manifest tag by tag for two things Android won't tell about a file: whether the app will show an icon, and
 * whether it wants to be woken when the phone starts.
 */
class ManifestWalk {
    private val icons = ArrayList<IconPart>()
    private val names = HashSet<String>()
    private var part: String? = null
    private var partEnabled = true
    private var inFilter = false

    val icon: IconState get() = AppRules.icon(icons, appEnabled = true)
    var startsAtBoot = false
        private set

    /** [name] is the tag's android:name, already looked up if it was a reference. */
    fun open(tag: String, name: String?, enabled: Boolean = true) {
        when (tag) {
            "activity", "activity-alias", "receiver", "service", "provider" -> { part = tag; partEnabled = enabled }
            "intent-filter" -> { inFilter = part != null; names.clear() }
            "action", "category" -> if (inFilter && name != null) names += name
        }
    }

    fun close(tag: String) {
        when (tag) {
            part -> part = null
            "intent-filter" -> {
                if (inFilter && part.orEmpty().startsWith("activity") && MAIN in names && LAUNCHER in names) icons += IconPart(partEnabled, switchedOff = false)
                if (inFilter && part == "receiver" && names.any { it in BOOT }) startsAtBoot = true
                inFilter = false
            }
        }
    }

    private companion object {
        const val MAIN = "android.intent.action.MAIN"
        const val LAUNCHER = "android.intent.category.LAUNCHER"
        val BOOT = setOf("android.intent.action.BOOT_COMPLETED", "android.intent.action.LOCKED_BOOT_COMPLETED", "android.intent.action.QUICKBOOT_POWERON")
    }
}
