package com.rfwatch.app.scan.spy

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.core.cs.spy.DeepReport
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The one thing the plain tests can't show: that Android lets this app, not a computer, run dumpsys and read
 * the answer. Give the app its two permissions first (tools/spyware/deep_scan.sh). Prints counts, never app names.
 */
@RunWith(AndroidJUnit4::class)
class DeepScannerDeviceTest {
    @Test fun readsThisPhone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scanner = DeepScanner(instrumentation.targetContext)
        assumeTrue("Run tools/spyware/deep_scan.sh first", scanner.access().ready)
        val from = System.currentTimeMillis()
        val report = runBlocking { scanner.read(from) }
        assertTrue("$report", report is Reading.Read)
        val r: DeepReport = (report as Reading.Read).value
        fun of(x: Reading<List<*>>) = when (x) { is Reading.Read -> "${x.value.size}"; is Reading.NotRead -> "not read, ${x.why}" }
        val days = r.sensorUseFromMs?.let { (from - it) / 86_400_000.0 }
        val kinds = (r.sensorUse as? Reading.Read)?.value.orEmpty().groupingBy { it.what }.eachCount()
        val states = (r.sensorUse as? Reading.Read)?.value.orEmpty().groupingBy { it.state }.eachCount()
        instrumentation.sendStatus(0, Bundle().apply {
            putString(
                "stream",
                "\nuse=${of(r.sensorUse)} $kinds $states daysBack=$days\nrunning=${of(r.running)} wakes=${of(r.wakes)} " +
                    "screen=${of(r.screenCapture)}\ngaps=${r.gaps.map { "${it.what}: ${it.why}" }}\ntook=${System.currentTimeMillis() - from} ms\n",
            )
        })
        assertEquals(emptyList<Any>(), r.gaps.filter { it.isFailure || it.why == WhyNot.NEEDS_DEEP_SCAN || it.why == WhyNot.ANDROID_HIDES_IT })
        assertTrue(r.running is Reading.Read)
    }
}
