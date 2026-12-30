package com.rfwatch.core.cs.spy

/** On our list, but not made to spy or steal. A sure match is worth a look; it is never called known spyware. */
val ThreatCategory.isUnwanted: Boolean get() = this == ThreatCategory.ADWARE || this == ThreatCategory.HACKTOOL || this == ThreatCategory.OTHER

/**
 * Judges one installed app. Only a strong match with the bundled list can say "known spyware". For every other app the
 * most it can say is "look at this", and that comes from combinations: hiding, reading the person, following them,
 * resisting removal and arriving from outside a store. A listed internet address in its code can do it too, because honest apps
 * seldom hold one, but that is never more than "look at this". One permission never does it, because a keyboard, a password
 * manager and a watch app each need something a spy needs too.
 *
 * Points are capped per [EvidenceGroup] so a long permission list can't outweigh what an app actually does. The weights
 * were set on the tuning half of `spyware/app_profiles.tsv` (core test resources); see SpyScorerProfilesTest for how
 * they do on the half that was kept back.
 */
object SpyScorer {

    /** Points at which an app no list knows becomes worth a look. */
    const val LOOK_AT = 30

    /** Points that only apps with several strong signs reach. */
    private const val STANDS_OUT = 60
    private const val RECENT_MS = 30L * 24 * 3600_000

    private const val P = "android.permission."
    private val CAPS = mapOf(
        EvidenceGroup.HIDING to 65, EvidenceGroup.READS_YOU to 45, EvidenceGroup.WATCHES_YOU to 25,
        EvidenceGroup.RESISTS_REMOVAL to 30, EvidenceGroup.STARTS_ITSELF to 5, EvidenceGroup.ORIGIN to 20,
    )

    /** Android's published sample signing keys (SHA-1). Anyone can sign with these, so they prove nothing about who made an app. */
    private val PUBLIC_KEYS = setOf("61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81", "27196E386B875E76ADF700E7EA84E4C6EEE33DFA")

    /** Points for listed addresses in an app's code, all of them together. */
    private const val ADDRESSES_MAX = 30

    /** An app with addresses of this many families carries a list of them, as ad blockers and antivirus apps do. */
    private const val CARRIES_A_LIST = 5

    /** Android 5.1. An app made for it is given every permission at once, without a question. */
    private const val OLD_TARGET = 22

    private val FILE_INSTALLERS = setOf("com.google.android.packageinstaller", "com.android.packageinstaller", "com.samsung.android.packageinstaller", "com.miui.packageinstaller")

    /** Powers worth telling someone about when Android won't say whether they are on. */
    private val MUST_KNOW = listOf(
        Power.ACCESSIBILITY to "read your screen", Power.NOTIFICATIONS to "read your notifications",
        Power.DEVICE_ADMIN to "block its own removal", Power.USAGE_ACCESS to "see which apps you use",
        Power.OVERLAY to "draw over other apps", Power.INSTALL_APPS to "install other apps",
    )

