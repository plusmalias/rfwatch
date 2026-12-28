package com.rfwatch.app.scan

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import com.rfwatch.core.rules.DeviceFacts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One Wi-Fi AP sighting, carrying the RTT-responder flag so the ranger can target it. */
data class WifiSighting(
    val facts: DeviceFacts,
    val bssid: String,
    val is80211mcResponder: Boolean,
    val timestampMs: Long,
    val radioDetails: String,
    val capabilities: String = "",
    val frequencyMhz: Int = 0,
    /** Decoded ASTM Remote ID from a beacon vendor element (Wi-Fi Beacon Remote ID drones). */
    val remoteId: com.rfwatch.core.id.RemoteIdInfo? = null,
    /** DJI DroneID vendor element present (proprietary; not decoded). */
    val djiDroneId: Boolean = false,
    /** Pwnagotchi peer-advertisement element (IE 222, JSON) — its name if present. */
    val pwnagotchi: String? = null,
    /** Decoded WPS attributes and vendor-element hints (API 30+). */
    val ies: com.rfwatch.core.id.WifiIeInfo? = null,
)

/**
 * Wi-Fi scanner. Android throttles `startScan()` (deprecated since API 28 but still the only way to
 * request a scan): 4 scans / 2 min for foreground apps (incl. a foreground service), 1 / 30 min in
 * the background. [WifiScanScheduler] keeps us inside those limits so scans are never wasted, while
 * SCAN_RESULTS_AVAILABLE broadcasts from system/other-app scans are still consumed passively.
 * [health] reports permission / Wi-Fi-off / location-off / throttled states; result parsing runs
 * off the main thread.
 */
