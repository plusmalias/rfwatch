package com.rfwatch.core.cs.spy

/** One thing to do, in order. */
data class AdviceStep(val title: String, val text: String)

/** [reach] is a phone number or web address, shown as plain text: a call from this phone stays in its call log. */
data class HelpContact(val name: String, val reach: String, val about: String)

/** What to do about a finding. [removal] is for later, and is kept apart so nobody starts there. */
data class Advice(
    val heading: String,
    val text: String,
    val steps: List<AdviceStep> = emptyList(),
    val contacts: List<HelpContact> = emptyList(),
    /** Shown only after a tap, so nobody starts there. */
    val removal: List<AdviceStep> = emptyList(),
    /** Always in view, outside anything that opens and closes: removing an app can alert whoever put it there. */
    val warning: String? = null,
)

/**
 * What to do after a finding. Removing spyware can tell the person who installed it, and destroys the
 * proof, so for anything a partner or relative could have put there "remove" is always the last step.
 */
object SafetyAdvice {

    /*
     * Contacts, checked on 29 December 2026. Open these pages again before each release: a wrong number is worse than none.
     *  - 000: "call Triple Zero (000)", read on https://www.triplezero.gov.au (stored copy, date not given)
     *  - 1800RESPECT: "You can call us on 1800 737 732, 24 hours a day, seven days a week", read on
     *    https://1800respect.org.au/calling-1800respect (copy stored 28 December 2026)
     *  - The rest are addresses only, seen as page titles in a web search; the pages themselves were not read:
     *    eSafety https://www.esafety.gov.au/key-topics/domestic-family-violence and /collecting-evidence-safely under it,
     *    https://stopstalkerware.org/resources/ , https://www.accessnow.org/help/ (Digital Security Helpline)
     */
    val EMERGENCY = HelpContact("Emergency", "000", "Police, fire or ambulance in Australia. Call if you're in danger now.")
    val RESPECT = HelpContact("1800RESPECT", "1800 737 732", "Support for domestic, family and sexual violence in Australia. Call at any hour. They can help you plan. 1800respect.org.au")
    val ESAFETY = HelpContact("eSafety Commissioner", "esafety.gov.au", "Advice on abuse through phones and apps in Australia, and on collecting evidence.")
    val ELSEWHERE = HelpContact("Outside Australia", "stopstalkerware.org/resources", "Help listed by the Coalition Against Stalkerware. In an emergency, call your local emergency number.")
    val EXPERTS = HelpContact("Access Now's Digital Security Helpline", "accessnow.org/help", "Help for journalists, activists and community groups who may be targeted.")

    private val abuseContacts = listOf(EMERGENCY, RESPECT, ESAFETY, ELSEWHERE)

    /** For every plan that says how to remove an app and doesn't already open with this. */
    const val CAN_ALERT = "If someone else put it there, they may notice when it's removed or switched off."

    private enum class Plan { KEEP_AS_IS, WAIT, REMOVE, ASK, HACKING_TOOL, UNWANTED, LOOK }

    /** Advice for the most serious finding, or null when nothing was found. */
    fun forReport(report: ScanReport): Advice? =
        report.apps.mapNotNull { a -> plan(a)?.let { it to a } }.minByOrNull { it.first.ordinal }?.let { (plan, app) -> advice(plan, app.app) }

    /** Advice for one app, or null when it is ordinary. */
    fun forApp(report: AppReport): Advice? = plan(report)?.let { advice(it, report.app) }

    private fun plan(r: AppReport): Plan? = when (r.verdict.level) {
        VerdictLevel.ORDINARY -> null
        VerdictLevel.LOOK -> r.matches.filter { it.strength == MatchStrength.STRONG && it.family.category.isUnwanted }.map { it.family.category }.let { kinds ->
            if (ThreatCategory.HACKTOOL in kinds) Plan.HACKING_TOOL else if (kinds.isNotEmpty()) Plan.UNWANTED else Plan.LOOK
        }
        VerdictLevel.KNOWN_DUAL_USE -> Plan.ASK
        VerdictLevel.KNOWN_SPYWARE -> {
            val kinds = r.matches.filter { it.strength == MatchStrength.STRONG }.map { it.family.category }.filterNot { it.honest }
            when {
                kinds.any { it == ThreatCategory.MERCENARY || it == ThreatCategory.STATE } -> Plan.KEEP_AS_IS
                // A remote access trojan is also a tool a partner can buy, so it gets the careful advice. So do the hacking
                // tools on the list, which someone made for this phone or the police left on it, and a finding we can't put a kind to.
                kinds.isEmpty() || kinds.any { it in PUT_THERE } -> Plan.WAIT
                else -> Plan.REMOVE
            }
        }
    }

    private val PUT_THERE = setOf(ThreatCategory.STALKERWARE, ThreatCategory.RAT, ThreatCategory.HACKTOOL, ThreatCategory.OTHER)

    private val otherPhone = AdviceStep(
        "Use another phone to get help",
        "Use one they've never had and can't get to, such as a friend's or one at work. This phone may show them your calls, messages and searches.",
    )
    private val saveRecord = AdviceStep(
        "Save a record",
        "Photos of these pages, taken with another phone, leave nothing on this one. You can also save a file and give it to someone you trust, but whoever watches this phone may see the file too.",
    )
    private val makePlan = AdviceStep(
        "Make a plan first",
        "Talk to a support service or the police before you change anything. They can help you think through what the person might do.",
    )

