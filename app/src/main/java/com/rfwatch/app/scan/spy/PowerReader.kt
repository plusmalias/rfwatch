package com.rfwatch.app.scan.spy

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import com.rfwatch.core.cs.spy.AccessibilityAbility
import com.rfwatch.core.cs.spy.Gap
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.PowerFacts
import com.rfwatch.core.cs.spy.PowerRules
import com.rfwatch.core.cs.spy.PowerState
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import java.util.concurrent.ConcurrentSkipListSet
import kotlinx.coroutines.CancellationException

/**
 * Reads who holds which special power. Needs no permission beyond seeing the app list. What the answers mean is
 * decided in [PowerRules]. Call it off the main thread.
 */
class PowerReader(private val context: Context) {

    private val pm: PackageManager get() = context.packageManager

    fun snapshot(): PowerSnapshot {
        val a11y = service<AccessibilityManager>()
        val installed = read { a11y!!.installedAccessibilityServiceList.orEmpty() }
        val connected = read { a11y!!.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).orEmpty() }
        val a11yOn = secure(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)

        val on = linkedMapOf<Power, Reading<Set<String>>>(
            // The setting is what the owner switched on; a connected service is on whatever the setting says.
            Power.ACCESSIBILITY to when (a11yOn) {
                is Reading.Read -> Reading.Read(PowerRules.packagesIn(a11yOn.value) + connected.orEmptyList().mapNotNull { it.pkg })
                is Reading.NotRead -> connected.map { list -> list.mapNotNull { it.pkg }.toSet() }
            },
            Power.NOTIFICATIONS to secure(NOTIFICATION_LISTENERS).map { PowerRules.packagesIn(it) },
            Power.DEVICE_ADMIN to read { service<DevicePolicyManager>()!!.activeAdmins.orEmpty().map { it.packageName }.toSet() },
            Power.KEYBOARD to secure(Settings.Secure.DEFAULT_INPUT_METHOD).one(),
            Power.DEFAULT_SMS to read { setOfNotNull(Telephony.Sms.getDefaultSmsPackage(context)) },
            Power.DEFAULT_PHONE to read { setOfNotNull(service<TelecomManager>()?.defaultDialerPackage) },
            Power.ASSISTANT to assistant(),
            // Android 10 moved this to a role that only the system may look up; the old setting is no longer written.
            Power.CALL_SCREENING to Reading.NotRead(WhyNot.ANDROID_HIDES_IT),
            Power.AUTOFILL to secure("autofill_service").one(),
            Power.LAUNCHER to default(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)),
            Power.BROWSER to default(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com")).addCategory(Intent.CATEGORY_BROWSABLE)),
        )
        val offered = buildMap {
            services("android.accessibilityservice.AccessibilityService")?.let { found ->
                put(Power.ACCESSIBILITY, found + installed.orEmptyList().mapNotNull { it.pkg })
            }
            services("android.service.notification.NotificationListenerService")?.let { put(Power.NOTIFICATIONS, it) }
            receivers("android.app.action.DEVICE_ADMIN_ENABLED")?.let { put(Power.DEVICE_ADMIN, it) }
            services("android.view.InputMethod")?.let { put(Power.KEYBOARD, it) }
            services("android.net.VpnService")?.let { put(Power.VPN, it) }
            services("android.telecom.CallScreeningService")?.let { put(Power.CALL_SCREENING, it) }
            services("android.service.autofill.AutofillService")?.let { put(Power.AUTOFILL, it) }
        }
        return PowerSnapshot(context, PowerFacts(Build.VERSION.SDK_INT, on, offered, abilities(a11yOn, installed.orEmptyList(), connected.orEmptyList())))
    }

    /**
     * Only services that are switched on: an app's other, idle services say nothing about what it can see now.
     * The connected copy is used too, because a running service may have asked for more than its manifest says.
     */
    private fun abilities(
        setting: Reading<String>,
        installed: List<AccessibilityServiceInfo>,
        connected: List<AccessibilityServiceInfo>,
    ): Map<String, Set<AccessibilityAbility>> {
        val names = ((setting as? Reading.Read)?.value).orEmpty().split(':')
            .mapNotNull { android.content.ComponentName.unflattenFromString(it.trim()) }.toSet()
        val switchedOn = installed.filter { info ->
            info.resolveInfo?.serviceInfo?.let { android.content.ComponentName(it.packageName, it.name) } in names
        }
        return (switchedOn + connected).mapNotNull { i -> i.pkg?.let { it to PowerRules.abilities(i.capabilities, i.eventTypes) } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, sets) -> sets.flatten().toSet() }
    }

    /** An empty assistant setting means "none chosen". One that was never written tells us nothing. */
    private fun assistant(): Reading<Set<String>> = read {
        val value = Settings.Secure.getString(context.contentResolver, "assistant")
            ?: Settings.Secure.getString(context.contentResolver, "voice_interaction_service")
        value?.let { setOfNotNull(PowerRules.packageIn(it)) } ?: return Reading.NotRead(WhyNot.NOT_ON_THIS_PHONE)
    }

    /** "android" answers when no default is chosen: it is the "open with" list, not an app. */
    @SuppressLint("QueryPermissionsNeeded")
    private fun default(intent: Intent): Reading<Set<String>> = read {
        setOfNotNull(pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.takeIf { it != "android" })
    }

    private fun secure(key: String): Reading<String> = read { Settings.Secure.getString(context.contentResolver, key).orEmpty() }

    /** Disabled parts are included: an app can switch its own service back on later. */
    @SuppressLint("QueryPermissionsNeeded")
    private fun services(action: String): Set<String>? = read {
        pm.queryIntentServices(Intent(action), PackageManager.MATCH_DISABLED_COMPONENTS).mapNotNull { it.serviceInfo?.packageName }.toSet()
    }.let { (it as? Reading.Read)?.value }

    @SuppressLint("QueryPermissionsNeeded")
    private fun receivers(action: String): Set<String>? = read {
        pm.queryBroadcastReceivers(Intent(action), PackageManager.MATCH_DISABLED_COMPONENTS).mapNotNull { it.activityInfo?.packageName }.toSet()
    }.let { (it as? Reading.Read)?.value }

    private inline fun <reified T : Any> service(): T? = context.getSystemService(T::class.java)

    private companion object {
        const val NOTIFICATION_LISTENERS = "enabled_notification_listeners"
        val AccessibilityServiceInfo.pkg: String? get() = resolveInfo?.serviceInfo?.packageName
        fun Reading<String>.one(): Reading<Set<String>> = map { setOfNotNull(PowerRules.packageIn(it)) }
    }
}