    fun assess(app: AppProfile, allMatches: List<IndicatorMatch>, identity: AppIdentity, nowMs: Long): SpyVerdict {
        val sheet = Sheet()
        val (addOnMatches, matches) = allMatches.partition { it.addOn }
        val real = identity.cert == CertCheck.MATCHES
        // For an app sold openly, the bundled list holds only its name, which is weak. Being sure the app really is the one
        // of that name completes the answer. Google Play lets only the owner of a name use it.
        val named = matches.filter {
            !app.isSystem && it.kind == IndicatorKind.PACKAGE && it.family.category.honest && (real || identity.confirmed || app.install.source == InstallSource.PLAY)
        }.toSet()
        // Malware copies the names of real apps, so a name says nothing about an app we know is the real one.
        val copiedName = (matches - named).filter {
            real && (it.strength == MatchStrength.WEAK || it.kind == IndicatorKind.PACKAGE && !it.family.category.honest) ||
                identity.confirmed && it.strength == MatchStrength.WEAK && it.kind == IndicatorKind.PACKAGE
        }
        val live = (matches - copiedName.toSet()).distinctBy { Triple(it.kind, it.family.name, it.strength) }
        val known = live.filter { it.strength == MatchStrength.STRONG || it in named }
        val unwanted = known.filter { it.family.category.isUnwanted }
        val spyware = known.filterNot { it.family.category.honest || it.family.category.isUnwanted }

        if (copiedName.isNotEmpty()) sheet.add(EvidenceGroup.REASSURING, 0, "Its name is also on a list of apps to watch for, but " + when {
            real -> "its signature shows it comes from its real maker."
            app.isSystem -> "this one came with the phone."
            else -> "it came from Google Play, which lets only the owner of a name use it."
        })
        (spyware + (known - spyware.toSet())).forEach { sheet.add(EvidenceGroup.KNOWN_MATCH, if (it in spyware) 100 else 60, knownText(it)) }
        unwanted.map { it.family.category }.distinct().forEach { sheet.add(EvidenceGroup.KNOWN_MATCH, 0, unwantedText(it)) }
        val dualUse = known.isNotEmpty() && spyware.isEmpty() && unwanted.isEmpty()
        if (dualUse) sheet.add(EvidenceGroup.KNOWN_MATCH, 0, dualUseText(known.first().family))

        val traits = if (app.isSystem) systemApp(app, identity, sheet) else userApp(app, identity, nowMs, sheet)
        val weak = live - known.toSet()
        weak.forEach { sheet.add(EvidenceGroup.KNOWN_MATCH, if (traits.builtIn) 0 else if (askAbout(it, app)) LOOK_AT else 10, weakText(it)) }
        val addOns = addOnMatches.distinctBy { it.family.name }.filter { m -> live.none { it.family.name == m.family.name } }
        addOns.forEach { sheet.add(EvidenceGroup.KNOWN_MATCH, if (app.isSystem) 0 else 9, addOnText(it)) }
        // An address adds nothing to a match that already gets its app shown. Next to a match that doesn't, it still does.
        val settled = (known + weak.filter { askAbout(it, app) }).map { it.family.name }.toSet()
        val address = addresses(app, settled, whyExempt = when {
            real -> "the app is signed by its real maker"
            traits.builtIn -> "the app came with the phone and is signed by the phone's maker"
            else -> null
        }, sheet)
        notRead(app, sheet)

        val score = sheet.total().coerceAtLeast(0)
        // A security app or a voice assistant needs most of what a spy needs. When we are sure it is that well-known app, and it
        // isn't hiding, what it holds is listed but isn't a reason to point at it. Known apps that get misused are on the list.
        val doesItsJob = identity.confirmed && !app.isSystem && !traits.sly
        val judged = when {
            spyware.isNotEmpty() -> VerdictLevel.KNOWN_SPYWARE
            dualUse -> VerdictLevel.KNOWN_DUAL_USE
            unwanted.isNotEmpty() || traits.owner || score >= LOOK_AT && !doesItsJob || weak.any { askAbout(it, app) } || address -> VerdictLevel.LOOK
            else -> VerdictLevel.ORDINARY
        }
        // Nothing of a removed app can run, so it is something to know about and never an alarm.
        val removed = app.leftBehind == LeftBehind.REMOVED
        val level = if (removed && judged != VerdictLevel.ORDINARY) VerdictLevel.LOOK else judged
        val headline = when (level) {
            VerdictLevel.KNOWN_SPYWARE -> categoryLabel(spyware.first().family.category)
            VerdictLevel.KNOWN_DUAL_USE -> openLabel(known.first().family)
            VerdictLevel.LOOK -> if (removed) "Removed, but its data was kept" else unwanted.firstOrNull()?.takeUnless { traits.owner }?.let { categoryLabel(it.family.category) } ?: traits.headline() ?: weak.firstOrNull()?.let(::weakHeadline)
                ?: "Holds an address that is on the known list".takeIf { address } ?: "Hidden from the phone's own app list".takeIf { app.leftBehind == LeftBehind.HIDDEN } ?: "Unusual mix of access"
            VerdictLevel.ORDINARY -> "Nothing unusual found"
        }
        return SpyVerdict(level, score, headline, sheet.lines())
    }

    /**
     * Second pass over the whole phone. The app that brought a spy app in often asks for nothing itself, so on its own it
     * looks ordinary. Stores, built-in apps and apps from a known maker are left alone: they install whatever they are told to.
     */
    fun withInstallers(apps: List<AppReport>): List<AppReport> {
        val brought = apps.filter { r ->
            val from = r.app.install.source
            (r.verdict.level == VerdictLevel.KNOWN_SPYWARE || r.verdict.level == VerdictLevel.LOOK && r.verdict.score >= STANDS_OUT) &&
                from != InstallSource.PLAY && from != InstallSource.OTHER_STORE && r.app.install.installer != r.app.packageName
        }.groupBy { it.app.install.installer }
        return apps.map { r ->
            val b = brought[r.app.packageName]
            if (b == null || r.app.isSystem || r.identity.cert == CertCheck.MATCHES || r.identity.confirmed || r.verdict.level == VerdictLevel.KNOWN_SPYWARE) return@map r
            val line = Evidence(EvidenceGroup.ORIGIN, "It put ${b.joinToString(" and ") { it.app.label }} on this phone, which this scan also points out.", LOOK_AT)
            val dual = r.verdict.level == VerdictLevel.KNOWN_DUAL_USE
            r.copy(verdict = r.verdict.copy(
                level = if (dual) r.verdict.level else VerdictLevel.LOOK, score = r.verdict.score + LOOK_AT,
                headline = if (r.verdict.level == VerdictLevel.ORDINARY) "Installed an app worth a look" else r.verdict.headline,
                evidence = (r.verdict.evidence + line).sortedBy { it.group.ordinal },
            ))
        }
    }

