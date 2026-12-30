package com.rfwatch.app.ui.screens.spyware

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import com.rfwatch.core.cs.spy.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf

/** Stand-ins for everything the tab talks to, so all of it can be pressed. Debug builds only. */
class SampleScanner(private val first: ScanReport?, private val answer: () -> Reading<ScanReport>, private val stuck: Boolean) : SpywareScanner {
    override fun lastReport() = first
    override suspend fun scan(onProgress: (ScanStep, Int, Int) -> Unit): Reading<ScanReport> {
        onProgress(ScanStep.APP_LIST, 343, 343); if (!stuck) delay(400)
        onProgress(ScanStep.SPECIAL_POWERS, 9, 9); if (!stuck) delay(400)
        if (stuck) { onProgress(ScanStep.APP_FILES, 84, 132); awaitCancellation() }
        for (i in 1..132) { onProgress(ScanStep.APP_FILES, i, 132); delay(20) }
        listOf(ScanStep.KNOWN_SPYWARE, ScanStep.WHATS_RUNNING, ScanStep.PHONE_HEALTH, ScanStep.CHANGES).forEach { onProgress(it, 0, 0); delay(300) }
        return answer()
    }
}

private object SampleTrackers : TrackerPart {
    override val credit = "Made-up companies, for looking at this page."
    private fun hit(name: String, company: String, category: String, level: Int, does: String) = TrackerHit(name, name, company, category, level, does)
    private val crash = hit("Example Crash", "Example", "crash", 1, "Sends a report when the app stops working.")
    private val ads = listOf(hit("Example Ads", "Example Ads Inc", "advertising", 3, "Shows adverts."), hit("AdSample", "Sample Media", "advertising", 3, "Shows adverts."), hit("Other Ads", "Other", "attribution", 3, "Counts which advert led you here."))
    private val broker = hit("Example Places", "Example Data", "location_broker", 5, "Collects where phones go and sells it.")
    override suspend fun scanAll(apps: List<AppProfile>, onProgress: (Int, Int) -> Unit): Map<String, Reading<List<TrackerHit>>> {
        val out = HashMap<String, Reading<List<TrackerHit>>>()
        apps.forEachIndexed { i, a ->
            delay(30)
            onProgress(i + 1, apps.size)
            out[a.packageName] = when {
                i % 7 == 0 -> Reading.NotRead(WhyNot.FAILED)
                i % 7 == 1 -> Reading.Read(ads + crash)
                i % 7 == 2 -> Reading.Read(listOf(crash))
                i == 3 -> Reading.Read(listOf(broker) + ads)
                else -> Reading.Read(emptyList())
            }
        }
        return out
    }
}

private object SampleLinks : LinkPart {
    private val bad = CheckAnswer(VerdictLevel.KNOWN_SPYWARE, "Known spyware website", listOf("It belongs to ExampleSpy, an app used to watch someone's phone in secret."), listOf("examplespy.example", "source EX-1"))
    override suspend fun checkText(text: String): Reading<CheckAnswer> { delay(300); return Reading.Read(if ("spy" in text) bad else CheckAnswer(VerdictLevel.ORDINARY, "Not on the list")) }
    override suspend fun checkFile(file: Uri): Reading<CheckAnswer> { delay(800); return Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED) }
}

private class SampleMemory : MemoryPart {
    private val marks = HashSet<String>()
    override fun lastScanMs(): Long? = null
    override var remember = true
    override fun recentChanges(): Reading<List<AppChange>> = Reading.Read(listOf(AppChange("com.example.radio", "Radio", ChangeType.PERMISSION_ON, null, "Use the mic", ChangeLevel.WORTH_A_LOOK, System.currentTimeMillis() - 12 * 86_400_000L)))
    override fun trusted(apps: List<AppReport>) = marks.toSet()
    override fun setTrusted(pkg: String, certSha256: String, on: Boolean) = true.also { if (on) marks += pkg else marks -= pkg }
    override fun thatWasMe(checkId: String) = Unit
    override fun wipe() = true.also { marks.clear() }
}

private class SampleDeep(private val on: Boolean) : DeepPart {
    override fun hasUsageAccess() = on
    override fun usageAccessIntent() = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    override fun isReady() = on
    override val whatItDoes = "Shows which apps used your mic, camera and location."
    override val beforeYouStart = listOf("Use a computer only you use.", "You don't need this. The normal scan works without it.")
    override val computers = listOf("Mac", "Windows", "Linux")
    override fun setUp(computer: Int) = listOf(GuideStep("Turn on USB debugging", "In Settings, About phone, tap Build number seven times."), GuideStep("Run these two commands", "One at a time, on your ${computers[computer]}.",
        listOf("./adb shell pm grant com.rfwatch.app android.permission.DUMP", "./adb shell pm grant com.rfwatch.app android.permission.PACKAGE_USAGE_STATS")), GuideStep("Turn USB debugging off again", "Then scan."))
    override fun undo(computer: Int) = listOf(GuideStep("To turn the deep scan off", "Run these.", listOf("./adb shell pm revoke com.rfwatch.app android.permission.DUMP")))
    override val makerNote: String? = null
}

private object SampleDb : DbPart {
    override suspend fun info() = SampleScan.db
    override suspend fun selfTest() = true
    override fun sources() = listOf("Made-up source one", "Made-up source two")
}

private object SampleRecord : RecordPart {
    @Composable override fun opener(): (ScanReport) -> Unit = {}
}

private object SampleLive : LivePart {
    override val now = flowOf(listOf(LiveSensor(SensorKind.CAMERA, "Camera: not in use", false), LiveSensor(SensorKind.MICROPHONE, "Mic: in use", true), LiveSensor(SensorKind.LOCATION, "GPS: not in use", false)))
}

