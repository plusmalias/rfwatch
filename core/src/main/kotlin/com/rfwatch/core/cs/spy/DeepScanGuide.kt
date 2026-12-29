package com.rfwatch.core.cs.spy

/** Which of the two one-time grants are in place. */
data class DeepAccess(
    val dump: Boolean,
    val usage: Boolean,
    /** Usage access was switched off for this app in Settings, which beats the grant. */
    val usageSwitchedOff: Boolean = false,
    /** False in the Play edition, which can't be given either. */
    val offered: Boolean = true,
) { val ready: Boolean get() = offered && dump && usage && !usageSwitchedOff }

enum class Computer(val label: String, internal val adb: String) {
    MAC("Mac", "./adb"),
    WINDOWS("Windows", ".\\adb"),
    LINUX("Linux", "./adb"),
}

data class GuideStep(val title: String, val text: String, /** To copy and run on the computer, in order. */ val commands: List<String> = emptyList())

/** How to turn the deep scan on and off again, in plain words. */
object DeepScanGuide {
    private val PERMISSIONS = listOf("android.permission.DUMP", "android.permission.PACKAGE_USAGE_STATS")

    /** [user]: 0 for the phone's main user. Without it, `pm` would change the app in the wrong profile. */
    fun grantCommands(packageName: String, user: Int = 0, adb: String = "adb"): List<String> = commands("grant", packageName, user, adb)

    fun revokeCommands(packageName: String, user: Int = 0, adb: String = "adb"): List<String> = commands("revoke", packageName, user, adb)

    private fun commands(verb: String, packageName: String, user: Int, adb: String): List<String> {
        // The name ends up in a command someone pastes into a terminal, so nothing but a package name gets through.
        require(packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) { "Not a package name" }
        val who = if (user == 0) "" else "--user $user "
        return PERMISSIONS.map { "$adb shell pm $verb $who$packageName $it" }
    }

    const val WHAT_IT_DOES = "Shows which apps used your mic, camera, location and clipboard, for up to about a week. Also what is running now, " +
        "what wakes itself up, and whether anything is recording your screen. You set it up once, with a computer. Nothing leaves this phone."

    /** Shown before the steps, not after. */
    val BEFORE_YOU_START: List<String> = listOf(
        "If someone checks this phone, they may notice. Developer options shows up in Settings, and RF Watch is listed under usage access.",
        "Use a computer only you use. The commands stay in its history.",
        "USB debugging gives a computer deep access to this phone. Left on, it is a risk in itself, so the last step turns it off.",
        "You don't need this. The normal scan works without it.",
    )

    fun setUp(packageName: String, computer: Computer, user: Int = 0): List<GuideStep> = listOf(
        GuideStep("Get Android's tools on your computer", getTools(computer)),
        GuideStep(
            "Turn on USB debugging",
            "On the phone, open Settings, About phone, and tap Build number seven times. Then open Settings, System, Developer options, and turn on " +
                "USB debugging. The menus differ a little between phones. Leave Wireless debugging off.",
        ),
        GuideStep(
            "Plug the phone in and allow this computer",
            "Use a cable that carries data, unlock the phone, then run this. The phone asks to allow USB debugging: tap Allow, but leave " +
                "\"Always allow from this computer\" unticked. Run it again. It should list one phone, with the word \"device\" beside it.",
            listOf("${computer.adb} devices"),
        ),
        GuideStep(
            "Run these two commands",
            "One at a time. No message means it worked. If one says SecurityException, the phone's maker or a workplace is blocking it. Any note for your " +
                "make of phone is below these steps. If it still won't work, do the last step anyway.",
            grantCommands(packageName, user, computer.adb),
        ),
        GuideStep(
            "Turn USB debugging off again",
            "In Developer options, tap Revoke USB debugging authorisations, then turn USB debugging off. Then turn off Developer options at the top of that " +
                "page. The deep scan keeps working, also after a restart or an app update. Unplug the phone.",
        ),
    )

    fun undo(packageName: String, computer: Computer, user: Int = 0): List<GuideStep> = listOf(
        GuideStep(
            "To turn the deep scan off",
            "Turn on USB debugging and plug the phone in as before, then run these. RF Watch may close. Turn USB debugging off again afterwards. " +
                "Uninstalling RF Watch also removes both.",
            revokeCommands(packageName, user, computer.adb),
        ),
    )

    private fun getTools(computer: Computer): String {
        val get = "Download \"SDK Platform-Tools\" for ${computer.label} from developer.android.com/tools/releases/platform-tools and unzip it. "
        return get + when (computer) {
            Computer.MAC -> "Open Terminal, type cd and a space, drag the platform-tools folder onto the window, and press Return."
            Computer.WINDOWS -> "Open the platform-tools folder, click the address bar, type cmd, and press Enter."
            Computer.LINUX -> "Open a terminal in the platform-tools folder."
        }
    }

    /**
     * Some makers stop a computer from giving permissions. Xiaomi: github.com/karasevm/PrivateDNSAndroid (README).
     * Oppo and OnePlus: forum posts only, so the wording stays careful.
     */
    fun makerNote(manufacturer: String): String? = when (manufacturer.trim().lowercase()) {
        "xiaomi", "redmi", "poco" ->
            "Xiaomi, Redmi and POCO phones: also turn on \"USB debugging (Security settings)\" in Developer options, or the commands are refused. Turn it off again afterwards."
        "oppo", "oneplus", "realme" ->
            "Some Oppo, OnePlus and realme phones refuse the commands. If yours does, look in Developer options for \"Disable permission monitoring\", turn it on, " +
                "restart the phone and try again. Turn it off again afterwards."
        else -> null
    }

    const val USAGE_SWITCHED_OFF = "Usage access is switched off for RF Watch, so most of the deep scan can't run. Turn it on in Settings, Apps, Special app access, Usage access."
}
