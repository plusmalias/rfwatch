package com.rfwatch.app.scan.spy

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.Composable
import com.rfwatch.app.repo.RfWatchRepository
import com.rfwatch.app.ui.historyOrNull
import com.rfwatch.app.ui.screens.rememberRecordSaver
import com.rfwatch.app.ui.screens.spyware.LookStore
import com.rfwatch.app.ui.screens.spyware.LooksPart
import com.rfwatch.app.ui.screens.spyware.ActivityPart
import com.rfwatch.app.ui.screens.spyware.AdvicePart
import com.rfwatch.app.ui.screens.spyware.DbPart
import com.rfwatch.app.ui.screens.spyware.CheckAnswer
import com.rfwatch.app.ui.screens.spyware.DeepPart
import com.rfwatch.app.ui.screens.spyware.LinkPart
import com.rfwatch.app.ui.screens.spyware.LivePart
import com.rfwatch.app.BuildConfig
import com.rfwatch.app.alerts.AlertManager
import com.rfwatch.app.scan.spy.watch.SpyWatch
import com.rfwatch.app.scan.spy.watch.WatchedApps
import com.rfwatch.app.ui.screens.spyware.LiveSensor
import com.rfwatch.app.ui.screens.spyware.MemoryPart
import com.rfwatch.app.ui.screens.spyware.RecordPart
import com.rfwatch.app.ui.screens.spyware.SettingsPart
import com.rfwatch.app.ui.screens.spyware.SpywareParts
import com.rfwatch.app.ui.screens.spyware.TrackerPart
import com.rfwatch.core.cs.spy.AppActivity
import com.rfwatch.core.cs.spy.AppIdentity
import com.rfwatch.core.cs.spy.AppIdentityDb
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.BackgroundWords
import com.rfwatch.core.cs.spy.Computer
import com.rfwatch.core.cs.spy.DeepScanGuide
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.HealthIntents
import com.rfwatch.core.cs.spy.IndicatorDb
import com.rfwatch.core.cs.spy.LiveUse
import com.rfwatch.core.cs.spy.LiveWords
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SafetyAdvice
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.SensorKind
import com.rfwatch.core.cs.spy.SpywareCredits
import com.rfwatch.core.cs.spy.TrackerSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/** Everything behind the spyware tab, joined up once. The readers and the lists open when first used. */
class SpywareCheck(private val context: Context, private val alerts: () -> AlertManager, private val repository: () -> RfWatchRepository) {

    private val memory by lazy { ScanMemory(context) }
    private val trackers by lazy { TrackerScanner(context) }
    private val addresses by lazy { AddressScanner(context) { memory.remember } }
    private val health by lazy { PhoneHealthReader(context, remember = { memory.remember }) }
    private val apps by lazy { AppReader(context, PowerReader(context)) }
    private val dataDays by lazy { DataUseLog(context) { memory.remember } }
    private val background by lazy { BackgroundReader(context, dataDays) }
    private val paired by lazy { PairedDevicesReader(context) { memory.remember } }
    private val deep by lazy { DeepScanner(context) }
    private val pages by lazy { AppPages(context) }
    private val files by lazy { FileCheck(context) }
    private val identities by lazy { AppIdentityDb() }

    /** Null in the Play edition, which can't list apps: then no switch shows either. */
    private val watch: SpyWatch? by lazy {
        if (!BuildConfig.ALLOW_STALKERWARE_SCAN) null else SpyWatch(
            context, memory,
            readApps = {
                // A reader of its own, so that its gaps don't get mixed up with those of a scan running at the same time.
                val reader = AppReader(context, PowerReader(context))
                reader.read(withFiles = false).map { WatchedApps(it, reader.gaps) }
            },
            notice = { alerts().phoneChanged() },
            clearNotice = { alerts().phoneChangedSeen() },
        )
    }

