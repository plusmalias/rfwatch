package com.rfwatch.core.cs.spy

import kotlinx.serialization.Serializable

/**
 * Personal things an app may reach through an ordinary permission, worded to follow "can now" or "can no longer".
 * Several Android permissions can carry one of these, so one switch is one change.
 */
enum class SensitiveAccess(val words: String, val level: ChangeLevel, private vararg val permissions: String) {
    MESSAGES("read your text messages", ChangeLevel.WORTH_A_LOOK, "READ_SMS", "RECEIVE_SMS"),
    CALLS("see your calls", ChangeLevel.WORTH_A_LOOK, "READ_CALL_LOG", "PROCESS_OUTGOING_CALLS"),
    LOCATION_ALWAYS("see your location, even in the background", ChangeLevel.WORTH_A_LOOK, "ACCESS_BACKGROUND_LOCATION"),
    MICROPHONE("use the mic", ChangeLevel.WORTH_A_LOOK, "RECORD_AUDIO"),
    CAMERA("use the camera", ChangeLevel.LISTED, "CAMERA"),
    LOCATION("see your location", ChangeLevel.LISTED, "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION"),
    CONTACTS("read your contacts", ChangeLevel.LISTED, "READ_CONTACTS"),
    CALENDAR("read your calendar", ChangeLevel.LISTED, "READ_CALENDAR"),
    PHOTOS("see your photos and videos", ChangeLevel.LISTED, "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_EXTERNAL_STORAGE"),
    ;

    fun isIn(granted: Set<String>): Boolean = permissions.any { "android.permission.$it" in granted }
}

/** What has to be remembered about one app to notice a change. Null or empty means "wasn't read", never "no". */
@Serializable
data class SavedApp(
    val packageName: String,
    val label: String,
    val version: Long = 0,
    val builtIn: Boolean = false,
    /** Current signer first. */
    val certs: List<String> = emptyList(),
    val source: InstallSource = InstallSource.UNKNOWN,
    val firstInstallMs: Long = 0,
    val icon: IconState? = null,
    val on: Set<Power> = emptySet(),
    val unread: Set<Power> = emptySet(),
    val access: Set<SensitiveAccess>? = null,
) {
    companion object {
        fun of(app: AppProfile, iconRead: Boolean = true) = SavedApp(
            packageName = app.packageName,
            label = app.label,
            version = app.versionCode,
            builtIn = app.isSystem,
            certs = app.certSha256.map { it.uppercase() },
            source = app.install.source,
            firstInstallMs = app.install.firstInstallMs.coerceAtLeast(0),
            // A switched-off app has no icon either, and that says nothing about hiding.
            icon = app.icon.takeIf { app.enabled && iconRead },
            on = Power.entries.filterTo(LinkedHashSet()) { app.has(it) },
            unread = Power.entries.filterTo(LinkedHashSet()) {
                val state = app.powers[it] ?: PowerState.UNKNOWN
                // "Off" can come from "it doesn't ask for this", which is no answer when what it asks for wasn't read.
                state == PowerState.UNKNOWN || (state == PowerState.OFF && app.requested.isEmpty() && app.certSha256.isEmpty())
            },
            // Nearly every app asks for something, so an empty list is more likely a failed read.
            access = if (app.requested.isEmpty()) null else SensitiveAccess.entries.filterTo(LinkedHashSet()) { it.isIn(app.granted) },
        )
    }
}

@Serializable
data class SavedCheck(
    val id: String,
    val title: String,
    val state: HealthState,
    val found: String,
    /** The check lists apps, so what changed is already told app by app. */
    val aboutApps: Boolean = false,
)

/**
 * The least that has to be kept from one scan to compare the next one with it. Nothing from inside any app, and no
 * file hashes.
 */
