package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.AccessibilityAbility
import com.rfwatch.core.cs.spy.Advice
import com.rfwatch.core.cs.spy.AppActivity
import com.rfwatch.core.cs.spy.AppChange
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.BackgroundWords
import com.rfwatch.core.cs.spy.CertCheck
import com.rfwatch.core.cs.spy.ChangeReport
import com.rfwatch.core.cs.spy.ChangeType
import com.rfwatch.core.cs.spy.DataUse
import com.rfwatch.core.cs.spy.FamilyInfo
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.HelpContact
import com.rfwatch.core.cs.spy.IconState
import com.rfwatch.core.cs.spy.IndicatorKind
import com.rfwatch.core.cs.spy.InstallInfo
import com.rfwatch.core.cs.spy.InstallSource
import com.rfwatch.core.cs.spy.MatchStrength
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.PairedKind
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.PowerState
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SafetyAdvice
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.SensorDiaryEntry
import com.rfwatch.core.cs.spy.SensorDiaryWords
import com.rfwatch.core.cs.spy.SensorKind
import com.rfwatch.core.cs.spy.SensorUse
import com.rfwatch.core.cs.spy.ServiceRun
import com.rfwatch.core.cs.spy.SpyScorer
import com.rfwatch.core.cs.spy.ThreatCategory
import com.rfwatch.core.cs.spy.TrackerHit
import com.rfwatch.core.cs.spy.UseState
import com.rfwatch.core.cs.spy.VerdictLevel
import com.rfwatch.core.cs.spy.WatchKind
import com.rfwatch.core.cs.spy.WatchNote
import com.rfwatch.core.cs.spy.WhyNot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The clock and the person's own way of writing time, passed in so the words can be tested. */
class Times(
    val nowMs: Long,
    val zone: ZoneId = ZoneId.systemDefault(),
    val h24: Boolean = false,
    val locale: Locale = Locale.getDefault(),
) {
    private val hour = DateTimeFormatter.ofPattern(if (h24) "HH:mm" else "h:mm a", locale)
    fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone)
    val today: LocalDate = at(nowMs).toLocalDate()
    fun hour(ms: Long): String = at(ms).format(hour)

    /** "Today", "Yesterday", "Monday", "12 December" or "12 December 2025". */
    fun day(date: LocalDate): String {
        val back = ChronoUnit.DAYS.between(date, today)
        return when {
            back == 0L -> "Today"
            back == 1L -> "Yesterday"
            back in 2..6 -> date.format(DateTimeFormatter.ofPattern("EEEE", locale))
            date.year == today.year -> date.format(DateTimeFormatter.ofPattern("d MMMM", locale))
            else -> date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale))
        }
    }
    fun day(ms: Long) = day(at(ms).toLocalDate())

    /** Lower-case inside a sentence, but weekdays and months keep their capital. */
    fun dayInside(date: LocalDate) = day(date).let { if (it == "Today" || it == "Yesterday") it.lowercase() else it }
    fun dayInside(ms: Long) = dayInside(at(ms).toLocalDate())

    fun ago(ms: Long): String {
        val gone = nowMs - ms
        return when {
            gone < 0 -> "${dayInside(ms)}, ${hour(ms)}" // the clock was changed
            gone < 60_000 -> "just now"
            gone < 3_600_000 -> "${gone / 60_000} min ago"
            gone < 86_400_000 -> "${gone / 3_600_000} h ago"
            else -> dayInside(ms)
        }
    }
}

data class ResultWords(val heading: String, val lines: List<String>)

/**
 * Every sentence the spyware tab shows. SpywareWordsTest reads this file and fails on words that promise
 * too much or frighten, and on any sentence written anywhere else in this folder.
 */
object SpywareWords {
    // ---- Whole tab
    const val TITLE = "Spyware check"
    const val PROTECT = "Protect"
    const val HIDE = "Hide"
    const val HIDE_FOR_READER = "Hide: close the app now"
    const val NO_APP_LIST = "This edition can't see your apps, so it can't look for spyware."
    const val NO_APP_LIST_WHY = "Google Play limits which apps may see your full app list. The other editions can."
    const val OPEN_SETTINGS = "Open Settings"
    const val SETTINGS_FAILED = "Couldn't open Settings. Look under Settings, Apps."

    fun title(page: SpywarePage): String = when (page) {
        SpywarePage.Home -> TITLE
        SpywarePage.LookAt -> "Apps to look at"
        SpywarePage.AllApps -> "All apps"
        is SpywarePage.App -> APP_DETAILS
        SpywarePage.Running -> "What's running"
        SpywarePage.Trackers -> "Hidden trackers"
        SpywarePage.Health -> "Phone health"
        SpywarePage.Changes -> "What changed"
        SpywarePage.Since -> "Installed since"
        SpywarePage.Deep -> "Deep scan"
        SpywarePage.Links -> "Check a link or file"
        SpywarePage.Facts -> "About the list"
        SpywarePage.Safety -> "Worried someone is watching?"
        SpywarePage.Gaps -> COULD_NOT_CHECK
        SpywarePage.Paired -> "Paired devices"
        SpywarePage.Data -> "Data sent and received"
        SpywarePage.Diary -> "Mic, camera and location"
        SpywarePage.Noticed -> "Noticed while monitoring"
        SpywarePage.Look -> LOOK_YOURSELF
        SpywarePage.More -> "More"
    }

    const val COULD_NOT_CHECK = "Couldn't check"

    // ---- How every page opens: one line, one next step, and the rest under a fold
    const val HOW = "How this works"
    const val NEXT = "Next"
    fun next(text: String) = "$NEXT: $text"
    const val NEXT_AGAIN = "check again after someone else has had your phone."
    const val NEXT_KNOW_APPS = "check that you know the apps below."
    const val NEXT_READ_FIRST = "read the steps below before you do anything."
    const val NEXT_ALLOW = "allow it in Settings, then come back here."
    const val NEXT_BLUETOOTH = "turn on Bluetooth, then come back here."
    const val NEXT_UNLOCK = "unlock the phone, then come back here."
    const val SEE_NOT_CHECKED = "See what wasn't checked"
    fun startWith(name: String) = "Start with $name"
    fun nextStartWith(name: String) = "start with \"$name\"."
    const val SOME_FAILED = "Some checks didn't work."
    fun knownCount(count: Int) = n(count, "known spyware app", "known spyware apps")
    fun lookCount(count: Int) = "${apps(count)} to look at."

    // ---- The parts of the first page, in order
    fun homePart(p: HomePart) = when (p) {
        HomePart.APPS -> "Your apps"
        HomePart.DID -> "What they did"
        HomePart.CONNECTIONS -> "Your connections"
        HomePart.PHONE -> "Your phone"
        HomePart.LOOK -> LOOK_YOURSELF
    }
    const val TAP_TO_SEE = "Tap to see"

    // ---- Scanning
    const val SCAN = "Scan this phone"
    const val SCAN_AGAIN = "Scan again"
    const val TRY_AGAIN = "Try again"
    const val STOP = "Stop"
    const val FIRST_HEADING = "Check this phone for spyware"
    const val FIRST_LINE = "Nothing leaves this phone."
    const val WHAT_IT_CHECKS = "What this checks"
    val WHAT_IT_CHECKS_LINES = listOf(
        "Your apps, what they can do, and your phone's settings.",
        "It can miss new or well-hidden spyware.",
        "It never removes or changes anything.",
    )
    const val KEEPS_GOING = "You can leave this screen. The scan keeps going."
    const val STOPPED = "Scan stopped"
    const val STOPPED_LINE = "Nothing was saved."
    const val NO_RESULT = "No result"
    const val NO_RESULT_LINE = "Android didn't give us the app list, so nothing was checked."
    fun noResult(w: WhyNot): List<String> = listOf(NO_RESULT_LINE) + if (w == WhyNot.FAILED) emptyList() else listOf("${why(w)}.")
    const val DONE_FOR_READER = "Done"
    const val NOW_FOR_READER = "Now"
    const val LATER_FOR_READER = "Not started"

