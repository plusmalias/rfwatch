package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.app.ui.toRowInfo
import com.rfwatch.app.ui.theme.DangerRed
import com.rfwatch.app.ui.theme.SignalBlue
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.DeviceKind
import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.MapItem
import com.rfwatch.core.model.Band
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** A capture has the colour of its category's heading on every tab. */
class CategoryColorTest {
    private val now = 1_800_000_000_000L

    private class Device(val kind: DeviceKind, val words: String? = null, val wifi: Boolean = false, val name: String? = "Thing", val classification: String = "UNKNOWN")

    private fun saved(d: Device) = DeviceEntity(
        id = "aa", band = if (d.wifi) "WIFI" else "BLE", displayName = d.name, lastMac = null, firstSeenMs = now, lastSeenMs = now, lastRssi = -60,
        classification = d.classification, category = d.words, kind = d.kind.name,
    )
    private fun live(d: Device) = LiveContact(
        id = "aa", band = if (d.wifi) Band.WIFI else Band.BLE, label = d.name ?: "aa", classification = d.classification, lastRssi = -60, lastSeenMs = now,
        category = d.words, kind = d.kind,
    )

    /** One device of every category that Radar, Find and Devices can show. */
    private val examples = mapOf(
        Category.DRONES to Device(DeviceKind.DRONE),
        Category.TRACKERS to Device(DeviceKind.TRACKER, classification = "TRACKER"),
        Category.FLEET to Device(DeviceKind.FLEET),
        Category.CAMERAS to Device(DeviceKind.CAMERA_IOT),
        Category.GLASSES to Device(DeviceKind.WEARABLE, "Camera glasses"),
        Category.PLATE_READERS to Device(DeviceKind.UNKNOWN, "Licence-plate reader"),
        Category.SURVEILLANCE_HUB to Device(DeviceKind.SURVEILLANCE_HUB),
        Category.POLICE to Device(DeviceKind.LAW_ENFORCEMENT),
        Category.FIRE_RESCUE to Device(DeviceKind.EMERGENCY, "Fire & rescue"),
        Category.AMBULANCE to Device(DeviceKind.EMERGENCY, "Ambulance"),
        Category.EMERGENCY to Device(DeviceKind.EMERGENCY),
        Category.MILITARY to Device(DeviceKind.MILITARY),
        Category.HACKING to Device(DeviceKind.ATTACK_TOOL),
        Category.PHONES to Device(DeviceKind.PHONE),
        Category.COMPUTERS to Device(DeviceKind.COMPUTER),
        Category.AUDIO to Device(DeviceKind.AUDIO),
        Category.WEARABLES to Device(DeviceKind.WEARABLE),
        Category.MEDICAL to Device(DeviceKind.HEALTH),
        Category.TV to Device(DeviceKind.TV_MEDIA),
        Category.SMART_HOME to Device(DeviceKind.SMART_HOME),
        Category.LOCKS to Device(DeviceKind.LOCK),
        Category.VEHICLES to Device(DeviceKind.VEHICLE),
        Category.MARINE to Device(DeviceKind.MARINE),
        Category.AGRICULTURE to Device(DeviceKind.AGRICULTURE),
        Category.ENVIRONMENT to Device(DeviceKind.ENVIRONMENT),
        Category.INFRASTRUCTURE to Device(DeviceKind.INFRASTRUCTURE),
        Category.ENERGY to Device(DeviceKind.ENERGY),
        Category.TOOLS to Device(DeviceKind.TOOL),
        Category.RETAIL to Device(DeviceKind.RETAIL_POS),
        Category.INPUT to Device(DeviceKind.INPUT),
        Category.BEACONS to Device(DeviceKind.BEACON),
        Category.NAMED to Device(DeviceKind.UNKNOWN),
        Category.ROUTERS to Device(DeviceKind.NETWORK, wifi = true),
        Category.HOTSPOTS to Device(DeviceKind.HOTSPOT, wifi = true),
        Category.HIDDEN_NETS to Device(DeviceKind.NETWORK, wifi = true, name = null),
        Category.UNNAMED to Device(DeviceKind.UNKNOWN, name = null),
    )

    @Test fun everyRowHasItsHeadingsColour() {
        for ((category, d) in examples) {
            assertEquals(category, categoryOf(saved(d)))
            assertEquals("$category, saved", categoryColor(category), saved(d).toRowInfo(now).color)
            assertEquals(category, categoryOf(live(d)))
            assertEquals("$category, live", categoryColor(category), live(d).toRowInfo(null).color)
            assertEquals("$category, live and saved", categoryColor(category), live(d).toRowInfo(saved(d)).color)
        }
    }

    /** The rest come from radio, cell and aircraft checks, not from a device's row. A new category must be added above or here. */
    @Test fun noCategoryIsForgotten() {
        assertEquals(
            setOf(
                Category.DRONE_LINKS, Category.FOLLOWERS, Category.AIRCRAFT_WATCH, Category.VHF, Category.UHF_CB, Category.FAKE_CELLS, Category.NEW_CELLS,
                Category.UPLINKS, Category.JAMMING, Category.DIRECTED_ENERGY, Category.TOWERS, Category.AIRCRAFT, Category.OTHER,
            ),
            Category.entries.toSet() - examples.keys,
        )
    }

    /** Neither the wording nor how serious it is may change the colour; that is what ALERT and CHECK are for. */
    @Test fun flaggedRowsKeepTheirCategorysColour() {
        for (classification in listOf("UNKNOWN", "NOTABLE", "PRIORITY")) for (words in listOf(null, "Bluetooth device", "Wi-Fi network")) {
            val phone = Device(DeviceKind.PHONE, words, classification = classification)
            assertEquals(SignalBlue, saved(phone).toRowInfo(now).color)
            assertEquals(SignalBlue, live(phone).toRowInfo(saved(phone)).color)
        }
        assertEquals("ALERT", live(Device(DeviceKind.PHONE, classification = "PRIORITY")).toRowInfo(null).badge)
        assertEquals("CHECK", live(Device(DeviceKind.PHONE, classification = "NOTABLE")).toRowInfo(null).badge)
        assertEquals(DangerRed, saved(examples.getValue(Category.POLICE)).toRowInfo(now).color)
        assertNotEquals(CatColors.CalmSlate, saved(examples.getValue(Category.SMART_HOME)).toRowInfo(now).color)
    }

    @Test fun everyMapRowHasItsHeadingsColour() {
        for (category in Category.entries) {
            val item = MapItem(
                layer = Layer.BLE, id = "aa", label = "Thing", kind = "", vendor = null, detail = "", bestRssi = -60,
                lat = 1.0, lon = 1.0, firstT = 1.0, lastT = 2.0, n = 1, group = category.title,
            )
            val (heading, rows) = mapGroups(listOf(item)).single()
            assertEquals(category, heading)
            assertEquals("$category", categoryColor(heading), mapRowColor(rows.single()))
        }
    }
}
