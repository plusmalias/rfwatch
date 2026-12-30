package com.rfwatch.app.ui.screens.spyware

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import com.rfwatch.app.BuildConfig
import com.rfwatch.core.cs.spy.Advice
import com.rfwatch.core.cs.spy.AppActivity
import com.rfwatch.core.cs.spy.AppChange
import com.rfwatch.core.cs.spy.AppProfile
import com.rfwatch.core.cs.spy.AppReport
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.DataDay
import com.rfwatch.core.cs.spy.DbInfo
import com.rfwatch.core.cs.spy.GuideStep
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.Power
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.SensorDiary
import com.rfwatch.core.cs.spy.SensorKind
import com.rfwatch.core.cs.spy.TrackerHit
import com.rfwatch.core.cs.spy.VerdictLevel
import com.rfwatch.core.cs.spy.WatchNote
import kotlinx.coroutines.flow.Flow

/*
 * Everything the spyware tab needs from the rest of the app, as small interfaces, so the screens can be
 * built, tested and shown with sample data before the real parts exist. A part left null hides its rows.
 */

/** Runs the whole check. One scan at a time; the ViewModel sees to that. */
interface SpywareScanner {
    /**
     * Checks this phone off the main thread and stops promptly when cancelled. [onProgress] may be called
     * from any thread: the step now running, how many are done, and out of how many (0 when not known).
     * Returns [Reading.NotRead] only when there is no app list, so nothing could be checked. Every smaller
     * failure belongs in [ScanReport.gaps].
     */
    suspend fun scan(onProgress: (step: ScanStep, done: Int, total: Int) -> Unit): Reading<ScanReport>

    /** The newest report still in memory, or null. */
    fun lastReport(): ScanReport?
}

/** Tracking code inside apps. Slow the first time, so it runs when the person opens that page. */
interface TrackerPart {
    /** One answer per package. [onProgress] is called with how many are done and out of how many. */
    suspend fun scanAll(apps: List<AppProfile>, onProgress: (Int, Int) -> Unit): Map<String, Reading<List<TrackerHit>>>
    /** Who the tracker list comes from. Its licence asks for this wherever results are shown. */
    val credit: String
}

/** What a pasted link or a picked file turned out to be. Only [VerdictLevel.KNOWN_SPYWARE] is shown in red. */
data class CheckAnswer(
    val level: VerdictLevel,
    /** A few plain words, such as "Known spyware website". */
    val title: String,
    val details: List<String> = emptyList(),
    /** Host names, hashes and the like. Shown last, closed. */
    val technical: List<String> = emptyList(),
)

/** Checks pasted text or a picked APK against the bundled list. Nothing is opened, fetched or installed. */
interface LinkPart {
    suspend fun checkText(text: String): Reading<CheckAnswer>
    suspend fun checkFile(file: Uri): Reading<CheckAnswer>
}

/** What the phone remembers between scans, and which apps the person said are theirs. All of it may touch the disk. */
interface MemoryPart {
    fun lastScanMs(): Long?
    /** Off forgets everything, marks included. */
    var remember: Boolean
    /** Newest first, from this and earlier scans. */
    fun recentChanges(): Reading<List<AppChange>>
    /** The apps in this scan that were marked and still have the certificate they had then. */
    fun trusted(apps: List<AppReport>): Set<String>
    /** False when it couldn't be saved. */
    fun setTrusted(pkg: String, certSha256: String, on: Boolean): Boolean
    /** The person says the change in this phone health check was theirs, so later scans stop showing it. */
    fun thatWasMe(checkId: String)
    fun wipe(): Boolean
}

/**
 * "Save a record". The tab calls [opener] once, at its top level and not inside a page, because the app can
 * lock while the file picker is open and the answer has to find its way back.
 */
interface RecordPart {
    @Composable fun opener(): (ScanReport) -> Unit
}

/** Picks the safety card. Null: no card. [PlainAdvice] is used until a fuller one is wired in. */
interface AdvicePart {
    fun forReport(report: ScanReport): Advice?
    fun forApp(report: AppReport): Advice?
}

