package com.rfwatch.app.ui.onboarding

import com.rfwatch.app.ui.onboarding.OnboardingPage.BACKGROUND_LOCATION
import com.rfwatch.app.ui.onboarding.OnboardingPage.DONE
import com.rfwatch.app.ui.onboarding.OnboardingPage.LIMITS
import com.rfwatch.app.ui.onboarding.OnboardingPage.NEARBY
import com.rfwatch.app.ui.onboarding.OnboardingPage.NOTIFICATIONS
import com.rfwatch.app.ui.onboarding.OnboardingPage.PHONE_STATE
import com.rfwatch.app.ui.onboarding.OnboardingPage.SAFETY
import com.rfwatch.app.ui.onboarding.OnboardingPage.STALKERWARE
import com.rfwatch.app.ui.onboarding.OnboardingPage.WELCOME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPlannerTest {

    private val none = emptySet<String>()

    /** Walks the flow from the start with fixed grants, as if every page were declined. */
    private fun walk(planner: OnboardingPlanner, granted: Set<String>): List<OnboardingPage> {
        val seen = mutableListOf(planner.first(granted))
        while (seen.last() != DONE) {
            seen += planner.next(seen.last(), granted)
            check(seen.size < 20) { "flow did not terminate" }
        }
        return seen
    }

    @Test fun freshInstallOnAndroid14_declineEverything_skipsBackgroundLocation() {
        val p = OnboardingPlanner(34)
        assertEquals(
            listOf(WELCOME, LIMITS, SAFETY, NEARBY, NOTIFICATIONS, PHONE_STATE, STALKERWARE, DONE),
            walk(p, none),
        )
    }

    @Test fun backgroundLocationOnlyAfterForegroundLocation() {
        val p = OnboardingPlanner(34)
        assertFalse(p.shouldShow(BACKGROUND_LOCATION, none))
        assertFalse(p.shouldShow(BACKGROUND_LOCATION, setOf(OnboardingPerms.BLUETOOTH_SCAN)))
        assertTrue(p.shouldShow(BACKGROUND_LOCATION, setOf(OnboardingPerms.FINE_LOCATION)))
        // Approximate-only is still foreground location.
        assertTrue(p.shouldShow(BACKGROUND_LOCATION, setOf(OnboardingPerms.COARSE_LOCATION)))
        assertFalse(p.shouldShow(BACKGROUND_LOCATION, setOf(OnboardingPerms.FINE_LOCATION, OnboardingPerms.BACKGROUND_LOCATION)))
    }

    @Test fun backgroundLocationComesAfterNearbyAndNotifications() {
        val p = OnboardingPlanner(34)
        val fg = setOf(OnboardingPerms.FINE_LOCATION, OnboardingPerms.COARSE_LOCATION)
        assertEquals(NOTIFICATIONS, p.next(NEARBY, fg))
        assertEquals(BACKGROUND_LOCATION, p.next(NOTIFICATIONS, fg))
        assertEquals(PHONE_STATE, p.next(BACKGROUND_LOCATION, fg))
    }

    @Test fun backgroundLocationNeverRequestedWithForegroundGroup() {
        for (sdk in 26..35) {
            assertFalse(OnboardingPerms.BACKGROUND_LOCATION in OnboardingPlanner(sdk).permissionsFor(NEARBY))
        }
    }

    @Test fun nearbyPermissionsPerSdk() {
        assertEquals(
            listOf(OnboardingPerms.FINE_LOCATION, OnboardingPerms.COARSE_LOCATION),
            OnboardingPlanner(30).permissionsFor(NEARBY),
        )
        assertEquals(
            listOf(
                OnboardingPerms.FINE_LOCATION, OnboardingPerms.COARSE_LOCATION,
                OnboardingPerms.BLUETOOTH_SCAN, OnboardingPerms.BLUETOOTH_CONNECT,
            ),
            OnboardingPlanner(31).permissionsFor(NEARBY),
        )
        assertTrue(OnboardingPerms.NEARBY_WIFI_DEVICES in OnboardingPlanner(33).permissionsFor(NEARBY))
        assertFalse(OnboardingPerms.NEARBY_WIFI_DEVICES in OnboardingPlanner(32).permissionsFor(NEARBY))
    }

    @Test fun notificationsPageOnlyOnAndroid13Plus() {
        assertFalse(OnboardingPlanner(32).isApplicable(NOTIFICATIONS))
        assertTrue(OnboardingPlanner(32).permissionsFor(NOTIFICATIONS).isEmpty())
        assertTrue(OnboardingPlanner(33).isApplicable(NOTIFICATIONS))
        assertEquals(listOf(OnboardingPerms.POST_NOTIFICATIONS), OnboardingPlanner(33).permissionsFor(NOTIFICATIONS))
    }

    @Test fun android8_noNotificationOrBackgroundPage_evenWithLocation() {
        val p = OnboardingPlanner(26)
        val fg = setOf(OnboardingPerms.FINE_LOCATION, OnboardingPerms.COARSE_LOCATION)
        assertEquals(listOf(WELCOME, LIMITS, SAFETY, PHONE_STATE, STALKERWARE, DONE), walk(p, fg))
        assertFalse(OnboardingPerms.BACKGROUND_LOCATION in p.allPermissions())
    }

    @Test fun android10_backgroundIsInAppDialog_android11UsesSettings() {
        assertTrue(OnboardingPlanner(29).isApplicable(BACKGROUND_LOCATION))
        assertFalse(OnboardingPlanner(29).backgroundLocationViaSettings())
        assertTrue(OnboardingPlanner(30).backgroundLocationViaSettings())
        assertTrue(OnboardingPlanner(34).backgroundLocationViaSettings())
    }

    @Test fun reopenWithEverythingGranted_showsOnlyInfoAndConsentPages() {
        val p = OnboardingPlanner(34)
        val all = p.allPermissions().toSet()
        assertEquals(listOf(WELCOME, LIMITS, SAFETY, STALKERWARE, DONE), walk(p, all))
    }

    @Test fun partialNearbyGrantStillShowsNearbyOnReopen() {
        val p = OnboardingPlanner(34)
        val partial = setOf(OnboardingPerms.COARSE_LOCATION, OnboardingPerms.BLUETOOTH_SCAN)
        assertTrue(p.shouldShow(NEARBY, partial))
        assertTrue(p.canMonitor(partial))
        assertFalse(p.isSatisfied(NEARBY, partial))
    }

    @Test fun canMonitorRequiresSomethingFromNearbyGroup() {
        val p = OnboardingPlanner(34)
        assertFalse(p.canMonitor(none))
        assertFalse(p.canMonitor(setOf(OnboardingPerms.READ_PHONE_STATE, OnboardingPerms.POST_NOTIFICATIONS)))
        assertTrue(p.canMonitor(setOf(OnboardingPerms.BLUETOOTH_SCAN)))
    }

    @Test fun doneIsTerminalAndPreviousWorks() {
        val p = OnboardingPlanner(34)
        assertEquals(DONE, p.next(DONE, none))
        assertNull(p.previous(WELCOME, none))
        assertEquals(SAFETY, p.previous(NEARBY, none))
        // Background page hidden without location: Back from PHONE_STATE lands on NOTIFICATIONS.
        assertEquals(NOTIFICATIONS, p.previous(PHONE_STATE, none))
    }

    @Test fun progressCountsVisiblePages() {
        val p = OnboardingPlanner(34)
        assertEquals(1 to 8, p.progress(WELCOME, none))
        assertEquals(8 to 8, p.progress(DONE, none))
        // A page that dropped out of the flow maps to its nearest position.
        val all = p.allPermissions().toSet()
        assertEquals(4 to 5, p.progress(NEARBY, all))
    }

    @Test fun stalkerwarePageAlwaysShownSoConsentCanBeRevoked() {
        for (sdk in listOf(26, 29, 30, 33, 34)) {
            val p = OnboardingPlanner(sdk)
            assertTrue(p.shouldShow(STALKERWARE, none))
            assertTrue(p.shouldShow(STALKERWARE, p.allPermissions().toSet()))
            assertTrue(p.permissionsFor(STALKERWARE).isEmpty())
        }
    }

    @Test fun undeclaredPermissionPagesAreSkipped() {
        val declared = setOf(
            OnboardingPerms.FINE_LOCATION, OnboardingPerms.COARSE_LOCATION,
            OnboardingPerms.BLUETOOTH_SCAN, OnboardingPerms.BLUETOOTH_CONNECT,
            OnboardingPerms.NEARBY_WIFI_DEVICES, OnboardingPerms.POST_NOTIFICATIONS,
        )
        val p = OnboardingPlanner(34, declared)
        val granted = setOf(OnboardingPerms.FINE_LOCATION, OnboardingPerms.COARSE_LOCATION)
        assertFalse(p.shouldShow(OnboardingPage.BACKGROUND_LOCATION, granted))
        assertFalse(p.shouldShow(OnboardingPage.PHONE_STATE, granted))
        assertFalse(OnboardingPage.BACKGROUND_LOCATION in p.visiblePages(granted))
        // Without manifest info the planner keeps its original behaviour.
        assertTrue(OnboardingPlanner(34).shouldShow(OnboardingPage.BACKGROUND_LOCATION, granted))
    }
}