    /** Null in the Play edition, which shows no diary. */
    private val diary: SensorDiaryKeeper? by lazy { if (BuildConfig.ALLOW_STALKERWARE_SCAN) SensorDiaryKeeper(context, background) { memory.remember } else null }

    /** When the owner last looked at each thing under "Look for yourself". */
    val looks: LooksPart by lazy { LookStore(context) { memory.remember } }

    private val scan = SpywareScan(
        SpywareScanParts(
            apps = { apps.read(onProgress = it) },
            appGaps = { apps.gaps },
            list = { if (IndicatorDb.selfTest()) IndicatorDb.info() else null },
            match = IndicatorDb::match,
            identifier = { all -> identities.builtInCerts(all).let { certs -> { app -> identities.identify(app, certs) } } },
            addresses = { all, onProgress -> addresses.scanAll(all, onProgress) },
            startUp = { health.startUpReport() },
            paired = { paired.read() },
            background = { background.read(it) },
            deep = { deep.read(it) },
            health = { health.read(it) },
            changes = { list, checks, at -> memory.compareAndSave(list, checks, at, apps.gaps) },
            log = { report -> if (historyOrNull { repository().logSpywareScan(report) } == null) sayNotSaved() },
            save = { repository().unlessWiping(it) },
        ),
    )

    val parts: SpywareParts by lazy {
        SpywareParts(
            scanner = scan,
            db = KnownList,
            trackers = Trackers(),
            links = Links(),
            memory = Memory(),
            record = Record,
            advice = Safety,
            deep = Deep(),
            live = Live(),
            activity = Activity,
            settings = Pages(),
            watch = watch,
            paired = paired,
            diary = diary,
            dataDays = dataDays,
            stillInstalled = ::isInstalled,
            wipes = scan.wipes,
        )
    }

    /** For "delete everything": what the last scans saved, and whatever is still in memory. */
    fun wipe() {
        scan.forget()
        listOf({ memory.wipe() }, { watch?.wipe() }, { paired.wipe() }, { diary?.wipe() }, { dataDays.wipe() }, { looks.wipe() }, { trackers.wipe() }, { addresses.wipe() }, { health.forget() }, { apps.wipe() }, { files.wipe() }).forEach { runCatching { it() } }
    }

    /** The result still shows. Only the event log entry is missing, so it isn't a gap in the check. */
    private suspend fun sayNotSaved() = withContext(Dispatchers.Main) {
        Toast.makeText(context, "Result not saved to the event log. Check that the phone has free storage.", Toast.LENGTH_LONG).show()
    }

    private fun isInstalled(pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        isHidden(pkg)
    } catch (_: Exception) {
        true // Android didn't answer, which doesn't mean the app is gone.
    }

    /** Still installed, but left out of what Android shows other apps. */
    private fun isHidden(pkg: String): Boolean = try {
        val app = context.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        app.flags and ApplicationInfo.FLAG_INSTALLED != 0 && app.sourceDir?.let { File(it).exists() } == true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        true
    }

    private object KnownList : DbPart {
        override suspend fun info() = IndicatorDb.info().copy(websites = IndicatorDb.domainCount())
        override suspend fun selfTest() = IndicatorDb.selfTest()
        override fun sources() = SpywareCredits.all()
    }

    private inner class Trackers : TrackerPart {
        override suspend fun scanAll(apps: List<AppProfile>, onProgress: (Int, Int) -> Unit) = trackers.scanAll(apps, onProgress)
        override val credit get() = TrackerSummary.CREDIT
    }

    private inner class Links : LinkPart {
        override suspend fun checkText(text: String) = CheckAnswers.text(text, IndicatorDb::domainMatch)
        override suspend fun checkFile(file: Uri): Reading<CheckAnswer> = when (val r = files.check(file)) {
            is Reading.NotRead -> r
            is Reading.Read -> {
                val matches = IndicatorDb.match(r.value)
                // The other lists only add who made it. Trouble with them must not hide a match.
                val identity = (read { identities.identify(r.value, emptySet()) } as? Reading.Read)?.value ?: AppIdentity()
                Reading.Read(CheckAnswers.file(r.value, matches, identity, System.currentTimeMillis()))
            }
        }
    }