    fun step(s: ScanStep) = when (s) {
        ScanStep.APP_LIST -> "App list"
        ScanStep.SPECIAL_POWERS -> "Special powers"
        ScanStep.APP_FILES -> "App files"
        ScanStep.KNOWN_SPYWARE -> "Known spyware list"
        ScanStep.WHATS_RUNNING -> "What's running"
        ScanStep.PHONE_HEALTH -> "Phone health"
        ScanStep.CHANGES -> "What changed"
    }

    fun stepNow(s: ScanStep) = when (s) {
        ScanStep.APP_LIST -> "Listing your apps"
        ScanStep.SPECIAL_POWERS -> "Checking special powers"
        ScanStep.APP_FILES -> "Checking app files"
        ScanStep.KNOWN_SPYWARE -> "Checking the spyware list"
        ScanStep.WHATS_RUNNING -> "Checking what's running"
        ScanStep.PHONE_HEALTH -> "Checking phone health"
        ScanStep.CHANGES -> "Checking what changed"
    }

    fun count(done: Int, total: Int) = if (total > 0) "$done of $total" else ""
    fun lastScan(ms: Long, t: Times) = "Last scan: ${t.dayInside(ms)}, ${t.hour(ms)}"

    // ---- The result
    private fun n(count: Int, one: String, many: String) = "$count ${if (count == 1) one else many}"
    fun apps(count: Int) = n(count, "app", "apps")

    private const val CAN_BE_MISSED = "New or hidden spyware can be missed."

    private const val NONE_KNOWN_PARTLY = "No known spyware in what we could check."

    private const val LIST_BROKEN = "The list of known spyware couldn't be opened, so your apps weren't compared with it."

    /** At most three lines: the result card must be readable at a glance. */
    fun result(v: ReportView, t: Times): ResultWords {
        val total = v.report.apps.size
        val stale = t.nowMs - v.report.atMs > STALE_DAYS * 86_400_000L
        val checked = "${apps(total)} checked · ${t.ago(v.report.atMs)}"
        val missed = when {
            !v.report.partlyChecked -> null
            v.report.gaps.any { it.hidesApps } -> "This phone may be hiding some apps from us."
            v.partlyReadApps > 0 -> "${v.partlyReadApps} of ${apps(total)} couldn't be fully checked."
            else -> SOME_FAILED
        }
        val look = v.toLookAt.size.let { if (it > 0) lookCount(it) else null }
        return when {
            v.known.isNotEmpty() -> ResultWords(knownCount(v.known.size), listOfNotNull(checked, missed))
            total == 0 -> ResultWords(NO_RESULT, listOf(NO_RESULT_LINE))
            v.report.db.total == 0 -> ResultWords("Only partly checked", listOfNotNull(LIST_BROKEN, look))
            v.report.partlyChecked -> ResultWords(
                "Only partly checked", listOfNotNull(NONE_KNOWN_PARTLY, missed, look),
            )
            stale -> ResultWords(
                "Last checked ${t.dayInside(v.report.atMs)}",
                listOfNotNull("No known spyware found then. Apps may have changed since.", look),
            )
            else -> ResultWords("No known spyware found", listOfNotNull(look, checked, CAN_BE_MISSED))
        }
    }

    fun couldNotCheck(count: Int) = "Couldn't check: ${n(count, "thing", "things")}"

    // ---- The rows on the first page
    fun markedNote(marked: Int): String? = if (marked == 0) null else "$marked marked as yours"

    fun runningNote(v: ReportView): String = when (val b = v.report.background) {
        is Reading.Read -> v.seenRunning?.let { "${apps(it)} ran in the background" } ?: why(WhyNot.ANDROID_TOO_OLD)
        is Reading.NotRead -> why(b.why)
    }

    fun trackersNote(s: TrackerState): String = when (s) {
        TrackerState.NotRun -> "Tap to look inside your apps"
        TrackerState.Failed -> why(WhyNot.FAILED)
        is TrackerState.Running -> "Looking: ${count(s.done, s.total)}"
        is TrackerState.Done -> s.apps.count { it.tier == TrackerTier.WORTH_A_LOOK }
            .let { if (it > 0) "${apps(it)} worth a look" else "${apps(s.checked)} checked" }
    }

    fun healthFine(v: ReportView) = "${healthSummary(v)}. ${if (v.healthChecked < v.report.health.size) "$HEALTH_GOOD in those" else HEALTH_GOOD}."
    fun healthLook(v: ReportView) = "${v.healthToLookAt} to look at. ${healthSummary(v)}."
    fun healthNote(v: ReportView): String = when {
        v.report.health.isEmpty() -> HEALTH_NONE
        v.healthToLookAt > 0 -> "${v.healthToLookAt} to look at"
        else -> healthSummary(v)
    }

    fun changesNote(r: Reading<ChangeReport>, t: Times): String = when (r) {
        is Reading.NotRead -> if (r.why == WhyNot.NEEDS_PERMISSION) REMEMBER_OFF else why(r.why)
        is Reading.Read -> {
            val since = r.value.sinceMs
            val c = r.value.changes
            when {
                since == null -> FIRST_SCAN
                c.isEmpty() -> "Nothing new since ${t.dayInside(since)}"
                else -> listOf(
                    Triple(c.count { it.type == ChangeType.INSTALLED || it.type == ChangeType.REINSTALLED }, "new app", "new apps"),
                    Triple(c.count { it.type == ChangeType.POWER_ON || it.type == ChangeType.PERMISSION_ON }, "new power", "new powers"),
                    Triple(c.count { it.type == ChangeType.REMOVED }, "removed", "removed"),
                ).filter { it.first > 0 }.joinToString(", ") { n(it.first, it.second, it.third) }.ifEmpty { n(c.size, "change", "changes") }
            }
        }
    }

    const val FIRST_SCAN = "Scan again another day to see"

    fun why(w: WhyNot): String = when (w) {
        WhyNot.ANDROID_HIDES_IT -> "Android hides this from every app"
        WhyNot.NEEDS_USAGE_ACCESS -> "Needs usage access"
        WhyNot.NEEDS_DEEP_SCAN -> "Needs the deep scan"
        WhyNot.NEEDS_PERMISSION -> "Needs a permission that is off"
        WhyNot.ANDROID_TOO_OLD -> "This Android version doesn't say"
        WhyNot.PHONE_LOCKED -> "The phone was locked. Unlock it and scan again"
        WhyNot.NOT_ON_THIS_PHONE -> "This phone doesn't have it"
        WhyNot.FIRST_SCAN -> FIRST_SCAN
        WhyNot.FORMAT_NOT_RECOGNISED -> "Android gave an answer we couldn't read"
        WhyNot.TIMED_OUT -> "It took too long"
        WhyNot.BLUETOOTH_OFF -> "Bluetooth is off"
        WhyNot.FAILED -> "It didn't work this time"
    }

    // ---- Safety
    val HELP = listOf(
        HelpContact("Emergency", "000", "Police, fire or ambulance in Australia."),
        HelpContact("1800RESPECT", "1800 737 732", "Support for domestic, family and sexual violence in Australia, at any hour."),
    )
    fun contact(c: HelpContact) = "${c.name}: ${c.reach}"

    fun advice(k: AdviceKind) = when (k) {
        AdviceKind.DONT_REMOVE_YET -> Advice(
            "Don't remove it yet",
            "Whoever put it there may notice. If you could be in danger, get advice first, on a different phone.", contacts = HELP,
        )
        AdviceKind.KEEP_AS_IS -> Advice("Keep this phone as it is", "Don't reset it. Get expert help, on a different phone.")
        AdviceKind.REMOVE -> Advice(
            "Remove this app",
            "Then change your passwords on a different phone. If someone close to you could have put it there, get advice first.", contacts = HELP, warning = SafetyAdvice.CAN_ALERT,
        )
    }
    fun gone(contacts: List<HelpContact>) = Advice(
        "It's gone, but someone may notice",
        "Whoever put it there may see that it stopped working. If you could be in danger, get advice first, on a different phone. " +
            "Some apps only hide, so scan again.", contacts = contacts.ifEmpty { HELP },
    )
    const val WHAT_TO_DO = "What to do next"
    const val IF_YOU_REMOVE = "If you decide to remove it"