/** Lines about what an app did ([recorded]) and what it could do by itself ([allowed]), never mixed. */
interface ActivityPart {
    fun recorded(app: AppProfile, activity: AppActivity?, report: BackgroundReport): List<String>
    fun allowed(app: AppProfile): List<String>
    fun canStartItself(app: AppProfile): Boolean
}

/** Optional access that shows more. Both can be off and the tab still works. */
interface DeepPart {
    fun hasUsageAccess(): Boolean
    fun usageAccessIntent(): Intent
    /** True once a computer has granted the deep scan. */
    fun isReady(): Boolean
    val whatItDoes: String
    /** Shown before the steps, not after. */
    val beforeYouStart: List<String>
    /** Kinds of computer to choose from, such as "Mac". */
    val computers: List<String>
    fun setUp(computer: Int): List<GuideStep>
    fun undo(computer: Int): List<GuideStep>
    /** What this phone's maker does differently, if anything. */
    val makerNote: String?
}

/** One sensor at this moment. Android never names the app that uses it. */
data class LiveSensor(val kind: SensorKind, val text: String, val inUse: Boolean)

interface LivePart {
    /** Listens only while collected. */
    val now: Flow<List<LiveSensor>>
}

/** Opens Android's own pages. False: this phone wouldn't open it. */
interface SettingsPart {
    fun openInfo(pkg: String): Boolean
    fun openPower(pkg: String, power: Power): Boolean
    /** False when there is no page for this check, so no button is shown. */
    fun hasPage(check: HealthCheck): Boolean
    fun openCheck(check: HealthCheck): Boolean
}

/** Facts about the bundled list. */
interface DbPart {
    suspend fun info(): DbInfo
    /** True when known test entries are found as they should be. */
    suspend fun selfTest(): Boolean
    /** Who the entries come from, one per line, for credit. */
    fun sources(): List<String> = emptyList()
}

/** What monitoring noticed between scans, and the switch for the short daily check. */
interface WatchPart {
    /** Newest first. */
    fun notes(): Reading<List<WatchNote>>
    /** On by default. It only runs while monitoring is on. */
    var daily: Boolean
    /** When the daily check last had an answer, or why it had none. Null: not tried yet. Off the main thread, like [notes]. */
    fun lastDaily(): Reading<Long>? = null
}

/** Bluetooth devices this phone is paired with. */
interface PairedPart {
    suspend fun read(): Reading<List<PairedDevice>>
    fun setMine(id: String, on: Boolean)
    /** Since when new devices are told apart, or why they can't be. Off the main thread, after [read]. */
    fun compared(): Reading<Long>? = null
}

/** When the microphone, camera and location were in use while monitoring ran. */
interface DiaryPart {
    suspend fun read(): Reading<SensorDiary>
    /** Why the diary may be incomplete or may not be kept. Null: it is saved. Off the main thread. */
    fun notSaved(): Reading.NotRead? = null
}

/** What an app sent and received per day, newest first. Off the main thread. */
interface DataDaysPart { fun days(pkg: String): Reading<List<DataDay>> }

class SpywareParts(
    val scanner: SpywareScanner,
    val db: DbPart? = null,
    val trackers: TrackerPart? = null,
    val links: LinkPart? = null,
    val memory: MemoryPart? = null,
    val record: RecordPart? = null,
    val advice: AdvicePart = PlainAdvice,
    val deep: DeepPart? = null,
    val live: LivePart? = null,
    val activity: ActivityPart = PlainActivity,
    val watch: WatchPart? = null,
    val paired: PairedPart? = null,
    val diary: DiaryPart? = null,
    val dataDays: DataDaysPart? = null,
    /** Null: [PlainSettings]. */
    val settings: SettingsPart? = null,
    /** False in the Play edition: the tab then says it can't look, and offers no scan. */
    val canListApps: Boolean = BuildConfig.ALLOW_STALKERWARE_SCAN,
    /** Asked again whenever an app's page is shown, so an app removed in Settings isn't still listed as there. */
    val stillInstalled: (packageName: String) -> Boolean = { true },
    /** Changes when "wipe everything" ran, so results on screen go too. */
    val wipes: Flow<Int> = kotlinx.coroutines.flow.flowOf(0),
)
