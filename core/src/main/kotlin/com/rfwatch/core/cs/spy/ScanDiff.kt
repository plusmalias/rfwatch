package com.rfwatch.core.cs.spy

/**
 * What is different from the last scan. Only differences between two things that were both read are reported: a value
 * Android wouldn't give on either side is not a change.
 */
object ScanDiff {

    /** Reserved start of [AppChange.packageName] for a change to the phone, followed by the health check's id. */
    const val PHONE = ":phone:"

    fun diff(old: ScanSnapshot?, new: ScanSnapshot): ChangeReport {
        if (old == null) return ChangeReport(sinceMs = null, changes = emptyList())
        val before = old.apps.associateBy { it.packageName }
        val now = new.apps.associateBy { it.packageName }
        val systemUpdated = old.system != new.system
        val found = ArrayList<Pair<AppChange, Boolean>>()

        for (a in new.apps) {
            val o = before[a.packageName]
            fun add(type: ChangeType, level: ChangeLevel, was: String? = null, becomes: String? = null) {
                found += AppChange(a.packageName, a.label, type, was, becomes, level, new.atMs) to a.builtIn
            }
            if (o == null) add(ChangeType.INSTALLED, newAppLevel(a), becomes = describeNew(a))
            else compare(a, o, old, new, systemUpdated, ::add)
        }
        for (o in old.apps) if (o.packageName !in now) {
            // Someone may be clearing up after themselves.
            val level = if (o.isHidden && !o.fromStore) ChangeLevel.WORTH_A_LOOK else ChangeLevel.LISTED
            found += AppChange(o.packageName, o.label, ChangeType.REMOVED, null, null, level, new.atMs) to o.builtIn
        }
        found += phoneChanges(old, new).map { it to false }

        return ChangeReport(
            // A clock set back since then would put the last scan in the future.
            sinceMs = minOf(old.atMs, new.atMs),
            // A system update touches dozens of built-in apps, so what the owner or someone else put there comes first.
            changes = found.sortedWith(
                compareBy({ it.first.level }, { it.second }, { ORDER.indexOf(it.first.type) }, { it.first.label.lowercase() }, { it.first.packageName }),
            ).map { it.first },
        )
    }

    private fun compare(
        a: SavedApp, o: SavedApp, old: ScanSnapshot, new: ScanSnapshot, systemUpdated: Boolean,
        add: (ChangeType, ChangeLevel, String?, String?) -> Unit,
    ) {
        fun ChangeLevel.forApp() = if (a.builtIn) lower() else this

        if (a.reinstalledSince(o)) add(ChangeType.REINSTALLED, originLevel(a), null, sourceWords(a.source))

        if (newSigner(o.certs, a.certs)) {
            val level = if (a.builtIn && systemUpdated) ChangeLevel.WORTH_A_LOOK else ChangeLevel.LOOK_NOW
            add(ChangeType.CERT_CHANGED, level, o.certs.first(), a.certs.first())
        }

        if (a.icon != null && o.icon != null && a.isHidden != o.isHidden) {
            if (a.isHidden) add(ChangeType.ICON_GONE, ChangeLevel.LOOK_NOW.forApp(), null, null)
            else add(ChangeType.ICON_BACK, ChangeLevel.LISTED, null, null)
        }

        for (p in Power.entries) {
            if (p in a.unread || p in o.unread || p !in old.powersKnown || p !in new.powersKnown) continue
            val isOn = p in a.on
            if (isOn == p in o.on) continue
            if (isOn) add(ChangeType.POWER_ON, levelOf(p).forApp(), null, wordsFor(p))
            else add(ChangeType.POWER_OFF, ChangeLevel.LISTED, wordsFor(p), null)
        }

        // An app that asked for nothing before and has a new version now really did ask for nothing before. Not so if its
        // certificate is missing too: then none of its details were read.
        val accessBefore = o.access ?: if (a.version != o.version && o.certs.isNotEmpty()) emptySet() else null
        if (a.access != null && accessBefore != null) for (s in SensitiveAccess.entries) {
            if (s !in old.accessKnown || s !in new.accessKnown) continue
            val isOn = s in a.access
            if (isOn == s in accessBefore) continue
            if (isOn) add(ChangeType.PERMISSION_ON, s.level.forApp(), null, s.words)
            else add(ChangeType.PERMISSION_OFF, ChangeLevel.LISTED, s.words, null)
        }

        if (!a.builtIn && a.source != o.source && a.source != InstallSource.UNKNOWN && o.source != InstallSource.UNKNOWN) {
            val level = if (o.fromStore && !a.fromStore) ChangeLevel.WORTH_A_LOOK else ChangeLevel.LISTED
            add(ChangeType.SOURCE_CHANGED, level, sourceWords(o.source), sourceWords(a.source))
        }
    }