    /** Heading and text, in the order a person needs them. */
    val SAFETY_STEPS = listOf(
        "Get help on a different phone" to "Use one the other person has never had. Someone who checks this phone can see this app is on it.",
        "Don't remove anything yet" to "The person who put it there may notice. Talk it through with someone first.",
        "Keep proof" to "Take a photo of the screen with another phone. A screenshot can sync to an account someone else can see.",
        "It may not be an app" to "Someone who knows your password can see your messages, photos and location without touching this phone.",
    )
    const val HIDE_EXPLAINED = "Hide closes the app at once. It doesn't erase the scan, and it can't stop spyware that has already seen the screen."

    // ---- App rows and labels
    fun category(c: ThreatCategory) = when (c) {
        ThreatCategory.STALKERWARE -> "Known spyware"
        ThreatCategory.MERCENARY -> "Spyware sold to governments"
        ThreatCategory.STATE -> "State-linked spyware"
        ThreatCategory.RAT -> "Remote access malware"
        ThreatCategory.BANKER -> "Steals bank logins"
        ThreatCategory.TROJAN -> "Harmful app"
        ThreatCategory.OTHER -> "On a list of apps to be careful with"
        ThreatCategory.FRAUD -> "Scam app"
        ThreatCategory.SPYLOAN -> "Loan app that takes your data"
        ThreatCategory.ADWARE -> "On a list of apps that show aggressive ads"
        ThreatCategory.HACKTOOL -> "A hacking tool"
        ThreatCategory.PARENTAL -> "Parental control app"
        ThreatCategory.TRACKING -> "Location tracking app"
        ThreatCategory.REMOTE_ACCESS -> "Remote control app"
    }

    const val WEAK_MATCH = "Same name as known spyware, not confirmed"

    fun rowNote(r: AppReport): String? = when (r.verdict.level) {
        VerdictLevel.KNOWN_SPYWARE -> r.mainMatch?.let { category(it.family.category) } ?: KNOWN_HEADING
        VerdictLevel.KNOWN_DUAL_USE -> r.verdict.headline.ifBlank { r.mainMatch?.let { category(it.family.category) } ?: "Can be used to watch someone" }
        VerdictLevel.LOOK -> r.verdict.headline.ifBlank { if (r.matches.isNotEmpty()) WEAK_MATCH else "Unusual access" }
        VerdictLevel.ORDINARY -> null
    }

    fun source(i: InstallSource): String = when (i) {
        InstallSource.BUILT_IN -> "Came with the phone"
        InstallSource.PLAY -> "From Google Play"
        InstallSource.OTHER_STORE -> "From another app store"
        InstallSource.FILE -> "Not from an app store"
        InstallSource.COMPUTER -> "Installed from a computer"
        InstallSource.UNKNOWN -> "Android doesn't say where it came from"
    }

    // ---- App details
    const val APP_DETAILS = "App details"
    const val NOT_IN_SCAN = "This app wasn't in the last scan."
    const val NO_LONGER_INSTALLED = "This app is no longer installed."
    const val UNKNOWN_APP = "We don't know this app. That isn't a bad sign by itself."
    const val WHY_LISTED = "Why it's listed"
    const val WHAT_WE_SAW = "What we saw"
    const val IN_ITS_FAVOUR = "In its favour"
    const val CAN_DO = "What it can do now"
    const val CAN_DO_NOTHING = "No special access is on."
    const val CAN_DO_NOT_READ = "We didn't see any special access, but we couldn't check all of it."
    const val OFF_NOW = "Built in, but off now"
    const val POWERS_NOT_READ = COULD_NOT_CHECK
    const val ACTIVITY = "When it was active"
    const val ORIGIN = "Where it came from"
    const val TECHNICAL = "Technical details"
    const val TRACKERS_INSIDE = "Trackers inside"
    const val ABOUT_TRACKERS = "About hidden trackers"
    const val SAVE_RECORD = "Save a record"
    const val APP_IN_SETTINGS = "Open in Settings"
    const val ACCESSIBILITY_SETTINGS = "Accessibility settings"
    const val ADMIN_SETTINGS = "Device admin settings"
    const val YES_MINE = "Yes, it's mine"
    const val NOT_SURE = "Not sure"
    const val UNMARK = "Undo"
    const val MARKED_LINE = "It stays on the list, lower down. If its signature changes, we ask again."
    const val NOT_SURE_LINE = "Ask anyone who has set up this phone for you. If you could be in danger, get advice first, on a different phone."
    const val CERT_DIFFERENT = "Its signature isn't its maker's. It may be a copy."
    const val DID_YOU = "Did you set it up?"
    const val QUESTION_LINE = "Many ordinary apps look like this."
    const val BY_ITSELF = "What it can do by itself"
    const val DO_YOU_KNOW = "Do you know this app?"

    /** What it is, in one or two sentences. Null when we have nothing to say. */
    fun whatItIs(r: AppReport): String? {
        // On an app with nothing unusual, a shared name or key says nothing about what it is.
        val m = r.mainMatch?.takeIf { r.verdict.level != VerdictLevel.ORDINARY } ?: return r.identity.what
        val name = m.family.name
        SpyScorer.kind(m.family)?.let { return r.identity.what ?: "Its name is on a list of $it." }
        if (m.strength == MatchStrength.WEAK && r.verdict.level != VerdictLevel.KNOWN_DUAL_USE) return listOfNotNull(
            r.identity.what,
            when (m.kind) {
                IndicatorKind.PACKAGE -> "It has the same name as $name, but honest apps can use that name too."
                // A key anyone can sign with names no app. "Why it's listed" explains it.
                IndicatorKind.CERT_SHA1, IndicatorKind.CERT_SHA256 -> if (m.family.category == ThreatCategory.OTHER) null else "It has the same signature as $name, but honest apps share that signature too."
                else -> "Its file is on a list under $name, but that isn't confirmed."
            },
        ).joinToString(" ").ifEmpty { null }
        return when (m.family.category) {
            ThreatCategory.PARENTAL -> "This is $name, made for watching a child's phone. It can also be used to watch an adult."
            ThreatCategory.TRACKING -> "This is $name. People use it to find a lost phone or share where they are. It can also be used to follow someone."
            ThreatCategory.REMOTE_ACCESS -> "This is $name. People use it for tech help. It can also be used to watch a phone."
            ThreatCategory.STALKERWARE -> "It matches $name, an app used to watch someone's phone in secret."
            ThreatCategory.MERCENARY -> "It matches $name, spyware sold to governments."
            ThreatCategory.STATE -> "It matches $name, spyware used by a government or a group close to one."
            ThreatCategory.BANKER -> "It matches $name, which steals bank logins."
            ThreatCategory.RAT -> "It matches $name, which lets someone control a phone from far away."
            else -> "It matches $name."
        }
    }

    fun about(f: FamilyInfo) = "About ${f.name}"

    fun aboutLines(f: FamilyInfo): List<Pair<String, String>> = listOfNotNull(
        f.does.takeIf { it.isNotEmpty() }?.let { "What it takes" to it.joinToString(", ") },
        f.hides.ifBlank { null }?.let { "How it hides" to it },
        f.soldAs.ifBlank { null }?.let { "Sold as" to it },
        f.aliases.takeIf { it.isNotEmpty() }?.let { "Also called" to it.joinToString(", ") },
        f.seen.ifBlank { null }?.let { "Seen" to it },
        f.refs.takeIf { it.isNotEmpty() }?.let { "Read more" to it.joinToString("\n") },
    )

