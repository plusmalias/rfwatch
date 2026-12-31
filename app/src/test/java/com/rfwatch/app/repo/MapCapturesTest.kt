package com.rfwatch.app.repo

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.ObservationEntity
import com.rfwatch.app.ui.DeviceFilter
import com.rfwatch.app.ui.DeviceTier
import com.rfwatch.app.ui.applyDeviceFilter
import com.rfwatch.app.ui.categoryTier
import com.rfwatch.app.ui.screens.ClosedByDefault
import com.rfwatch.app.ui.screens.inStep
import com.rfwatch.app.ui.screens.mapGroups
import com.rfwatch.app.ui.screens.mapPins
import com.rfwatch.app.ui.screens.mapRowColor
import com.rfwatch.app.ui.toRowInfo
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.id.RemoteIdInfo
import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.MapAgg
import com.rfwatch.core.map.MapItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Map sorts a saved device as the Devices tab does, whatever its name says. */
class MapCapturesTest {
    private val now = 1_800_000_000_000L

    private fun device(
        id: String, name: String?, wifi: Boolean = false, kind: DeviceKind? = null, words: String? = null, classification: String = "UNKNOWN",
        brand: String? = null, model: String? = null, own: Boolean = false, trusted: Boolean = false, tracker: String? = null,
    ) = DeviceEntity(
        id = id, band = if (wifi) "WIFI" else "BLE", displayName = name, lastMac = null, firstSeenMs = now, lastSeenMs = now, lastRssi = -60,
        classification = classification, category = words, kind = kind?.name, brand = brand, model = model, isOwnDevice = own, isAllowlisted = trusted,
        trackerType = tracker, observedLat = 1.0, observedLon = 1.0, observedAccuracyM = 8.0,
    )

    private fun onMap(d: DeviceEntity) = mapItemOf(d, emptyList(), null, null)!!
    /** The heading a device is under on Devices. Null for the ones marked as yours or trusted, which have a heading of their own there. */
    private fun onDevices(d: DeviceEntity) = applyDeviceFilter(listOf(d), DeviceFilter(), now).groups.single().category

    private fun assertSame(expected: Category, d: DeviceEntity) {
        assertEquals(expected, onMap(d).category)
        assertEquals(expected, onDevices(d))
        assertEquals(d.toRowInfo(now).color, mapRowColor(onMap(d)))
    }

    @Test fun aBluetoothDeviceWithNoKnownTypeIsNotSortedByItsName() {
        assertSame(Category.NAMED, device("a", "Kitchen speaker"))
        assertSame(Category.NAMED, device("a", "Kitchen speaker", kind = DeviceKind.UNKNOWN, words = "Bluetooth device"))
        assertSame(Category.UNNAMED, device("a", null))
        assertSame(Category.AUDIO, device("a", "Kitchen speaker", kind = DeviceKind.AUDIO))
    }

    @Test fun aWifiDeviceWithNoKnownTypeIsNotSortedByItsName() {
        for (kind in listOf(null, DeviceKind.UNKNOWN, DeviceKind.NETWORK)) {
            assertSame(Category.ROUTERS, device("a", "Living room TV", wifi = true, kind = kind, words = "Smart home Wi-Fi"))
            assertSame(Category.HIDDEN_NETS, device("a", null, wifi = true, kind = kind))
        }
    }

    @Test fun aTrackerMarkedAsYoursIsCalmOnEveryTab() {
        val tag = device("a", "Tile tracker", kind = DeviceKind.TRACKER, words = "Bluetooth item tracker", classification = "TRACKER", tracker = "TILE")
        assertSame(Category.TRACKERS, tag)
        for (mine in listOf(tag.copy(isOwnDevice = true), tag.copy(isAllowlisted = true))) {
            assertEquals(Category.BEACONS, onMap(mine).category)
            assertEquals(mine.toRowInfo(now).color, mapRowColor(onMap(mine)))
            assertNull("under yours or trusted", onDevices(mine))
        }
    }

    @Test fun everyDeviceHasTheSameCategoryAndColourAsOnDevices() {
        val words = listOf(null, "Bluetooth device", "Phone hotspot", "Bluetooth item tracker", "Bluetooth item tracker (owner nearby)", "Camera glasses", "Licence-plate camera", "Fire & rescue", "Ambulance & EMS")
        var checked = 0
        for (kind in DeviceKind.entries + null) for (wifi in listOf(false, true)) for (w in words) for (classification in listOf("UNKNOWN", "NOTABLE", "PRIORITY", "TRACKER"))
            for (name in listOf(null, "Kitchen speaker", "HackRF", "AirTag")) for (made in listOf(null, "Bose")) {
                val d = device("a", name, wifi, kind, w, classification, brand = made)
                val item = onMap(d)
                assertEquals("$d", onDevices(d), item.category)
                assertEquals("$d", d.toRowInfo(now).color, mapRowColor(item))
                val mine = d.copy(isOwnDevice = true)
                assertEquals("$mine", mine.toRowInfo(now).color, mapRowColor(onMap(mine)))
                checked++
            }
        assertTrue(checked > 5_000)
    }

