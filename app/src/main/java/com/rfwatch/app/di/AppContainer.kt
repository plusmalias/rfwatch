package com.rfwatch.app.di

import android.app.NotificationManager
import android.content.Context
import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.data.RfWatchDatabase
import com.rfwatch.app.export.EvidenceExporter
import com.rfwatch.app.monitor.MonitorChoice
import com.rfwatch.app.repo.RfWatchRepository
import com.rfwatch.app.scan.BleScanner
import com.rfwatch.app.scan.CellScanner
import com.rfwatch.app.scan.RttRanger
import com.rfwatch.app.scan.WifiScanner
import com.rfwatch.app.sensors.HeadingProvider
import com.rfwatch.app.sensors.LocationProvider
import com.rfwatch.core.rules.RuleEngine
import com.rfwatch.core.rules.RulePacks
import org.osmdroid.tileprovider.modules.SqlTileWriter

/**
 * Hand-rolled dependency graph — the app is small enough that a DI framework would be
 * overhead. Everything is lazy so construction is cheap and the database (which touches the
 * Keystore) is only opened when first needed.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    private val retentionPrefs by lazy { appContext.getSharedPreferences("rfwatch_retention", Context.MODE_PRIVATE) }

    /** Kept on the phone, so a stop or start by the user outlives the process. */
    internal val monitorChoice: MonitorChoice by lazy {
        val prefs = appContext.getSharedPreferences("rfwatch_settings", Context.MODE_PRIVATE)
        MonitorChoice(
            saved = if (prefs.contains(PREF_MONITORING_WANTED)) prefs.getBoolean(PREF_MONITORING_WANTED, true) else null,
            save = { prefs.edit().putBoolean(PREF_MONITORING_WANTED, it).apply() },
        )
    }

    val database: RfWatchDatabase by lazy { RfWatchDatabase.create(appContext) }

    /**
     * True when saved history could not be opened, so this run shows and records into a temporary, empty
     * database that is lost when the app closes. False until the database is first used; once true, it stays
     * so until the app restarts. Reading this does not open the database.
     */
    val historyLocked: kotlinx.coroutines.flow.StateFlow<Boolean> get() = RfWatchDatabase.historyLocked
    val alertManager: AlertManager by lazy { AlertManager(appContext) }
    val headingProvider: HeadingProvider by lazy { HeadingProvider(appContext) }
    val locationProvider: LocationProvider by lazy { LocationProvider(appContext) }
    val bleScanner: BleScanner by lazy { BleScanner(appContext) }
    val wifiScanner: WifiScanner by lazy { WifiScanner(appContext) }
    val rttRanger: RttRanger by lazy { RttRanger(appContext) }
    val cellScanner: CellScanner by lazy { CellScanner(appContext) }
    val classicScanner: com.rfwatch.app.scan.ClassicScanner by lazy { com.rfwatch.app.scan.ClassicScanner(appContext) }
    val spyware: com.rfwatch.app.scan.spy.SpywareCheck by lazy { com.rfwatch.app.scan.spy.SpywareCheck(appContext, { alertManager }) { repository } }

    /** Rule engine built from the bundled packs (all enabled by default). */
    val ruleEngine: RuleEngine by lazy { RuleEngine(RulePacks.loadBuiltin()) }

    val repository: RfWatchRepository by lazy {
        RfWatchRepository(
            database = database,
            alertManager = alertManager,
            ruleEngine = ruleEngine,
            bleScanner = bleScanner,
            wifiScanner = wifiScanner,
            rttRanger = rttRanger,
            cellScanner = cellScanner,
            headingProvider = headingProvider,
            locationProvider = locationProvider,
            onStatus = { com.rfwatch.app.widget.StatusWidget.push(appContext, it) },
            retentionDays = {
                appContext.getSharedPreferences("rfwatch_settings", Context.MODE_PRIVATE)
                    .getInt("retention_days", com.rfwatch.core.data.RetentionPolicy.DEFAULT_RETENTION_DAYS)
            },
            loadPurgeClock = { retentionPrefs.getString("purge_clock", null) },
            savePurgeClock = { retentionPrefs.edit().putString("purge_clock", it).apply() },
            deleteOtherFiles = {
                RfWatchDatabase.deleteUnopenedHistory(appContext)
                EvidenceExporter.deleteExports(appContext)
                spyware.wipe()
                // Posted alerts name devices; the monitoring notification belongs to the service and stays.
                appContext.getSystemService(NotificationManager::class.java).cancelAll()
                // Cached map tiles show which places were looked at. Purged through osmdroid, which keeps the file open.
                runCatching { SqlTileWriter().purgeCache() }
            },
        )
    }

    private companion object { const val PREF_MONITORING_WANTED = "monitoring_wanted" }
}
