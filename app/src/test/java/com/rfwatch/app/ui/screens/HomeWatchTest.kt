package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.HomeSeen
import com.rfwatch.app.repo.HomeStatus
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

    @Test fun alertTextClaimsOnlyWhatIsKnown() {
        assertEquals("Heard on 1 of 9 earlier home visits.", homeHeardBefore(1, 9, true))
        assertTrue("change address" in homeHeardBefore(0, 3, true))
        assertFalse("change address" in homeHeardBefore(0, 3, false))
    }
}
