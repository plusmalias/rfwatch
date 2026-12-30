package com.rfwatch.app.ui.screens.spyware

import com.rfwatch.core.cs.spy.*

/**
 * A made-up phone, so every page can be seen without one. Debug builds only. Every app, company and finding is
 * invented; the spyware names are "Example…" so a screenshot can't be taken for a claim about a real app.
 */
object SampleScan {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    private const val DAY = 24 * HOUR
    private const val P = "android.permission."

    private val stalker = FamilyInfo("ExampleSpy", ThreatCategory.STALKERWARE, listOf("ExampleTrack", "MyExample"), listOf("messages", "calls", "location", "photos", "what's on the screen"),
        "No icon. Listed as \"System Service\".", "a way to monitor a partner", "2019", listOf("https://example.org/examplespy"))
    private val remote = FamilyInfo("Example Remote", ThreatCategory.REMOTE_ACCESS, does = listOf("the screen", "taps"))
    private val finder = FamilyInfo("Example Family Finder", ThreatCategory.TRACKING, does = listOf("location"))

    private fun app(pkg: String, label: String, now: Long, daysAgo: Int = 200, source: InstallSource = InstallSource.PLAY, granted: Set<String> = emptySet(), powers: Map<Power, PowerState> = emptyMap(),
        icon: IconState = IconState.VISIBLE, boot: Boolean = false, abilities: Set<AccessibilityAbility> = emptySet(), system: Boolean = false, types: Set<String> = emptySet()) = AppProfile(
        pkg, label, versionName = "4.2.1", versionCode = 420, targetSdk = 34, isSystem = system, icon = icon,
        install = InstallInfo(source, if (source == InstallSource.PLAY) "com.android.vending" else null, now - daysAgo * DAY - 5 * HOUR, now - daysAgo * DAY / 3),
        certSha256 = listOf("9F1C".repeat(16)), certSha1 = listOf("00112233445566778899AABBCCDDEEFF00112233"),
        hashes = Reading.Read(ApkHashes("ab12".repeat(16), "cd34".repeat(10), "ef56".repeat(8))), granted = granted.mapTo(HashSet()) { P + it },
        powers = powers, accessibility = abilities, selfStart = SelfStart(boot, types),
    )

    private fun ordinary(a: AppProfile, what: String? = null) = AppReport(a, AppIdentity(what), emptyList(), SpyVerdict(VerdictLevel.ORDINARY, 0, "", emptyList()))

    private fun knownApp(now: Long) = AppReport(
        app("com.example.helper", "Example Helper", now, 17, InstallSource.FILE,
            setOf("READ_SMS", "ACCESS_FINE_LOCATION", "ACCESS_BACKGROUND_LOCATION", "RECORD_AUDIO", "READ_CALL_LOG", "READ_CONTACTS"),
            mapOf(Power.ACCESSIBILITY to PowerState.ON, Power.NOTIFICATIONS to PowerState.ON, Power.DEVICE_ADMIN to PowerState.ON, Power.OVERLAY to PowerState.AVAILABLE, Power.SILENT_SCREEN_CAPTURE to PowerState.UNKNOWN),
            IconState.NONE, true, setOf(AccessibilityAbility.READS_SCREEN, AccessibilityAbility.SEES_KEYS), types = setOf("microphone", "location")),
        AppIdentity(imitates = "It calls itself a part of Android, but it isn't one."),
        listOf(IndicatorMatch(IndicatorKind.CERT_SHA1, "00112233445566778899AABBCCDDEEFF00112233", stalker, MatchStrength.STRONG, "EX-1", "2024-06")),
        SpyVerdict(VerdictLevel.KNOWN_SPYWARE, 140, "Known spyware", listOf(
            Evidence(EvidenceGroup.KNOWN_MATCH, "Its signature is on the known spyware list", 100), Evidence(EvidenceGroup.HIDING, "It has no icon in your app drawer", 20),
            Evidence(EvidenceGroup.READS_YOU, "It can read your screen", 10), Evidence(EvidenceGroup.RESISTS_REMOVAL, "It's hard to remove (device admin)", 10),
            Evidence(EvidenceGroup.ORIGIN, "It didn't come from an app store", 0),
        )),
    )

