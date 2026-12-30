package com.rfwatch.app.ui.screens.spyware

import android.content.Intent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Draws every page with made-up data, at normal and largest text. For an emulator only, never a person's phone. It needs
 * SpywareSampleActivity in a debug manifest.
 */
@RunWith(AndroidJUnit4::class)
class SpywarePagesDeviceTest {
    @get:Rule val rule = createEmptyComposeRule()

    /** [has]: text that is on the page once it is drawn. */
    private fun shown(show: String, page: SpywarePage, font: Float, has: String = SpywareWords.title(page), check: () -> Unit) {
        val intent = Intent(InstrumentationRegistry.getInstrumentation().targetContext, SpywareSampleActivity::class.java)
            .putExtra("show", show).putExtra("page", if (page is SpywarePage.App) "app:${page.packageName}" else page.key).putExtra("font", font).putExtra("width", 360)
        ActivityScenario.launch<SpywareSampleActivity>(intent).use {
            rule.waitUntil(20_000) { rule.onAllNodesWithText(has).fetchSemanticsNodes().isNotEmpty() }
            // The title is there before the report is: a page that is still loading shows nothing worth checking.
            if (show in WITH_REPORT) rule.waitUntil(20_000) {
                listOf(SpywareWords.SCAN_FIRST, SpywareWords.CHECKING, SpywareWords.NOT_IN_SCAN).all { rule.onAllNodesWithText(it).fetchSemanticsNodes().isEmpty() }
            }
            check()
        }
    }
    private val WITH_REPORT = setOf("known", "look", "none", "partly")

    private fun scrollTo(text: String) = rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true))
    private val folds = SemanticsMatcher("a fold") { it.config.getOrNull(SemanticsProperties.StateDescription) in setOf(SpywareWords.OPEN_FOR_READER, SpywareWords.CLOSED_FOR_READER) }
    private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNull(key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>): T? = if (key in this) this[key] else null

    @Test fun everyPageDrawsInEveryStateAndTextSize() {
        for (show in listOf("known", "none", "partly")) for (font in listOf(1f, 2f)) for (page in samplePages) shown(show, page, font) {}
    }

    @Test fun theFirstPageKeepsItsOrder() {
        for (show in listOf("known", "look", "none", "partly")) for (font in listOf(1f, 2f)) shown(show, SpywarePage.Home, font, SpywareWords.SCAN_AGAIN) {
            HomePart.entries.forEach { scrollTo(SpywareWords.homePart(it)) }
        }
        for (show in listOf("first", "failed", "scanning")) for (font in listOf(1f, 2f)) shown(show, SpywarePage.Home, font, when (show) { "first" -> SpywareWords.SCAN; "failed" -> SpywareWords.TRY_AGAIN; else -> SpywareWords.STOP }) {}
    }

    @Test fun anAppsOwnPageWarnsBeforeItSaysHowToRemove() {
        for (font in listOf(1f, 2f)) for (name in listOf("com.example.helper", "com.example.remote")) shown("known", SpywarePage.App(name), font) { scrollTo("may notice") }
    }

    @Test fun whatCouldNotBeReadSaysSoFirst() {
        for (font in listOf(1f, 2f)) for (page in listOf(SpywarePage.Paired, SpywarePage.Diary, SpywarePage.Noticed)) shown("partly", page, font) {
            rule.waitUntil(20_000) { rule.onAllNodesWithText("Not checked", substring = true).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test fun theWarningsAreInViewWithoutOpeningAnything() {
        for (font in listOf(1f, 2f)) {
            shown("known", SpywarePage.Paired, font) { scrollTo(SpywareWords.PAIRED_CAREFUL) }
            shown("known", SpywarePage.Noticed, font) { scrollTo("may notice") }
            shown("known", SpywarePage.Health, font) { scrollTo("may notice") }
            shown("known", SpywarePage.Deep, font) { scrollTo(SpywareWords.USAGE_CAREFUL) }
            shown("known", SpywarePage.Look, font) { scrollTo(SpywareWords.LOOK_CAREFUL) }
        }
    }

    @Test fun aFoldIsAButtonAndAHeadingAndSaysWhetherItIsOpen() = shown("known", SpywarePage.Paired, 1f) {
        scrollTo(SpywareWords.HOW)
        fun fold() = rule.onAllNodes(folds).fetchSemanticsNodes().first { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == SpywareWords.HOW } }.config
        assertEquals(Role.Button, fold().getOrNull(SemanticsProperties.Role))
        assertTrue(SemanticsProperties.Heading in fold())
        assertEquals(SpywareWords.CLOSED_FOR_READER, fold().getOrNull(SemanticsProperties.StateDescription))
        assertNotNull(fold().getOrNull(SemanticsActions.OnClick)?.label)
        rule.onAllNodesWithText(SpywareWords.HOW).onFirst().performClick()
        rule.waitForIdle()
        assertEquals(SpywareWords.OPEN_FOR_READER, fold().getOrNull(SemanticsProperties.StateDescription))
        scrollTo(SpywareWords.PAIRED_HOW.last())
    }
}
