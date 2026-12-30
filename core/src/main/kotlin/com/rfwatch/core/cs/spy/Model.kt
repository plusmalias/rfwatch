package com.rfwatch.core.cs.spy

/*
 * Shared types for the spyware check. Readers in :app fill these in, the logic in :core judges them
 * and the screens show them. Nothing here touches Android.
 */

/** One attempt to read something. "Couldn't read" is never the same as "no". */
sealed interface Reading<out T> {
    data class Read<T>(val value: T) : Reading<T>
    data class NotRead(val why: WhyNot, val detail: String? = null) : Reading<Nothing>
}

fun <T> Reading<T>.valueOrNull(): T? = (this as? Reading.Read)?.value

enum class WhyNot {
    /** No ordinary app may read this. */
    ANDROID_HIDES_IT,
    NEEDS_USAGE_ACCESS,
    NEEDS_DEEP_SCAN,
    NEEDS_PERMISSION,
    ANDROID_TOO_OLD,
    PHONE_LOCKED,
    NOT_ON_THIS_PHONE,
    FIRST_SCAN,
    FORMAT_NOT_RECOGNISED,
    TIMED_OUT,
    BLUETOOTH_OFF,
    FAILED,
}

/** Something the scan did not check, shown to the user beside the result. */
data class Gap(
    val what: String,
    val why: WhyNot,
    val packages: List<String> = emptyList(),
    /** Whole apps may be missing from the scan, so whatever the reason, "none found" can't be said of this phone. */
    val hidesApps: Boolean = false,
) {
    /** Only failures make a scan "partly checked"; limits of Android and optional extras do not. */
    val isFailure: Boolean get() = hidesApps || why == WhyNot.FAILED || why == WhyNot.TIMED_OUT || why == WhyNot.FORMAT_NOT_RECOGNISED
}

// ---- Indicator database ----------------------------------------------------------------------

enum class IndicatorKind { PACKAGE, CERT_SHA1, CERT_SHA256, APK_SHA256, APK_SHA1, APK_MD5 }

/** [honest]: sold openly for a real purpose, but sometimes turned on someone. Never call these spyware. */
enum class ThreatCategory(val honest: Boolean = false) {
    STALKERWARE, PARENTAL(honest = true), TRACKING(honest = true), REMOTE_ACCESS(honest = true),
    MERCENARY, STATE, BANKER, RAT, SPYLOAN, ADWARE, FRAUD, TROJAN, HACKTOOL, OTHER,
}

/** STRONG identifies the app by itself. WEAK is shared with honest apps and never enough alone. */
enum class MatchStrength { STRONG, WEAK }

data class FamilyInfo(
    val name: String,
    val category: ThreatCategory,
    val aliases: List<String> = emptyList(),
    /** What it collects, in plain words. */
    val does: List<String> = emptyList(),
    val hides: String = "",
    val soldAs: String = "",
    val seen: String = "",
    val refs: List<String> = emptyList(),
)

data class IndicatorMatch(
    val kind: IndicatorKind,
    val value: String,
    val family: FamilyInfo,
    val strength: MatchStrength,
    val source: String = "",
    val seen: String = "",
    /** Only an add-on file (a split) matched, not the app's main file. Always [MatchStrength.WEAK], so it can't turn an app red. */
    val addOn: Boolean = false,
)

/**
 * A listed internet address found in an app's code. Never an [IndicatorMatch]: honest apps can mention an address too, so this
 * is at most "worth a look". See AppAddresses for how [veryOld] and [familiesInApp] are worked out.
 */
data class AddressMatch(
    val host: String,
    val family: FamilyInfo,
    val strength: MatchStrength,
    /** Year the address was last seen in use. Null: the list doesn't say. */
    val lastSeenYear: Int?,
    /** Long out of use, or undated. Old addresses get resold, so these are shown and not counted. */
    val veryOld: Boolean,
    /** How many different families the whole app matched. Ad blockers, antivirus and checkers carry lists and match many. */
    val familiesInApp: Int,
)

data class DbInfo(
    /** ISO date the bundled list was built. */
    val builtOn: String,
    val counts: Map<IndicatorKind, Int>,
    val families: Int,
    /** Addresses for the link check. They can't match an installed app, so [total] leaves them out. */
    val websites: Int = 0,
) { val total: Int get() = counts.values.sum() }

// ---- One installed app -----------------------------------------------------------------------

enum class Power {
    ACCESSIBILITY, NOTIFICATIONS, DEVICE_ADMIN, DEVICE_OWNER, PROFILE_OWNER, USAGE_ACCESS, OVERLAY,
    INSTALL_APPS, ALL_FILES, WRITE_SETTINGS, VPN, SILENT_SCREEN_CAPTURE, MOCK_LOCATION, BATTERY_EXEMPT,
    KEYBOARD, DEFAULT_SMS, DEFAULT_PHONE, ASSISTANT, CALL_SCREENING, AUTOFILL, LAUNCHER, BROWSER,
}

