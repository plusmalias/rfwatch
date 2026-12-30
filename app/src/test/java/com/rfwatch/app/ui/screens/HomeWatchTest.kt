package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.HomeSeen
import com.rfwatch.app.repo.HomeStatus
import com.rfwatch.app.repo.homeAlertDetail
import com.rfwatch.app.repo.homeHeardBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeWatchTest {
    private val now = 1_700_000_000_000L
    private val watching = HomeStatus(isSet = true, visitsLearned = 3, inside = true, loaded = true, alertsFromMs = now - 1, lastFixMs = now - 1_000)

    @Test fun greenOnlyWhileItCanAlert() {
        assertEquals(VerdictTone.GOOD, homeHub(watching, true, now).tone)
        for (h in listOf(
            HomeStatus(), HomeStatus(loaded = true), watching.copy(visitsLearned = 2), watching.copy(alertsFromMs = now + 1), watching.copy(alertsFromMs = 0),
            watching.copy(lastFixMs = 0), watching.copy(lastFixMs = now - HOME_FIX_STALE_MS - 1), watching.copy(lastFixMs = now + 3_600_000),
        )) assertTrue("$h", homeHub(h, true, now).tone != VerdictTone.GOOD)
        assertEquals("scanning stopped", VerdictTone.WARN, homeHub(watching, false, now).tone)
    }

    @Test fun unreadHomeIsNotCalledUnset() {
        assertFalse("Not set" in homeHub(HomeStatus(), true, now).text)
        assertTrue("Not set" in homeHub(HomeStatus(loaded = true), true, now).text)
        assertTrue("Reading" in homeCardText(HomeStatus(), now))
    }

    @Test fun oldLocationDoesNotSayYoureHome() {
        assertTrue("home" in homeHub(watching, true, now).text)
        assertFalse("you're home ·" in homeHub(watching.copy(visitsLearned = 1, lastFixMs = 1), true, now).text)
        assertFalse(" · you're home" in homeHub(watching.copy(visitsLearned = 1, lastFixMs = 1), true, now).text)
    }

    private fun seen(id: String, type: String?, visits: Int, at: Long, kind: String = "CAMERA_IOT") =
        HomeSeen(DeviceEntity(id = id, band = "BLE", displayName = "Dev $id", lastMac = id, firstSeenMs = at - 5, lastSeenMs = at, lastRssi = -60, trackerType = type, kind = kind), visits, false)

    @Test fun addressesOfOneMakeAreOneLineAndComeFirst() {
        val groups = homeGroups(listOf(seen("c", null, 9, 900), seen("a", "TILE", 1, 100), seen("b", "TILE", 1, 200), seen("d", null, 1, 50)), 9)
        assertEquals(listOf("Tile", "Dev d", "Dev c"), groups.map { it.title })
        assertEquals(listOf("a", "b"), groups[0].ids)
        assertEquals(95L to 200L, groups[0].firstMs to groups[0].lastMs)
        assertFalse("one address says nothing about when the tag came", groups[0].maybeLater)
        assertEquals(listOf(true, false), groups.drop(1).map { it.maybeLater })
    }

    @Test fun whatThePersonSaidTheyDontKnowIsNotCalledNew() {
        fun detail(visitsHeard: Int?) = homeAlertDetail("Tile", 6, 10, -60, visitsHeard, 8, bluetooth = false)
        assertEquals("Tile — heard at home 6× over 10 min (-60 dBm). You said you don't know this device, so it isn't treated as normal.", detail(0))
        assertEquals("Tile — new at home, heard 6× over 10 min (-60 dBm). Not heard on 8 earlier home visits.", detail(null))
        assertEquals("Tile — new at home, heard 6× over 10 min (-60 dBm). Heard on 1 of 8 earlier home visits.", detail(1))
        // These titles stand above both kinds of line, in the log and in the report.
        for (title in listOf(alertTitle("NEW_AT_HOME"), eventTitle("NEW_AT_HOME"))) assertEquals("Unknown device at home", title)
    }

    @Test fun theListSaysWhatThePersonDoesntKnow() {
        val camera = homeGroups(listOf(seen("c", null, 0, 900).copy(notKnown = true, heardThisVisit = true)), 8).single()
        assertFalse(camera.maybeLater)
        assertEquals("You said you don't know this one, so it isn't treated as normal.", homeGroupText(camera, 8))
        assertEquals("Heard on this visit.", homeGroupText(homeGroups(listOf(seen("c", null, 0, 900)), 8).single(), 8))
        assertEquals("Heard on 8 of 8 home visits.", homeGroupText(homeGroups(listOf(seen("c", null, 8, 900)), 8).single(), 8))

        val a = seen("a", "TILE", 0, 100).copy(notKnown = true)
        assertTrue("You said you don't know this one" in homeGroupText(homeGroups(listOf(a), 8).single(), 8))
        val mixed = homeGroupText(homeGroups(listOf(a, seen("b", "TILE", 1, 200)), 8).single(), 8)
        assertTrue(mixed, "You said you don't know 1 of these addresses." in mixed)
    }

    @Test fun alertTextClaimsOnlyWhatIsKnown() {
        assertEquals("Heard on 1 of 9 earlier home visits.", homeHeardBefore(1, 9, true))
        assertTrue("change address" in homeHeardBefore(0, 3, true))
        assertFalse("change address" in homeHeardBefore(0, 3, false))
    }
}