    fun power(p: Power): String = when (p) {
        Power.ACCESSIBILITY -> "Read your screen"
        Power.NOTIFICATIONS -> "Read notifications"
        Power.DEVICE_ADMIN -> "Resist being removed"
        Power.DEVICE_OWNER -> "Manage the whole phone"
        Power.PROFILE_OWNER -> "Manage the work profile"
        Power.USAGE_ACCESS -> "See which apps you use"
        Power.OVERLAY -> "Draw over apps"
        Power.INSTALL_APPS -> "Install apps"
        Power.ALL_FILES -> "Open all your files"
        Power.WRITE_SETTINGS -> "Change phone settings"
        Power.VPN -> "Carry your internet traffic"
        Power.SILENT_SCREEN_CAPTURE -> "Record the screen without asking"
        Power.MOCK_LOCATION -> "Fake this phone's location"
        Power.BATTERY_EXEMPT -> "Keep running while the phone sleeps"
        Power.KEYBOARD -> "See what you type"
        Power.DEFAULT_SMS -> "Handle all your messages"
        Power.DEFAULT_PHONE -> "Handle your calls"
        Power.ASSISTANT -> "Act as your assistant"
        Power.CALL_SCREENING -> "Screen your calls"
        Power.AUTOFILL -> "Fill in passwords"
        Power.LAUNCHER -> "Be your home screen"
        Power.BROWSER -> "Open your links"
    }

    private fun ability(a: AccessibilityAbility) = when (a) {
        AccessibilityAbility.READS_SCREEN -> "Read your screen"
        AccessibilityAbility.SEES_KEYS -> "See what you type"
        AccessibilityAbility.TAPS_FOR_YOU -> "Tap and swipe for you"
        AccessibilityAbility.TAKES_SCREENSHOTS -> "Take screenshots"
    }

    /** What the app can do at this moment, most telling first. Only what is switched on. */
    fun canDo(a: AppProfile): List<String> {
        fun has(vararg p: String) = p.any { "android.permission.$it" in a.granted }
        return buildList {
            if (a.has(Power.ACCESSIBILITY)) {
                if (a.accessibility.isEmpty()) add("Use Accessibility") else a.accessibility.sorted().forEach { add(ability(it)) }
            }
            if (has("READ_SMS", "RECEIVE_SMS")) add("Read messages")
            if (a.has(Power.NOTIFICATIONS)) add(power(Power.NOTIFICATIONS))
            if (has("READ_CALL_LOG", "PROCESS_OUTGOING_CALLS")) add("See calls")
            if (has("ACCESS_BACKGROUND_LOCATION")) add("See your location, even in the background")
            else if (has("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION")) add("See your location")
            if (has("RECORD_AUDIO")) add("Use the mic")
            if (has("CAMERA")) add("Use the camera")
            if (has("READ_CONTACTS")) add("Read contacts")
            if (has("READ_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO")) add("See your photos")
            if (has("READ_CALENDAR")) add("Read your calendar")
            if (has("SEND_SMS")) add("Send messages")
            Power.entries.filter { it != Power.ACCESSIBILITY && it != Power.NOTIFICATIONS && a.has(it) }.forEach { add(power(it)) }
            if (a.selfStart.atBoot) add("Start with the phone")
        }.distinct()
    }

    /** An app we couldn't read all of may hold something we don't know about. */
    fun canDoNothing(a: AppProfile, gaps: List<Gap> = emptyList()): String =
        if (powersNotRead(a).isEmpty() && gaps.none { it.isFailure && a.packageName in it.packages }) CAN_DO_NOTHING else CAN_DO_NOT_READ

    fun offNow(a: AppProfile): List<String> = Power.entries.filter { a.powers[it] == PowerState.AVAILABLE }.map(::power)
    /** A power that is missing altogether wasn't read either. */
    fun powersNotRead(a: AppProfile): List<String> = Power.entries.filter { (a.powers[it] ?: PowerState.UNKNOWN) == PowerState.UNKNOWN }.map(::power)

    fun originLines(i: InstallInfo, builtIn: Boolean, t: Times): List<String> = buildList {
        add(source(if (builtIn) InstallSource.BUILT_IN else i.source) + ".")
        // Built-in apps carry the date the system image was made, which tells a person nothing.
        if (!builtIn) add(
            if (i.firstInstallMs > 0) "Installed ${t.dayInside(i.firstInstallMs)}, ${t.hour(i.firstInstallMs)}."
            else "Android didn't give an install date.",
        )
        if (i.lastUpdateMs > 0 && i.lastUpdateMs - i.firstInstallMs > 60_000) add("Updated ${t.dayInside(i.lastUpdateMs)}.")
    }

    /** What Android recorded for one app. */
    fun recorded(a: AppActivity?, t: Times): List<String> = if (a == null) listOf("Android gave us no records for this app.") else buildList {
        val last = a.runs.maxByOrNull { it.endMs ?: Long.MAX_VALUE }
        if (last == null) add("No background runs recorded.")
        else {
            add("Ran in the background ${n(a.runs.size, "time", "times")}. The latest:")
            add(run(last, null, t))
        }
        add(a.lastOpenedMs?.let { "You last opened it ${t.ago(it)}." } ?: "No record of you opening it.")
        a.dataBytes?.let { add("Used ${bytes(it)} of data.") }
    }

    /** What an app could do by itself. Not proof that it did. */
    fun allowed(a: AppProfile): List<String> = when {
        !a.enabled -> listOf("Switched off, so it can't run.")
        a.stopped -> listOf("Stopped, so it can't start itself until someone opens it.")
        a.selfStart.atBoot -> listOf("Can start with the phone.")
        else -> emptyList()
    }

    fun activityNotRead(w: WhyNot) = "Not checked. ${why(w)}."

    fun technical(r: AppReport): List<Pair<String, String>> = buildList {
        val a = r.app
        add("Package" to a.packageName)
        r.matches.forEach { m ->
            val strength = if (m.strength == MatchStrength.STRONG) "strong" else "weak"
            add("Match" to listOf(if (m.addOn) "add-on file" else indicator(m.kind), strength, m.family.name, m.source, m.seen).filter { it.isNotBlank() }.joinToString(", "))
            add("Matched on" to m.value)
        }
        add("Version" to "${tidy(a.versionName ?: "?")} (${a.versionCode})")
        a.install.installer?.let { add("Installer" to it) }
        r.identity.maker?.let { add("Maker" to it) }
        when (r.identity.cert) {
            CertCheck.MATCHES -> add("Signature" to "The maker's")
            CertCheck.DIFFERENT -> add("Signature" to "Not the maker's")
            CertCheck.NO_RECORD -> Unit
        }
        a.certSha256.forEach { add("Cert SHA-256" to it) }
        a.certSha1.forEach { add("Cert SHA-1" to it) }
        when (val h = a.hashes) {
            is Reading.Read -> add("File SHA-256" to h.value.sha256)
            is Reading.NotRead -> add("File" to "Not checked. ${why(h.why)}.")
        }
        if (a.icon != IconState.VISIBLE) add("App icon" to if (a.icon == IconState.NONE) "None" else "Switched off")
        if (a.selfStart.serviceTypes.isNotEmpty()) add("Services may use" to a.selfStart.serviceTypes.sorted().joinToString(", "))
        add("Score" to r.verdict.score.toString())
        if (a.granted.isNotEmpty()) add("Permissions on" to tidy(a.granted.map { it.substringAfterLast('.') }.sorted().joinToString(", "), 4_000))
    }

    fun indicator(k: IndicatorKind) = when (k) {
        IndicatorKind.PACKAGE -> "package name"
        IndicatorKind.CERT_SHA1, IndicatorKind.CERT_SHA256 -> "signature"
        IndicatorKind.APK_SHA256, IndicatorKind.APK_SHA1, IndicatorKind.APK_MD5 -> "exact file"
    }

    // ---- App lists
    const val SEARCH = "Search apps"
    const val ERASE_SEARCH = "Empty the search"
    const val NO_MATCH = "No apps match."
    const val NOTHING_HERE = "No apps here."
    const val SHOW_ALL = "Show all apps"
    const val KNOWN_HEADING = "Known spyware"
    const val LOOK_HEADING = "Look at these"
    const val MINE_HEADING = "Marked as yours"
    fun knownNone(v: ReportView): String = when {
        v.report.db.total == 0 -> LIST_BROKEN
        v.report.partlyChecked -> "$NONE_KNOWN_PARTLY $CAN_BE_MISSED"
        else -> "No known spyware found. $CAN_BE_MISSED"
    }
    fun lookNone(v: ReportView): String = if (v.report.partlyChecked) "No apps to look at, in what we could check." else "No apps to look at."
    const val LOOK_LINE = "Often fine. Check that you know each one."
    fun someOf(shown: Int, total: Int) = "$shown of ${apps(total)}"
    fun sort(s: AppSort) = when (s) {
        AppSort.IMPORTANT -> "Sort: most important"
        AppSort.NAME -> "Sort: name"
        AppSort.NEWEST -> "Sort: newest"
    }