/** AVAILABLE: the app offers it, but it is switched off now. UNKNOWN: Android wouldn't say. */
enum class PowerState { ON, AVAILABLE, OFF, UNKNOWN }

enum class AccessibilityAbility { READS_SCREEN, SEES_KEYS, TAPS_FOR_YOU, TAKES_SCREENSHOTS }

enum class IconState { VISIBLE, NONE, SWITCHED_OFF }

enum class InstallSource { BUILT_IN, PLAY, OTHER_STORE, FILE, COMPUTER, UNKNOWN }

data class InstallInfo(
    val source: InstallSource = InstallSource.UNKNOWN,
    val installer: String? = null,
    val firstInstallMs: Long = 0,
    val lastUpdateMs: Long = 0,
)

data class ApkHashes(val sha256: String, val sha1: String, val md5: String)

/** An app Android leaves out of its ordinary list. HIDDEN: still installed. REMOVED: gone, with its data kept on the phone. */
enum class LeftBehind { HIDDEN, REMOVED }

/** What an app can do without being opened, from its manifest. */
data class SelfStart(
    val atBoot: Boolean = false,
    /** Declared foreground service types such as "microphone" or "location": allowed, not proof of use. */
    val serviceTypes: Set<String> = emptySet(),
    val declaresJobs: Boolean = false,
)

data class AppProfile(
    val packageName: String,
    val label: String,
    val uid: Int = 0,
    val versionName: String? = null,
    val versionCode: Long = 0,
    val targetSdk: Int = 0,
    val isSystem: Boolean = false,
    /** A built-in app whose file has been replaced by an update. */
    val isUpdatedSystem: Boolean = false,
    /** Signed with the same key as Android itself on this phone. */
    val signedByPlatform: Boolean = false,
    val enabled: Boolean = true,
    val stopped: Boolean = false,
    val icon: IconState = IconState.VISIBLE,
    val install: InstallInfo = InstallInfo(),
    /** Current signer first, then earlier ones. Upper-case hex. */
    val certSha256: List<String> = emptyList(),
    val certSha1: List<String> = emptyList(),
    val hashes: Reading<ApkHashes> = Reading.NotRead(WhyNot.FAILED),
    val requested: Set<String> = emptySet(),
    val granted: Set<String> = emptySet(),
    val powers: Map<Power, PowerState> = emptyMap(),
    val accessibility: Set<AccessibilityAbility> = emptySet(),
    val selfStart: SelfStart = SelfStart(),
    /** base.apk and splits; readable by any app. */
    val apkPaths: List<String> = emptyList(),
    /** What its launcher icons are called, where that differs from [label]. Disguised apps often use two names. */
    val iconLabels: List<String> = emptyList(),
    /** Signed with the throwaway "Android Debug" key that developer tools make, not a maker's own. */
    val debugSigned: Boolean = false,
    /** Null for an ordinary installed app. */
    val leftBehind: LeftBehind? = null,
    /** Hashes of the add-on files (splits) beside the main file. */
    val addOnHashes: Reading<List<ApkHashes>> = Reading.Read(emptyList()),
    /** Listed internet addresses in its code. */
    val addresses: Reading<List<AddressMatch>> = Reading.NotRead(WhyNot.FAILED),
    /** Android 13 and later block Accessibility for an app from a file until someone allows it. It is on, so someone did. */
    val accessibilityUnblocked: Boolean = false,
    /** The security chip says this phone started verified and locked, so built-in apps are its maker's own. False also when that couldn't be read. */
    val startVerified: Boolean = false,
) {
    fun has(p: Power): Boolean = powers[p] == PowerState.ON
}

// ---- What an app is --------------------------------------------------------------------------

/** DIFFERENT: we know the maker's certificates for this package and this is none of them. */
enum class CertCheck { MATCHES, DIFFERENT, NO_RECORD }

data class AppIdentity(
    /** One plain sentence, or null when we don't know the app. */
    val what: String? = null,
    val maker: String? = null,
    val cert: CertCheck = CertCheck.NO_RECORD,
    /** Plain sentence when the name or package copies a system part or a popular app. */
    val imitates: String? = null,
    /**
     * An app on our list that is what it says: its certificate matches, it came with the phone, or Google Play
     * installed it (Play lets only the owner of a package name publish it).
     */
    val confirmed: Boolean = false,
    /** Added later, but signed with the certificate of a maker we know: one on our list, one of the phone's own apps, or a well-known app from Google Play. */
    val sameMaker: Boolean = false,
)

// ---- Judgement -------------------------------------------------------------------------------

