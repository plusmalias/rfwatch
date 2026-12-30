package com.rfwatch.app.ui.screens.spyware

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The sample must keep showing each result, or its screenshots stop meaning anything. */
class SampleScanTest {
    private val now = System.currentTimeMillis()

    @Test fun `each sample gives the result it is named for`() {
        assertEquals(ResultKind.KNOWN, ReportView(SampleScan.known(now), emptySet(), now).kind)
        assertEquals(ResultKind.LOOK, ReportView(SampleScan.look(now), emptySet(), now).kind)
        assertEquals(ResultKind.NONE_KNOWN, ReportView(SampleScan.nothing(now), emptySet(), now).kind)
        assertEquals(ResultKind.NO_RESULT, ReportView(SampleScan.partly(now), emptySet(), now).kind)
    }

    @Test fun `no app is listed twice, and no timeline key repeats`() {
        val v = ReportView(SampleScan.known(now), emptySet(), now)
        assertEquals(v.report.apps.size, v.rows.size)
        val items = timeline(v, TimelineFilter.ALL, showBuiltIn = true, java.time.ZoneId.systemDefault()).items
        assertTrue(items.size > 40)
        assertEquals(items.size, items.map { it.key }.toSet().size)
    }

    @Test fun `every page of the tab can be opened in the samples`() {
        val all = listOf(SpywarePage.LookAt, SpywarePage.AllApps, SpywarePage.Running, SpywarePage.Trackers, SpywarePage.Health, SpywarePage.Changes, SpywarePage.Since, SpywarePage.Deep, SpywarePage.Links,
            SpywarePage.Facts, SpywarePage.Safety, SpywarePage.Gaps, SpywarePage.More, SpywarePage.Paired, SpywarePage.Data, SpywarePage.Diary, SpywarePage.Noticed, SpywarePage.Look)
        assertEquals(all.toSet(), samplePages.toSet())
        assertEquals(samplePages.size, samplePages.map { it.key }.toSet().size)
    }
}