    /**
     * Both lists have the current signer first. Android checks that a new key was signed off by the old one, and then lists
     * both. That is a normal key change. An empty list means it couldn't be read, which is no change either.
     */
    fun newSigner(before: List<String>, now: List<String>): Boolean =
        before.isNotEmpty() && now.isNotEmpty() && now.first() !in before && before.first() !in now

    private fun phoneChanges(old: ScanSnapshot, new: ScanSnapshot): List<AppChange> {
        val before = old.health.associateBy { it.id }
        return new.health.mapNotNull { c ->
            val o = before[c.id] ?: return@mapNotNull null
            if (c.state == HealthState.COULD_NOT_CHECK || o.state == HealthState.COULD_NOT_CHECK) return@mapNotNull null
            if (c.aboutApps || o.aboutApps) return@mapNotNull null
            // An update can turn six months old overnight, and a reported change stops being shown. Neither is news.
            if (c.found == o.found || c.state == HealthState.GOOD && o.state != HealthState.GOOD && c.id in HealthMemory.REPEATING) return@mapNotNull null
            val level = when {
                c.state > o.state -> if (c.state == HealthState.RISK) ChangeLevel.LOOK_NOW else ChangeLevel.WORTH_A_LOOK
                c.state < o.state -> ChangeLevel.LISTED
                // Same state, different words: another version of RF Watch wrote them, or only time has passed.
                old.scanner != new.scanner || sameButOlder(o.found, c.found) -> return@mapNotNull null
                c.state == HealthState.GOOD -> ChangeLevel.LISTED
                else -> ChangeLevel.WORTH_A_LOOK
            }
            AppChange(PHONE + c.id, c.title, ChangeType.PHONE_SETTING, o.found, c.found, level, new.atMs)
        }
    }

    /** "3 weeks old" and "2 months old" are the same finding; "1 certificate" and "2 certificates" are not. */
    private fun sameButOlder(a: String, b: String): Boolean {
        if (a == b) return true
        val bare = a.replace(AGE, "#")
        return bare != a && bare == b.replace(AGE, "#")
    }

    private val AGE = Regex("""\b(\d+|an?|one)\s+(minute|hour|day|week|month|year)s?\b|\btoday\b|\byesterday\b""", RegexOption.IGNORE_CASE)

    // ---- How much it matters ------------------------------------------------------------------

    /** One step down: a built-in app came with the phone, so the same change says less about it. */
    private fun ChangeLevel.lower() = if (this == ChangeLevel.LOOK_NOW) ChangeLevel.WORTH_A_LOOK else ChangeLevel.LISTED

    private val SavedApp.isHidden: Boolean get() = icon == IconState.NONE || icon == IconState.SWITCHED_OFF
    private val SavedApp.fromStore: Boolean get() = source == InstallSource.PLAY || source == InstallSource.OTHER_STORE

    fun levelOf(p: Power): ChangeLevel = when (p) {
        Power.ACCESSIBILITY, Power.NOTIFICATIONS, Power.DEVICE_ADMIN, Power.DEVICE_OWNER, Power.PROFILE_OWNER,
        Power.SILENT_SCREEN_CAPTURE -> ChangeLevel.LOOK_NOW
        Power.USAGE_ACCESS, Power.OVERLAY, Power.INSTALL_APPS, Power.ALL_FILES, Power.VPN, Power.MOCK_LOCATION, Power.KEYBOARD,
        Power.DEFAULT_SMS, Power.DEFAULT_PHONE, Power.ASSISTANT, Power.CALL_SCREENING, Power.AUTOFILL, Power.LAUNCHER -> ChangeLevel.WORTH_A_LOOK
        Power.WRITE_SETTINGS, Power.BATTERY_EXEMPT, Power.BROWSER -> ChangeLevel.LISTED
    }

    /** Google's own store quietly adds helper apps with no icon, so no icon alone is not enough for [ChangeLevel.LOOK_NOW]. */
    private fun originLevel(a: SavedApp): ChangeLevel = when {
        a.builtIn -> ChangeLevel.LISTED
        a.isHidden && !a.fromStore -> ChangeLevel.LOOK_NOW
        a.isHidden || !a.fromStore -> ChangeLevel.WORTH_A_LOOK
        else -> ChangeLevel.LISTED
    }

    private fun newAppLevel(a: SavedApp): ChangeLevel {
        val holds = a.on.map { levelOf(it) } +
            // Half the apps in a store use the mic, so on a new one that alone is ordinary.
            a.access.orEmpty().filter { it != SensitiveAccess.MICROPHONE }.map { it.level }
        val most = holds.minOrNull() ?: ChangeLevel.LISTED
        return minOf(originLevel(a), if (a.builtIn) most.lower() else most)
    }