    /**
     * Listed internet addresses in the app's code. Returns whether one of them makes the app worth a look. Never more than that: an
     * honest app can hold such an address too. [settled]: families that already got the app shown, so their addresses add nothing.
     */
    private fun addresses(app: AppProfile, settled: Set<String>, whyExempt: String?, s: Sheet): Boolean {
        val found = app.addresses.valueOrNull().orEmpty()
        val families = found.maxOfOrNull { it.familiesInApp } ?: return false
        if (families >= CARRIES_A_LIST) {
            s.add(EvidenceGroup.ORIGIN, 0, "Its code holds addresses of $families different names on the known list. Ad blockers, antivirus apps and other checkers carry lists like that, so this isn't counted.")
            return false
        }
        var left = ADDRESSES_MAX
        var look = false
        for (a in found) {
            if (a.family.name in settled) continue
            val why = when {
                whyExempt != null -> "But $whyExempt, so this isn't counted."
                a.veryOld && a.lastSeenYear == null -> "The list doesn't say when that address was last in use, so this isn't counted."
                a.veryOld -> "The address was last seen in use in ${a.lastSeenYear}, and old ones get new owners, so this isn't counted."
                a.strength == MatchStrength.WEAK -> "Honest apps can use that address too, so this isn't counted."
                else -> null
            }
            if (why == null) look = true
            s.add(EvidenceGroup.KNOWN_MATCH, if (why == null) left else 0, addressText(a, why))
            if (why == null) left = 0
        }
        return look
    }

    // ---- Apps someone installed -----------------------------------------------------------------