    private fun lookAt(now: Long) = listOf(
        AppReport(app("com.example.remote", "Example Remote", now, 300, powers = mapOf(Power.OVERLAY to PowerState.ON, Power.ACCESSIBILITY to PowerState.AVAILABLE), boot = true),
            AppIdentity("Lets someone help you from another device.", "Example Pty Ltd", CertCheck.MATCHES), listOf(IndicatorMatch(IndicatorKind.CERT_SHA256, "9F1C".repeat(16), remote, MatchStrength.STRONG, "EX-2")),
            SpyVerdict(VerdictLevel.KNOWN_DUAL_USE, 40, "Remote control app", listOf(Evidence(EvidenceGroup.WATCHES_YOU, "It can show your screen to someone else", 20),
                Evidence(EvidenceGroup.STARTS_ITSELF, "It can start by itself", 5), Evidence(EvidenceGroup.REASSURING, "It came from Google Play", -10)))),
        AppReport(app("com.example.sync.service.background.helper.verylongpackagename", "Example Sync and Backup Service for All Your Devices (Free Edition)", now, 2, InstallSource.FILE, setOf("CAMERA", "RECORD_AUDIO"),
            mapOf(Power.ACCESSIBILITY to PowerState.ON, Power.BATTERY_EXEMPT to PowerState.ON), IconState.SWITCHED_OFF, true, setOf(AccessibilityAbility.READS_SCREEN)),
            AppIdentity(), emptyList(), SpyVerdict(VerdictLevel.LOOK, 65, "Hidden, and reads the screen", listOf(Evidence(EvidenceGroup.HIDING, "Its icon is switched off", 25),
                Evidence(EvidenceGroup.READS_YOU, "It can read your screen", 25), Evidence(EvidenceGroup.ORIGIN, "It was installed in the last 30 days", 5)))),
        AppReport(app("com.example.finder", "Family Finder", now, 90, granted = setOf("ACCESS_FINE_LOCATION", "ACCESS_BACKGROUND_LOCATION"), boot = true, types = setOf("location")),
            AppIdentity("Shows family members on a map."), listOf(IndicatorMatch(IndicatorKind.CERT_SHA1, "00", finder, MatchStrength.STRONG, "EX-3")),
            SpyVerdict(VerdictLevel.KNOWN_DUAL_USE, 30, "Location tracking app", listOf(Evidence(EvidenceGroup.WATCHES_YOU, "It can see your location, even in the background", 15)))),
    )

    private fun others(now: Long): List<AppReport> {
        val mine = listOf("Bank", "Weather", "Music", "Chat", "Maps", "Podcasts", "Notes", "Recipes", "Train Times", "Photos", "Fitness", "Calendar", "Email", "Shopping", "Radio", "Puzzles", "Torch",
            "Fuel Prices", "Library", "Translate", "Video", "Files", "Password Keeper", "Keyboard", "Launcher").mapIndexed { i, n ->
            val pkg = "com.example." + n.lowercase().replace(" ", "")
            ordinary(app(pkg, n, now, 5 + i * 23, granted = buildSet { if (i % 3 == 1) add("ACCESS_FINE_LOCATION"); if (i % 5 == 3) { add("CAMERA"); add("RECORD_AUDIO") } },
                powers = if (n == "Fitness" || n == "Chat") mapOf(Power.NOTIFICATIONS to PowerState.ON) else emptyMap(), boot = i % 4 == 2, types = if (n == "Maps") setOf("location") else emptySet()),
                if (n == "Weather") "Shows the forecast." else null)
        }
        val built = (1..211).map { i -> ordinary(app("com.android.part$i", "System part $i", now, 900, InstallSource.BUILT_IN, system = true, boot = i % 5 == 0)) }
        return mine + built
    }

    private fun background(now: Long): BackgroundReport {
        fun run(pkg: String, from: Long?, to: Long?, off: Long = 0, types: Set<String> = emptySet(), known: Boolean = true) = ServiceRun(pkg, "$pkg.Service", from?.let { now - it }, to?.let { now - it }, known, off, types)
        val runs = listOf(
            run("com.example.helper", 9 * HOUR, null, 6 * HOUR, setOf("microphone", "location")), run("com.example.helper", 34 * HOUR, 25 * HOUR, 7 * HOUR, setOf("microphone", "location")),
            run("com.example.music", 5 * HOUR, 4 * HOUR, 40 * MIN), run("com.example.maps", 28 * HOUR, 27 * HOUR, 10 * MIN, setOf("location")), run("com.example.fitness", 30 * HOUR, 29 * HOUR, 55 * MIN, setOf("location")),
            run("com.example.weather", 7 * HOUR, 7 * HOUR - 20_000), run("com.example.finder", null, 80 * HOUR, 3 * HOUR, setOf("location")), run("com.example.chat", 52 * HOUR, 51 * HOUR, known = false),
        ) + (1..40).map { i -> run("com.android.part$i", i * 3 * HOUR, i * 3 * HOUR - 5 * MIN) }
        return BackgroundReport(now - 9 * DAY, now, runs.groupBy { it.packageName }.map { (p, r) -> AppActivity(p, r, if (p == "com.example.helper") null else now - 6 * HOUR, 4, 48_000_000, data = DataUse(31_000_000, 17_000_000, 24_000_000, 2_000_000)) } + AppActivity("com.example.bank", emptyList(), now - 2 * DAY, 3, 900_000), 40 * HOUR,
            removedApps = Reading.Read(DataUse(5_200_000, 61_000_000, 1_100_000, 3_000_000)))
    }

