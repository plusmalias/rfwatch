package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.ui.DeviceFilter
import com.rfwatch.app.ui.applyDeviceFilter
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.model.Band
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FindGroupsTest {

    private val now = 1_800_000_000_000L

    private class Made(val live: LiveContact, val saved: DeviceEntity)

    private fun made(id: String, kind: DeviceKind, rssi: Int, classification: String = "UNKNOWN", mine: Boolean = false, name: String? = "Thing $id") = Made(
        LiveContact(id = id, band = Band.BLE, label = name ?: id, classification = classification, lastRssi = rssi, lastSeenMs = now, kind = kind),
        DeviceEntity(
            id = id, band = "BLE", displayName = name, lastMac = null, firstSeenMs = now, lastSeenMs = now, lastRssi = rssi,
            classification = classification, isOwnDevice = mine, kind = kind.name,
        ),
    )

    private val ordinary = listOf(
        made("a", DeviceKind.UNKNOWN, -40, name = null),
        made("b", DeviceKind.PHONE, -80),
        made("c", DeviceKind.AUDIO, -50),
        made("d", DeviceKind.PHONE, -60),
        made("e", DeviceKind.AUDIO, -55, mine = true),
    )
    private val flagged = made("z", DeviceKind.ATTACK_TOOL, -90)

    private fun find(devices: List<Made>) = findGroups(devices.map { it.live }, devices.associate { it.saved.id to it.saved })
    private fun onDevices(devices: List<Made>) = applyDeviceFilter(devices.map { it.saved }, DeviceFilter(), now).groups
    private fun rows(groups: List<FindGroup>) = groups.map { g -> g.key to g.devices.map { it.id } }

    @Test fun sameHeadingsInTheSameOrderAsDevices() {
        assertEquals(onDevices(ordinary).map { it.category }, find(ordinary).map { it.category })
        assertTrue(find(ordinary).none { it.flagged })
    }

    @Test fun flaggedIsOnTopAndTheRestKeepDevicesOrder() {
        val groups = find(ordinary + flagged)
        assertEquals(FLAGGED_GROUP, groups.first().key)
        assertEquals(listOf("z"), groups.first().devices.map { it.id })
        // Its own category had nothing else in it, so that heading is gone here.
        val expected = onDevices(ordinary + flagged).filter { g -> g.devices.any { it.id != "z" } }.map { it.category }
        assertEquals(expected, groups.drop(1).map { it.category })
    }

    @Test fun emptyGroupsAreLeftOutAndStrongestComesFirst() {
        val groups = find(ordinary)
        assertTrue(groups.all { it.devices.isNotEmpty() })
        assertEquals(listOf("d", "b"), groups.first { it.category == Category.PHONES }.devices.map { it.id })
        assertEquals(listOf("e"), groups.last().devices.map { it.id })
        assertEquals(YOURS, groups.last().key)
        assertTrue(findGroups(emptyList(), emptyMap()).isEmpty())
    }

    @Test fun orderHoldsDuringATouchAndCatchesUpAfter() {
        val shown = find(ordinary)
        // b is now the stronger phone, c has gone, a new phone and a new flagged device have turned up.
        val later = listOf(ordinary[0], made("b", DeviceKind.PHONE, -30), ordinary[3], ordinary[4], made("f", DeviceKind.PHONE, -20), flagged)
        val held = holdOrder(shown, find(later))
        assertEquals(shown.map { it.key } + FLAGGED_GROUP, held.map { it.key })
        val phones = held.first { it.category == Category.PHONES }.devices
        assertEquals(listOf("d", "b", "f"), phones.map { it.id })
        assertEquals(-30, phones[1].lastRssi)
        assertEquals(listOf("c"), held.first { it.category == Category.AUDIO }.devices.map { it.id })
        // Held again: nothing is added twice.
        assertEquals(rows(held), rows(holdOrder(held, find(later))))
        // Lifted: the screen shows the fresh list.
        val after = find(later)
        assertEquals(FLAGGED_GROUP, after.first().key)
        assertEquals(listOf("f", "b", "d"), after.first { it.category == Category.PHONES }.devices.map { it.id })
        assertFalse(after.any { it.category == Category.AUDIO })
    }

    @Test fun aSearchOpensEveryGroup() {
        val closed = find(ordinary + flagged).associate { it.key to false }
        for (g in find(ordinary + flagged)) {
            assertFalse(groupOpen(g.key, g.category, closed, searching = false))
            assertTrue(groupOpen(g.key, g.category, closed, searching = true))
        }
    }

    @Test fun usualStart() {
        assertTrue(groupOpen(FLAGGED_GROUP, null, emptyMap(), false))
        assertTrue(groupOpen(Category.PHONES.name, Category.PHONES, emptyMap(), false))
        assertFalse(groupOpen(Category.UNNAMED.name, Category.UNNAMED, emptyMap(), false))
        assertFalse(groupOpen(YOURS, null, emptyMap(), false))
    }
}
