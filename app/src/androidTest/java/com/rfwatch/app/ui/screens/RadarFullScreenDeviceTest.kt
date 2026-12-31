package com.rfwatch.app.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rfwatch.app.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The real Radar tab. For an emulator only, never a person's phone. */
@RunWith(AndroidJUnit4::class)
class RadarFullScreenDeviceTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun waitFor(description: String) =
        rule.waitUntil(30_000) { rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
    private fun tabs() = rule.onAllNodesWithText("Devices").fetchSemanticsNodes().size
    private fun list() = rule.onAllNodesWithText("Named").fetchSemanticsNodes().size

    @Test fun oneTapFillsTheScreenAndAnotherBringsTheListBack() {
        ActivityScenario.launch(MainActivity::class.java).use { app ->
            waitFor(RADAR_FULL)
            assertTrue(tabs() > 0 && list() > 0)
            val before = rule.onNodeWithText("Auto", substring = true).getUnclippedBoundsInRoot().top

            rule.onNodeWithContentDescription(RADAR_FULL).performClick()
            waitFor(RADAR_NORMAL)
            assertTrue("the list and the tabs are gone", tabs() == 0 && list() == 0)
            assertTrue("the radar grew", rule.onNodeWithText("Auto", substring = true).getUnclippedBoundsInRoot().top > before + 100.dp)
            rule.onNodeWithText("RNG", substring = true).assertIsDisplayed()

            app.recreate() // as when the phone is turned
            waitFor(RADAR_NORMAL)

            rule.onNodeWithContentDescription(RADAR_NORMAL).performClick()
            waitFor(RADAR_FULL)
            assertTrue(tabs() > 0 && list() > 0)
        }
    }

    @Test fun backLeavesFullScreenNotTheApp() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor(RADAR_FULL)
            rule.onNodeWithContentDescription(RADAR_FULL).performClick()
            waitFor(RADAR_NORMAL)
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }
            waitFor(RADAR_FULL)
        }
    }
}
