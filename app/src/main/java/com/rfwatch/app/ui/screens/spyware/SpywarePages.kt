package com.rfwatch.app.ui.screens.spyware

import androidx.compose.runtime.Composable
import com.rfwatch.core.cs.spy.ScanReport

@Composable internal fun RunningPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Running) {}
@Composable internal fun TrackersPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Trackers) {}
@Composable internal fun HealthPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Health) {}
@Composable internal fun ChangesPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Changes) {}
@Composable internal fun SincePage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Since) {}
@Composable internal fun DeepPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Deep) {}
@Composable internal fun LinksPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Links) {}
@Composable internal fun FactsPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Facts) {}
@Composable internal fun SafetyPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Safety) {}
@Composable internal fun GapsPage(vm: SpywareViewModel) = PageList(vm, SpywarePage.Gaps) {}
@Composable internal fun MorePage(vm: SpywareViewModel, saveRecord: ((ScanReport) -> Unit)?) = PageList(vm, SpywarePage.More) {}
