package com.rfwatch.core.cs.spy

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One change, so that the daily check doesn't tell what monitoring already told. [power] only for [WatchKind.POWER_ON]. */
@Serializable
data class WatchKey(val kind: WatchKind, val packageName: String, val power: Power? = null)

data class WatchFinding(val key: WatchKey, val label: String?)

@Serializable
data class SavedNote(val kind: WatchKind, val atMs: Long, val packageName: String?, val label: String?) {
    fun toNote() = WatchNote(kind, atMs, packageName, label)
}

/** Everything monitoring remembers about changes on this phone, kept in one file. */
@Serializable
data class WatchFile(
    /** Newest first. */
    val notes: List<SavedNote> = emptyList(),
    /** Not dropped with old notes: the last scan can be older than they are, and the daily check would tell everything again. */
    val told: Set<WatchKey> = emptySet(),
    /** Services that were on when last looked, as "package/full.Class". Null: never read. */
    val accessibility: Set<String>? = null,
    val notificationAccess: Set<String>? = null,
    /** When the daily comparison last had an answer. */
    val comparedMs: Long? = null,
) {
    /** [found] put on top, the most serious first. Nothing is lost if the clock is wrong, only sorted by when it was noticed. */
    fun telling(found: List<WatchFinding>, nowMs: Long): WatchFile {
        val new = found.sortedBy { ORDER.indexOf(it.key.kind) }.distinctBy { it.key.kind to it.key.packageName }
            .map { SavedNote(it.key.kind, nowMs, it.key.packageName, it.label) }
        return copy(notes = trim(new + notes, nowMs), told = capped(told + found.map { it.key }))
    }

    fun recent(nowMs: Long): List<SavedNote> = trim(notes, nowMs)

    /** What was noticed while the file couldn't be opened, on top of what was in it. */
    fun over(older: WatchFile, nowMs: Long) = WatchFile(
        notes = trim((notes + older.notes).distinct(), nowMs),
        told = capped(older.told + told),
        accessibility = accessibility ?: older.accessibility,
        notificationAccess = notificationAccess ?: older.notificationAccess,
        comparedMs = comparedMs ?: older.comparedMs,
    )

    fun encode(): String = json.encodeToString(Envelope.serializer(), Envelope(VERSION, this))

    @Serializable
    private data class Envelope(val version: Int, val data: WatchFile)

    companion object {
        const val VERSION = 1
        const val MAX_NOTES = 300
        const val KEEP_MS = 90L * 24 * 3600_000
        private const val MAX_TOLD = 2_000
        const val UNREADABLE = "What RF Watch noticed earlier can't be opened any more."

        private val ORDER = listOf(
            WatchKind.ON_THE_LIST, WatchKind.NEW_SIGNER, WatchKind.ACCESSIBILITY_ON, WatchKind.NOTIFICATIONS_ON,
            WatchKind.ICON_GONE, WatchKind.POWER_ON, WatchKind.APP_ADDED, WatchKind.APP_REMOVED,
        )
        private val ORDINARY = setOf(WatchKind.APP_ADDED, WatchKind.APP_REMOVED)
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        /** A full list drops apps that came and went before anything more telling. */
        private fun trim(all: List<SavedNote>, nowMs: Long): List<SavedNote> {
            val kept = all.filter { it.atMs > nowMs - KEEP_MS }
            if (kept.size <= MAX_NOTES) return kept
            return kept.withIndex().sortedBy { it.value.kind in ORDINARY }.take(MAX_NOTES).sortedBy { it.index }.map { it.value }
        }

        private fun capped(keys: Set<WatchKey>) = if (keys.size <= MAX_TOLD) keys else keys.toList().takeLast(MAX_TOLD).toSet()

        fun decode(text: String): Reading<WatchFile> = try {
            val root = json.parseToJsonElement(text).jsonObject
            if (root["version"]?.jsonPrimitive?.intOrNull != VERSION) Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
            else Reading.Read(json.decodeFromJsonElement<Envelope>(root).data)
        } catch (_: IllegalArgumentException) {
            Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
        }
    }
}

/** What counts as a change worth telling, for monitoring and for the daily comparison. */
object WatchRules {
    /** Monitoring and the daily check can both see the same install happen. */
    private const val JUST_TOLD_MS = 10 * 60_000L

    /** "pkg/.Service:pkg2/pkg2.Other" as full names, so that the same service written another way or in another order is no change. */
    fun components(raw: String?): Set<String> = raw.orEmpty().split(':').mapNotNull { part ->
        val pkg = part.trim().substringBefore('/', "")
        val name = part.trim().substringAfter('/', "")
        if (pkg.isEmpty() || name.isEmpty()) null else "$pkg/${if (name.startsWith('.')) pkg + name else name}"
    }.toSet()

    fun packageOf(component: String) = component.substringBefore('/')

    /**
     * An app was installed ([isNew]) or updated. [certsBefore]: what it was last signed with, also when it was removed in
     * between, because that is how one app is swapped for another. Null or empty: not known, so nothing is said about it.
     */
    fun appEvent(app: AppProfile, isNew: Boolean, certsBefore: List<String>?, onTheList: Boolean, file: WatchFile): List<WatchFinding> = buildList {
        fun add(kind: WatchKind) { add(WatchFinding(WatchKey(kind, app.packageName), app.label)) }
        if (isNew) add(WatchKind.APP_ADDED)
        if (ScanDiff.newSigner(certsBefore.orEmpty(), app.certSha256)) add(WatchKind.NEW_SIGNER)
        // Told once: a listed app that updates every week is no news every week.
        if (onTheList && (isNew || WatchKey(WatchKind.ON_THE_LIST, app.packageName) !in file.told)) add(WatchKind.ON_THE_LIST)
    }

