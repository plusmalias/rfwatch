package com.rfwatch.app.scan.spy

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.core.cs.spy.BackgroundReport
import com.rfwatch.core.cs.spy.BackgroundWords
import com.rfwatch.core.cs.spy.LiveSensorsNow
import com.rfwatch.core.cs.spy.LiveWords
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SensorKind
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Run by hand on a phone or emulator; results print in the terminal, not in logcat. Usage access decides which half is checked. */
@RunWith(AndroidJUnit4::class)
class BackgroundOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun say(text: String) = instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$text") })

    @Test fun background() = runBlocking {
        val reader = BackgroundReader(context)
        say("Settings page: ${reader.accessIntent().resolveActivity(context.packageManager)?.shortClassName}")
        val now = System.currentTimeMillis()
        val reading = reader.read(now)
        if (!reader.hasAccess()) {
            assertEquals(Reading.NotRead(WhyNot.NEEDS_USAGE_ACCESS), reading)
            say("No usage access, and it says so")
            return@runBlocking
        }
        assertTrue("$reading", reading is Reading.Read)
        val report: BackgroundReport = (reading as Reading.Read).value
        say("${BackgroundWords.period(report)} Read in ${System.currentTimeMillis() - now} ms. Gaps: ${report.gaps}")
        report.apps.filter { it.runs.isNotEmpty() || (it.dataBytes ?: 0) > 0 }.forEach { a ->
            say("${a.packageName}: screen off ${BackgroundWords.duration(a.screenOffMs)}, opened ${a.timesOpened}, data ${a.dataBytes} (+${a.dataSharedWith} apps)")
            a.runs.forEach { say("    $it") }
        }
        assertTrue("RF Watch reads other apps, not only itself", report.apps.any { it.packageName != context.packageName })
        assertTrue(report.apps.flatMap { it.runs }.all { r -> (r.startMs ?: 0) <= (r.endMs ?: now) && r.screenOffMs in 0..(now - report.fromMs) })
    }

    /** Listens for 40 seconds: switch the camera, a recorder and a map on and off meanwhile. */
    @Test fun liveSensors() = runBlocking {
        val seen = ArrayList<LiveSensorsNow>()
        withTimeoutOrNull(40_000) {
            LiveSensors(context).inUseNow().collect { now ->
                seen += now
                say(listOf(SensorKind.CAMERA to now.camera, SensorKind.MICROPHONE to now.microphone, SensorKind.LOCATION to now.location)
                    .joinToString("\n") { (kind, reading) -> LiveWords.line(kind, reading) } + "\n")
            }
        }
        assertTrue(seen.isNotEmpty())
    }
}