/** One moment's answers about every app. Safe to ask from several threads. */
class PowerSnapshot internal constructor(private val context: Context, private val facts: PowerFacts) {

    private val appOps = context.getSystemService(AppOpsManager::class.java)
    private val dpm: DevicePolicyManager? = context.getSystemService(DevicePolicyManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val refused = ConcurrentSkipListSet<String>()

    fun powersOf(pkg: String, uid: Int, requested: Set<String>): Map<Power, PowerState> = facts.powersOf(
        pkg, requested,
        opMode = { op -> if (Build.VERSION.SDK_INT >= 30) asked(pkg) { appOps.unsafeCheckOpNoThrow(op, uid, pkg) } else null },
        granted = { context.packageManager.checkPermission(it, pkg) == PackageManager.PERMISSION_GRANTED },
        holds = { p ->
            asked(pkg) {
                when (p) {
                    Power.DEVICE_OWNER -> dpm!!.isDeviceOwnerApp(pkg)
                    Power.PROFILE_OWNER -> dpm!!.isProfileOwnerApp(pkg)
                    Power.BATTERY_EXEMPT -> power.isIgnoringBatteryOptimizations(pkg)
                    else -> null
                }
            }
        },
    )

    /** What [pkg]'s switched-on accessibility services may do. Empty when none is on. */
    fun accessibilityOf(pkg: String): Set<AccessibilityAbility> = facts.abilities[pkg].orEmpty()

    /** Ask after the last [powersOf]: apps Android refused to answer for are added as they come up. */
    val gaps: List<Gap>
        get() = facts.gaps() + refused.toList().let { if (it.isEmpty()) emptyList() else listOf(Gap("Some special powers of these apps", WhyNot.FAILED, it)) }

    private fun <T> asked(pkg: String, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        refused += pkg
        throw e
    }
}