    private inner class Memory : MemoryPart {
        override fun lastScanMs() = memory.lastScanMs()
        override var remember: Boolean
            get() = memory.remember
            set(on) { memory.remember = on; if (!on) { health.forget(); trackers.wipe(); addresses.wipe(); watch?.wipe(); paired.wipe(); diary?.wipe(); dataDays.wipe(); looks.wipe() } }
        override fun recentChanges() = memory.recentChanges()
        override fun trusted(apps: List<AppReport>) = memory.trusted(apps)
        override fun setTrusted(pkg: String, certSha256: String, on: Boolean) = memory.setTrusted(pkg, certSha256, on)
        override fun thatWasMe(checkId: String) { health.thatWasMe(checkId); scan.wasMe(checkId) }
        /** The saved tracker and address results and the noticed changes go too: they name the apps that were on this phone. */
        override fun wipe() = memory.wipe().also { health.forget(); trackers.wipe(); addresses.wipe(); watch?.wipe(); paired.wipe(); diary?.wipe(); dataDays.wipe(); looks.wipe() }
    }

    private object Record : RecordPart {
        @Composable override fun opener(): (ScanReport) -> Unit {
            val saver = rememberRecordSaver()
            return { saver.open(it) }
        }
    }

    private object Safety : AdvicePart {
        override fun forReport(report: ScanReport) = SafetyAdvice.forReport(report)
        override fun forApp(report: AppReport) = SafetyAdvice.forApp(report)
    }

    private object Activity : ActivityPart {
        override fun recorded(app: AppProfile, activity: AppActivity?, report: BackgroundReport) = BackgroundWords.recorded(app, activity, report)
        override fun allowed(app: AppProfile) = BackgroundWords.allowed(app)
        override fun canStartItself(app: AppProfile) = BackgroundWords.canStartItself(app)
    }

    private inner class Deep : DeepPart {
        override fun hasUsageAccess() = background.hasAccess()
        override fun usageAccessIntent(): Intent = background.accessIntent()
        override fun isReady() = deep.access().let { it.dump && it.usage && !it.usageSwitchedOff }
        override val whatItDoes get() = DeepScanGuide.WHAT_IT_DOES
        override val beforeYouStart get() = DeepScanGuide.BEFORE_YOU_START
        override val computers get() = Computer.entries.map { it.label }
        override fun setUp(computer: Int) = DeepScanGuide.setUp(context.packageName, Computer.entries[computer], deep.user)
        override fun undo(computer: Int) = DeepScanGuide.undo(context.packageName, Computer.entries[computer], deep.user)
        override val makerNote: String?
            get() = listOfNotNull(DeepScanGuide.USAGE_SWITCHED_OFF.takeIf { deep.access().usageSwitchedOff }, DeepScanGuide.makerNote(Build.MANUFACTURER))
                .joinToString("\n").ifEmpty { null }
    }

    private inner class Live : LivePart {
        override val now = LiveSensors(context).inUseNow().map { n ->
            listOf(SensorKind.CAMERA to n.camera, SensorKind.MICROPHONE to n.microphone, SensorKind.LOCATION to n.location).map { (kind, r) ->
                LiveSensor(kind, LiveWords.line(kind, r), r is Reading.Read && r.value !in setOf(LiveUse.NOT_IN_USE, LiveUse.CHECKING, LiveUse.RF_WATCH))
            }
        }
    }

    private inner class Pages : SettingsPart {
        override fun openInfo(pkg: String) = pages.openInfo(pkg)
        override fun openPower(pkg: String, power: Power) = pages.openPower(pkg, power)
        override fun hasPage(check: HealthCheck) = check.opens != null && HealthIntents.intents(check).isNotEmpty()
        override fun openCheck(check: HealthCheck) = openHealthScreen(context, check)
    }
}
