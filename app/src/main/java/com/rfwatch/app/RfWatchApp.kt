package com.rfwatch.app

import android.app.Application
import com.rfwatch.app.di.AppContainer
import com.rfwatch.core.id.VendorDb
import com.rfwatch.core.id.Vendors
import org.osmdroid.config.Configuration
import java.io.File

/** Application entry point; owns the single [AppContainer] (manual dependency graph). */
class RfWatchApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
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
            runCatching { Vendors.loadClasspath() }
            runCatching { VendorDb.company(0x004C) }
            // Plaintext evidence exports in cache/exports are only meant to live long enough to be shared.
            runCatching { com.rfwatch.app.export.EvidenceExporter.purgeExports(this, 60 * 60_000L) }
            // Re-assert the launcher alias (e.g. a build that disabled the disguise via resources).
            runCatching { com.rfwatch.app.discreet.Discreet.syncLauncherAlias(this) }
        }.start()
        container = AppContainer(this)
    }
}