    fun filter(f: AppFilter) = when (f) {
        AppFilter.TO_LOOK_AT -> "To look at"
        AppFilter.NOT_FROM_STORE -> "Not from a store"
        AppFilter.NO_ICON -> "No icon"
        AppFilter.NEW -> "New"
        AppFilter.READS_SCREEN -> "Reads the screen"
        AppFilter.READS_NOTIFICATIONS -> "Reads notifications"
        AppFilter.HARD_TO_REMOVE -> "Hard to remove"
        AppFilter.MIC -> "Mic"
        AppFilter.CAMERA -> "Camera"
        AppFilter.LOCATION -> "Location"
        AppFilter.MESSAGES -> "Messages"
        AppFilter.DRAWS_OVER -> "Draws over apps"
        AppFilter.SEES_APPS -> "Sees which apps you use"
        AppFilter.INSTALLS_APPS -> "Installs apps"
        AppFilter.STARTS_ITSELF -> "Starts itself"
        AppFilter.MINE -> "Marked as yours"
        AppFilter.BUILT_IN -> "Built in"
    }
    fun filterChip(f: AppFilter, count: Int) = "${filter(f)} $count"

    // ---- What's running
    const val HIDDEN_BY_ANDROID = "Android hides this"
    const val TURN_ON_USAGE = "Turn on usage access to see which apps ran."
    const val SHOW_ME_HOW = "Show me how"
    const val RIGHT_NOW = "Right now"
    const val NOBODY_NAMED = "Android doesn't say which app."
    const val SCREEN_CAPTURED = "Capturing the screen now"
    const val NO_RUNS = "Nothing recorded for this choice."
    const val RUNS_NOT_RECORDED = "This Android version keeps no record of what ran in the background."
    const val PART_MISSING = "Part of this couldn't be read, so something may be missing."
    fun sensorPeriod(fromMs: Long?, t: Times) =
        if (fromMs == null) "This phone only says when each app last used each of these." else "Mic, camera and location records: ${period(fromMs, t).replaceFirstChar { it.lowercase() }}"
    const val BY_APP = "By app"
    const val BY_TIME = "By time"
    const val NOW = "Now"
    const val WAKES = "Wakes itself up"
    fun runningNow(a: DeepApp, t: Times): String {
        val since = a.running.mapNotNull { it.sinceMs }.minOrNull()
        return listOfNotNull(n(a.running.size, "service", "services"), since?.let { "since ${t.dayInside(it)}, ${t.hour(it)}" }).joinToString(" · ") + "." +
            mayUse(a.running.flatMapTo(HashSet()) { it.types })
    }
    fun wakes(a: DeepApp): String {
        val often = a.wakes.mapNotNull { it.everyMs }.filter { it > 0 }.minOrNull()
        val count = a.wakes.mapNotNull { it.count }.sum()
        return listOfNotNull(
            often?.let { "Every ${duration(it)}" }, count.takeIf { it > 0 }?.let { n(it, "time so far", "times so far") },
            "carries on after a restart".takeIf { a.wakes.any { it.survivesRestart } },
        ).joinToString(" · ").ifEmpty { n(a.wakes.size, "timer", "timers") }
    }
    const val CANT_SHOW = "What this can't show"
    val CANT_SHOW_LINES = listOf(
        "Android hides some background work from other apps.",
        "Running is normal for music, fitness, backup and VPN apps.",
        "\"Allowed to use\" doesn't mean it did.",
        "Records of what removed apps did are gone. Only the total data they used is kept.",
    )
    fun period(fromMs: Long, t: Times) = "From ${t.dayInside(fromMs)}, ${t.hour(fromMs)}, the oldest record Android kept"
    fun showBuiltIn(count: Int) = "Show ${n(count, "entry", "entries")} from built-in apps"
    const val SHOW_BUILT_IN_APPS = "Show built-in apps"
    const val HIDE_BUILT_IN = "Leave out built-in apps"
    fun canStart(count: Int) = "Can start itself: $count"
    const val CAN_START_LINE = "Allowed to start with the phone. Not proof that it ran."
    fun timelineFilter(f: TimelineFilter) = when (f) {
        TimelineFilter.SCREEN_OFF -> "Screen off"
        TimelineFilter.SENSORS -> "Mic, camera, location"
        TimelineFilter.ALL -> "All"
    }

    private fun mayUse(types: Set<String>): String {
        val named = listOfNotNull(
            "the mic".takeIf { "microphone" in types }, "the camera".takeIf { "camera" in types },
            "location".takeIf { "location" in types }, "screen recording".takeIf { "mediaProjection" in types },
        )
        return if (named.isEmpty()) "" else " Allowed to use ${named.joinToString(", ")}."
    }

    /** One background run. [underDay]: it sits below a heading with its day, so the day isn't repeated. */
    fun run(r: ServiceRun, underDay: LocalDate?, t: Times): String {
        val start = r.startMs
        val end = r.endMs
        fun point(ms: Long, day: LocalDate?) = if (day == t.at(ms).toLocalDate()) t.hour(ms) else "${t.dayInside(ms)}, ${t.hour(ms)}"
        val from = start?.let { point(it, underDay) }
        // An end on another day must say so, or "9:41 pm to 6:02 am" reads as one evening.
        val until = end?.let { point(it, start?.let { s -> t.at(s).toLocalDate() } ?: underDay) }
        val time = when {
            start != null && end != null && !r.endKnown -> "$from. The end wasn't recorded, last seen $until."
            start != null && end != null && end - start < 60_000 -> "$from, for less than a minute."
            start != null && end != null -> "$from to $until."
            start != null -> "Started $from. No stop recorded, so it may still be running."
            r.startUnclear -> "The phone's clock was changed, so we don't know when it started. " + (until?.let { "${if (r.endKnown) "Stopped" else "Last seen"} $it." } ?: "No stop recorded.")
            end != null && !r.endKnown -> "Already running when the records begin. The end wasn't recorded, last seen $until."
            end != null -> "Already running when the records begin. Stopped $until."
            else -> "Already running when the records begin. No stop recorded."
        }
        val off = if (r.screenOffMs >= 60_000) " Screen off for ${if (r.endKnown) "" else "up to "}${duration(r.screenOffMs)}." else ""
        return (time + off + mayUse(r.allowedTypes)).replaceFirstChar { it.uppercase() }
    }

    fun sensor(k: SensorKind) = when (k) {
        SensorKind.MICROPHONE -> "the mic"
        SensorKind.CAMERA -> "the camera"
        SensorKind.LOCATION -> "your location"
        SensorKind.CLIPBOARD -> "copied text"
        SensorKind.SMS -> "your messages"
        SensorKind.CONTACTS -> "your contacts"
        SensorKind.CALL_LOG -> "your call list"
        SensorKind.SCREEN -> "the screen"
        SensorKind.ACCESSIBILITY -> "Accessibility"
        SensorKind.NOTIFICATIONS -> "your notifications"
    }

    fun use(u: SensorUse, underDay: LocalDate?, t: Times): String {
        val how = when (u.state) {
            UseState.ON_SCREEN -> ", while on screen"
            UseState.SERVICE, UseState.BACKGROUND -> ", in the background"
            UseState.UNKNOWN -> ""
        }
        // Older records round every use up to whole minutes, so a second of the mic arrives as a minute.
        val long = u.durationMs?.takeIf { it >= 60_000 }?.let { " for ${if (it % 60_000 == 0L) "up to " else ""}${duration(it)}" } ?: ""
        val at = if (underDay == null) "Last used ${sensor(u.what)} ${t.ago(u.atMs)}" else "${t.hour(u.atMs)}: used ${sensor(u.what)}"
        return "$at$long$how." + if (u.running) " Still in use when this phone was scanned." else ""
    }