    private fun userApp(app: AppProfile, id: AppIdentity, nowMs: Long, s: Sheet): Traits {
        val t = Traits()
        val real = id.cert == CertCheck.MATCHES
        val play = app.install.source == InstallSource.PLAY
        val store = play || app.install.source == InstallSource.OTHER_STORE
        val held = app.granted
        val outside = origin(app, real, nowMs, s) && !real
        val removed = app.leftBehind == LeftBehind.REMOVED
        when (app.leftBehind) {
            LeftBehind.HIDDEN -> s.add(EvidenceGroup.HIDING, 9, "It is still on this phone, but Android leaves it out of the ordinary list of apps.")
            LeftBehind.REMOVED -> s.add(EvidenceGroup.HIDING, 5, "It was removed from this phone, but its data was kept. It can't run, and putting it back would bring the data back too.")
            null -> {}
        }
        if (app.targetSdk in 1..OLD_TARGET) s.add(EvidenceGroup.ORIGIN, if (store) 4 else 8, "It is made for a very old Android, which lets it have its permissions without asking you one by one.")
        // The sample key has its own line.
        if (app.debugSigned && app.certSha1.firstOrNull()?.uppercase() !in PUBLIC_KEYS) s.add(EvidenceGroup.ORIGIN, 8, "It is signed with a test key, the kind developers use before an app is finished, so we can't tell who made it.")

        // Hiding and pretending
        when {
            removed -> {}
            !app.enabled -> s.add(EvidenceGroup.REASSURING, 0, "This app is disabled, so it can't run until someone turns it back on.")
            app.icon == IconState.SWITCHED_OFF -> { t.hidden = true; s.add(EvidenceGroup.HIDING, 25, "It had an app icon, and the icon has been switched off so you won't see it.") }
            app.icon == IconState.NONE && id.sameMaker && !play && !real -> s.add(EvidenceGroup.HIDING, 0, "It has no app icon. It is signed by a maker we know from other apps, and add-ons are often like that.")
            app.icon == IconState.NONE && (play || real) -> s.add(EvidenceGroup.HIDING, 0, "It has no app icon. That is normal for an add-on that comes from a store.")
            app.icon == IconState.NONE -> { t.hidden = true; s.add(EvidenceGroup.HIDING, 15, "It has no app icon, so you won't see it among your apps.") }
        }
        if (!real) id.imitates?.let { t.pretends = !play; s.add(EvidenceGroup.HIDING, if (play) 5 else if (store) 15 else 25, sentence(it)) }
        if (id.cert == CertCheck.DIFFERENT) {
            t.notReal = !play
            s.add(EvidenceGroup.HIDING, if (play) 5 else 40, "It uses the identity of a well-known app, but it isn't signed by that app's maker.")
        }
        val sly = t.sly

        // Jobs you gave it explain a power, but only for an app that isn't hiding.
        fun job(p: Power) = !sly && app.has(p)
        // Copied from the old phone, so the paired watch most likely was too.
        val moved = app.install.source == InstallSource.UNKNOWN && app.install.installer in AppRules.PHONE_COPIERS
        val pairs = !sly && (store || real || id.sameMaker || moved) && app.requested.any { it.startsWith(P + "REQUEST_COMPANION_") }
        val phoneApp = job(Power.DEFAULT_PHONE) || job(Power.CALL_SCREENING)

        // Reads you
        val seesScreen = accessibility(app, s, t, eased = job(Power.AUTOFILL), home = job(Power.LAUNCHER))
        if (app.accessibilityUnblocked) s.add(EvidenceGroup.READS_YOU, 8, "Android blocks Accessibility for apps from a file. Someone lifted that block for this app.")
        if (app.has(Power.NOTIFICATIONS)) {
            t.reads += "your notifications"
            when {
                pairs -> s.add(EvidenceGroup.READS_YOU, 6, "It can read your notifications. Apps that pair with a watch or another device need this to pass them on.")
                job(Power.LAUNCHER) || phoneApp -> s.add(EvidenceGroup.READS_YOU, 6, "It can read your notifications, which home screen and phone apps use to show missed calls and new messages.")
                else -> s.add(EvidenceGroup.READS_YOU, 15, "It can read your notifications, including messages and login codes.")
            }
        }
        val sms = P + "READ_SMS" in held
        if (sms || P + "RECEIVE_SMS" in held) when {
            job(Power.DEFAULT_SMS) -> s.add(EvidenceGroup.READS_YOU, 0, "It can read your text messages because it is your messages app.")
            sms -> { t.reads += "your messages"; s.add(EvidenceGroup.READS_YOU, if (pairs) 3 else 10, "It can read your text messages.") }
            else -> s.add(EvidenceGroup.READS_YOU, 3, "It can see new text messages as they arrive.")
        }
        if (P + "READ_CALL_LOG" in held) when {
            phoneApp || pairs -> s.add(EvidenceGroup.READS_YOU, 0, if (pairs) "It can see your call list, which a watch or paired device uses to show who rang." else "It can see your call list because it handles your calls.")
            else -> { t.reads += "your call list"; s.add(EvidenceGroup.READS_YOU, 7, "It can see who you call and who calls you.") }
        }
        if (P + "READ_CONTACTS" in held) s.add(EvidenceGroup.READS_YOU, 2, "It can read your contacts.")
        if (app.has(Power.USAGE_ACCESS)) s.add(EvidenceGroup.READS_YOU, 3, "It can see which apps you use and when.")
        if (app.has(Power.ALL_FILES)) s.add(EvidenceGroup.READS_YOU, 2, "It can open all the files on your phone.")
        if (app.has(Power.KEYBOARD)) when {
            !outside -> s.add(EvidenceGroup.READS_YOU, 0, "It is one of your keyboards, so it sees what you type with it. That is how every keyboard works.")
            else -> { t.reads += "what you type"; s.add(EvidenceGroup.READS_YOU, 15, "It is one of your keyboards, so it sees what you type, and it didn't come from a store.") }
        }

        // Watches and follows you
        val follows = P + "ACCESS_BACKGROUND_LOCATION" in held
        when {
            follows -> { t.follows = true; s.add(EvidenceGroup.WATCHES_YOU, 10, "It can follow your location even when you aren't using it.") }
            P + "ACCESS_FINE_LOCATION" in held && "location" in app.selfStart.serviceTypes -> s.add(EvidenceGroup.WATCHES_YOU, 4, "It can follow your location while it runs.")
        }
        if (P + "RECORD_AUDIO" in held) when {
            "microphone" in app.selfStart.serviceTypes -> s.add(EvidenceGroup.WATCHES_YOU, 5, "It can use the microphone, and can keep using it while the screen shows something else.")
            else -> s.add(EvidenceGroup.WATCHES_YOU, 3, "It can use the microphone.")
        }
        if (P + "CAMERA" in held) s.add(EvidenceGroup.WATCHES_YOU, 2, "It can use the camera.")
        when {
            app.has(Power.SILENT_SCREEN_CAPTURE) -> { t.reads += "your screen"; s.add(EvidenceGroup.WATCHES_YOU, 15, "It can record your screen without asking you each time.") }
            "mediaProjection" in app.selfStart.serviceTypes -> s.add(EvidenceGroup.WATCHES_YOU, 3, "It is built to record or share the screen.")
        }
        if (P + "PROCESS_OUTGOING_CALLS" in held && !phoneApp && !pairs) s.add(EvidenceGroup.WATCHES_YOU, 5, "It is told every number you dial. Hidden apps use this to open when a secret code is dialled.")

        // Hard to remove, starts itself
        t.admin = app.has(Power.DEVICE_ADMIN)
        t.owner = app.has(Power.DEVICE_OWNER)
        when {
            t.owner -> s.add(EvidenceGroup.RESISTS_REMOVAL, 30, "It controls this whole phone, the way an employer or school controls a phone it hands out. Check that you know who set this up.")
            app.has(Power.PROFILE_OWNER) -> s.add(EvidenceGroup.RESISTS_REMOVAL, 10, "It manages a work profile on this phone. That is normal if you set one up for work or study.")
            t.admin -> s.add(EvidenceGroup.RESISTS_REMOVAL, 18, "It is a device admin, so it can't be removed the usual way until that is switched off.")
        }
        if (app.selfStart.atBoot) s.add(EvidenceGroup.STARTS_ITSELF, 2, "It starts by itself when the phone starts.")
        if (app.has(Power.BATTERY_EXEMPT)) s.add(EvidenceGroup.STARTS_ITSELF, 2, "It is allowed to keep running when the phone would normally put apps to sleep.")

        // Worth more together than apart
        val kinds = listOf(
            app.has(Power.NOTIFICATIONS) || sms || P + "RECEIVE_SMS" in held, P + "READ_CALL_LOG" in held, follows || P + "ACCESS_FINE_LOCATION" in held,
            P + "RECORD_AUDIO" in held, P + "CAMERA" in held, P + "READ_CONTACTS" in held, P + "READ_CALENDAR" in held, seesScreen,
            app.has(Power.ALL_FILES) || P + "READ_MEDIA_IMAGES" in held || P + "READ_EXTERNAL_STORAGE" in held,
        ).count { it }
        val strong = listOf(seesScreen, app.has(Power.NOTIFICATIONS), t.admin).count { it }
        if (sly && (strong > 0 || kinds >= 3)) s.add(EvidenceGroup.HIDING, 20, "It hides or pretends to be something else, and it can also read or follow you. Honest apps rarely do both.")
        if (outside && strong >= 2) s.add(EvidenceGroup.READS_YOU, 10, "It holds more than one of the strongest powers an app can have, and it didn't come from a store.")
        if (outside && kinds >= 5) s.add(EvidenceGroup.READS_YOU, 10, "It can collect $kinds different kinds of personal information, and it didn't come from a store.")
        if (follows && t.admin) s.add(EvidenceGroup.RESISTS_REMOVAL, 8, "It can follow your location and it is hard to remove.")

        // What counts in its favour. An app that hides or pretends gets the sentence but no credit.
        val credit = if (sly) 0 else 1
        when {
            real -> s.add(EvidenceGroup.REASSURING, -40 * credit, "It is signed by its real maker" + (id.maker?.let { ", $it" } ?: "") + ".")
            id.confirmed && play -> s.add(EvidenceGroup.REASSURING, 0, "It's a well-known app, and Google Play lets only its maker use that name.")
            app.signedByPlatform && app.certSha1.firstOrNull()?.uppercase() !in PUBLIC_KEYS -> s.add(EvidenceGroup.REASSURING, -15 * credit, "It is signed by the phone's maker.")
            id.sameMaker -> s.add(EvidenceGroup.REASSURING, -15 * credit, "It is signed by a maker we know from other apps.")
        }
        when (app.install.source) {
            InstallSource.PLAY -> s.add(EvidenceGroup.REASSURING, -10 * credit, "Installed from Google Play. That helps, though spy apps have got into it before.")
            InstallSource.OTHER_STORE -> s.add(EvidenceGroup.REASSURING, -8 * credit, "Installed from an app store.")
            else -> {}
        }
        val asks = app.requested + app.granted
        if (asks.isNotEmpty() && P + "INTERNET" !in asks && P + "SEND_SMS" !in asks)
            s.add(EvidenceGroup.REASSURING, -10 * credit, "It never asks for internet access, so it can't send anything out by itself.")
        return t
    }