enum class VerdictLevel {
    /** Strong match with something made to spy or steal. The only level shown in red. */
    KNOWN_SPYWARE,
    /** Strong match with an honest app that gets abused: parental, tracking, remote access. */
    KNOWN_DUAL_USE,
    /** Weak match, or unusual access. */
    LOOK,
    ORDINARY,
}

enum class EvidenceGroup { KNOWN_MATCH, HIDING, READS_YOU, WATCHES_YOU, RESISTS_REMOVAL, ORIGIN, STARTS_ITSELF, REASSURING }

/** [points] may be negative or zero; [text] is always a sentence a person can read. */
data class Evidence(val group: EvidenceGroup, val text: String, val points: Int)

data class SpyVerdict(
    val level: VerdictLevel,
    val score: Int,
    /** A few words for the list row, such as "Hidden, and reads the screen". */
    val headline: String,
    val evidence: List<Evidence>,
)

// ---- Trackers inside apps --------------------------------------------------------------------

data class TrackerHit(
    val id: String,
    val name: String,
    val company: String,
    val category: String,
    /** 1 (crash reports) to 5 (sells your location). */
    val invasiveness: Int,
    val whatItDoes: String,
)

// ---- Activity over time ----------------------------------------------------------------------

/** A foreground service seen running. Null [startMs]: already running when the records begin, unless [startUnclear]. */
data class ServiceRun(
    val packageName: String,
    val service: String?,
    val startMs: Long?,
    val endMs: Long?,
    /** False when the phone shut down or no stop was recorded. */
    val endKnown: Boolean,
    val screenOffMs: Long,
    /** Types this service is allowed to use, from the manifest. */
    val allowedTypes: Set<String> = emptySet(),
    /** Its start was recorded, but the clock was moved since, so we can't say when it was. */
    val startUnclear: Boolean = false,
)

data class AppActivity(
    val packageName: String,
    val runs: List<ServiceRun> = emptyList(),
    val lastOpenedMs: Long? = null,
    val timesOpened: Int = 0,
    /** Bytes sent plus received, per uid. Null: not read. */
    val dataBytes: Long? = null,
    /** Other installed apps counted in [dataBytes], because Android counts them together. */
    val dataSharedWith: Int = 0,
    /** Time any of [runs] was going with the screen off. Runs overlap, so this is not their sum. */
    val screenOffMs: Long = 0,
    /** [dataBytes] in more detail. Null: not read. */
    val data: DataUse? = null,
)

/** Mobile and Wi-Fi data together. Android counts in blocks of about two hours, so every split by screen is "about". */
data class DataUse(
    val sentBytes: Long,
    val receivedBytes: Long,
    /** The part of each while the screen was off. Null: couldn't be told, which isn't none. */
    val sentScreenOffBytes: Long? = null,
    val receivedScreenOffBytes: Long? = null,
)

data class BackgroundReport(
    /** Oldest record Android returned, not what was asked for. */
    val fromMs: Long,
    val toMs: Long,
    val apps: List<AppActivity>,
    val screenOffMs: Long = 0,
    /** The phone's clock was moved, so times in this report may be off. */
    val clockChanged: Boolean = false,
    /** What this phone would not tell us, beside the records it did. */
    val gaps: List<Gap> = emptyList(),
    /** Everything sent and received by apps removed since, which Android keeps as one total. */
    val removedApps: Reading<DataUse> = Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS),
)

// ---- While monitoring runs -------------------------------------------------------------------

/** One time the microphone, camera or location was in use. RF Watch's own use is left out. */
data class SensorDiaryEntry(
    val what: SensorKind,
    val startMs: Long,
    /** Null: still going, or monitoring stopped before it ended. */
    val endMs: Long?,
    /** Whether the screen was on when it started. Null: not known. */
    val screenOn: Boolean?,
    /** Package. Only when exactly one app with that access was active, and even then only "likely". */
    val likelyApp: String? = null,
    /** A phone or video call was going, which explains the microphone. */
    val duringCall: Boolean = false,
)

/** Newest first. Times outside [watched] were not looked at, so an empty stretch there doesn't mean nothing happened. */
data class SensorDiary(val entries: List<SensorDiaryEntry>, val watched: List<LongRange> = emptyList())

enum class WatchKind { APP_ADDED, APP_REMOVED, NEW_SIGNER, ACCESSIBILITY_ON, NOTIFICATIONS_ON, POWER_ON, ICON_GONE, ON_THE_LIST }

/**
 * Something that changed between scans. [packageName] and [label] are for RF Watch's own locked screens. They must never reach
 * a notification: someone else may see the lock screen.
 */
data class WatchNote(val kind: WatchKind, val atMs: Long, val packageName: String?, val label: String?)

/** What a paired Bluetooth device says it is. */
enum class PairedKind { PHONE, COMPUTER, HEADPHONES, SPEAKER, CAR, WATCH, KEYBOARD_OR_MOUSE, TRACKER, OTHER }

