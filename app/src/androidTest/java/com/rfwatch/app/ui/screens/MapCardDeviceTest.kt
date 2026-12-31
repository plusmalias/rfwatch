package com.rfwatch.app.ui.screens

import android.graphics.Point
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.app.MainActivity
import com.rfwatch.app.RfWatchApp
import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.core.detect.Category
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    @Before fun saveCaptures() {
        assumeTrue("Skipped: this is not an emulator", Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val now = System.currentTimeMillis()
        fun heard(n: Int, name: String?, at: GeoPoint, classification: String = "UNKNOWN") = DeviceEntity(
            id = "map-card-test-$n", band = "BLE", displayName = name, lastMac = null, firstSeenMs = now - 60_000, lastSeenMs = now,
            lastRssi = -50 - n, observedLat = at.latitude, observedLon = at.longitude, observedAccuracyM = 8.0, observedAtMs = now, classification = classification,
        )
        val app = instrumentation.targetContext.applicationContext as RfWatchApp
        runBlocking {
            app.container.database.deviceDao().upsertAll(
                listOf(heard(1, "Kitchen speaker", group), heard(2, "Hall lamp", group), heard(3, "Desk fan", group), heard(4, "Garden light", alone),
                    heard(5, "Blue tag", mixed, "TRACKER"), heard(6, "Travel headphones", mixed), heard(7, "Porch lamp", mixed), heard(8, null, mixed),
                    heard(9, "Red box", oneKind), heard(10, "Green box", oneKind)),
            )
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
        rule.onNodeWithText("Map").performClick()
        rule.waitUntil(30_000) { count("mapped captures", part = true) > 0 && count("0 mapped captures · 0 categories") == 0 }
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
        SystemClock.sleep(8_000)
        assertEquals("list of 3", card())
        rule.onNodeWithText("Hall lamp").performClick()
        SystemClock.sleep(8_000)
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

    /** One heading; the list is scrolled to it first. */
    private fun heading(category: Category) = category.title.uppercase().let { title ->
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
        rule.onNodeWithText(title)
    }
    private fun assertGroup(category: Category, open: Boolean) {
        heading(category).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, if (open) "Open" else "Closed"))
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
        SystemClock.sleep(8_000)
        assertGroup(Category.TRACKERS, open = false)
        assertGroup(Category.UNNAMED, open = true)
        heading(Category.NAMED)
        rule.onNodeWithText("Porch lamp").performClick()
        SystemClock.sleep(8_000)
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