@Serializable
data class ScanSnapshot(
    val atMs: Long,
    val apps: List<SavedApp>,
    val health: List<SavedCheck> = emptyList(),
    /** RF Watch's own version. A new one may word its checks differently, which is not a change on the phone. */
    val scanner: Int = 0,
    /** Android's build. When it changed, built-in apps are expected to change with it. */
    val system: String = "",
    /** What the version that wrote this knew to look at. Anything added later was not looked at, so it can't be "new". */
    val powersKnown: Set<Power> = Power.entries.toSet(),
    val accessKnown: Set<SensitiveAccess> = SensitiveAccess.entries.toSet(),
) {
    /**
     * This scan with the holes filled by what [old] knew. Without it, one scan that couldn't read something would
     * become the thing to compare with, and a change either side of it would never be noticed.
     *
     * [stillInstalled] is asked about each app missing from this scan's list: Android can leave one out.
     */
    fun fillGapsFrom(old: ScanSnapshot, stillInstalled: (String) -> Boolean = { false }): ScanSnapshot {
        val before = old.apps.associateBy { it.packageName }
        val here = apps.mapTo(HashSet()) { it.packageName }
        val filled = apps.map { a -> before[a.packageName]?.let { a.filledFrom(it, old) } ?: a }
        val leftOut = old.apps.filter { it.packageName !in here && stillInstalled(it.packageName) }
            .map { it.copy(unread = it.unread + (powersKnown - old.powersKnown), access = it.access.asFarAs(old)) }

        val checksBefore = old.health.associateBy { it.id }
        val checksHere = health.mapTo(HashSet()) { it.id }
        val checks = health.map { c -> if (c.state == HealthState.COULD_NOT_CHECK) checksBefore[c.id] ?: c else c } +
            // Kept only within one version of the app: a new version may have dropped the check for good.
            old.health.filter { it.id !in checksHere && scanner == old.scanner }
        return copy(apps = filled + leftOut, health = checks)
    }

    private fun SavedApp.filledFrom(o: SavedApp, old: ScanSnapshot): SavedApp {
        // A fresh install starts from nothing: what the earlier one held says nothing about it.
        if (reinstalledSince(o)) return this
        val known = unread.filterTo(HashSet()) { it in old.powersKnown && it !in o.unread }
        return copy(
            certs = certs.ifEmpty { o.certs },
            source = if (source == InstallSource.UNKNOWN) o.source else source,
            firstInstallMs = if (firstInstallMs == 0L) o.firstInstallMs else firstInstallMs,
            icon = icon ?: o.icon,
            on = on + known.filter { it in o.on },
            unread = unread - known,
            access = access ?: o.access.asFarAs(old),
        )
    }

    /** Not carried over when this version looks at more than [old] did, or the extra would pass for "not allowed". */
    private fun Set<SensitiveAccess>?.asFarAs(old: ScanSnapshot) = takeIf { old.accessKnown.containsAll(accessKnown) }

    companion object {
        /** [gaps]: what the reader had to leave out, because a profile alone can't say that its icon wasn't read. */
        fun of(apps: List<AppProfile>, health: List<HealthCheck>, atMs: Long, scanner: Int = 0, system: String = "", gaps: List<Gap> = emptyList()) = ScanSnapshot(
            atMs = atMs,
            apps = apps.distinctBy { it.packageName }.map { a ->
                SavedApp.of(a, iconRead = gaps.none { it.what == AppRules.ICONS_GAP && (it.packages.isEmpty() || a.packageName in it.packages) })
            },
            health = health.distinctBy { it.id }.map { SavedCheck(it.id, it.title, it.state, it.found, it.packages.isNotEmpty()) },
            scanner = scanner,
            system = system,
        )
    }
}

/**
 * Removed and installed again between two scans. Any different time counts, not only a later one, because the clock may
 * have been set back. Built-in apps can't be reinstalled, but Android does move their dates.
 */
internal fun SavedApp.reinstalledSince(o: SavedApp): Boolean =
    !builtIn && !o.builtIn && firstInstallMs > 0 && o.firstInstallMs > 0 && firstInstallMs != o.firstInstallMs