    // ---- Apps that came with the phone ------------------------------------------------------------

    /**
     * Built-in apps hold sensitive permissions by design and often have no icon, so permissions don't count here and a
     * missing icon counts little. The phone maker's signature settles it for a file that came with the phone. It isn't
     * the last word on a replaced file: some phones use Android's public sample keys, and makers' real keys have leaked.
     */
    private fun systemApp(app: AppProfile, id: AppIdentity, s: Sheet): Traits {
        val t = Traits()
        val publicKey = app.certSha1.firstOrNull()?.uppercase() in PUBLIC_KEYS
        val real = id.cert == CertCheck.MATCHES
        t.owner = app.has(Power.DEVICE_OWNER)
        if (t.owner) s.add(EvidenceGroup.RESISTS_REMOVAL, 30, "It controls this whole phone, the way an employer or school controls a phone it hands out. Check that you know who set this up.")
        if (app.signedByPlatform && !app.isUpdatedSystem) {
            t.builtIn = true
            s.add(EvidenceGroup.REASSURING, 0, "It came with the phone and is signed by the phone's maker.")
            return t
        }
        val phoneMaker = app.signedByPlatform && !publicKey
        // We hold no certificate for it, but we know the app, and Android takes an update only from whoever signed the first one.
        val known = !real && !phoneMaker && !publicKey && id.confirmed
        if (known) s.add(EvidenceGroup.REASSURING, -15, "It came with the phone, and it's an app we know" + (id.maker?.let { " from $it" } ?: "") + ".")
        else if (phoneMaker) s.add(EvidenceGroup.REASSURING, -15, "It came with the phone and has been updated since. The update is signed by the phone's maker.")
        else if (app.isUpdatedSystem && !real) s.add(EvidenceGroup.ORIGIN, 5, "It came with the phone, but its file has been replaced since.")
        else if (!real) s.add(EvidenceGroup.ORIGIN, 0, "It is part of the phone's software, but it isn't signed by the phone's maker. Many phones have a few like this.")
        if (publicKey) s.add(EvidenceGroup.ORIGIN, 8, "It is signed with a sample key that anyone can use, so we can't tell who made it.")

        // Empty test parts and the like have no icon, an Android name and sometimes a sample key, yet can do nothing.
        // So how a built-in app looks counts only once it holds a power that lets it read or resist someone.
        val holdsPower = app.has(Power.ACCESSIBILITY) || app.has(Power.NOTIFICATIONS) || app.has(Power.DEVICE_ADMIN)
        fun ifPowerful(points: Int) = if (holdsPower) points else 0
        when {
            !app.enabled -> s.add(EvidenceGroup.REASSURING, 0, "This app is disabled, so it can't run until someone turns it back on.")
            // With a verified start nobody can have added a built-in app, and phone makers switch off the icons of parts that aren't for
            // this model. An app signed with a key that anyone has could still have been replaced.
            app.icon == IconState.SWITCHED_OFF && !real && app.startVerified && !publicKey ->
                s.add(EvidenceGroup.HIDING, 0, "Its app icon is switched off. This phone's software was checked when it started, so the app came from the phone's maker, and makers do this.")
            app.icon == IconState.SWITCHED_OFF && !real -> { t.hidden = true; s.add(EvidenceGroup.HIDING, ifPowerful(20), "It had an app icon, and the icon has been switched off so you won't see it.") }
            app.icon == IconState.NONE && !real && !phoneMaker && !known -> { t.hidden = true; s.add(EvidenceGroup.HIDING, ifPowerful(10), "It has no app icon. Many built-in parts don't, so this only matters together with other things.") }
        }
        if (!real) id.imitates?.let { t.pretends = true; s.add(EvidenceGroup.HIDING, ifPowerful(20), sentence(it)) }
        if (id.cert == CertCheck.DIFFERENT) s.add(EvidenceGroup.HIDING, ifPowerful(10), "It uses the identity of a well-known app, but it isn't signed by that app's maker. Phone makers sometimes sign their own copy.")
        val seesScreen = accessibility(app, s, t, eased = false, home = false)
        if (app.has(Power.NOTIFICATIONS)) {
            t.reads += "your notifications"
            s.add(EvidenceGroup.READS_YOU, if (app.has(Power.LAUNCHER) || app.has(Power.ASSISTANT)) 0 else 15, "It can read your notifications, including messages and login codes.")
        }
        t.admin = app.has(Power.DEVICE_ADMIN)
        if (t.admin && !t.owner) s.add(EvidenceGroup.RESISTS_REMOVAL, 15, "It is a device admin, so it can't be switched off the usual way until that is turned off.")
        val strong = listOf(seesScreen, app.has(Power.NOTIFICATIONS), t.admin).count { it }
        if (strong > 0 && (t.pretends || app.icon == IconState.SWITCHED_OFF && t.hidden))
            s.add(EvidenceGroup.HIDING, 20, "It hides or pretends to be something else, and it can also read or follow you. Honest apps rarely do both.")
        if (real) s.add(EvidenceGroup.REASSURING, -40, "It came with the phone and is signed by its real maker" + (id.maker?.let { ", $it" } ?: "") + ".")
        return t
    }