class WifiScanner(
    private val context: Context,
    private val env: ScanEnvironment = ScanEnvironment(context),
) {

    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val scheduler = WifiScanScheduler(minIntervalMs = SCAN_INTERVAL_MS)
    private val _health = MutableStateFlow(ScanHealth())
    val health: StateFlow<ScanHealth> = _health.asStateFlow()

    /** True while the OS throttles our scans (always before API 30; afterwards unless disabled in Developer Options). */
    val throttleNoticeNeeded: Boolean get() = isThrottleEnabled()

    private fun isThrottleEnabled(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { wifi?.isScanThrottleEnabled ?: true }.getOrDefault(true)
        else true

    private companion object {
        const val SCAN_INTERVAL_MS = 30_000L
        const val MAX_RESULT_AGE_MS = 120_000L
        const val GATE_POLL_MS = 5_000L
    }

    @SuppressLint("MissingPermission") // WIFI_SCAN permissions verified via env.missing() before each call
    fun scans(): Flow<List<WifiSighting>> = callbackFlow {
        val mgr = wifi
        if (mgr == null || !env.hasFeature(PackageManager.FEATURE_WIFI)) {
            _health.value = ScanHealth(ScanStatus.UNSUPPORTED, "No Wi-Fi on this device")
            awaitClose { _health.value = _health.value.copy(status = ScanStatus.STOPPED) }
            return@callbackFlow
        }
        val wakeups = Channel<Unit>(Channel.CONFLATED)
        var throttled = 0
        var lastStartMs = 0L
        val lastResultMs = java.util.concurrent.atomic.AtomicLong(0L) // written by the processor coroutine

        fun publish(status: ScanStatus, detail: String = "", missing: List<String> = emptyList()) {
            _health.value = ScanHealth(
                status = status, detail = detail, missingPermissions = missing,
                startsInWindow = scheduler.startsInWindow(System.currentTimeMillis()),
                throttledCount = throttled, lastStartMs = lastStartMs, lastResultMs = lastResultMs.get(),
            )
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) wakeups.trySend(Unit)
            }
        }
        env.registerSystemReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))

        // Parse results (information elements can be large) on a background dispatcher, not the main thread.
        val processor = launch(Dispatchers.Default) {
            for (w in wakeups) {
                if (!env.canRun(ScanPermissions.Operation.WIFI_SCAN)) continue
                val elapsedNowMs = SystemClock.elapsedRealtime()
                val wallNowMs = System.currentTimeMillis()
                val results = try { mgr.scanResults.orEmpty() } catch (e: SecurityException) { emptyList() } catch (e: Exception) { emptyList() }
                val fresh = results.mapNotNull { result ->
                    val ageMs = (elapsedNowMs - result.timestamp / 1_000L).coerceAtLeast(0L)
                    if (ageMs > MAX_RESULT_AGE_MS) null else runCatching { result.toSighting(wallNowMs - ageMs) }.getOrNull()
                }
                if (fresh.isNotEmpty()) lastResultMs.set(wallNowMs)
                send(fresh)
            }
        }
        wakeups.trySend(Unit) // deliver whatever the system already has cached

        val scanRequester = launch {
            while (isActive) {
                val missing = env.missing(ScanPermissions.Operation.WIFI_SCAN)
                if (missing.isNotEmpty()) {
                    publish(ScanStatus.PERMISSION_MISSING, "Location permission is required for Wi-Fi scan results", missing)
                    delay(GATE_POLL_MS); continue
                }
                @Suppress("DEPRECATION")
                val radioUsable = runCatching { mgr.isWifiEnabled || mgr.isScanAlwaysAvailable }.getOrDefault(false)
                if (!radioUsable) { publish(ScanStatus.RADIO_OFF, "Wi-Fi is off"); delay(GATE_POLL_MS); continue }
                if (!env.isLocationEnabled()) {
                    publish(ScanStatus.LOCATION_OFF, "Location services are off — Android returns no Wi-Fi results")
                    delay(GATE_POLL_MS); continue
                }
                val now = System.currentTimeMillis()
                val foreground = env.isAppForeground()
                val wait = scheduler.delayUntilAllowed(now, foreground, isThrottleEnabled())
                if (wait > 0) {
                    if (wait > SCAN_INTERVAL_MS) {
                        if (_health.value.status != ScanStatus.THROTTLED) throttled++
                        publish(ScanStatus.THROTTLED,
                            if (foreground) "Android limits Wi-Fi scans to 4 per 2 min" else "Background: Android allows 1 Wi-Fi scan per 30 min; using passive results")
                    }
                    // Re-evaluate at least every GATE_POLL_MS: foreground state may change.
                    delay(wait.coerceAtMost(GATE_POLL_MS)); continue
                }
                @Suppress("DEPRECATION")
                val started = try { mgr.startScan() } catch (e: SecurityException) { false } catch (e: Exception) { false }
                scheduler.record(now)
                lastStartMs = now
                if (started) publish(ScanStatus.OK)
                else { throttled++; publish(ScanStatus.THROTTLED, "startScan() rejected by the OS (throttled); using cached/passive results") }
                delay(SCAN_INTERVAL_MS)
            }
        }
        awaitClose {
            scanRequester.cancel()
            processor.cancel()
            wakeups.close()
            env.unregister(receiver)
            _health.value = _health.value.copy(status = ScanStatus.STOPPED, detail = "")
        }
    }

    /** Remote ID / French Drone ID / DJI DroneID vendor-specific elements (API 30+ exposes beacon IEs). */
    private fun ScanResult.droneVendorElements(): Pair<com.rfwatch.core.id.RemoteIdInfo?, Boolean> {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null to false
        var remoteId: com.rfwatch.core.id.RemoteIdInfo? = null
        var dji = false
        runCatching {
            informationElements.filter { it.id == 221 }.forEach { ie ->
                val buf = ie.bytes.duplicate()
                val body = ByteArray(buf.remaining()).also { buf.get(it) }
                if (body.size >= 3) {
                    val oui = body.copyOfRange(0, 3)
                    if (oui.contentEquals(com.rfwatch.core.id.RemoteIdParser.DJI_OUI)) dji = true
                    com.rfwatch.core.id.RemoteIdParser.parseWifiVendorElement(body)?.let {
                        remoteId = remoteId?.merge(it) ?: it
                    }
                }
            }
        }
        return remoteId to dji
    }

    /** Pwnagotchi announces itself with a custom information element 222 carrying JSON ("name": …). */
    private fun ScanResult.pwnagotchiName(): String? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        return runCatching {
            informationElements.firstOrNull { it.id == 222 }?.let { ie ->
                val buf = ie.bytes.duplicate()
                val text = String(ByteArray(buf.remaining()).also { buf.get(it) }, Charsets.UTF_8)
                if ("pwnd_tot" in text || "pwnagotchi" in text || "\"name\"" in text)
                    Regex("\"name\"\\s*:\\s*\"([^\"]{1,40})\"").find(text)?.groupValues?.get(1) ?: "pwnagotchi"
                else null
            }
        }.getOrNull()
    }

    /** WPS model/device-name attributes and chipset vendor elements, decoded in :core. */
    private fun ScanResult.decodedIes(): com.rfwatch.core.id.WifiIeInfo? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        return runCatching {
            com.rfwatch.core.id.WifiIes.parse(informationElements.filter { it.id == 221 }.map { ie ->
                val buf = ie.bytes.duplicate()
                ie.id to ByteArray(buf.remaining()).also { buf.get(it) }
            })
        }.getOrNull()
    }

    private fun ScanResult.toSighting(now: Long): WifiSighting {
        val droneElements = droneVendorElements()
        val ies = decodedIes()
        val ssidStr = wifiSsid()
        val hidden = ssidStr.isNullOrBlank()
        val rttResponder = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P && is80211mcResponder
        val channel = frequencyToChannel(frequency)
        val addressInfo = runCatching {
            val firstOctet = BSSID.substringBefore(':').toInt(16)
            if ((firstOctet and 0x02) != 0) "Locally administered BSSID (vendor OUI may be unavailable)" else "Globally administered BSSID"
        }.getOrDefault("BSSID type unavailable")
        val width = when (channelWidth) {
            ScanResult.CHANNEL_WIDTH_20MHZ -> "20 MHz"
            ScanResult.CHANNEL_WIDTH_40MHZ -> "40 MHz"
            ScanResult.CHANNEL_WIDTH_80MHZ -> "80 MHz"
            ScanResult.CHANNEL_WIDTH_160MHZ -> "160 MHz"
            ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> "80+80 MHz"
            else -> null
        }
        val radioDetails = buildList {
            add("BSSID $BSSID")
            add("OUI ${BSSID.split(':').take(3).joinToString(":")}")
            add(addressInfo)
            add("Wi-Fi ${frequency} MHz${channel?.let { " · channel $it" } ?: ""}${width?.let { " · $it" } ?: ""}")
            add("Security/capabilities: ${capabilities.take(120)}")
            add(if (hidden) "SSID hidden" else "SSID $ssidStr")
            if (rttResponder) add("802.11mc RTT responder advertised")
            ies?.wps?.let { w ->
                listOfNotNull(
                    w.manufacturer?.let { "maker $it" }, w.modelName?.let { "model $it" }, w.modelNumber?.let { "number $it" },
                    w.deviceName?.let { "device name $it" }, w.category?.let { "type $it" },
                ).takeIf { it.isNotEmpty() }?.let { add("WPS: " + it.joinToString(", ")) }
            }
            ies?.vendors?.takeIf { it.isNotEmpty() }?.let { add("Vendor elements: " + it.joinToString()) }
        }.joinToString(" · ")
        return WifiSighting(
            facts = DeviceFacts(
                mac = BSSID,
                ssid = ssidStr,
                name = null,
                hiddenSsid = hidden,
                rssi = level,
            ),
            bssid = BSSID,
            is80211mcResponder = rttResponder,
            timestampMs = now,
            radioDetails = radioDetails,
            capabilities = capabilities.orEmpty(),
            frequencyMhz = frequency,
            remoteId = droneElements.first,
            djiDroneId = droneElements.second,
            pwnagotchi = pwnagotchiName(),
            ies = ies,
        )
    }

    private fun frequencyToChannel(mhz: Int): Int? = when {
        mhz == 2484 -> 14
        mhz in 2412..2472 && (mhz - 2407) % 5 == 0 -> (mhz - 2407) / 5
        mhz in 5000..5895 && (mhz - 5000) % 5 == 0 -> (mhz - 5000) / 5
        mhz in 5955..7115 && (mhz - 5950) % 5 == 0 -> (mhz - 5950) / 5
        else -> null
    }

    @Suppress("DEPRECATION")
    private fun ScanResult.wifiSsid(): String? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            wifiSsid?.toString()?.trim('"')?.ifBlank { null }
        } else {
            SSID?.ifBlank { null }
        }
}