    private fun advice(plan: Plan, app: AppProfile): Advice = when (plan) {
        Plan.WAIT -> Advice(
            "Don't remove it yet",
            "Whoever put it there may notice it's gone, and removing it destroys evidence. If you could be in danger, get advice first, on a different phone.",
            listOf(
                otherPhone, saveRecord, makePlan,
                AdviceStep("Remove it when you're ready", "Until then, using the phone as usual for everyday things means nothing looks different to them."),
            ),
            abuseContacts, removal(app),
        )
        Plan.KEEP_AS_IS -> Advice(
            "Keep this phone as it is",
            "Don't reset it and don't remove the app. An expert may be able to find out more from it.",
            listOf(
                AdviceStep("Stop using it for anything private", "Use a different phone for calls, messages and passwords."),
                saveRecord,
                AdviceStep("Get expert help", "Contact them from a different phone. They may ask to look at this one."),
            ),
            listOf(EXPERTS, EMERGENCY, ELSEWHERE), removal(app), CAN_ALERT,
        )
        Plan.REMOVE -> Advice(
            "Remove this app",
            "It's built to make money out of you or take your information. If someone close to you could have put it there, get advice before you remove it.",
            listOf(
                saveRecord,
                AdviceStep("Turn off Wi-Fi and mobile data", "This stops it sending anything while you remove it."),
                AdviceStep("Remove the app", "Follow the steps under \"How to remove it\"."),
                AdviceStep("Change your passwords on a different phone", "Start with email and your bank. If you use banking on this phone, call your bank."),
            ),
            abuseContacts, removal(app), CAN_ALERT,
        )
        Plan.ASK -> Advice(
            "Did you set it up?",
            "This app is sold openly, for things like family location or remote help. It can also be used to watch someone.",
            listOf(
                AdviceStep("If you set it up", "Open it and check who it shares with. Turn off anything you didn't agree to."),
                AdviceStep("If you didn't, or felt you had to say yes", "Don't remove it straight away. Whoever set it up may notice."),
                otherPhone, saveRecord, makePlan,
            ),
            abuseContacts, removal(app), CAN_ALERT,
        )
        Plan.HACKING_TOOL -> Advice(
            "Work out who put it here",
            "It's on our list as a hacking tool. Some people install these themselves. Others are put on a phone to get into it.",
            listOf(
                AdviceStep("If you installed it yourself", "Check that you still need it. Remove it if you don't."),
                AdviceStep("If you didn't", "Don't remove it straight away. It may show who has had this phone, and whoever put it there may notice if it goes."),
                otherPhone, saveRecord, makePlan,
            ),
            abuseContacts, removal(app), CAN_ALERT,
        )
        Plan.UNWANTED -> Advice(
            "You probably don't need this app",
            "It's on our list of unwanted apps, not on the list of spyware.",
            listOf(
                AdviceStep("Do you use it?", "Apps like this often arrive with a game or a free tool. If you don't use it, you can remove it."),
                AdviceStep("If someone close to you could have put it there", "Leave it where it is for now and get advice first. Whoever put it there may notice if it goes."),
                saveRecord,
            ),
            abuseContacts, removal(app), CAN_ALERT,
        )
        Plan.LOOK -> Advice(
            "Work out what it is first",
            "Nothing here proves this is spyware. Many ordinary apps look like this.",
            listOf(
                AdviceStep("Do you know this app?", "Think about whether you installed it, or whether it came with the phone or from work or school."),
                AdviceStep("If you don't, and someone could be watching you", "Leave it where it is for now. Whoever put it there may notice if it goes."),
                otherPhone, saveRecord, makePlan,
            ),
            abuseContacts, removal(app), CAN_ALERT,
        )
    }

    /**
     * How to remove [app] when the time comes. A step is left out only when we know the app doesn't have that
     * power; when Android wouldn't say, the step stays. Menus differ between phones, so it points to Settings search.
     */
    fun removal(app: AppProfile): List<AdviceStep> = buildList {
        fun mayHave(p: Power) = app.powers[p].let { it == null || it == PowerState.ON || it == PowerState.UNKNOWN }
        if (app.has(Power.DEVICE_OWNER) || app.has(Power.PROFILE_OWNER)) {
            add(AdviceStep("This phone or profile is managed by the app", "If the phone is from work or school, ask them. Otherwise, it can only be removed by deleting the work profile or by resetting the phone."))
        }
        if (mayHave(Power.DEVICE_ADMIN)) {
            add(AdviceStep("Turn off device admin", "In Settings, search for \"device admin\". Turn this app off there if it's listed. Android won't remove an app while it's an admin."))
        }
        if (mayHave(Power.ACCESSIBILITY)) {
            add(AdviceStep("Turn off accessibility", "In Settings, open Accessibility, then this app if it's listed, and turn it off. An app with this power can close the page when you try to remove it."))
        }
        if (mayHave(Power.NOTIFICATIONS)) {
            add(AdviceStep("Turn off notification access", "In Settings, search for \"notification access\" and turn this app off if it's listed."))
        }
        if (app.isSystem) {
            add(AdviceStep("Turn the app off", "It's part of the phone's own software, so it can't be uninstalled. In Settings, Apps, open it and tap Disable if you can. If it shouldn't be there, ask the phone's maker or a repair shop you trust."))
        } else {
            add(AdviceStep("Uninstall the app", "In Settings, Apps, open it and tap Uninstall. If the button is grey, check the device admin page again."))
        }
        add(AdviceStep("Restart, then scan again", "If the app comes back or won't go, a factory reset removes it. Copy your photos first, and don't restore apps from a backup."))
        add(AdviceStep("Lock them out", "Set a new screen lock. On a different phone, change your Google password and look at which devices are signed in and who can see your location."))
    }
}