    // ---- Shared pieces ---------------------------------------------------------------------------

    /**
     * Returns whether it can read the screen or the typing. [eased]: it also fills in your passwords, which explains it.
     * [home]: it is your home screen, which explains tapping but not reading.
     */
    private fun accessibility(app: AppProfile, s: Sheet, t: Traits, eased: Boolean, home: Boolean): Boolean {
        if (!app.has(Power.ACCESSIBILITY)) return false
        val can = app.accessibility
        val screen = AccessibilityAbility.READS_SCREEN in can || AccessibilityAbility.TAKES_SCREENSHOTS in can
        val keys = AccessibilityAbility.SEES_KEYS in can
        val taps = AccessibilityAbility.TAPS_FOR_YOU in can
        when {
            eased && (screen || keys) -> s.add(EvidenceGroup.READS_YOU, 10, "It can read your screen. It also fills in your passwords, and password managers use this to find the right boxes.")
            screen && keys -> s.add(EvidenceGroup.READS_YOU, 25, "It can read your screen and see what you type in other apps.")
            screen -> s.add(EvidenceGroup.READS_YOU, 20, "It can read what is on your screen.")
            keys -> s.add(EvidenceGroup.READS_YOU, 20, "It can see what you type in other apps.")
            taps && home -> s.add(EvidenceGroup.READS_YOU, 6, "It can tap and swipe for you in other apps. Home screen apps use this for gestures, such as a double tap to lock.")
            taps -> s.add(EvidenceGroup.READS_YOU, 12, "It can tap and swipe for you in other apps.")
            else -> s.add(EvidenceGroup.READS_YOU, 15, "It is switched on under Accessibility. Android didn't say exactly what it can do there.")
        }
        if (screen) t.reads += "your screen" else if (keys) t.reads += "what you type" else t.controls = true
        return screen || keys
    }

    /** Returns whether we know it came from outside a store. No record, or copied from an old phone, is not knowing. */
    private fun origin(app: AppProfile, real: Boolean, nowMs: Long, s: Sheet): Boolean {
        val by = app.install.installer
        val outside = when (app.install.source) {
            InstallSource.PLAY, InstallSource.OTHER_STORE, InstallSource.BUILT_IN -> false
            InstallSource.COMPUTER -> { s.add(EvidenceGroup.ORIGIN, 15, "It was put on the phone from a computer over a cable."); true }
            InstallSource.FILE, InstallSource.UNKNOWN -> when {
                by == app.packageName -> { s.add(EvidenceGroup.ORIGIN, 3, "It updates itself instead of using an app store."); true }
                by in AppRules.PHONE_COPIERS -> { s.add(EvidenceGroup.ORIGIN, 0, "It was copied across from another phone."); false }
                by != null && by !in FILE_INSTALLERS -> { s.add(EvidenceGroup.ORIGIN, 12, "Another app on this phone put it here, not a store: $by."); true }
                app.install.source == InstallSource.FILE -> { s.add(EvidenceGroup.ORIGIN, 8, "It was installed from a file, not from an app store."); true }
                else -> { s.add(EvidenceGroup.ORIGIN, 0, "Android has no record of where it came from. That isn't counted for or against it."); false }
            }
        }
        if (app.install.firstInstallMs > 0 && nowMs - app.install.firstInstallMs in 0 until RECENT_MS) s.add(EvidenceGroup.ORIGIN, if (outside && !real) 3 else 0, "It was installed in the last 30 days.")
        if (app.certSha1.firstOrNull()?.uppercase() in PUBLIC_KEYS) s.add(EvidenceGroup.ORIGIN, 8, "It is signed with a sample key that anyone can use, so we can't tell who made it.")
        return outside
    }

