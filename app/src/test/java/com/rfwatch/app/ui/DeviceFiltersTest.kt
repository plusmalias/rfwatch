package com.rfwatch.app.ui

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.DeviceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceFiltersTest {
    private val now = 10 * 24 * 60 * 60_000L

    private fun dev(
        id: String, band: String = "BLE", kind: DeviceKind = DeviceKind.UNKNOWN, name: String? = null,
        firstAgoMin: Long = 60 * 48, lastAgoMin: Long = 0, rssi: Int = -70, seen: Int = 1,
        classification: String = "UNKNOWN", own: Boolean = false, trusted: Boolean = false,
    ) = DeviceEntity(
        id = id, band = band, displayName = name, lastMac = id,
        firstSeenMs = now - firstAgoMin * 60_000, lastSeenMs = now - lastAgoMin * 60_000, lastRssi = rssi,
        classification = classification, kind = kind.name, seenCount = seen,
        isOwnDevice = own, isAllowlisted = trusted,
    )

    private val inventory = listOf(
        dev("tag", kind = DeviceKind.TRACKER, classification = "TRACKER", rssi = -50, seen = 40, firstAgoMin = 30),
        dev("axon", kind = DeviceKind.LAW_ENFORCEMENT, name = "AXON Body 3", lastAgoMin = 90),
        dev("buds", kind = DeviceKind.AUDIO, name = "My Buds", own = true, rssi = -40),
        dev("router", band = "WIFI", kind = DeviceKind.NETWORK, name = "HomeNet", lastAgoMin = 60 * 30, seen = 900),
        dev("phone", kind = DeviceKind.PHONE, lastAgoMin = 1, rssi = -90),
    )

    private fun ids(f: DeviceFilter) = applyDeviceFilter(inventory, f, now).visible.map { it.id }

    @Test fun defaultKeepsDiscoveryOrderAndEverything() {
        assertEquals(listOf("tag", "axon", "buds", "router", "phone"), ids(DeviceFilter()))
    }

    @Test fun nicknameCountsAsAName() {
        val list = listOf(dev("a", name = "Mango"), dev("b").copy(nickname = "Apple tag"), dev("c"))
        assertEquals(listOf("a", "b"), applyDeviceFilter(list, DeviceFilter(status = setOf(StatusFilter.NAMED)), now).visible.map { it.id })
        assertEquals(listOf("b", "a", "c"), applyDeviceFilter(list, DeviceFilter(sort = DeviceSort.NAME), now).visible.map { it.id })
    }

    @Test fun aMakerNamedSystemsIsNotAnAmbulance() {
        val elbit = dev("m", kind = DeviceKind.MILITARY).copy(category = "Military · Elbit Systems tactical / UAS gear")
        assertEquals(DeviceTier.CHECK, deviceTier(elbit))
        val ems = dev("e", kind = DeviceKind.EMERGENCY, classification = "NOTABLE").copy(category = "EMS defibrillator")
        assertEquals(DeviceTier.HINT, deviceTier(ems))
    }

    @Test fun timeWindowsUseLastHeard() {
        assertEquals(listOf("tag", "buds", "phone"), ids(DeviceFilter(window = TimeWindow.LIVE)))
        assertEquals(listOf("tag", "axon", "buds", "phone"), ids(DeviceFilter(window = TimeWindow.TODAY)))
    }

    @Test fun threatsExcludeOwnAndIncludeLawAndTrackers() {
        assertEquals(listOf("tag", "axon"), ids(DeviceFilter(status = setOf(StatusFilter.THREATS))))
        val trustedTag = applyDeviceFilter(listOf(dev("t", kind = DeviceKind.TRACKER, classification = "TRACKER", trusted = true)),
            DeviceFilter(status = setOf(StatusFilter.THREATS)), now)
        assertTrue(trustedTag.visible.isEmpty())
    }

    @Test fun findMyWithOwnerNearbyIsNotAThreatButSeparatedIs() {
        val nearby = dev("n", kind = DeviceKind.TRACKER, classification = "TRACKER").copy(model = "Apple Find My broadcast (owner nearby)")
        val separated = dev("s", kind = DeviceKind.TRACKER, classification = "TRACKER").copy(model = "Apple Find My broadcast (separated from its owner)")
        val v = applyDeviceFilter(listOf(nearby, separated), DeviceFilter(status = setOf(StatusFilter.THREATS)), now)
        assertEquals(listOf("s"), v.visible.map { it.id })
    }

    @Test fun everydayAppleNotableIsNotAThreat() {
        val iphone = dev("i", kind = DeviceKind.PHONE, classification = "NOTABLE").copy(brand = "Apple")
        val camera = dev("c", kind = DeviceKind.CAMERA_IOT, classification = "NOTABLE").copy(brand = "Wyze")
        val v = applyDeviceFilter(listOf(iphone, camera), DeviceFilter(status = setOf(StatusFilter.THREATS)), now)
        assertEquals(listOf("c"), v.visible.map { it.id })
    }

    @Test fun statusFiltersCombineWithAnd() {
        assertEquals(listOf("tag"), ids(DeviceFilter(status = setOf(StatusFilter.THREATS, StatusFilter.NEW))))
        assertEquals(listOf("axon", "router"), ids(DeviceFilter(status = setOf(StatusFilter.NAMED, StatusFilter.HIDE_MINE))))
    }

    @Test fun multipleKindsAreOrAndCountsIgnoreKindFilter() {
        val v = applyDeviceFilter(inventory, DeviceFilter(kinds = setOf(DeviceKind.TRACKER, DeviceKind.AUDIO)), now)
        assertEquals(listOf("tag", "buds"), v.visible.map { it.id })
        assertEquals(1, v.kindCounts[DeviceKind.PHONE])
        assertEquals(5, v.total)
    }

    @Test fun bandAndSearch() {
        assertEquals(listOf("router"), ids(DeviceFilter(band = BandFilter.WIFI)))
        assertEquals(listOf("axon"), ids(DeviceFilter(query = "  body ")))
        assertEquals(listOf("axon"), ids(DeviceFilter(query = "axon / law")))
    }

    @Test fun sorts() {
        assertEquals("buds", ids(DeviceFilter(sort = DeviceSort.STRONGEST)).first())
        assertEquals("router", ids(DeviceFilter(sort = DeviceSort.MOST_HEARD)).first())
        assertEquals(listOf("tag", "buds"), ids(DeviceFilter(sort = DeviceSort.LAST_HEARD)).take(2))
        val byName = ids(DeviceFilter(sort = DeviceSort.NAME))
        assertEquals(listOf("axon", "router", "buds"), byName.take(3))
        assertTrue(byName.takeLast(2).containsAll(listOf("tag", "phone")))
    }

    @Test fun clearKeepsSortOnly() {
        assertTrue(DeviceFilter(sort = DeviceSort.NAME).isDefault)
        assertTrue(!DeviceFilter(window = TimeWindow.LIVE).isDefault)
    }

    @Test fun splitsIntoCategoriesWithAlertsFirstAndYoursLast() {
        val v = applyDeviceFilter(inventory + dev("nameless"), DeviceFilter(), now)
        assertEquals(
            listOf(Category.TRACKERS, Category.POLICE, Category.PHONES, Category.ROUTERS, Category.UNNAMED, null), v.groups.map { it.category },
        )
        assertEquals(listOf("buds"), v.groups.last().devices.map { it.id })
        assertEquals(v.visible.map { it.id }.toSet(), v.groups.flatMap { g -> g.devices.map { it.id } }.toSet())
        assertEquals(v.visible.size, v.groups.sumOf { it.devices.size })
    }

    @Test fun aCategoryShowsOnlyItsOwnAndLeavesTheOtherCounts() {
        val v = applyDeviceFilter(inventory, DeviceFilter(category = Category.POLICE), now)
        assertEquals(listOf("axon"), v.visible.map { it.id })
        assertEquals(1, v.categoryCounts[Category.TRACKERS])
        assertEquals(null, v.categoryCounts[Category.AUDIO]) // yours, so not counted as a find
        assertEquals(5, v.beforeCategory)
    }

    @Test fun groupsKeepTheChosenOrder() {
        val list = listOf(dev("weak", kind = DeviceKind.PHONE, rssi = -90), dev("strong", kind = DeviceKind.PHONE, rssi = -40))
        assertEquals(listOf("strong", "weak"), applyDeviceFilter(list, DeviceFilter(sort = DeviceSort.STRONGEST), now).groups.single().devices.map { it.id })
    }

    @Test fun theViewKnowsWhichFilterMadeIt() {
        val f = DeviceFilter(category = Category.PHONES, sort = DeviceSort.NAME)
        assertEquals(f, applyDeviceFilter(inventory, f, now).filter)
    }

    @Test fun lookingForSomethingOpensClosedGroups() {
        for (f in listOf(
            DeviceFilter(query = "ring"), DeviceFilter(category = Category.PHONES), DeviceFilter(kinds = setOf(DeviceKind.PHONE)),
            DeviceFilter(band = BandFilter.WIFI), DeviceFilter(status = setOf(StatusFilter.THREATS)),
        )) assertTrue("$f", f.opensGroups)
        for (f in listOf(DeviceFilter(), DeviceFilter(query = " "), DeviceFilter(sort = DeviceSort.NAME), DeviceFilter(window = TimeWindow.LIVE))) assertTrue("$f", !f.opensGroups)
    }

    @Test fun aGroupSaysHowManyInItAreFlagged() {
        val list = listOf(
            dev("hidden1", band = "WIFI", kind = DeviceKind.NETWORK),
            dev("hidden2", band = "WIFI", kind = DeviceKind.NETWORK, classification = "NOTABLE"),
            dev("phone", kind = DeviceKind.PHONE),
        )
        val groups = applyDeviceFilter(list, DeviceFilter(), now).groups.associateBy { it.category }
        assertEquals(2, groups.getValue(Category.HIDDEN_NETS).devices.size)
        assertEquals(1, groups.getValue(Category.HIDDEN_NETS).flagged)
        assertEquals(0, groups.getValue(Category.PHONES).flagged)
    }

    @Test fun pickerTotalsMatchWhatEachChoiceLists() {
        for (f in listOf(
            DeviceFilter(), DeviceFilter(status = setOf(StatusFilter.THREATS)), DeviceFilter(category = Category.PHONES),
            DeviceFilter(band = BandFilter.WIFI), DeviceFilter(kinds = setOf(DeviceKind.TRACKER, DeviceKind.PHONE)),
            DeviceFilter(status = setOf(StatusFilter.THREATS, StatusFilter.NAMED), window = TimeWindow.TODAY),
        )) {
            val v = applyDeviceFilter(inventory, f, now)
            assertEquals("$f", ids(f.copy(category = null, status = f.status - StatusFilter.THREATS)).size, v.beforeCategory)
            assertEquals("$f", ids(f.copy(category = null, status = f.status + StatusFilter.THREATS)).size, v.flaggedBeforeCategory)
        }
    }

    @Test fun yoursOfTheChosenTypeAreReportedNotCounted() {
        val list = inventory + dev("myTag", kind = DeviceKind.TRACKER, classification = "TRACKER", trusted = true)
        val audio = applyDeviceFilter(list, DeviceFilter(query = "my buds", category = Category.AUDIO), now)
        assertTrue(audio.visible.isEmpty())
        assertEquals(listOf("buds"), audio.yoursLeftOut?.devices?.map { it.id })

        val trackers = applyDeviceFilter(list, DeviceFilter(category = Category.TRACKERS), now)
        assertEquals(listOf("tag"), trackers.visible.map { it.id })
        assertEquals(1, trackers.categoryCounts[Category.TRACKERS])
        assertEquals(listOf("myTag"), trackers.yoursLeftOut?.devices?.map { it.id })

        assertEquals(null, applyDeviceFilter(list, DeviceFilter(category = Category.PHONES), now).yoursLeftOut)
        assertEquals(null, applyDeviceFilter(list, DeviceFilter(category = Category.AUDIO, status = setOf(StatusFilter.HIDE_MINE)), now).yoursLeftOut)
        assertEquals(null, applyDeviceFilter(list, DeviceFilter(), now).yoursLeftOut) // listed in its own group there
    }
}