    fun runningApp(a: RunningApp): String = listOfNotNull(
        n(a.runs, "run", "runs"),
        a.longestScreenOffMs.takeIf { it >= 60_000 }?.let { "up to ${duration(it)} with the screen off" },
        "may still be running".takeIf { a.maybeRunning },
        a.dataBytes?.takeIf { it > 0 }?.let { "${bytes(it)} of data" + BackgroundWords.shared(a.dataSharedWith) },
    ).joinToString(" · ")

    fun duration(ms: Long): String {
        val min = ms / 60_000
        return when {
            min < 1 -> "less than a minute"
            min < 60 -> "$min min"
            min < 48 * 60 -> if (min % 60 == 0L) "${min / 60} h" else "${min / 60} h ${min % 60} min"
            else -> n((min / 1440).toInt(), "day", "days")
        }
    }

    fun bytes(b: Long): String = when {
        b < 1_000_000 -> "under 1 MB"
        b < 1_000_000_000 -> "about ${b / 1_000_000} MB"
        else -> "about ${"%.1f".format(Locale.ROOT, b / 1e9)} GB"
    }

    // ---- Trackers
    const val TRACKERS_LOOK = "Look inside my apps"
    const val TRACKERS_WAIT = "The first look can take a minute."
    const val TRACKERS_NOW = "Looking inside your apps"
    const val SCAN_FIRST = "Scan this phone first."
    fun trackerTier(t: TrackerTier) = when (t) {
        TrackerTier.WORTH_A_LOOK -> "Worth a look"
        TrackerTier.ADVERTS -> "Adverts and profiling"
        TrackerTier.ORDINARY -> "Ordinary services only"
    }
    fun trackersDone(s: TrackerState.Done) = when {
        s.checked == 0 && s.notRead.isNotEmpty() -> "Not checked. No app files could be read."
        s.checked == 0 -> "Not checked. Every app came with the phone."
        s.apps.isEmpty() -> "No known tracking code found in ${apps(s.checked)}."
        else -> "Found in ${s.apps.size} of ${apps(s.checked)}."
    }
    fun trackersNotRead(count: Int) = "${apps(count)} couldn't be read"
    fun trackedApp(a: TrackedApp): String {
        val who = a.hits.filter { tierOf(it, a.canSeeLocation) != TrackerTier.ORDINARY }.map { it.company.ifBlank { it.name } }.distinct()
        return when (who.size) {
            0 -> n(a.hits.size, "common service, such as crash reports", "common services, such as crash reports")
            1, 2 -> who.joinToString(" and ")
            else -> "${who[0]}, ${who[1]} and ${who.size - 2} more"
        }
    }
    fun tracker(h: TrackerHit) = listOf(h.whatItDoes, h.company.takeIf { it.isNotBlank() && !it.equals(h.name, true) }?.let { "Made by $it." }.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" ")
    const val SEES_LOCATION_TOO = "This app can see your location."
    const val TRACKERS_MISSED = "Some code can be missed."
    const val NO_TRACKERS = "No known tracking code found."

    // ---- Phone health
    fun healthSummary(v: ReportView) = "${v.healthChecked} of ${v.report.health.size} checked"
    const val HEALTH_LOOK = "Look at these"
    const val HEALTH_GOOD = "Nothing to change"
    const val HEALTH_NOT = COULD_NOT_CHECK
    const val HEALTH_NONE = "Phone health wasn't checked."
    const val WAS_ME = "That was me"
    const val WAS_ME_SAVED = "Saved. We'll tell you if it changes again."
    const val HEALTH_CAREFUL = "If someone else set up this phone, they may notice a changed setting."

    // ---- Changes
    fun since(ms: Long, t: Times) = "Since ${t.dayInside(ms)}, ${t.hour(ms)}"
    const val FIRST_SCAN_LONG = "Scan again another day to see what changed."
    const val NOTHING_CHANGED = "No changes found."
    /** The reason in full where there is one. After a crash it is only the name of the error, which tells a person nothing. */
    fun changesNotRead(r: Reading.NotRead) = r.detail?.takeIf { ' ' in it } ?: activityNotRead(r.why)
    const val REMEMBER = "Remember scans"
    const val REMEMBER_LINE = "Needed to show changes. Kept on this phone."
    const val REMEMBER_OFF = "Remember scans is off"
    const val EARLIER_CHANGES = "Earlier changes"
    const val NOT_SAVED = "Couldn't save that."
    const val FORGET = "Forget earlier scans"
    const val FORGOTTEN = "Earlier scans and marks are gone."
    const val NOT_FORGOTTEN = "Couldn't delete that. Please try again."

    fun changeGroup(t: ChangeType) = when (t) {
        ChangeType.INSTALLED, ChangeType.REINSTALLED -> "New apps"
        ChangeType.POWER_ON, ChangeType.PERMISSION_ON -> "New powers"
        ChangeType.REMOVED -> "Removed"
        ChangeType.PHONE_SETTING -> "Phone settings"
        ChangeType.POWER_OFF, ChangeType.PERMISSION_OFF, ChangeType.CERT_CHANGED, ChangeType.ICON_GONE,
        ChangeType.ICON_BACK, ChangeType.SOURCE_CHANGED -> "Other changes"
    }

    /** [AppChange.after] is a plain word or two from the comparison, such as "Read your screen". */
    fun change(c: AppChange, t: Times): String {
        val to = c.after?.ifBlank { null }
        val from = c.before?.ifBlank { null }
        return when (c.type) {
            // The day of the scan that found it. When it was installed is on the app's own page.
            ChangeType.INSTALLED -> listOfNotNull("First seen ${t.dayInside(c.atMs)}", to).joinToString(" · ")
            ChangeType.REINSTALLED -> "Removed and put back · ${t.dayInside(c.atMs)}"
            ChangeType.REMOVED -> "No longer on this phone"
            ChangeType.POWER_ON, ChangeType.PERMISSION_ON -> "Now on: ${to ?: "special access"}"
            ChangeType.POWER_OFF, ChangeType.PERMISSION_OFF -> "Now off: ${from ?: to ?: "special access"}"
            ChangeType.CERT_CHANGED -> "Signed by someone else now"
            ChangeType.ICON_GONE -> "Its icon disappeared"
            ChangeType.ICON_BACK -> "Its icon is back"
            ChangeType.SOURCE_CHANGED -> if (to != null) "Now from a different place: $to" else "Now from a different place"
            ChangeType.PHONE_SETTING -> if (from != null && to != null) "Was: $from. Now: $to" else to ?: "Changed"
        }
    }

    // ---- Installed since
    const val SINCE_LINE = "Apps put on this phone since a day you choose, such as a day someone had it."
    const val PICK_DATE = "Pick a date"
    const val CHOOSE = "Choose"
    const val CANCEL = "Cancel"
    fun lastDays(days: Int) = "$days days"
    fun sinceCount(count: Int, date: LocalDate, t: Times) = "${apps(count)} since ${t.dayInside(date)}"
    fun withoutDate(count: Int) = "${apps(count)} without an install date"
    const val SINCE_LIMIT = "An app that was removed and put back shows the newer date. Removed apps aren't listed."
    fun installed(ms: Long, source: InstallSource, t: Times) = "${t.day(ms)} · ${source(source).replaceFirstChar { it.lowercase() }}"

    // ---- Deep scan
    const val DEEP_BOTH = "Both extras are on."
    const val DEEP_ONE = "One of the two extras is on."
    const val DEEP_NONE = "The two extras are off."
    const val NEXT_DEEP = "open one below to see what it adds and how to turn it on."
    const val DEEP_LINE = "Optional. The scan works without it."
    const val DEEP_CAREFUL = "Someone who checks this phone could notice these changes."
    const val USAGE = "Usage access"
    const val ON = "On"
    const val USAGE_NOTE = "Off · set up on this phone"
    const val COMPUTER = "Computer set-up"
    const val COMPUTER_NOTE = "Off · needs a computer and cable"
    const val USAGE_LINE = "Shows which apps ran and when, for about 10 days back."
    /** A trace on the phone, so it stays in view above the fold. */
    const val USAGE_CAREFUL =
        "RF Watch will be listed by name in Settings. Anyone who looks there can see it."
    const val BEFORE = "Before you start"
    const val WHICH_COMPUTER = "Which computer?"
    fun numbered(i: Int, title: String) = "${i + 1}. $title"
    const val COPY = "Copy"
    const val COPIED = "Copied"
    const val UNDO = "Undo this"
    const val UNDO_USAGE = "Turn off usage access in Settings."