    private fun notRead(app: AppProfile, s: Sheet) {
        val unknown = MUST_KNOW.filter { app.powers[it.first] == PowerState.UNKNOWN }.map { it.second }
        if (unknown.isNotEmpty()) s.add(EvidenceGroup.READS_YOU, 0, "Android wouldn't say whether it can ${orList(unknown)}. That isn't counted for or against it.")
        if (app.hashes is Reading.NotRead && app.leftBehind != LeftBehind.REMOVED) s.add(EvidenceGroup.ORIGIN, 0, "Its file wasn't read, so we couldn't compare it with the files on the known list.")
    }

    /**
     * Whether a shared name is enough to ask about. For apps sold openly the name on the list is usually the app itself,
     * wherever it came from. For the rest a store's own copy of a common name is most likely a different app.
     */
    private fun askAbout(m: IndicatorMatch, app: AppProfile): Boolean = when {
        app.isSystem || m.kind != IndicatorKind.PACKAGE || m.family.category == ThreatCategory.OTHER -> false
        m.family.category.honest -> true
        else -> app.install.source != InstallSource.PLAY && app.install.source != InstallSource.OTHER_STORE
    }

    // ---- Words -----------------------------------------------------------------------------------

    /** The list names some apps one by one and others by kind, such as "Call recorder apps". Null for the first sort. */
    fun kind(f: FamilyInfo): String? = f.name.takeIf { f.category.honest && (" apps" in it || it.endsWith(" trackers") || "watchers for" in it) }
        ?.removePrefix("Other ")?.let { if (it.drop(1).take(1).any(Char::isLowerCase)) it.replaceFirstChar(Char::lowercase) else it }

    /** Not every app in the tracking group follows your location: some record calls or forward messages. */
    private fun openLabel(f: FamilyInfo): String = when {
        kind(f) != null -> "On a list of ${kind(f)}"
        f.category == ThreatCategory.TRACKING && f.does.isNotEmpty() && f.does.none { "location" in it } -> "App that can be used to watch someone"
        else -> categoryLabel(f.category)
    }

    private fun whatItIs(f: FamilyInfo): String =
        if (f.category.honest) openLabel(f).let { if (it.startsWith("App ")) "an a" + it.drop(1) else describe(f.category) } else describe(f.category)

    private fun addOnText(m: IndicatorMatch) = "One of its add-on files is the same as one listed under ${m.family.name}, ${kind(m.family)?.let { "a list of $it" } ?: whatItIs(m.family)}. " +
        "Its main file isn't, and honest apps can share an add-on, so this isn't proof."

    private fun addressText(a: AddressMatch, notCounted: String?): String =
        "Its code holds an internet address, ${a.host}, that is listed under ${a.family.name}, ${kind(a.family)?.let { "a list of $it" } ?: whatItIs(a.family)}. " +
            (notCounted ?: "An app can hold an address for honest reasons, so this isn't proof.")

    private fun knownText(m: IndicatorMatch): String {
        kind(m.family)?.let { if (m.kind == IndicatorKind.PACKAGE) return "Its name is on a list of $it." }
        val what = whatItIs(m.family)
        return when (m.kind) {
            IndicatorKind.PACKAGE -> "Its name is on the known list as ${m.family.name}, $what."
            IndicatorKind.CERT_SHA1, IndicatorKind.CERT_SHA256 -> "Its signature is on the known list as ${m.family.name}, $what."
            else -> "Its file is an exact match for ${m.family.name}, $what."
        }
    }

    private fun dualUseText(f: FamilyInfo) = if (kind(f) != null) "Many people use apps like this honestly, but they can also be used to watch someone. Did you set it up?"
    else "This app is sold openly and many people use it honestly, but someone may be using this to follow you" +
        (if (f.category == ThreatCategory.REMOTE_ACCESS) " or control your phone" else "") + ". Did you set it up?"

    private fun unwantedText(c: ThreatCategory) = when (c) {
        ThreatCategory.ADWARE -> "Apps like this fill the phone with ads, and some also collect information about you. They aren't listed as a way to watch someone."
        ThreatCategory.HACKTOOL -> "Some people put tools like this on their own phone, to test its security. If you didn't, someone may have used it to get into this phone."
        else -> "We don't know enough about it to say what it does."
    }

    private fun weakText(m: IndicatorMatch): String = when {
        m.family.category == ThreatCategory.OTHER && m.kind != IndicatorKind.PACKAGE -> "It is signed with a key that many unrelated apps share, so this alone means little."
        m.kind == IndicatorKind.CERT_SHA1 || m.kind == IndicatorKind.CERT_SHA256 ->
            "Its signature also appears on ${m.family.name}, but honest apps share that signature, so this alone means little."
        m.kind == IndicatorKind.PACKAGE && kind(m.family) != null -> "Its name is on a list of ${kind(m.family)}. If you didn't put it here, someone may be using it to watch you."
        m.family.category.honest -> "Its name is on a list of apps like this: ${m.family.name}. If you didn't put it here, someone may be using this to follow you."
        m.family.category == ThreatCategory.OTHER -> "Its name is on a list of ordinary apps that are sometimes misused: ${m.family.name}."
        else -> "It has the same name as ${m.family.name}, ${describe(m.family.category)}. Other apps can have that name too, so this isn't confirmed."
    }

