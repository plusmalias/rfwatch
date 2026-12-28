package com.rfwatch.app.repo

import com.rfwatch.core.cs.DeviceSummary
import com.rfwatch.core.cs.SameDeviceHints
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstSignalsNeededTest {

    /** Look-alike phones changing address about every 15 min, for two days. */
    @Test fun skippingFarAwayDevicesNeverChangesTheHints() {
        val r = Random(7)
        val all = ArrayList<DeviceSummary>()
        for (phone in 0 until 6) {
            var t = r.nextLong(900_000)
            while (t < 2 * 86_400_000L) {
                val end = t + 600_000 + r.nextLong(600_000)
                val id = "5%X:00:00:00:%02X:%02X".format(phone, all.size shr 8, all.size and 255)
                all += DeviceSummary(id, "BLE", id, "Phone ${phone % 3}", "Apple", null, "PHONE", t, end, -50 - r.nextInt(30))
                t = end + r.nextLong(-90_000, 420_000)
            }
        }
        val first = all.associate { it.id to -50 - r.nextInt(30) }
        var hints = 0
        for (target in all) {
            val needed = firstSignalsNeeded(target, all).toSet()
            val full = SameDeviceHints.forDevice(target, all) { first[it] }
            assertEquals(full, SameDeviceHints.forDevice(target, all) { id -> first[id].takeIf { id in needed } })
            assertTrue("${needed.size}", needed.size < 12)
            hints += full.size
        }
        assertTrue("the simulation must produce hints", hints > 50)
    }
}