    // ---- Words --------------------------------------------------------------------------------

    /** "from a file, no icon, can read your notifications" */
    private fun describeNew(a: SavedApp): String {
        val can = a.on.map { levelOf(it) to wordsFor(it) } + a.access.orEmpty().map { it.level to it.words }
        val notable = can.filter { it.first != ChangeLevel.LISTED }.sortedBy { it.first }.map { it.second }
        val parts = listOfNotNull(sourceWords(a.source), "no icon".takeIf { a.isHidden && !a.builtIn }) +
            notable.take(SHOWN).map { "can $it" } +
            listOfNotNull("and ${notable.size - SHOWN} more".takeIf { notable.size > SHOWN })
        return parts.joinToString(", ")
    }

    private const val SHOWN = 3

    fun sourceWords(s: InstallSource): String = when (s) {
        InstallSource.BUILT_IN -> "came with the phone"
        InstallSource.PLAY -> "from the Play Store"
        InstallSource.OTHER_STORE -> "from another app store"
        InstallSource.FILE -> "from a file"
        InstallSource.COMPUTER -> "from a computer"
        InstallSource.UNKNOWN -> "from an unknown place"
    }

    /** Follows "can now" or "can no longer". */
    fun wordsFor(p: Power): String = when (p) {
        Power.ACCESSIBILITY -> "use accessibility access, which can let it read your screen"
        Power.NOTIFICATIONS -> "read your notifications"
        Power.DEVICE_ADMIN -> "act as a device admin, which makes it hard to remove"
        Power.DEVICE_OWNER -> "manage this whole phone"
        Power.PROFILE_OWNER -> "manage a work profile on this phone"
        Power.USAGE_ACCESS -> "see which apps you use"
        Power.OVERLAY -> "draw over other apps"
        Power.INSTALL_APPS -> "install other apps"
        Power.ALL_FILES -> "read all your files"
        Power.WRITE_SETTINGS -> "change phone settings"
        Power.VPN -> "run a VPN, which your internet traffic can pass through"
        Power.SILENT_SCREEN_CAPTURE -> "record your screen without asking"
        Power.MOCK_LOCATION -> "give other apps a made-up location"
        Power.BATTERY_EXEMPT -> "keep running while the phone saves battery"
        Power.KEYBOARD -> "act as your keyboard, which sees what you type"
        Power.DEFAULT_SMS -> "handle your text messages"
        Power.DEFAULT_PHONE -> "handle your phone calls"
        Power.ASSISTANT -> "act as your assistant"
        Power.CALL_SCREENING -> "screen your calls"
        Power.AUTOFILL -> "fill in your passwords"
        Power.LAUNCHER -> "act as your home screen"
        Power.BROWSER -> "open your web links"
    }

    /** The power that [wordsFor] gave these words for. Null for words of another version of RF Watch. */
    fun powerFor(words: String?): Power? = Power.entries.firstOrNull { wordsFor(it) == words }

    /** One plain sentence for a change, for the screen and the saved record alike. */
    fun sentence(c: AppChange): String = when (c.type) {
        ChangeType.INSTALLED -> "New app" + c.after?.let { ": $it" }.orEmpty()
        ChangeType.REMOVED -> "No longer installed"
        ChangeType.REINSTALLED -> "Removed and installed again" + c.after?.let { ", $it" }.orEmpty()
        ChangeType.POWER_ON, ChangeType.PERMISSION_ON -> "Can now ${c.after}"
        ChangeType.POWER_OFF, ChangeType.PERMISSION_OFF -> "Can no longer ${c.before}"
        ChangeType.CERT_CHANGED -> "Its signature changed, so this may be a different maker's copy"
        ChangeType.ICON_GONE -> "Its icon is gone from your app drawer"
        ChangeType.ICON_BACK -> "Its icon is back in your app drawer"
        ChangeType.SOURCE_CHANGED -> "Now ${c.after}. Before: ${c.before}"
        ChangeType.PHONE_SETTING -> "Was: ${c.before}. Now: ${c.after}"
    }

    private val ORDER = listOf(
        ChangeType.CERT_CHANGED, ChangeType.INSTALLED, ChangeType.ICON_GONE, ChangeType.POWER_ON, ChangeType.PHONE_SETTING,
        ChangeType.PERMISSION_ON, ChangeType.REINSTALLED, ChangeType.SOURCE_CHANGED, ChangeType.REMOVED,
        ChangeType.POWER_OFF, ChangeType.PERMISSION_OFF, ChangeType.ICON_BACK,
    )
}