    private fun weakHeadline(m: IndicatorMatch) = if (kind(m.family) != null) openLabel(m.family) else if (m.family.category.honest) openLabel(m.family).replaceFirstChar { it.lowercase() }.let { "May be a" + (if (it.startsWith("app")) "n " else " ") + it } else when (m.family.category) {
        ThreatCategory.ADWARE -> "Same name as an app with aggressive ads, not confirmed"
        ThreatCategory.HACKTOOL -> "Same name as a hacking tool, not confirmed"
        ThreatCategory.FRAUD -> "Same name as a scam app, not confirmed"
        ThreatCategory.BANKER, ThreatCategory.RAT, ThreatCategory.TROJAN, ThreatCategory.SPYLOAN -> "Same name as known malware, not confirmed"
        else -> "Same name as known spyware, not confirmed"
    }

    private fun describe(c: ThreatCategory) = when (c) {
        ThreatCategory.STALKERWARE -> "an app sold to secretly watch someone's phone"
        ThreatCategory.PARENTAL -> "a parental control app"
        ThreatCategory.TRACKING -> "a location tracking app"
        ThreatCategory.REMOTE_ACCESS -> "a remote control app"
        ThreatCategory.MERCENARY -> "spyware sold to governments"
        ThreatCategory.STATE -> "spyware used by a government or a group close to one"
        ThreatCategory.BANKER -> "malware that steals bank logins"
        ThreatCategory.RAT -> "malware that lets a stranger control the phone"
        ThreatCategory.SPYLOAN -> "a loan app that takes people's personal data"
        ThreatCategory.ADWARE -> "an app that shows aggressive ads"
        ThreatCategory.FRAUD -> "a scam app"
        ThreatCategory.HACKTOOL -> "a hacking tool"
        ThreatCategory.TROJAN -> "a harmful app"
        ThreatCategory.OTHER -> "an app to be careful with"
    }

    fun categoryLabel(c: ThreatCategory): String = when (c) {
        ThreatCategory.STALKERWARE -> "Known spyware"
        ThreatCategory.PARENTAL -> "Parental control app"
        ThreatCategory.TRACKING -> "Location tracking app"
        ThreatCategory.REMOTE_ACCESS -> "Remote control app"
        ThreatCategory.MERCENARY -> "Spyware sold to governments"
        ThreatCategory.STATE -> "State-linked spyware"
        ThreatCategory.BANKER -> "Steals bank logins"
        ThreatCategory.RAT -> "Remote access malware"
        ThreatCategory.SPYLOAN -> "Loan app that takes your data"
        ThreatCategory.ADWARE -> "On a list of apps that show aggressive ads"
        ThreatCategory.FRAUD -> "Scam app"
        ThreatCategory.HACKTOOL -> "A hacking tool"
        ThreatCategory.TROJAN -> "Harmful app"
        ThreatCategory.OTHER -> "On a list of apps to be careful with"
    }

    private fun orList(items: List<String>) = if (items.size == 1) items[0] else items.dropLast(1).joinToString(", ") + " or " + items.last()
    private fun sentence(text: String) = text.trim().let { if (it.endsWith(".")) it else "$it." }

    /** What stood out, for the headline and the final decision. */
    private class Traits {
        var hidden = false; var pretends = false; var notReal = false
        var admin = false; var owner = false; var follows = false; var controls = false; var builtIn = false
        val reads = LinkedHashSet<String>()
        val sly get() = hidden || pretends || notReal

        fun headline(): String? {
            if (owner) return "Controls this whole phone"
            val how = when { hidden -> "Hidden"; pretends -> "Pretends to be something else"; notReal -> "Not from its real maker"; else -> null }
            val does = when {
                reads.isNotEmpty() -> "reads " + reads.take(2).joinToString(" and ")
                controls -> "can control your screen"
                follows && admin -> "is hard to remove and can follow you"
                follows -> "can follow your location"
                admin -> "is hard to remove"
                else -> null
            }
            return when {
                how != null && does != null -> "$how, and $does"
                how != null -> how
                does != null && follows && !does.contains("follow") -> does.replaceFirstChar { it.uppercase() } + ", and can follow you"
                else -> does?.removePrefix("is ")?.replaceFirstChar { it.uppercase() }
            }
        }
    }

    /** Collects evidence and keeps each group under its cap. */
    private class Sheet {
        private val out = ArrayList<Evidence>()
        private val used = HashMap<EvidenceGroup, Int>()
        fun add(g: EvidenceGroup, points: Int, text: String) {
            val room = CAPS[g]?.let { it - (used[g] ?: 0) } ?: Int.MAX_VALUE
            val n = if (points > 0) points.coerceAtMost(room.coerceAtLeast(0)) else points
            used[g] = (used[g] ?: 0) + n
            out += Evidence(g, text, n)
        }
        fun total() = out.sumOf { it.points }
        fun lines(): List<Evidence> = out.sortedBy { it.group.ordinal }
    }
}