    private fun deep(now: Long) = DeepReport(
        Reading.Read(listOf(SensorUse("com.example.helper", SensorKind.MICROPHONE, now - 8 * HOUR, 4 * MIN, UseState.SERVICE), SensorUse("com.example.helper", SensorKind.LOCATION, now - 2 * HOUR, null, UseState.BACKGROUND),
            SensorUse("com.example.chat", SensorKind.CAMERA, now - 26 * HOUR, 2 * MIN, UseState.ON_SCREEN))),
        Reading.Read(listOf(RunningService("com.example.helper", "A", true, now - 9 * HOUR, setOf("microphone")), RunningService("com.example.helper", "B", false, now - 8 * HOUR), RunningService("com.android.part1", "C", false, null))),
        Reading.Read(listOf(SelfWake("com.example.helper", "alarm", 15 * MIN, 96, true), SelfWake("com.example.weather", "job", 6 * HOUR, null, true))), Reading.Read(listOf("com.example.helper")),
    )

    private fun check(id: String, title: String, state: HealthState, found: String, meaning: String = "", why: WhyNot? = null, packages: List<String> = emptyList(), opens: String? = null) =
        HealthCheck(id, title, state, found, meaning, why, packages, opens)

    private val health = listOf(
        check("debugging", "USB debugging", HealthState.LOOK, "On", "A computer can control this phone over a cable. Turn it off unless you use it.", opens = "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"),
        check("lock", "Screen lock", HealthState.RISK, "None", "Anyone holding the phone can open it and install things.", opens = "android.app.action.SET_NEW_PASSWORD"),
        check("accessibility", "Apps that can read your screen", HealthState.LOOK, "2 apps", "They can read what's on screen. Do you know them?", packages = listOf("com.example.helper", "com.example.sync.service.background.helper.verylongpackagename")),
        check("update", "Security update", HealthState.GOOD, "1 month old", "Known holes up to then are closed."), check("vpn", "VPN", HealthState.GOOD, "None", "Your traffic isn't sent through an app."),
        check("ca", "Added certificates", HealthState.GOOD, "None", "Nobody added a way to read your web traffic."),
        check("boot", "Bootloader", HealthState.COULD_NOT_CHECK, "No answer", "Android didn't give an answer.", WhyNot.FAILED), check("other", "Private space", HealthState.COULD_NOT_CHECK, "Hidden", "Android hides it from every app.", WhyNot.ANDROID_HIDES_IT),
    )

    private fun changes(now: Long) = ChangeReport(now - 4 * DAY, listOf(
        AppChange("com.example.sync.service.background.helper.verylongpackagename", "Example Sync and Backup Service for All Your Devices (Free Edition)", ChangeType.INSTALLED, null, "not from a store", ChangeLevel.LOOK_NOW, now - 2 * DAY),
        AppChange("com.example.weather", "Weather", ChangeType.INSTALLED, null, "Google Play", ChangeLevel.LISTED, now - 3 * DAY),
        AppChange("com.example.sync.service.background.helper.verylongpackagename", "Example Sync and Backup Service for All Your Devices (Free Edition)", ChangeType.POWER_ON, null, "Read your screen", ChangeLevel.LOOK_NOW, now - 2 * DAY),
        AppChange("com.example.game", "Example Game", ChangeType.REMOVED, null, null, ChangeLevel.LISTED, now - DAY),
        AppChange("", "Screen lock", ChangeType.PHONE_SETTING, "PIN", "None", ChangeLevel.WORTH_A_LOOK, now - DAY),
    ))

    val db = DbInfo("2026-12-20", mapOf(IndicatorKind.APK_SHA256 to 41_310, IndicatorKind.PACKAGE to 9_402, IndicatorKind.CERT_SHA1 to 5_120, IndicatorKind.CERT_SHA256 to 2_377), 1_904)

    /** One known spyware app, three to look at, everything switched on. */
    fun known(now: Long, access: Boolean = true) = report(now, listOf(knownApp(now)) + lookAt(now), access)
    fun look(now: Long) = report(now, lookAt(now), access = false)
    fun nothing(now: Long) = report(now, emptyList(), access = false, health = health.filter { it.state == HealthState.GOOD })
    fun partly(now: Long) = nothing(now).let { it.copy(gaps = it.gaps + Gap("App files", WhyNot.FAILED, it.apps.take(41).map { a -> a.app.packageName })) }

    private fun report(now: Long, found: List<AppReport>, access: Boolean, health: List<HealthCheck> = this.health) = ScanReport(
        now - 2 * MIN, db, found + others(now), health,
        if (access) Reading.Read(background(now)) else Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS), if (access) Reading.Read(deep(now)) else Reading.NotRead(WhyNot.NEEDS_DEEP_SCAN),
        Reading.Read(if (access) changes(now) else ChangeReport(null, emptyList())),
        if (access) listOf(Gap("Clipboard history", WhyNot.FORMAT_NOT_RECOGNISED)) else listOf(Gap("Which apps ran", WhyNot.NEEDS_USAGE_ACCESS), Gap("Mic and camera history", WhyNot.NEEDS_DEEP_SCAN)),
    )
}