private const val DAY = 86_400_000L
private const val HOUR = 3_600_000L

/** Known and look: something found. Partly: couldn't be read. Every other state: nothing found. */
private fun <T> sampled(show: String, found: T, nothing: T, why: WhyNot = WhyNot.FAILED): Reading<T> =
    when (show) { "known", "look" -> Reading.Read(found); "partly" -> Reading.NotRead(why); else -> Reading.Read(nothing) }

private class SamplePaired(private val show: String, private val now: Long) : PairedPart {
    private var devices = listOf(
        PairedDevice("a", "Old headphones", PairedKind.HEADPHONES, now - 60 * DAY, isNew = false, mine = true),
        PairedDevice("b", "KITCHEN-PC", PairedKind.COMPUTER, now - 2 * DAY, isNew = true),
        PairedDevice("c", null, PairedKind.OTHER, now - 60 * DAY, isNew = false),
    )
    override suspend fun read() = sampled(show, devices, emptyList(), WhyNot.BLUETOOTH_OFF)
    override fun setMine(id: String, on: Boolean) { devices = devices.map { if (it.id == id) it.copy(mine = on) else it } }
    override fun compared(): Reading<Long> = Reading.Read(now - 60 * DAY)
}

private class SampleDiary(private val show: String, private val now: Long) : DiaryPart {
    private val watched = List(7) { i -> (now - i * DAY - 8 * HOUR)..(now - i * DAY - HOUR) }
    override suspend fun read() = sampled(show, SensorDiary(listOf(
        SensorDiaryEntry(SensorKind.MICROPHONE, now - 5 * HOUR, now - 5 * HOUR + 1_320_000, screenOn = false, likelyApp = "com.example.helper"),
        SensorDiaryEntry(SensorKind.CAMERA, now - 4 * HOUR, now - 4 * HOUR + 20_000, screenOn = true),
        SensorDiaryEntry(SensorKind.MICROPHONE, now - 3 * HOUR, null, screenOn = null, duringCall = true),
    ), watched), SensorDiary(emptyList(), if (show == "first") emptyList() else watched))
    override fun notSaved() = if (show == "known") Reading.NotRead(WhyNot.FAILED, "The latest couldn't be saved. Check that the phone has free storage.") else null
}

private object SampleDays : DataDaysPart {
    override fun days(pkg: String) = Reading.Read(List(3) { i ->
        com.rfwatch.core.cs.spy.DataDay(java.time.LocalDate.now().minusDays(i.toLong()), pkg, com.rfwatch.core.cs.spy.DataUse(4_000_000L * (i + 1), 900_000L, 1_000_000L, null))
    })
}

private class SampleWatch(private val show: String, private val now: Long) : WatchPart {
    override var daily = show != "first"
    override fun notes() = sampled(show, listOfNotNull(
        WatchNote(WatchKind.ON_THE_LIST, now - 30 * HOUR, "com.example.helper", "System Helper").takeIf { show == "known" },
        WatchNote(WatchKind.ACCESSIBILITY_ON, now - 29 * HOUR, "com.example.remote", "Remote"),
        WatchNote(WatchKind.APP_REMOVED, now - 50 * HOUR, "com.example.old", "Old game"),
    ), emptyList())
    override fun lastDaily(): Reading<Long>? = when (show) { "first" -> null; "partly" -> Reading.NotRead(WhyNot.FIRST_SCAN); else -> Reading.Read(now - 7 * HOUR) }
}

private class SampleLooks(private val show: String, private val now: Long) : LooksPart {
    private val dates = hashMapOf("accounts" to now - 20 * DAY, "system" to now - 3 * DAY)
    override val ticket = 0
    override fun looked() = sampled(show, dates.toMap(), emptyMap())
    override fun markLooked(id: String, ticket: Int) = true.also { dates[id] = now }
    override fun wipe() = true.also { dates.clear() }
}

/** Every page that opens by its key. One that is missing here opens the first page instead. */
val samplePages: List<SpywarePage> = listOf(SpywarePage.LookAt, SpywarePage.AllApps, SpywarePage.Running, SpywarePage.Trackers, SpywarePage.Health, SpywarePage.Changes, SpywarePage.Since, SpywarePage.Deep, SpywarePage.Links, SpywarePage.Facts, SpywarePage.Safety, SpywarePage.Gaps, SpywarePage.More,
    SpywarePage.Paired, SpywarePage.Data, SpywarePage.Diary, SpywarePage.Noticed, SpywarePage.Look)

/** The states a page can be opened in: known, look, none, partly, failed, scanning, first. */
fun sampleViewModel(show: String, page: String?, work: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default): SpywareViewModel {
    val now = System.currentTimeMillis()
    val report = when (show) { "known" -> SampleScan.known(now); "look" -> SampleScan.look(now); "none" -> SampleScan.nothing(now); "partly" -> SampleScan.partly(now); else -> null }
    val scanner = SampleScanner(report, { if (show == "failed") Reading.NotRead(WhyNot.FAILED) else Reading.Read(report ?: SampleScan.known(System.currentTimeMillis())) }, stuck = show == "scanning")
    val parts = SpywareParts(scanner, SampleDb, SampleTrackers, SampleLinks, SampleMemory(), SampleRecord, deep = SampleDeep(show == "known"), live = SampleLive,
        watch = SampleWatch(show, now), paired = SamplePaired(show, now), diary = SampleDiary(show, now), dataDays = SampleDays)
    return SpywareViewModel(parts, work = work, looks = SampleLooks(show, now)).apply {
        if (show == "scanning" || show == "failed") startScan()
        if (page != null) open(if (page.startsWith("app:")) SpywarePage.App(page.removePrefix("app:")) else samplePages.firstOrNull { it.key == page } ?: SpywarePage.Home)
    }
}