    /** Pins, Flagged, All, "captures here", the bottom list and the counts in Layers all go by the one category. */
    @Test fun theMapsListsAndCountsAgreeWithDevices() {
        val devices = listOf(
            device("a", "Kitchen speaker"), device("b", "Living room TV", wifi = true, words = "Smart home"), device("c", "Pixel", kind = DeviceKind.PHONE),
            device("d", "Tile", kind = DeviceKind.TRACKER, classification = "TRACKER"), device("e", null), device("f", null, wifi = true, brand = "TP-Link"),
        )
        val items = devices.map(::onMap)
        val headings = applyDeviceFilter(devices, DeviceFilter(), now)
        assertEquals(headings.groups.map { it.category to it.devices.size }, mapGroups(items).map { it.first to it.second.size })
        assertEquals(headings.categoryCounts, items.groupingBy { it.category }.eachCount())
        val pins = mapPins(items, "", emptySet(), groupRotating = true, liveCutoffS = 0.0)
        assertEquals(headings.groups.map { it.category }, mapGroups(pins.all).map { it.first })
        assertEquals(listOf("d"), pins.flagged.map { it.id })
    }

    /** These had a pin until now, because the maker's name was taken for theirs. Off at first like other nameless ones, never lost. */
    @Test fun namelessDevicesOfAKnownMakerAreInLayers() {
        val items = listOf(onMap(device("a", null, brand = "Bose")), onMap(device("b", null, wifi = true, brand = "TP-Link", model = "Archer")))
        assertEquals(listOf(Category.UNNAMED, Category.HIDDEN_NETS), items.map { it.category })
        assertEquals(0, mapPins(items, "", ClosedByDefault, groupRotating = true, liveCutoffS = 0.0).all.size)
        assertEquals(2, mapPins(items, "", emptySet(), groupRotating = true, liveCutoffS = 0.0).all.size)
        assertTrue(items.none { categoryTier(it.category) != DeviceTier.HINT })
    }

    @Test fun aDroneSendingItsPlaceStaysADroneAtThatPlace() {
        val item = mapItemOf(device("a", "Unknown"), emptyList(), null, RemoteIdInfo(lat = 2.0, lon = 3.0))!!
        assertEquals(Category.DRONES, item.category)
        assertEquals(2.0, item.drawLat, 1e-6)
    }

    @Test fun severalHearingsGiveOneCapture() {
        val heard = (0..3).map { ObservationEntity(deviceId = "a", band = "BLE", rssi = -70 + it, timestampMs = now - it * 1_000, lat = 1.0 + it * 1e-4, lon = 1.0, gpsAccuracyM = 5.0) }
        val item = mapItemOf(device("a", "Kitchen speaker"), heard, null, null)!!
        assertEquals(4, item.n)
        assertEquals(-67, item.bestRssi)
        assertEquals(Category.NAMED, item.category)
        assertNotNull(item.place)
        assertNull(mapItemOf(device("a", "Kitchen speaker").copy(observedLat = null), emptyList(), null, null))
    }

    @Test fun capturesWithNoDeviceKeepTheMapsOwnSorting() {
        fun plain(layer: Layer, kind: String, label: String, flag: String? = null) = MapAgg.merge(null, layer, "x", label, kind, null, "", -60, 1.0, 1.0, 1.0, flag)
        assertEquals(Category.TOWERS, plain(Layer.CELL, "4G", "4G").category)
        assertEquals(Category.FAKE_CELLS, plain(Layer.CELL, "2G", "2G", "2G cell").category)
        assertEquals(Category.POLICE, plain(Layer.AIRCRAFT, "aircraft_police", "POLAIR").category)
    }

    @Test fun anOpenListFollowsANewCategoryAndKeepsTheRest() {
        val tag = device("a", "Tile", kind = DeviceKind.TRACKER, classification = "TRACKER")
        val opened: List<MapItem> = listOf(onMap(tag).copy(n = 7), onMap(device("b", "Lamp")))
        val latest = listOf(onMap(tag.copy(isOwnDevice = true)), onMap(device("c", "New"))).associateBy { it.id }
        val shown = inStep(opened, latest)
        assertEquals(listOf(Category.BEACONS, Category.NAMED), shown.map { it.category })
        assertEquals(listOf("a", "b"), shown.map { it.id })
        assertEquals(7, shown[0].n)
    }
}
