package com.rfwatch.app.scan.spy

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.app.RfWatchApp
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.ScanStep
import com.rfwatch.core.cs.spy.WhyNot
import com.rfwatch.core.cs.spy.valueOrNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The scan behind the button, with everything it uses in the real app: the bundled list, this phone's apps and, once
 * allowed, usage access and the deep scan. It is saved like any other scan. Prints counts; app names only with `-e names true`.
 */
@RunWith(AndroidJUnit4::class)
class WholeScanDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val names = InstrumentationRegistry.getArguments().getString("names") == "true"
    private fun say(text: String) = instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$text") })

    @Test fun twoScansInARow() = runBlocking {
        val app = instrumentation.targetContext.applicationContext as RfWatchApp
        val parts = app.container.spyware.parts
        repeat(2) { round ->
            val from = System.currentTimeMillis()
            val steps = LinkedHashMap<ScanStep, Long>()
            val result = parts.scanner.scan { step, _, _ -> synchronized(steps) { steps.putIfAbsent(step, System.currentTimeMillis() - from) } }
            val took = System.currentTimeMillis() - from
            assertTrue("$result", result is Reading.Read)
            val r: ScanReport = (result as Reading.Read).value
            say("scan ${round + 1}: ${r.apps.size} apps in $took ms, steps began at $steps")
            say("list ${r.db.total}, known ${r.known.size}, to look at ${r.toLookAt.size}, health ${r.health.groupingBy { it.state }.eachCount()}")
            say("background ${r.background.valueOrNull()?.apps?.size}, deep ${r.deep.valueOrNull()?.let { d -> "${d.sensorUse.valueOrNull()?.size} uses, ${d.running.valueOrNull()?.size} running, ${d.wakes.valueOrNull()?.size} wakes" }}, changes ${r.changes.javaClass.simpleName}")
            say("gaps ${r.gaps.map { "${it.what}: ${it.why} ${it.packages.size}" }}")
            if (names) r.toLookAt.forEach { a -> say("${a.app.packageName}: ${a.verdict.headline}: ${a.verdict.evidence.map { it.text }}") }
            assertTrue(r.db.total > 0)
            assertEquals("spyware on a test phone", emptyList<String>(), r.known.map { it.app.packageName })
            // An emulator without hardware help runs out of time now and then, and the scan says so.
            assertEquals(emptyList<Any>(), r.gaps.filter { it.isFailure && it.why != WhyNot.TIMED_OUT })
        }
        val from = System.currentTimeMillis()
        val apps = parts.trackers!!.scanAll(parts.scanner.lastReport()!!.apps.map { it.app }) { _, _ -> }
        val read = apps.values.mapNotNull { it.valueOrNull() }
        say("trackers: ${read.size} of ${apps.size} apps read, ${read.count { it.isNotEmpty() }} with trackers, in ${System.currentTimeMillis() - from} ms")
        apps.forEach { (pkg, r) -> if (r is Reading.NotRead) say("not read: ${if (names) pkg else "one app"}, ${r.why} ${r.detail}") }
    }
}
