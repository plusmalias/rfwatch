package com.rfwatch.app

import android.app.Application
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import com.rfwatch.app.di.AppContainer
import com.rfwatch.app.discreet.Discreet
import com.rfwatch.app.monitor.MonitorService
import com.rfwatch.app.widget.StatusWidget
import com.rfwatch.core.detect.FingerprintDb
import com.rfwatch.core.id.VendorDb
import com.rfwatch.core.id.Vendors
import org.osmdroid.config.Configuration
import java.io.File
import java.util.Locale

/** Application entry point; owns the single [AppContainer] (manual dependency graph). */
class RfWatchApp : Application() {

    lateinit var container: AppContainer
        private set

    /** Turning discreet mode on must also change what is already on screen. A field: prefs hold listeners weakly. */
    private val discreetListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Discreet.PREF_DISGUISE || key == Discreet.PREF_NEUTRAL_NOTIFICATIONS) {
            container.alertManager.onDiscreetChanged()
            MonitorService.refreshNotification(this)
            StatusWidget.refresh(this)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Configure region-aware fingerprint gating (serving network -> SIM -> locale; zero extra permissions).
        FingerprintDb.country = {
            val tm = getSystemService(TELEPHONY_SERVICE) as? TelephonyManager
            listOfNotNull(
                runCatching { tm?.networkCountryIso }.getOrNull(),
                runCatching { tm?.simCountryIso }.getOrNull(),
                Locale.getDefault().country,
            ).firstOrNull { it.length == 2 }?.uppercase(Locale.US)
        }
        // Configure osmdroid cleanly (offline flavor never uses network; mapsOnline sets identifying User-Agent).
        runCatching {
            val cfg = Configuration.getInstance()
            cfg.userAgentValue = "RFWatch/${BuildConfig.VERSION_NAME} (Android; osmdroid)"
            val base = File(cacheDir, "osmdroid").apply { mkdirs() }
            cfg.osmdroidBasePath = base
            cfg.osmdroidTileCache = File(base, "tiles").apply { mkdirs() }
        }
        // Pre-warm Hunt's 3,297-rule FingerprintDb, 1,454-brand BrandDb, SIG/FastPair tables & OUI/CID registries off-main.
        Thread {
            runCatching { com.rfwatch.app.scan.spy.FileCheck.deleteLeftovers(this) }
            runCatching { Vendors.loadClasspath() }
            runCatching { VendorDb.company(0x004C) }
        }.start()
        container = AppContainer(this)
        getSharedPreferences("rfwatch_settings", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(discreetListener)
        // The launcher keeps the last picture: if Android ended the process (e.g. a permission was taken away),
        // the widget would go on saying "Monitoring". Monitoring updates it again once it runs.
        runCatching { StatusWidget.refresh(this) }
    }
}