    /** Leaves out what the daily check told minutes ago. */
    fun notJustTold(found: List<WatchFinding>, file: WatchFile, nowMs: Long) = found.filterNot { f ->
        f.key in file.told && file.notes.any { it.kind == f.key.kind && it.packageName == f.key.packageName && kotlin.math.abs(nowMs - it.atMs) < JUST_TOLD_MS }
    }

    /** After a removal, whatever this app does when it comes back is news again. */
    fun forgetting(file: WatchFile, pkg: String) = file.copy(told = file.told.filterTo(LinkedHashSet()) { it.packageName != pkg })

    /** The opposite of [kind] happened to [packages], so [kind] is news again. */
    fun undone(file: WatchFile, kind: WatchKind, packages: Set<String>) =
        file.copy(told = file.told.filterTo(LinkedHashSet()) { it.kind != kind || it.packageName !in packages })

    /**
     * The daily comparison's changes as findings, told ones included. Small changes to built-in apps are left out, because a
     * system update makes dozens, and so are powers that hardly matter. The next real scan lists all of them.
     */
    fun daily(report: ChangeReport, apps: List<AppProfile>, onTheList: (AppProfile) -> Boolean): List<WatchFinding> {
        val byName = apps.associateBy { it.packageName }
        return report.changes.flatMap { c ->
            val app = byName[c.packageName]
            val small = c.level == ChangeLevel.LISTED
            fun one(kind: WatchKind, power: Power? = null) = WatchFinding(WatchKey(kind, c.packageName, power), c.label)
            fun listed() = if (app != null && onTheList(app)) listOf(one(WatchKind.ON_THE_LIST)) else emptyList()
            when (c.type) {
                ChangeType.INSTALLED -> if (small && app?.isSystem == true) emptyList() else
                    // A comparison only says "new" for these, however much they may do by now.
                    listOf(one(WatchKind.APP_ADDED)) + powersOf(app).filter { app?.isSystem != true }.map { one(it.first, it.second) } + listed()
                ChangeType.REINSTALLED -> listOf(one(WatchKind.APP_ADDED)) + listed()
                ChangeType.REMOVED -> listOf(one(WatchKind.APP_REMOVED))
                ChangeType.CERT_CHANGED -> listOf(one(WatchKind.NEW_SIGNER)) + listed()
                ChangeType.ICON_GONE -> if (small) emptyList() else listOf(one(WatchKind.ICON_GONE))
                ChangeType.POWER_ON -> if (small) emptyList() else ScanDiff.powerFor(c.after).let { p -> listOf(one(kindOf(p), p.takeIf { kindOf(p) == WatchKind.POWER_ON })) }
                else -> emptyList()
            }
        }.distinct()
    }

    private fun powersOf(app: AppProfile?) = Power.entries.filter { app?.has(it) == true && ScanDiff.levelOf(it) != ChangeLevel.LISTED }
        .map { p -> kindOf(p) to p.takeIf { kindOf(p) == WatchKind.POWER_ON } }

    private fun kindOf(p: Power?) = when (p) {
        Power.ACCESSIBILITY -> WatchKind.ACCESSIBILITY_ON
        Power.NOTIFICATIONS -> WatchKind.NOTIFICATIONS_ON
        else -> WatchKind.POWER_ON
    }

    /**
     * What stays told after a daily comparison that found [found]. A change that is no longer there may be told again if it
     * comes back, but not when it is only missing because it couldn't be read today. [toldBefore]: as it was when the apps
     * were read, so that what monitoring tells meanwhile isn't dropped.
     */
    fun stillTold(file: WatchFile, toldBefore: Set<WatchKey>, found: List<WatchFinding>, apps: List<AppProfile>, iconsRead: Boolean): WatchFile {
        val here = apps.associateBy { it.packageName }
        val now = found.mapTo(HashSet()) { it.key }
        fun unread(app: AppProfile, p: Power?) = p != null && (app.powers[p] ?: PowerState.UNKNOWN) == PowerState.UNKNOWN
        fun gone(k: WatchKey): Boolean {
            val app = here[k.packageName]
            return when (k.kind) {
                WatchKind.APP_ADDED, WatchKind.APP_REMOVED -> true
                WatchKind.ON_THE_LIST -> app == null
                WatchKind.NEW_SIGNER -> app == null || app.certSha256.isNotEmpty()
                WatchKind.ICON_GONE -> app == null || iconsRead && app.enabled
                WatchKind.ACCESSIBILITY_ON -> app == null || !unread(app, Power.ACCESSIBILITY)
                WatchKind.NOTIFICATIONS_ON -> app == null || !unread(app, Power.NOTIFICATIONS)
                WatchKind.POWER_ON -> app == null || !unread(app, k.power)
            }
        }
        return file.copy(told = file.told.filterTo(LinkedHashSet()) { it in now || it !in toldBefore || !gone(it) })
    }
}
