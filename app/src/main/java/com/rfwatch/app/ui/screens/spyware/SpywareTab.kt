package com.rfwatch.app.ui.screens.spyware

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfwatch.app.ui.theme.ConsolePanel
import com.rfwatch.app.ui.theme.ConsoleText
import com.rfwatch.app.ui.theme.OkGreen
import com.rfwatch.core.cs.spy.ScanReport
import kotlinx.coroutines.launch

/**
 * The spyware check: one button, one result, five rows. Everything else is a tap deeper.
 *
 * It draws its own title bar, so the shared one must be left out while it shows. [onHide] closes the app at
 * once; [onBack] leaves the tab from its first page.
 */
@Composable
fun SpywareTab(vm: SpywareViewModel, onHide: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, backTo: String = SpywareWords.PROTECT) {
    KeepFromOtherApps()
    val pages by vm.pages.collectAsStateWithLifecycle()
    val page = pages.last()
    BackHandler(enabled = pages.size > 1) { vm.back() }

    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val say: (String) -> Unit = remember { { text -> scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } } }
    val saveRecord: ((ScanReport) -> Unit)? = vm.parts.record?.opener()

    // Keeps an open section or a choice on a page while a page above it is open, and forgets it once closed.
    val holder = rememberSaveableStateHolder()
    val shownBefore = remember { HashSet<String>() }
    LaunchedEffect(pages) {
        val now = pages.map { it.key }
        (shownBefore - now.toSet()).forEach { holder.removeState(it); shownBefore -= it }
        shownBefore += now
    }

    BoxWithConstraints(modifier) {
        val tight = maxWidth / LocalDensity.current.fontScale < 300.dp
        CompositionLocalProvider(LocalTight provides tight, LocalTimes provides rememberTimes(), LocalSay provides say) {
            Column {
                TitleBar(
                    SpywareWords.title(page), if (pages.size > 1) SpywareWords.title(pages[pages.lastIndex - 1]) else backTo,
                    onBack = { if (!vm.back()) onBack() }, onHide = onHide,
                )
                Box(Modifier.weight(1f)) { holder.SaveableStateProvider(page.key) { SpywarePageContent(vm, page, saveRecord) } }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun SpywarePageContent(vm: SpywareViewModel, page: SpywarePage, saveRecord: ((ScanReport) -> Unit)?) = when (page) {
    SpywarePage.Home -> HomePage(vm, saveRecord)
    SpywarePage.LookAt -> LookAtPage(vm)
    SpywarePage.AllApps -> AllAppsPage(vm)
    is SpywarePage.App -> AppPage(vm, page, saveRecord)
    SpywarePage.Running -> RunningPage(vm)
    SpywarePage.Trackers -> TrackersPage(vm)
    SpywarePage.Health -> HealthPage(vm)
    SpywarePage.Changes -> ChangesPage(vm)
    SpywarePage.Since -> SincePage(vm)
    SpywarePage.Deep -> DeepPage(vm)
    SpywarePage.Links -> LinksPage(vm)
    SpywarePage.Facts -> FactsPage(vm)
    SpywarePage.Safety -> SafetyPage(vm)
    SpywarePage.Gaps -> GapsPage(vm)
    SpywarePage.Paired -> PairedPage(vm)
    SpywarePage.Data -> DataPage(vm)
    SpywarePage.Diary -> DiaryPage(vm)
    SpywarePage.Noticed -> NoticedPage(vm)
    SpywarePage.Look -> LookPage(vm)
    SpywarePage.More -> MorePage(vm, saveRecord)
}

/** Back, title and Hide on every page. With a large font or a narrow phone the title gets its own line. */
@Composable
private fun TitleBar(title: String, backTo: String, onBack: () -> Unit, onHide: () -> Unit) {
    val tight = LocalTight.current
    Surface(color = ConsolePanel) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(if (tight) Modifier.weight(1f) else Modifier.widthIn(max = 160.dp)) {
                    TextButton(onClick = onBack, Modifier.heightIn(min = 48.dp)) {
                        Text("‹ $backTo", color = OkGreen, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!tight) Title(title, Modifier.weight(1f).padding(start = 4.dp))
                TextButton(onClick = onHide, Modifier.heightIn(min = 48.dp).semantics { contentDescription = SpywareWords.HIDE_FOR_READER }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Filled.VisibilityOff, contentDescription = null, Modifier.size(18.dp), tint = ConsoleText)
                        Text(SpywareWords.HIDE, color = ConsoleText, maxLines = 1)
                    }
                }
            }
            if (tight) Title(title, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
        }
    }
}

@Composable
private fun Title(text: String, modifier: Modifier) =
    Text(text, modifier.semantics { heading() }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = ConsoleText, maxLines = 2, overflow = TextOverflow.Ellipsis)

/**
 * For every page that shows what was found. While it is open: on Android 14+ only apps that declare themselves
 * accessibility tools can read it (a dishonest one can still claim to be), and Recents shows no picture of it.
 * Screenshots still work, because the person may need one as proof.
 */
@Composable
internal fun KeepFromOtherApps() {
    val view = LocalView.current
    val activity = LocalContext.current.activity()
    // Before Android 13 only the no-screenshots flag keeps a page out of Recents, so it is on just while the app is being
    // left. Discreet mode keeps the same flag on all the time: then it isn't ours to take off.
    val owner = LocalLifecycleOwner.current
    if (Build.VERSION.SDK_INT < 33) DisposableEffect(owner, activity) {
        val window = activity?.window
        var ours = false
        fun takeOff() { if (ours) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE); ours = false }
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) takeOff()
            if (event == Lifecycle.Event.ON_PAUSE && window != null && window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                ours = true
            }
        }
        owner.lifecycle.addObserver(watch)
        onDispose { owner.lifecycle.removeObserver(watch); takeOff() }
    }
    DisposableEffect(view, activity) {
        if (Build.VERSION.SDK_INT >= 34) view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        if (Build.VERSION.SDK_INT >= 33) activity?.setRecentsScreenshotEnabled(false)
        onDispose {
            if (Build.VERSION.SDK_INT >= 34) view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_AUTO)
            if (Build.VERSION.SDK_INT >= 33) activity?.setRecentsScreenshotEnabled(true)
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