data class PairedDevice(
    /** Stable for this phone. Not the address itself, so a screenshot or record gives nothing away. */
    val id: String,
    val name: String?,
    val kind: PairedKind,
    /** When RF Watch first saw it paired, which can be later than when it was paired. */
    val firstSeenMs: Long,
    /** Not there at an earlier check. False at the first check, when there is nothing to compare with. */
    val isNew: Boolean,
    val mine: Boolean = false,
)

// ---- Deep scan -------------------------------------------------------------------------------

enum class SensorKind { MICROPHONE, CAMERA, LOCATION, CLIPBOARD, SMS, CONTACTS, CALL_LOG, SCREEN, ACCESSIBILITY, NOTIFICATIONS }

enum class UseState { ON_SCREEN, SERVICE, BACKGROUND, UNKNOWN }

data class SensorUse(
    val packageName: String,
    val what: SensorKind,
    val atMs: Long,
    val durationMs: Long?,
    val state: UseState,
    /** Still in use when the dump was taken. */
    val running: Boolean = false,
)

data class RunningService(val packageName: String, val service: String, val foreground: Boolean, val sinceMs: Long?, val types: Set<String> = emptySet())

data class SelfWake(val packageName: String, val what: String, val everyMs: Long?, val count: Int?, val survivesRestart: Boolean)

enum class DeepPart { SENSOR_USE, RUNNING, WAKES, SCREEN_CAPTURE }

data class DeepReport(
    val sensorUse: Reading<List<SensorUse>>,
    val running: Reading<List<RunningService>>,
    val wakes: Reading<List<SelfWake>>,
    /** Packages capturing the screen right now. */
    val screenCapture: Reading<List<String>>,
    /** Oldest use Android returned, so the screen can say how far back this goes. Null: no history, only last uses. */
    val sensorUseFromMs: Long? = null,
    /** Parts of the above that are missing or were cut short. */
    val gaps: List<Gap> = emptyList(),
    /** Parts where something was lost. An empty list there doesn't mean there was none. */
    val incomplete: Set<DeepPart> = emptySet(),
)

// ---- Phone health ----------------------------------------------------------------------------

enum class HealthState { GOOD, LOOK, RISK, COULD_NOT_CHECK }

data class HealthCheck(
    val id: String,
    val title: String,
    val state: HealthState,
    /** What was found, in a few words. */
    val found: String,
    /** What it means, one or two sentences. */
    val meaning: String,
    val why: WhyNot? = null,
    val packages: List<String> = emptyList(),
    /** Intent action or component that opens the right screen; null when there isn't one. */
    val opens: String? = null,
)

// ---- Changes since the last scan -------------------------------------------------------------

enum class ChangeType { INSTALLED, REMOVED, REINSTALLED, POWER_ON, POWER_OFF, PERMISSION_ON, PERMISSION_OFF, CERT_CHANGED, ICON_GONE, ICON_BACK, SOURCE_CHANGED, PHONE_SETTING }

enum class ChangeLevel { LOOK_NOW, WORTH_A_LOOK, LISTED }

data class AppChange(val packageName: String, val label: String, val type: ChangeType, val before: String?, val after: String?, val level: ChangeLevel, val atMs: Long)

/** [sinceMs] null: this scan is the starting point, so there is nothing to compare with yet. */
data class ChangeReport(val sinceMs: Long?, val changes: List<AppChange>)

// ---- The whole scan --------------------------------------------------------------------------

enum class ScanStep { APP_LIST, SPECIAL_POWERS, APP_FILES, KNOWN_SPYWARE, WHATS_RUNNING, PHONE_HEALTH, CHANGES }

data class AppReport(
    val app: AppProfile,
    val identity: AppIdentity,
    val matches: List<IndicatorMatch>,
    val verdict: SpyVerdict,
    val activity: AppActivity? = null,
    val sensorUse: List<SensorUse> = emptyList(),
)

data class ScanReport(
    val atMs: Long,
    val db: DbInfo,
    val apps: List<AppReport>,
    val health: List<HealthCheck>,
    val background: Reading<BackgroundReport>,
    val deep: Reading<DeepReport>,
    val changes: Reading<ChangeReport>,
    val gaps: List<Gap>,
    /** Null: not part of this check. Empty: none are paired. Bluetooth off is [Reading.NotRead], because Android then gives an empty list. */
    val paired: Reading<List<PairedDevice>>? = null,
) {
    val known: List<AppReport> get() = apps.filter { it.verdict.level == VerdictLevel.KNOWN_SPYWARE }
    val toLookAt: List<AppReport> get() = apps.filter { it.verdict.level == VerdictLevel.KNOWN_DUAL_USE || it.verdict.level == VerdictLevel.LOOK }
    val partlyChecked: Boolean get() = gaps.any { it.isFailure }
}
