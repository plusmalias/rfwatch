package com.rfwatch.app.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import com.rfwatch.core.alerts.AlertPhrasing
import com.rfwatch.core.alerts.AlertType
import com.rfwatch.core.alerts.LawEncounter
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Raises alerts (step 11): each [AlertType] has its own notification channel, a distinct
 * vibration pattern, and a spoken phrase from the :core [AlertPhrasing] (which omits the
 * direction unless confidence is high). TTS uses the Australian English voice.
 */
class AlertManager(private val context: Context) : TextToSpeech.OnInitListener {

    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val tts = TextToSpeech(context, this)
    @Volatile private var ttsReady = false

    private val vibrator: Vibrator =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

    init {
        createChannels()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale("en", "AU")
            ttsReady = true
        }
    }

    /** Raise an alert. [relativeBearingDeg] is relative to the user's facing (0 = ahead). */
    fun raise(
        type: AlertType,
        title: String,
        deviceLabel: String?,
        relativeBearingDeg: Double?,
        confidence: Double,
        speak: Boolean = true,
        /** When set, the notification gets an "It's mine" action that marks this device as the user's own. */
        deviceId: String? = null,
    ): String {
        val phrase = AlertPhrasing.phrase(type, relativeBearingDeg, confidence)
        val discreet = com.rfwatch.app.discreet.Discreet.neutralNotifications(context)
        val text = if (discreet) NEUTRAL_TEXT else if (deviceLabel != null) "$phrase ($deviceLabel)" else phrase

        val channel = channelId(type)
        val priority = when {
            isQuietAlert(type) -> NotificationCompat.PRIORITY_LOW
            type in STATUS_TYPES -> NotificationCompat.PRIORITY_DEFAULT
            else -> NotificationCompat.PRIORITY_HIGH
        }
        val category = when {
            isQuietAlert(type) || type in STATUS_TYPES -> NotificationCompat.CATEGORY_STATUS
            else -> NotificationCompat.CATEGORY_ALARM
        }
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(if (discreet) NEUTRAL_TITLE else title)
            .setContentText(text)
            .setPriority(priority)
            .setCategory(category)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .apply {
                // Left out in discreet mode: the button says what the alert is about, and works without unlocking the app.
                if (deviceId != null && !discreet && type in MARK_MINE_TYPES) {
                    val mine = android.app.PendingIntent.getBroadcast(
                        context, deviceId.hashCode(),
                        android.content.Intent(context, MarkMineReceiver::class.java)
                            // Extras don't tell PendingIntents apart; without this, another alert type for the
                            // device (or a hash clash with another device) rewrites this button's target.
                            .setAction("mine:${type.name}:$deviceId")
                            .putExtra(MarkMineReceiver.EXTRA_DEVICE_ID, deviceId)
                            .putExtra(MarkMineReceiver.EXTRA_NOTIFICATION_ID, type.ordinal + 1000),
                        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    addAction(0, "It's mine", mine)
                }
            }
            .build()
        nm.notify(type.ordinal + 1000, n)
        val quiet = isQuietAlert(type)
        if (!quiet) flash(type, if (discreet) "" else title)

        if (!quiet) vibrate(type)
        if (speak && !quiet && ttsReady && !discreet) {
            tts.speak(phrase, TextToSpeech.QUEUE_ADD, null, "rfwatch-${type.name}")
        }
        return phrase
    }

    private val prefs = context.getSharedPreferences("rfwatch_settings", Context.MODE_PRIVATE)

    /** A request to flash the open app's screen in [colorArgb] while the alert dings. */
    data class FlashRequest(val colorArgb: Long, val title: String)

    private val _flashes = kotlinx.coroutines.flow.MutableSharedFlow<FlashRequest>(extraBufferCapacity = 8)
    /** Collected by MainActivity to pulse a full-screen colour overlay. */
    val flashes: kotlinx.coroutines.flow.SharedFlow<FlashRequest> = _flashes
    private val strobeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    private val strobing = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun flashColor(type: AlertType): Long = when (type) {
        AlertType.AXON_SIGNATURE, AlertType.LAW_ENFORCEMENT_SIGNATURE, AlertType.PRIORITY_NEARBY,
        AlertType.PRIORITY_APPROACHING -> 0xFFFF3B4E
        AlertType.LAW_VEHICLE_FOLLOWING, AlertType.POSSIBLE_FOLLOWER -> 0xFFFF7A1A
        AlertType.DRONE_NEARBY -> 0xFFE040FB
        AlertType.CAMERA_IOT_SIGNATURE, AlertType.NEW_AT_HOME, AlertType.SWEEP_HIT, AlertType.IMSI_CATCHER -> 0xFFFFB020
        AlertType.TRACKER_FOLLOWING -> 0xFFF277A6
        AlertType.EMERGENCY_VEHICLE -> 0xFF3B82F6
        AlertType.ATTACK_TOOL, AlertType.BLE_SPAM, AlertType.EVIL_TWIN -> 0xFF22D3EE
        AlertType.SKIMMER_SUSPECTED, AlertType.STALKERWARE -> 0xFFFF3B4E
    }

    /** Screen flash (if the app is open) and optional camera-torch strobe for a loud alert. */
    private fun flash(type: AlertType, title: String) {
        if (prefs.getBoolean(PREF_FLASH_SCREEN, true)) _flashes.tryEmit(FlashRequest(flashColor(type), title))
        if (prefs.getBoolean(PREF_FLASH_TORCH, false)) strobeTorch()
    }

    /** Pulses the back camera's flash LED; needs no permission and works with the screen off. */
    private fun strobeTorch() {
        if (!strobing.compareAndSet(false, true)) return
        strobeScope.launch {
            try {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                val id = cm.cameraIdList.firstOrNull {
                    val c = cm.getCameraCharacteristics(it)
                    c.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
                } ?: return@launch
                repeat(6) {
                    cm.setTorchMode(id, true); kotlinx.coroutines.delay(110)
                    cm.setTorchMode(id, false); kotlinx.coroutines.delay(140)
                }
            } catch (_: Exception) {
                // Camera in use by another app, or no flash: skip silently.
            } finally {
                strobing.set(false)
            }
        }
    }

    /**
     * Live, updating notification for a possible law-enforcement encounter. [loud] alerts with
     * heads-up, vibration and (if enabled) speech; otherwise the same notification is refreshed
     * silently. Disabled entirely by the "Police equipment alerts" setting.
     */
    @Synchronized // with lawEncounterEnded: a hit still being handled when monitoring stops must not post after it
    fun lawEncounter(encounter: LawEncounter, loud: Boolean, emergencyNearby: Boolean = false) {
        if (!com.rfwatch.app.monitor.MonitorService.running.value) return
        if (!prefs.getBoolean(PREF_LAW_ALERTS, true)) { nm.cancel(LAW_NOTIFICATION_ID); return }
        if (!encounter.alerted) return // only weak matches that alerted recently: listed and logged, not notified
        val strongest = encounter.strongest ?: return
        val count = encounter.signatures.size
        // Police, ambulance and fire share routers, light bars and radios; say so when EMS/fire gear is also heard.
        val discreet = com.rfwatch.app.discreet.Discreet.neutralNotifications(context)
        val title = if (discreet) NEUTRAL_TITLE else if (emergencyNearby && !encounter.hasPriority) "Possible police / ambulance / fire vehicle nearby" else "Possible police equipment nearby"
        val text = "${strongest.label} · ${strengthWords(strongest.lastRssi)} (${strongest.lastRssi} dBm)" +
            if (count > 1) " · $count signatures" else ""
        val now = System.currentTimeMillis()
        val details = encounter.signatures.joinToString("\n") {
            "• ${it.label}: ${it.lastRssi} dBm, ${((now - it.lastSeenMs) / 1000).coerceAtLeast(0)} s ago"
        } + "\nVendor radio signatures only — not proof police are present."
        val n = NotificationCompat.Builder(context, LAW_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(if (discreet) NEUTRAL_TEXT else text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (discreet) NEUTRAL_TEXT else "$text\n$details"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(!loud)
            // A quiet refresh must not ring after the user swiped the alert away. Only then: silencing one
            // that is still up could pull down its heads-up banner.
            .setSilent(!loud && nm.activeNotifications.none { it.id == LAW_NOTIFICATION_ID })
            .setWhen(encounter.startedMs).setShowWhen(true).setUsesChronometer(true)
            .setContentIntent(openAppIntent())
            .build()
        nm.notify(LAW_NOTIFICATION_ID, n)
        if (loud) {
            flash(AlertType.LAW_ENFORCEMENT_SIGNATURE, if (discreet) "" else "POSSIBLE POLICE EQUIPMENT · ${strongest.label.substringBefore(" (")}")
            vibrate(if (encounter.hasPriority) AlertType.AXON_SIGNATURE else AlertType.LAW_ENFORCEMENT_SIGNATURE)
            if (ttsReady && prefs.getBoolean(PREF_LAW_SPEAK, true) && !discreet) {
                tts.speak(
                    "Possible police equipment. ${strongest.label.substringBefore(" (")}, ${strengthWords(strongest.lastRssi)}.",
                    TextToSpeech.QUEUE_FLUSH, null, "rfwatch-law",
                )
            }
        }
    }

    /** Turns the live notification into a dismissible "last detected" summary. */
    @Synchronized
    fun lawEncounterEnded(encounter: LawEncounter) {
        // Switched off mid-encounter: the live notification is ongoing, so nothing else would remove it.
        if (!prefs.getBoolean(PREF_LAW_ALERTS, true)) { nm.cancel(LAW_NOTIFICATION_ID); return }
        if (!encounter.alerted) return
        val discreet = com.rfwatch.app.discreet.Discreet.neutralNotifications(context)
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(encounter.lastSeenMs))
        val n = NotificationCompat.Builder(context, LAW_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (discreet) NEUTRAL_TITLE else "Possible police equipment last detected $time")
            .setContentText(if (discreet) NEUTRAL_TEXT else encounter.signatures.joinToString { it.label.substringBefore(" (") })
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                if (discreet) NEUTRAL_TEXT else encounter.signatures.joinToString("\n") { "• ${it.label}: strongest ${it.maxRssi} dBm" },
            ))
            .setOngoing(false).setAutoCancel(true).setOnlyAlertOnce(true).setSilent(true)
            .setContentIntent(openAppIntent())
            .build()
        nm.notify(LAW_NOTIFICATION_ID, n)
    }

    /** One quiet notice for any number of changes: a later one takes the place of the first. */
    fun phoneChanged() {
        val (title, text) = phoneChangedWords(com.rfwatch.app.discreet.Discreet.neutralNotifications(context))
        val n = NotificationCompat.Builder(context, CHANGES_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setSilent(true).setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        nm.notify(CHANGES_NOTIFICATION_ID, n)
    }

    fun phoneChangedSeen() = nm.cancel(CHANGES_NOTIFICATION_ID)

    fun lawAlertsEnabled(): Boolean = prefs.getBoolean(PREF_LAW_ALERTS, true)

    fun lawSpeakEnabled(): Boolean = prefs.getBoolean(PREF_LAW_SPEAK, true)

    fun emergencyAlertsEnabled(): Boolean = prefs.getBoolean(PREF_EMERGENCY_ALERTS, true)

    private fun strengthWords(rssi: Int) = when {
        rssi >= -60 -> "very close"
        rssi >= -75 -> "nearby"
        rssi >= -85 -> "in range"
        else -> "distant"
    }

    private fun openAppIntent(): android.app.PendingIntent = android.app.PendingIntent.getActivity(
        context, 0,
        android.content.Intent(context, com.rfwatch.app.MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun vibrate(type: AlertType) {
        val pattern = when (type) {
            AlertType.PRIORITY_NEARBY -> longArrayOf(0, 200, 150, 200)
            AlertType.PRIORITY_APPROACHING -> longArrayOf(0, 120, 80, 120, 80, 320)
            AlertType.TRACKER_FOLLOWING -> longArrayOf(0, 400, 200, 400, 200, 400)
            AlertType.NEW_AT_HOME -> longArrayOf(0, 250, 500, 250)
            AlertType.SWEEP_HIT -> longArrayOf(0, 80, 60, 80, 60, 80)
            AlertType.IMSI_CATCHER -> longArrayOf(0, 500, 150, 150, 150, 500)
            AlertType.AXON_SIGNATURE -> longArrayOf(0, 250, 150, 250)
            AlertType.LAW_ENFORCEMENT_SIGNATURE -> longArrayOf(0, 350, 180, 350)
            AlertType.CAMERA_IOT_SIGNATURE -> longArrayOf(0, 120, 100, 120)
            AlertType.DRONE_NEARBY -> longArrayOf(0, 90, 70, 90, 70, 90, 70, 300)
            AlertType.POSSIBLE_FOLLOWER -> longArrayOf(0, 600, 250, 600)
            AlertType.LAW_VEHICLE_FOLLOWING -> longArrayOf(0, 600, 150, 300, 150, 600)
            AlertType.EMERGENCY_VEHICLE -> longArrayOf(0, 200, 120, 200, 120, 200)
            AlertType.ATTACK_TOOL -> longArrayOf(0, 80, 60, 80, 60, 80, 60, 400)
            AlertType.BLE_SPAM -> longArrayOf(0, 60, 40, 60, 40, 60, 40, 60, 40, 60)
            AlertType.EVIL_TWIN -> longArrayOf(0, 500, 100, 100, 100, 500)
            AlertType.SKIMMER_SUSPECTED -> longArrayOf(0, 700, 200, 700)
            AlertType.STALKERWARE -> longArrayOf(0, 300, 150, 300)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION") vibrator.vibrate(pattern, -1)
        }
    }

    private fun channelId(type: AlertType) = when (type) {
        AlertType.TRACKER_FOLLOWING -> TRACKER_CHANNEL
        AlertType.POSSIBLE_FOLLOWER -> FOLLOWER_CHANNEL
        else -> "ch_" + type.name.lowercase()
    }

    /** After a discreet setting changes: rename the channels and hide what alerts already on screen say. */
    fun onDiscreetChanged() {
        createChannels()
        if (!com.rfwatch.app.discreet.Discreet.neutralNotifications(context)) return
        nm.activeNotifications.filter { it.notification.channelId != MONITOR_CHANNEL }.forEach { shown ->
            val n = NotificationCompat.Builder(context, shown.notification.channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(NEUTRAL_TITLE)
                .setContentText(NEUTRAL_TEXT)
                .setOngoing(shown.isOngoing).setAutoCancel(true)
                .setOnlyAlertOnce(true).setSilent(true)
                .setContentIntent(openAppIntent())
                .build()
            nm.notify(shown.tag, shown.id, n)
        }
    }

    private fun createChannels() {
        // Android keeps a channel's loudness, so the once loud follower channel is replaced; one the user turned off stays off.
        val followerOff = nm.getNotificationChannel(OLD_FOLLOWER_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        nm.deleteNotificationChannel(OLD_FOLLOWER_CHANNEL)
        val channels = listOf(
            AlertType.PRIORITY_NEARBY to "Priority device nearby",
            AlertType.PRIORITY_APPROACHING to "Priority device approaching",
            AlertType.NEW_AT_HOME to "Unknown device at home",
            AlertType.SWEEP_HIT to "Room sweep hit",
            AlertType.IMSI_CATCHER to "Unusual phone tower",
            AlertType.AXON_SIGNATURE to "Possible Axon device signature",
            AlertType.LAW_ENFORCEMENT_SIGNATURE to "Possible law-enforcement radio signature",
            AlertType.CAMERA_IOT_SIGNATURE to "Possible camera / IoT radio signature",
            AlertType.DRONE_NEARBY to "Drone nearby (Remote ID / DroneID)",
            AlertType.LAW_VEHICLE_FOLLOWING to "Possible police equipment travelling with you",
            AlertType.EMERGENCY_VEHICLE to "Possible ambulance / fire equipment nearby",
            AlertType.ATTACK_TOOL to "Hacking tool nearby",
            AlertType.BLE_SPAM to "Bluetooth spam attack",
            AlertType.EVIL_TWIN to "Possible fake / evil-twin Wi-Fi",
            AlertType.SKIMMER_SUSPECTED to "Possible card skimmer",
            AlertType.STALKERWARE to "Stalkerware check result",
        ).map { (type, name) ->
            val importance = if (type in STATUS_TYPES) NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_HIGH
            NotificationChannel(channelId(type), name, importance).apply {
                enableVibration(type !in STATUS_TYPES)
            }
        } + NotificationChannel(LAW_CHANNEL, "Possible police equipment (live)", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Live alert while possible law-enforcement radio signatures are nearby"
            enableVibration(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        } + NotificationChannel(TRACKER_CHANNEL, "Persistent item-tracker-like signal", NotificationManager.IMPORTANCE_LOW).apply {
            enableVibration(false)
        } + NotificationChannel(
            FOLLOWER_CHANNEL, "Device travelling with you",
            if (followerOff) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_LOW,
        ).apply {
            enableVibration(false)
        } + NotificationChannel(MONITOR_CHANNEL, "Monitoring active", NotificationManager.IMPORTANCE_LOW) + listOfNotNull(
            // Last, so that the numbers in the discreet names below stay as they were. The Play edition can't see other apps.
            if (!com.rfwatch.app.BuildConfig.ALLOW_STALKERWARE_SCAN) null
            else NotificationChannel(CHANGES_CHANNEL, "Changes on this phone", NotificationManager.IMPORTANCE_LOW).apply { enableVibration(false) },
        )
        // Android shows the channel name on a long-press, so discreet mode needs neutral ones too.
        // Creating an existing channel again only updates its name and description.
        if (com.rfwatch.app.discreet.Discreet.neutralNotifications(context)) {
            channels.forEachIndexed { i, c ->
                c.name = if (c.id == MONITOR_CHANNEL) "Background" else "Reminders ${i + 1}"
                c.description = null
            }
        }
        channels.forEach { nm.createNotificationChannel(it) }
    }

    fun shutdown() {
        tts.stop(); tts.shutdown()
    }

    companion object {
        const val MONITOR_CHANNEL = "ch_monitor"
        const val LAW_CHANNEL = "ch_law_live"
        const val TRACKER_CHANNEL = "ch_tracker_candidate_v3"
        private const val FOLLOWER_CHANNEL = "ch_possible_follower_v2"
        private const val OLD_FOLLOWER_CHANNEL = "ch_possible_follower"
        const val PREF_LAW_ALERTS = "law_alerts"
        const val PREF_LAW_SPEAK = "law_speak"
        const val PREF_FLASH_SCREEN = "flash_screen"
        const val PREF_FLASH_TORCH = "flash_torch"
        const val PREF_EMERGENCY_ALERTS = "emergency_alerts"
        private val STATUS_TYPES = setOf(
            AlertType.CAMERA_IOT_SIGNATURE,
            AlertType.NEW_AT_HOME,
            AlertType.EMERGENCY_VEHICLE,
            AlertType.SWEEP_HIT,
        )
        private val MARK_MINE_TYPES = setOf(
            AlertType.ATTACK_TOOL, AlertType.CAMERA_IOT_SIGNATURE, AlertType.TRACKER_FOLLOWING, AlertType.POSSIBLE_FOLLOWER,
            AlertType.NEW_AT_HOME, AlertType.EMERGENCY_VEHICLE, AlertType.PRIORITY_NEARBY,
        )
        private const val LAW_NOTIFICATION_ID = 4242
        private const val CHANGES_CHANNEL = "ch_phone_changes"
        private const val CHANGES_NOTIFICATION_ID = 4243
    }
}
