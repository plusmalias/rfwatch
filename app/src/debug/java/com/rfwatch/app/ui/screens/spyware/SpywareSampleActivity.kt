package com.rfwatch.app.ui.screens.spyware

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.rfwatch.app.ui.theme.ConsoleBackground
import com.rfwatch.app.ui.theme.RfWatchTheme
import kotlinx.coroutines.Dispatchers

/**
 * The spyware tab with made-up data, for screenshots. Debug builds only, and only once a debug manifest lists it:
 * `<activity android:name="com.rfwatch.app.ui.screens.spyware.SpywareSampleActivity" android:exported="true" />`
 *
 * adb shell am start -S -n com.rfwatch.app/.ui.screens.spyware.SpywareSampleActivity --es show known --es page running --ef font 2.0 --ei width 320
 * - show: known, look, none, partly, failed, scanning, first
 * - page: look, all, running, trackers, health, changes, since, deep, links, facts, safety, gaps, more, paired, data, diary, noticed, yourself, app:com.example.helper, app:com.example.remote
 */
class SpywareSampleActivity : ComponentActivity() {
    private val vm: SpywareViewModel by viewModels {
        viewModelFactory { initializer { sampleViewModel(intent.getStringExtra("show") ?: "known", intent.getStringExtra("page")) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val font = intent.getFloatExtra("font", 1f)
        val width = intent.getIntExtra("width", 0)
        setContent { Sample(vm, font, if (width > 0) width.dp else Dp.Unspecified) { finish() } }
    }
}

@Composable
private fun Sample(vm: SpywareViewModel, font: Float = 1f, width: Dp = Dp.Unspecified, onLeave: () -> Unit = {}) = RfWatchTheme {
    Surface(Modifier.fillMaxSize(), color = ConsoleBackground) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * font)) {
            SpywareTab(vm, onHide = onLeave, onBack = onLeave, Modifier.safeDrawingPadding().widthIn(max = width).fillMaxHeight())
        }
    }
}

@Composable
private fun Shown(show: String, page: String? = null) = Sample(remember { sampleViewModel(show, page, Dispatchers.Unconfined) })

@Preview(name = "Known spyware", widthDp = 390, heightDp = 1100) @Composable private fun KnownPreview() = Shown("known")
@Preview(name = "To look at", widthDp = 390, heightDp = 900) @Composable private fun LookPreview() = Shown("look")
@Preview(name = "Nothing known", widthDp = 390, heightDp = 900) @Composable private fun NonePreview() = Shown("none")
@Preview(name = "Partly checked", widthDp = 390, heightDp = 900) @Composable private fun PartlyPreview() = Shown("partly")
@Preview(name = "No result", widthDp = 390, heightDp = 500) @Composable private fun FailedPreview() = Shown("failed")
@Preview(name = "Scanning", widthDp = 390, heightDp = 640) @Composable private fun ScanningPreview() = Shown("scanning")
@Preview(name = "First time", widthDp = 390, heightDp = 640) @Composable private fun FirstPreview() = Shown("first")
@Preview(name = "Narrow, largest font", widthDp = 320, heightDp = 1400, fontScale = 2f) @Composable private fun LargePreview() = Shown("known")
@Preview(name = "App: known", widthDp = 390, heightDp = 1300) @Composable private fun AppPreview() = Shown("known", "app:com.example.helper")
@Preview(name = "App: question, largest font", widthDp = 320, heightDp = 1600, fontScale = 2f) @Composable private fun QuestionPreview() = Shown("look", "app:com.example.remote")
@Preview(name = "All apps", widthDp = 390, heightDp = 900) @Composable private fun AllPreview() = Shown("known", "all")
@Preview(name = "What's running", widthDp = 390, heightDp = 1100) @Composable private fun RunningPreview() = Shown("known", "running")
@Preview(name = "What's running, no access", widthDp = 390, heightDp = 900) @Composable private fun NoAccessPreview() = Shown("look", "running")
@Preview(name = "Phone health", widthDp = 390, heightDp = 900) @Composable private fun HealthPreview() = Shown("known", "health")
@Preview(name = "What changed", widthDp = 390, heightDp = 1000) @Composable private fun ChangesPreview() = Shown("known", "changes")
@Preview(name = "Paired devices", widthDp = 390, heightDp = 900) @Composable private fun PairedPreview() = Shown("known", "paired")
@Preview(name = "Paired devices, not read, largest font", widthDp = 320, heightDp = 900, fontScale = 2f) @Composable private fun PairedNotReadPreview() = Shown("partly", "paired")
@Preview(name = "Data", widthDp = 390, heightDp = 1000) @Composable private fun DataPreview() = Shown("known", "data")
@Preview(name = "Diary, largest font", widthDp = 320, heightDp = 1600, fontScale = 2f) @Composable private fun DiaryPreview() = Shown("known", "diary")
@Preview(name = "Noticed", widthDp = 390, heightDp = 1000) @Composable private fun NoticedPreview() = Shown("known", "noticed")
@Preview(name = "Look for yourself, largest font", widthDp = 320, heightDp = 1600, fontScale = 2f) @Composable private fun YourselfPreview() = Shown("known", "yourself")
@Preview(name = "Couldn't check", widthDp = 390, heightDp = 1300) @Composable private fun GapsPreview() = Shown("look", "gaps")
