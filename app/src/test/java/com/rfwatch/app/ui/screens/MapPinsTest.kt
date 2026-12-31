package com.rfwatch.app.ui.screens

import com.rfwatch.core.detect.Category
import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.MapItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapPinsTest {
    private fun ble(id: String, label: String, group: String, lastT: Double = 1000.0) = MapItem(
        layer = Layer.BLE, id = id, label = label, kind = "", vendor = null, detail = "", bestRssi = -60,
        lat = 1.0, lon = 1.0, firstT = lastT - 10, lastT = lastT, n = 1, group = group,
    )

    private val tracker = ble("aa", "Tile tracker", Category.TRACKERS.title)
    private val other = ble("bb", "AirTag", Category.TRACKERS.title, lastT = 100.0)

    @Test fun flaggedFollowsTheSearch() {
        val pins = mapPins(listOf(tracker, other), "tile", emptySet(), groupRotating = false, liveCutoffS = 0.0)
        assertEquals(listOf("aa"), pins.flagged.map { it.id })
        assertEquals(listOf("aa"), pins.all.map { it.id })
    }

    @Test fun flaggedStaysVisibleWhenItsCategoryIsHiddenAndLiveUsesTheCutoff() {
        val pins = mapPins(listOf(tracker, other), "", setOf(Category.TRACKERS), groupRotating = false, liveCutoffS = 500.0)
        assertEquals(2, pins.flagged.size)
        assertEquals(2, pins.all.size)
        assertEquals(listOf("aa"), pins.live.map { it.id })
    }

    @Test fun aClusterHasTheSameHeadingsAsRadarStrongestFirst() {
        val phone = ble("cc", "Pixel", Category.PHONES.title)
        val weak = ble("dd", "Galaxy", Category.PHONES.title).copy(bestRssi = -90)
        val police = ble("ee", "Body camera", Category.POLICE.title)
        val groups = mapGroups(listOf(weak, phone, police, tracker))
        assertEquals(listOf(Category.TRACKERS, Category.POLICE, Category.PHONES), groups.map { it.first })
        assertEquals(listOf("cc", "dd"), groups.last().second.map { it.id })
        assertTrue(mapGroups(emptyList()).isEmpty())
    }

    @Test fun groupsStartLikeOnDevicesAndThenStayAsChosen() {
        assertTrue(mapGroupOpen(Category.PHONES, only = false, emptyMap()))
        for (c in ClosedByDefault) assertFalse(mapGroupOpen(c, only = false, emptyMap()))
        assertFalse(mapGroupOpen(Category.PHONES, only = false, mapOf("PHONES" to false)))
        assertTrue(mapGroupOpen(Category.UNNAMED, only = false, mapOf("UNNAMED" to true)))
    }

    @Test fun theOnlyGroupStartsOpenButCanBeClosed() {
        assertTrue(mapGroupOpen(Category.UNNAMED, only = true, emptyMap()))
        assertFalse(mapGroupOpen(Category.UNNAMED, only = true, mapOf("UNNAMED" to false)))
    }
}