    // ---- Links and files
    const val LINKS_OPENING = "Nothing checked yet."
    const val NEXT_LINK = "paste a link or message, or choose a file."
    const val LINKS_LINE = "Checked on this phone. The link isn't opened and the file isn't installed."
    const val LINK_LABEL = "Paste a link or message"
    const val CHECK = "Check"
    const val PICK_FILE = "Pick an app file (APK)"
    const val NO_FILE_PICKER = "This phone has no file picker."
    const val CHECKING = "Checking"
    const val LINK_LIMIT = "Not on the list doesn't mean it can be trusted."
    fun notChecked(w: WhyNot) = "Couldn't check that. ${why(w)}."

    // ---- About the list
    const val FACTS_NOT_READ = "Couldn't read the list."
    fun listMade(date: LocalDate?, raw: String, t: Times) = "List made ${date?.let { t.dayInside(it) } ?: raw}"
    const val LIST_OLD = "Newer spyware may be missed. Look for an app update."
    const val LIST_OLD_DAYS = 180
    const val LIST_WEBSITES = "Website addresses, for checking links"
    fun listTotal(total: Int, families: Int) = "${number(total)} entries, ${number(families)} apps and groups"
    fun number(k: Int): String = "%,d".format(Locale.ENGLISH, k)
    fun listKind(k: IndicatorKind) = when (k) {
        IndicatorKind.PACKAGE -> "App names"
        IndicatorKind.CERT_SHA1 -> "Signatures (SHA-1)"
        IndicatorKind.CERT_SHA256 -> "Signatures (SHA-256)"
        IndicatorKind.APK_SHA256 -> "Exact files (SHA-256)"
        IndicatorKind.APK_SHA1 -> "Exact files (SHA-1)"
        IndicatorKind.APK_MD5 -> "Exact files (MD5)"
    }
    const val SELF_TEST = "Test the list"
    const val SELF_TEST_OK = "The list works on this phone."
    const val SELF_TEST_BAD = "The list isn't working. Don't rely on this scan. Reinstall the app."
    const val SOURCES = "Where it comes from"

    // ---- What couldn't be checked
    fun gapKind(k: GapKind) = when (k) {
        GapKind.FAILED -> "Didn't work this time"
        GapKind.OPTIONAL -> "You can switch these on"
        GapKind.LATER -> "From the next scan"
        GapKind.NEVER -> LOOK_YOURSELF
    }
    const val GAPS_NONE = "Every check in this scan worked."
    const val NO_APP_CAN = "No app can see this"
    /** The last things in that list are the same for everyone, whatever the scan did. */
    val NO_APP_CAN_LINE get() = "$NO_APP_CAN: ${names(LOOK_ITEMS.map { it.title.replaceFirstChar { c -> c.lowercase() } })}."
    /** What only the person can look at. The steps look and change nothing: signing a device out can be noticed. */
    val LOOK_ITEMS = listOf(
        LookItem(
            "accounts", "Your online accounts", "Someone with your password can read your account without touching this phone.",
            listOf("Open your Google account and choose Security.", "Look at the list of devices that are signed in.", "Check that the recovery phone and email are yours."),
        ),
        LookItem(
            "location", "Who can see where you are", "Location sharing is set in your accounts, so this check can't see it.",
            listOf("In Google Maps, tap your picture, then Location sharing.", "Check who is listed.", "Look in any family app you use too."),
        ),
        LookItem(
            "chats", "Inside other apps", "Android keeps each app's messages and files private.",
            listOf("In each chat app, open its settings and find Linked devices.", "Check that every computer and phone listed is yours."),
        ),
        LookItem(
            "spaces", "Other spaces on this phone", "Apps in a work profile, private space or another user aren't checked.",
            listOf("In Settings, search for users, work profile and private space.", "Look for any that you didn't set up."),
        ),
        LookItem(
            "system", "The system itself", "Spyware built into Android can hide from every app.",
            listOf("In Google Play, tap your picture, then Play Protect, and see if it's on.", "In Settings, search for security update and look at its date.", "If something still feels wrong, ask a repair shop you trust to look."),
        ),
    )
    const val LOOK_YOURSELF = "Look for yourself"
    const val LOOK_CAREFUL = "Only look for now. If you sign a device out or change a setting, whoever set it up may notice."
    const val LOOK_OTHER_PHONE = "Someone who watches this phone may see what you open on it. For your accounts, use a different phone if you can."
    const val I_LOOKED = "I looked today"
    const val NOT_LOOKED = "Not looked yet"
    fun lastLooked(ms: Long, t: Times) = "Last looked: ${t.dayInside(ms)}"
    fun lookedForReader(title: String) = "$I_LOOKED: $title"
    const val LOOKED_NOT_KEPT = "The date isn't kept, because Remember scans is off."
    const val LOOKED_NOT_READ = "Couldn't check when you last looked"
    fun lookedCount(done: Int, total: Int) = "You've looked at $done of $total."
    fun lookNote(count: Int) = n(count, "thing no app can check for you", "things no app can check for you")
    fun couldNotLine(count: Int) = if (count == 1) "1 thing couldn't be checked." else "$count things couldn't be checked."
    const val NEXT_LOOK = "look for yourself, with the steps below."
    val STEPS_APPS = listOf("In Settings, open Apps and find each app named here.", "Check that you know it and put it there.")
    val STEPS_RUNNING = listOf("In Settings, open Battery and see which apps used it.", "Check that you know the ones near the top.")
    /** What the reader of Android's records calls its own limits. */
    val GAPS_ABOUT_RUNNING = setOf("Short jobs, alarms and messages that wake an app for a moment", "Which apps kept running with the screen off")
    const val GAP_DATA = "Data used by each app"
    const val STEP_KNOW = "Check that you know everything listed there."
    val STEPS_OTHER = listOf("In Settings, search for the name above.", "If nothing comes up, this phone doesn't show it.")
    fun names(labels: List<String>, most: Int = 12) =
        labels.take(most).joinToString(", ") + if (labels.size > most) " and ${labels.size - most} more" else ""

    // ---- Paired devices
    fun pairedKind(k: PairedKind) = when (k) {
        PairedKind.PHONE -> "Phone"
        PairedKind.COMPUTER -> "Computer"
        PairedKind.HEADPHONES -> "Headphones"
        PairedKind.SPEAKER -> "Speaker"
        PairedKind.CAR -> "Car"
        PairedKind.WATCH -> "Watch"
        PairedKind.KEYBOARD_OR_MOUSE -> "Keyboard or mouse"
        PairedKind.TRACKER -> "Tracker"
        PairedKind.OTHER -> "Bluetooth device"
    }
    const val NO_NAME = "No name"
    fun pairedCount(count: Int) = n(count, "paired device", "paired devices")
    const val PAIRED_NONE = "No paired Bluetooth devices."
    fun pairedNew(count: Int) = n(count, "new paired device", "new paired devices")
    fun pairedUnmarked(count: Int) = if (count == 1) "1 paired device isn't marked as yours." else "$count paired devices aren't marked as yours."
    fun pairedAllMine(count: Int) = if (count == 1) "Your 1 paired device is marked as yours." else "All $count paired devices are marked as yours."
    fun pairedNote(d: PairedDevice, t: Times) = listOfNotNull(
        "New".takeIf { d.isNew && !d.mine }, MINE_HEADING.takeIf { d.mine }, pairedKind(d.kind), "first seen ${t.dayInside(d.firstSeenMs)}",
    ).joinToString(" · ")
    const val NEXT_KNOW_NEW = "check that you know what is new."
    const val NEXT_MARK = "mark the ones that are yours."
    const val PAIRED_CAREFUL = "If you unpair a device, whoever paired it may notice."
    const val THIS_IS_MINE = "This is mine"
    fun mineForReader(name: String) = "$THIS_IS_MINE: $name"
    fun unmarkForReader(name: String) = "$UNMARK: $name"
    val PAIRED_HOW = listOf(
        "These are Bluetooth devices that this phone remembers.",
        "First seen is when RF Watch first saw it, which can be later than when it was paired.",
        "Nothing is marked new at the first check, because there is nothing to compare with.",
        "A name can be changed by anyone who has the device.",
    )

