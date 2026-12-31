package com.rfwatch.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Point
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.app.MainActivity
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.model.Band
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView

/** The real Map tab with real taps. It saves made-up devices, so it only runs on an emulator, never on a person's phone. */
@RunWith(AndroidJUnit4::class)
class MapCardDeviceTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // Out at sea, away from anything the emulator hears. One degree of longitude is about 99 km here.
    private val group = GeoPoint(-27.0, 157.0)
    private val alone = GeoPoint(-27.0, 157.0006)
    private val empty = GeoPoint(-27.0, 156.9994)
    private val mixed = GeoPoint(-26.9991, 157.0)
    private val oneKind = GeoPoint(-26.9991, 157.0006)
    private val nearby = GeoPoint(-27.0009, 157.0)
    private val untyped = GeoPoint(-27.0009, 157.0006)

    private class Near(val n: Int, val name: String, val kind: DeviceKind, val category: Category, val classification: String = "UNKNOWN")
    private val near = listOf(
        Near(11, "Pocket phone", DeviceKind.PHONE, Category.PHONES),
        Near(12, "Odd phone", DeviceKind.PHONE, Category.PHONES, "NOTABLE"),
        Near(13, "Body camera", DeviceKind.LAW_ENFORCEMENT, Category.POLICE),
        Near(14, "Porch switch", DeviceKind.SMART_HOME, Category.SMART_HOME),
    )

    @Before fun saveCaptures() {
        assumeTrue("Skipped: this is not an emulator", Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val now = System.currentTimeMillis()
        fun heard(n: Int, name: String?, at: GeoPoint, classification: String = "UNKNOWN", kind: DeviceKind? = null, band: String = "BLE") = DeviceEntity(
            id = "map-card-test-$n", band = band, displayName = name, lastMac = null, firstSeenMs = now - 60_000, lastSeenMs = now,
            lastRssi = -50 - n, observedLat = at.latitude, observedLon = at.longitude, observedAccuracyM = 8.0, observedAtMs = now, classification = classification,
            kind = kind?.name,
        )
        val app = instrumentation.targetContext.applicationContext as RfWatchApp
        runBlocking {
            app.container.database.deviceDao().upsertAll(
                listOf(heard(1, "Kitchen speaker", group), heard(2, "Hall lamp", group), heard(3, "Desk fan", group), heard(4, "Garden light", alone),
                    heard(5, "Blue tag", mixed, "TRACKER", DeviceKind.TRACKER), heard(6, "Travel headphones", mixed, kind = DeviceKind.AUDIO), heard(7, "Porch lamp", mixed), heard(8, null, mixed),
                    heard(9, "Red box", oneKind), heard(10, "Green box", oneKind),
                    heard(15, "Lost tag", untyped, "TRACKER", DeviceKind.TRACKER), heard(16, "Den speaker", untyped), heard(17, "Living room TV", untyped, band = "WIFI")) +
                    near.map { heard(it.n, it.name, nearby, it.classification, it.kind) },
            )
            // A run before this one may have left them marked, and the app may have read that already.
            for (n in listOf(5, 15)) app.container.repository.setDeviceFlags("map-card-test-$n", own = false)
        }
    }

    private fun mapIn(v: View): MapView? = v as? MapView
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { mapIn(g.getChildAt(it)) } }

    private fun ActivityScenario<MainActivity>.map(block: (MapView) -> Unit) = onActivity { block(mapIn(it.window.decorView)!!) }

    private fun touch(action: Int, down: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        instrumentation.sendPointerSync(e)
        e.recycle()
    }

    /** A finger on the glass, so the map gets the tap twice as on a phone: when it lifts, and again once it can't be a double tap. */
    private fun ActivityScenario<MainActivity>.tap(at: GeoPoint) {
        // Pins that were just replaced don't answer until they are drawn, which takes a slow emulator longer than one frame.
        rule.waitForIdle()
        SystemClock.sleep(500)
        val p = Point()
        map { mv ->
            mv.projection.toPixels(at, p)
            val corner = IntArray(2).also(mv::getLocationOnScreen)
            p.offset(corner[0], corner[1])
        }
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, p.x.toFloat(), p.y.toFloat())
        SystemClock.sleep(60)
        touch(MotionEvent.ACTION_UP, down, p.x.toFloat(), p.y.toFloat())
        SystemClock.sleep(1_200)
        rule.waitForIdle()
    }

    private fun onMap(block: ActivityScenario<MainActivity>.() -> Unit) = ActivityScenario.launch(MainActivity::class.java).use { app ->
        rule.waitUntil(30_000) { count("Map") > 0 }
        // A tap before the app's window is on screen is lost, so it is made sure that the Map opened.
        var tries = 0
        do {
            rule.onNodeWithText("Map").performClick()
            val opened = runCatching { rule.waitUntil(10_000) { count("mapped captures", part = true) > 0 } }.isSuccess
        } while (!opened && ++tries < 3)
        rule.waitUntil(60_000) {
            letPass(500) // or a second load, if the first came too early, would never be due
            count("mapped captures", part = true) > 0 && count("0 mapped captures · 0 categories") == 0
        }
        // A small drag, so that the map stops following the phone's own place.
        var x = 0f; var y = 0f
        app.map { mv -> val c = IntArray(2).also(mv::getLocationOnScreen); x = c[0] + mv.width / 2f; y = c[1] + mv.height / 2f }
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, x, y)
        for (i in 1..6) { SystemClock.sleep(30); touch(MotionEvent.ACTION_MOVE, down, x + i * 15, y) }
        SystemClock.sleep(200)
        touch(MotionEvent.ACTION_UP, down, x + 90, y)
        SystemClock.sleep(800)
        app.map { mv -> mv.controller.stopAnimation(false); mv.controller.setZoom(18.0); mv.controller.setCenter(GeoPoint(-27.0002, 157.0)) }
        SystemClock.sleep(1_200)
        app.block()
    }

    private fun count(text: String, part: Boolean = false) = rule.onAllNodesWithText(text, substring = part).fetchSemanticsNodes().size
    /** Which card is up: the list, one capture by name, or neither. */
    private fun card(): String = when {
        count("captures here", part = true) > 0 -> "list of ${(1..99).first { count("$it captures here") > 0 }}"
        count("Copy") > 0 -> listOf("Kitchen speaker", "Hall lamp", "Desk fan", "Garden light").firstOrNull { count(it) > 0 } ?: "another capture"
        else -> "none"
    }
    private fun pressClose() { rule.onNodeWithContentDescription("Close").performClick(); rule.waitForIdle() }

    /** Moves the test's clock, which the screen's timers go by and which stands still while a test sleeps. On the main thread, or it may meet Android drawing. */
    private fun letPass(ms: Long) = instrumentation.runOnMainSync { rule.mainClock.advanceTimeBy(ms) }

    /** The Map loads its captures anew every 6 s. */
    private fun reload() = repeat(2) {
        letPass(6_500)
        SystemClock.sleep(2_000)
        rule.waitForIdle()
    }

    @Test fun oneCaptureStaysOpenUntilItIsClosed() = onMap {
        tap(alone)
        assertEquals("Garden light", card())
        pressClose()
        assertEquals("none", card())
        tap(alone)
        assertEquals("Garden light", card())
        tap(empty)
        assertEquals("none", card())
    }

    @Test fun aClusterStaysOpenUntilItIsClosed() = onMap {
        tap(group)
        assertEquals("list of 3", card())
        pressClose()
        assertEquals("none", card())
        tap(group)
        assertEquals("list of 3", card())
        tap(empty)
        assertEquals("none", card())
    }

    /** Closing the capture draws the map anew between the two halves of the tap. It is opened from the drawer, so no tap on the map comes before. */
    @Test fun aClusterTappedWhileACaptureIsOpenStaysOpen() = onMap {
        rule.onNodeWithText("mapped captures", substring = true).performClick()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Garden light"))
        rule.onNodeWithText("Garden light").performClick()
        SystemClock.sleep(1_000)
        assertEquals("Garden light", card())
        tap(group)
        assertEquals("list of 3", card())
        SystemClock.sleep(1_000)
        assertEquals("list of 3", card())
    }

    @Test fun closingACaptureFromTheListGoesBackToTheList() = onMap {
        tap(group)
        rule.onNodeWithText("Hall lamp").performClick()
        SystemClock.sleep(1_000)
        assertEquals("Hall lamp", card())
        rule.onNodeWithText("Centre").performClick()
        SystemClock.sleep(1_000)
        assertEquals("Hall lamp", card())
        pressClose()
        assertEquals("list of 3", card())
        rule.onNodeWithText("Desk fan").performClick()
        assertEquals("Desk fan", card())
        tap(empty)
        assertEquals("list of 3", card())
        tap(empty)
        assertEquals("none", card())
    }

    @Test fun anotherPinReplacesTheListForGood() = onMap {
        tap(group)
        rule.onNodeWithText("Hall lamp").performClick()
        tap(alone)
        assertEquals("Garden light", card())
        pressClose()
        assertEquals("none", card())
    }

    @Test fun theReloadEverySixSecondsLeavesTheCardOpen() = onMap {
        tap(group)
        reload()
        assertEquals("list of 3", card())
        rule.onNodeWithText("Hall lamp").performClick()
        reload()
        assertEquals("Hall lamp", card())
        pressClose()
        assertEquals("list of 3", card())
    }

    /** The Map leaves nameless devices out until they are switched on in Layers. */
    private fun showUnnamed() {
        val before = (0..999).first { count("All ($it)") > 0 }
        rule.onNodeWithContentDescription("Layers").performClick()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(Category.UNNAMED.title))
        rule.onNodeWithText(Category.UNNAMED.title).performClick()
        rule.onNodeWithContentDescription("Layers").performClick()
        rule.waitUntil(10_000) { count("All ($before)") == 0 }
        SystemClock.sleep(1_000)
    }

    /** Compose reads the screen from the test's thread, which can meet Android drawing it on the main one. Only that is tried again. */
    private fun scrollTo(text: String) {
        fun go() = rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true, ignoreCase = true))
        try { go() } catch (e: IllegalArgumentException) {
            if ("multithreaded access" !in e.message.orEmpty()) throw e
            SystemClock.sleep(1_000)
            go()
        }
    }

    /** One heading; the list is scrolled to it first. */
    private fun heading(category: Category) = category.title.uppercase().let { title ->
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
        rule.onNodeWithText(title)
    }
    private fun assertGroup(category: Category, open: Boolean) {
        heading(category).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, if (open) "Open" else "Closed"))
    }

    /** The colour a text is really drawn in. */
    private fun colorOf(text: String) = colorOf(hasText(text, substring = true))
    private fun colorOf(text: SemanticsMatcher) = mutableListOf<TextLayoutResult>().also {
        rule.onNode(text, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it)
    }.single().layoutInput.style.color.copy(alpha = 1f)

    @Test fun textHasItsCategorysColour() = onMap {
        tap(mixed)
        for ((row, category) in listOf("-55 dBm" to Category.TRACKERS, "-56 dBm" to Category.AUDIO, "-57 dBm" to Category.NAMED)) {
            heading(category)
            assertEquals(categoryColor(category).toArgb(), colorOf("$row · NEAR").toArgb())
        }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Travel headphones"))
        rule.onNodeWithText("Travel headphones").performClick()
        assertEquals(categoryColor(Category.AUDIO).toArgb(), colorOf("NEAR ±").toArgb())
    }

    /** Radar and Find only list what is in range, and an emulator hears nothing, so these are put in by hand. Only while the Map is up, which doesn't list them. They stay for a minute. */
    private fun hearNearby() {
        val repo = (instrumentation.targetContext.applicationContext as RfWatchApp).container.repository
        fun part(name: String) = repo.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(repo)
        @Suppress("UNCHECKED_CAST") val contacts = part("_contacts") as MutableStateFlow<Map<String, LiveContact>>
        // The list the scanner publishes from; without this, the next Wi-Fi scan would drop them again.
        @Suppress("UNCHECKED_CAST") val scanned = part("liveContacts") as MutableMap<String, LiveContact>
        val now = System.currentTimeMillis()
        val heard = near.associate {
            "map-card-test-${it.n}" to LiveContact(
                id = "map-card-test-${it.n}", band = Band.BLE, label = it.name, classification = it.classification,
                lastRssi = -50 - it.n, lastSeenMs = now, kind = it.kind,
            )
        }
        scanned.putAll(heard)
        instrumentation.runOnMainSync { contacts.value = heard }
        SystemClock.sleep(1_000)
    }

    /** Looks for the exact colour in the row as drawn, which its solid dot or bar must have. */
    private fun assertDrawnIn(row: String, category: Category, tab: String) {
        rule.waitForIdle()
        SystemClock.sleep(500)
        val screen = keepPicture(tab).copy(Bitmap.Config.ARGB_8888, false)
        val at = rule.onAllNodesWithText(row, substring = true).onFirst().fetchSemanticsNode().let { it.boundsInWindow }
        val ys = (at.top.toInt() - 10).coerceAtLeast(0)..(at.bottom.toInt() + 10).coerceAtMost(screen.height - 1)
        val same = ys.sumOf { y -> (0 until screen.width / 4).count { x -> screen.getPixel(x, y) == categoryColor(category).toArgb() } }
        assertTrue("$tab: $row at $at is not in the colour of $category ($same)", same > 50)
    }

    private fun keepPicture(tab: String): Bitmap = instrumentation.uiAutomation.takeScreenshot().also { picture ->
        File(instrumentation.targetContext.getExternalFilesDir(null), "tab-$tab.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun everyTabShowsADeviceInTheSameColour() = onMap {
        tap(nearby)
        assertEquals("list of 4", card())
        for (d in near) { heading(d.category); rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(d.name)); assertDrawnIn(d.name, d.category, "Map") }
        pressClose()
        for (tab in listOf("Find", "Devices", "Radar")) for (two in near.chunked(2)) {
            rule.onAllNodesWithText("Map").onLast().performClick()
            hearNearby()
            rule.onAllNodesWithText(tab).onLast().performClick()
            SystemClock.sleep(1_500)
            for (d in two) {
                rule.waitUntil(10_000) { rule.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
                // Radar takes a few seconds to draw and list everything on an emulator.
                runCatching {
                    rule.waitUntil(20_000) {
                        runCatching { rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(d.name, substring = true)) }.isSuccess
                    }
                }.onFailure { keepPicture(tab); throw AssertionError("$tab doesn't list ${d.name}", it) }
                assertDrawnIn(d.name, d.category, tab)
            }
        }
    }

    /** Their names say speaker and TV, but nothing else does, and marking a tracker as yours calms it down. Devices decides all three. */
    @Test fun untypedDevicesAndYourOwnTrackerAreSortedAsOnDevices() = onMap {
        val untypedOnes = listOf("Den speaker" to Category.NAMED, "Living room TV" to Category.ROUTERS)
        tap(untyped)
        assertEquals("list of 3", card())
        for ((name, category) in listOf("Lost tag" to Category.TRACKERS) + untypedOnes) {
            heading(category)
            scrollTo(name)
            assertDrawnIn(name, category, "Map-untyped")
        }
        for (wrong in listOf(Category.AUDIO, Category.TV)) assertEquals(0, count(wrong.title.uppercase()))
        rule.onNode(hasScrollToNodeAction()).performScrollToIndex(0) // to a row, it would stop with the row still under the heading
        rule.onNodeWithText("Lost tag").performClick()
        assertEquals(categoryColor(Category.TRACKERS).toArgb(), colorOf("NEAR ±").toArgb())
        rule.onNodeWithText("Mark mine").performClick()
        reload() // the open card and the list behind it follow
        assertEquals(categoryColor(Category.BEACONS).toArgb(), colorOf("NEAR ±").toArgb())
        pressClose()
        assertEquals("list of 3", card())
        heading(Category.BEACONS)
        assertEquals(0, count(Category.TRACKERS.title.uppercase()))
        pressClose()
        // The bottom list agrees, and your own devices aren't on the Map.
        rule.onNodeWithText("mapped captures", substring = true).performClick()
        SystemClock.sleep(1_000)
        for ((name, category) in untypedOnes) {
            scrollTo(name)
            assertEquals(name, categoryColor(category).toArgb(), colorOf(hasText("NEAR ±", substring = true) and hasAnySibling(hasText(name))).toArgb())
        }
        assertTrue(runCatching { scrollTo("Lost tag") }.isFailure)
        rule.onAllNodesWithText("Devices").onLast().performClick()
        SystemClock.sleep(1_500)
        for ((name, category) in untypedOnes) { scrollTo(name); assertDrawnIn(name, category, "Devices-untyped") }
        scrollTo("Yours")
        rule.onAllNodesWithText("Yours", substring = true, ignoreCase = true).onFirst().performClick()
        scrollTo("Lost tag")
        assertDrawnIn("Lost tag", Category.BEACONS, "Devices-mine")
    }

    @Test fun aMixedClusterIsDividedIntoCategories() = onMap {
        showUnnamed()
        tap(mixed)
        assertEquals("list of 4", card())
        assertGroup(Category.TRACKERS, open = true)
        assertEquals(1, count("Blue tag"))
        assertGroup(Category.AUDIO, open = true)
        assertGroup(Category.NAMED, open = true)
        assertGroup(Category.UNNAMED, open = false)
        heading(Category.AUDIO).performClick()
        assertGroup(Category.AUDIO, open = false)
        assertEquals(0, count("Travel headphones"))
        heading(Category.AUDIO).performClick()
        assertGroup(Category.AUDIO, open = true)
        assertEquals(1, count("Travel headphones"))
        pressClose()
        assertEquals("none", card())
    }

    @Test fun groupsStayAsTheyWereAfterACaptureAndAReload() = onMap {
        showUnnamed()
        tap(mixed)
        assertEquals("list of 4", card())
        heading(Category.TRACKERS).performClick()
        heading(Category.UNNAMED).performClick()
        reload()
        assertGroup(Category.TRACKERS, open = false)
        assertGroup(Category.UNNAMED, open = true)
        heading(Category.NAMED)
        rule.onNodeWithText("Porch lamp").performClick()
        reload()
        assertEquals(1, count("Copy"))
        pressClose()
        assertEquals("list of 4", card())
        assertGroup(Category.TRACKERS, open = false)
        assertGroup(Category.AUDIO, open = true)
        assertGroup(Category.UNNAMED, open = true)
    }

    @Test fun aClusterOfOneCategoryStartsOpen() = onMap {
        tap(oneKind)
        assertEquals("list of 2", card())
        assertGroup(Category.NAMED, open = true)
        assertEquals(1, count("Green box"))
        heading(Category.NAMED).performClick()
        assertEquals(0, count("Green box"))
        // Another cluster starts afresh.
        tap(group)
        assertEquals("list of 3", card())
        assertGroup(Category.NAMED, open = true)
    }
}