    // ---- Data sent and received
    const val DATA_NONE = "No data use recorded for your apps."
    fun dataMost(name: String) = "$name sent the most."
    fun dataUsedMost(name: String) = "$name used the most."
    const val NEXT_DATA = "check that you know why it uses data."
    private fun amount(b: Long) = if (b <= 0) "none" else bytes(b)
    fun data(d: AppData): String {
        val use = d.use ?: return "Used ${amount(d.total)}. Sent and received can't be told apart." + sharedData(d.sharedWith)
        return "${dataUse(use)}${sharedData(d.sharedWith)}"
    }
    private fun sharedData(others: Int) = if (others <= 0) "" else " Counted together with ${n(others, "other app", "other apps")}."
    fun dataUse(u: DataUse): String {
        val sent = u.sentScreenOffBytes
        val got = u.receivedScreenOffBytes
        // Only blocks of time with the screen off throughout are counted, so a known amount is the least it can be.
        fun part(b: Long?, what: String) = b?.let { if (it <= 0) "none seen $what" else "at least about ${bytes(it)} $what" }
        val known = listOfNotNull(part(sent, "sent"), part(got, "received"))
        val off = listOfNotNull(
            known.takeIf { it.isNotEmpty() }?.let { "With the screen off: ${it.joinToString(", ")}." },
            when { known.isEmpty() -> "How much with the screen off isn't known."; sent == null -> "How much was sent then isn't known."; got == null -> "How much was received then isn't known."; else -> null },
        ).joinToString(" ")
        return "Sent ${amount(u.sentBytes)}, received ${amount(u.receivedBytes)}. $off"
    }
    const val DATA_DAYS = "Data, day by day"
    const val REMOVED_APPS = "Apps removed since"
    const val REMOVED_NONE = "No data recorded for removed apps."
    const val REMOVED_LINE = "Android gives one total for all of them, without names."
    fun dataNotRead(count: Int) = "Data use couldn't be read for ${apps(count)}."
    val DATA_HOW = listOf(
        "Mobile data and Wi-Fi are added together.",
        "Android counts in blocks of about two hours. Only blocks with the screen off the whole time count as screen off, so the real amount can be higher.",
        "Backups, photos and video can use a lot. A small number isn't a good sign by itself: messages take little space.",
        "This shows how much was sent, not what or to whom.",
    )

    // ---- The mic, camera and location diary
    fun sensorName(k: SensorKind) = when (k) {
        SensorKind.MICROPHONE -> "Mic"
        SensorKind.CAMERA -> "Camera"
        SensorKind.LOCATION -> "Location"
        else -> sensor(k).replaceFirstChar { it.uppercase() }
    }
    const val DIARY_NOT_WATCHING = "RF Watch hasn't been watching, so it can't say."
    const val NEXT_MONITOR = "turn on monitoring, on the Radar page."
    const val DIARY_NONE = "Nothing seen in use while RF Watch was watching."
    fun diaryCount(count: Int) = "In use ${n(count, "time", "times")} while RF Watch was watching."
    const val NEXT_SCREEN_OFF = "check the times when the screen was off."
    const val NEXT_KNOW_TIMES = "check that you know what each one was."
    const val WATCHED_TITLE = "When it was watching"
    const val WATCHED_UNKNOWN = "When RF Watch was watching isn't known."
    const val IN_USE_TITLE = "What was in use"
    const val WATCHED_ONLY = "Outside these times, nobody looked."
    private fun point(ms: Long, t: Times) = "${t.day(ms)}, ${t.hour(ms)}"
    fun span(from: Long, to: Long, t: Times) =
        "${point(from, t)} to ${if (t.at(from).toLocalDate() == t.at(to).toLocalDate()) t.hour(to) else point(to, t)}"
    fun earlierTimes(count: Int) = n(count, "earlier time", "earlier times")
    fun diary(e: SensorDiaryEntry, app: String?, t: Times): String {
        val end = e.endMs
        val time = when {
            end == null -> "${point(e.startMs, t)}. No end recorded."
            end - e.startMs < 60_000 -> "${point(e.startMs, t)}, for less than a minute."
            else -> "${span(e.startMs, end, t)}."
        }
        val screen = when (e.screenOn) { true -> "Screen on."; false -> "Screen off."; null -> "Screen on or off isn't known." }
        val who = if (app == null) NOBODY_NAMED else "Likely $app."
        return listOfNotNull(time, screen, "During a call.".takeIf { e.duringCall }, who).joinToString(" ")
    }
    val DIARY_HOW = listOf(
        "RF Watch only sees this while monitoring is on. Its own use is left out.",
        "Android doesn't say which app it was. An app is named only when just one was active that could have done it, so it's a guess.",
        "Calls, voice typing and maps use these too.",
        SensorDiaryWords.LIMITS,
    )

    // ---- Noticed while monitoring
    fun note(k: WatchKind) = when (k) {
        WatchKind.APP_ADDED -> "New app"
        WatchKind.APP_REMOVED -> "Removed"
        WatchKind.NEW_SIGNER -> "Signed by someone else now"
        WatchKind.ACCESSIBILITY_ON -> "Accessibility was switched on. It can read your screen"
        WatchKind.NOTIFICATIONS_ON -> "It can now read your notifications"
        WatchKind.POWER_ON -> "It has a new power"
        WatchKind.ICON_GONE -> "Its icon disappeared"
        WatchKind.ON_THE_LIST -> "Matches the list of known spyware"
    }
    fun noted(w: WatchNote, t: Times) = "${note(w.kind)} · ${t.dayInside(w.atMs)}, ${t.hour(w.atMs)}"
    const val AN_APP = "An app"
    fun noticedCount(count: Int) = "${n(count, "change", "changes")} noticed."
    fun noticedListed(count: Int) = "${apps(count)} noticed that ${if (count == 1) "matches" else "match"} known spyware."
    const val NOTICED_NONE = "No changes noticed while monitoring."
    const val NEXT_YOUR_CHANGES = "check that these changes were yours."
    const val DAILY = "Check once a day"
    const val DAILY_LINE = "Compares your apps with the last scan. It only runs while monitoring is on."
    const val DAILY_OFF = "The daily check is off."
    const val DAILY_NEVER = "The daily check hasn't run yet."
    fun daily(on: Boolean?, r: Reading<Long>?, t: Times): String = when {
        on == null -> activityNotRead(WhyNot.FAILED)
        r is Reading.Read -> (if (on) "" else "$DAILY_OFF ") + "It last compared ${t.dayInside(r.value)}, ${t.hour(r.value)}."
        !on -> DAILY_OFF
        r is Reading.NotRead -> "The daily check couldn't compare. ${whyRemembered(r.why)}."
        else -> DAILY_NEVER
    }
    /** For what is kept between scans, a missing permission means that remembering was switched off. */
    fun whyRemembered(w: WhyNot) = when (w) {
        WhyNot.NEEDS_PERMISSION -> REMEMBER_OFF
        WhyNot.FIRST_SCAN -> "There is no earlier scan to compare with"
        else -> why(w)
    }
    val NOTICED_HOW = listOf(
        "While monitoring is on, RF Watch looks for new and removed apps and for new access to your screen and notifications.",
        "Changes made while monitoring was off are found by the daily check or your next scan.",
        "Notes are kept for up to 90 days.",
    )
    const val NEXT_REMEMBER = "switch on \"Remember scans\" below."
    const val NEXT_REMEMBER_THERE = "switch on \"Remember scans\" under What changed."

    // ---- For screen readers
    const val OPEN_ACTION = "Open"
    const val SHOW_ACTION = "Show"
    const val CLOSE_ACTION = "Close"
    const val OPEN_FOR_READER = "Open"
    const val CLOSED_FOR_READER = "Closed"
}
