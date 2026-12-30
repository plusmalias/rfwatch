package com.rfwatch.app.ui.screens

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.EventEntity
import com.rfwatch.app.repo.CheckKinds
import com.rfwatch.app.repo.LiveContact
import com.rfwatch.core.cs.CarConcern
import com.rfwatch.core.cs.CarShape
import com.rfwatch.core.cs.CarStop
import com.rfwatch.core.cs.TrackerType
import com.rfwatch.core.model.Band
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSweepRunTest {
    private val start = 1_000_000L
    private val tag = "C0:00:00:00:00:01"
    private val other = "C0:00:00:00:00:02"
    private val separated = "1EFF4C0012191000" + "00".repeat(23)
    private val nearOwner = "07FF4C0012021000"

    private fun contact(id: String, rssi: Int, at: Long, hex: String? = null, type: TrackerType? = null, band: Band = Band.BLE) =
        LiveContact(id, band, id, "UNKNOWN", trackerType = type, lastRssi = rssi, lastSeenMs = at, rawAdvHex = hex)

    private fun device(id: String, own: Boolean = false, trusted: Boolean = false) = DeviceEntity(
        id = id, band = "BLE", displayName = null, lastMac = id, firstSeenMs = 1, lastSeenMs = 2, lastRssi = -60, isOwnDevice = own, isAllowlisted = trusted,
    )

    /** Every stop done, with a tag that is strongest at the back. */
    private fun sweep(hex: String = separated, stops: List<CarStop> = CarStop.entries): CarSweepRecorder {
        val r = CarSweepRecorder(start)
        var t = start
        for (stop in stops) {
            repeat(5) {
                t += 1_000
                r.add(listOf(contact(tag, if (stop == CarStop.BACK) -55 else -78, t, hex, TrackerType.APPLE_FIND_MY), contact(other, -90, t)), stop)
            }
            r.done += stop
        }
        return r
    }

    @Test fun plantedTagIsRedAndPlaced() {
        val r = sweep().result(emptyMap(), emptyList(), true, start)
        assertEquals(listOf(tag), r.items.map { it.id })
        assertEquals(CarConcern.TRACKER, r.items.single().concern)
        assertEquals(CarShape.StrongestAt(CarStop.BACK), r.items.single().shape)
        assertEquals(VerdictTone.DANGER, r.verdict.tone)
        assertEquals(VerdictTone.DANGER, carHub(r.log, "Mon").tone)
        assertTrue(tag in r.log!!)
    }

    @Test fun tagNearItsOwnerIsListedInAmber() {
        val r = sweep(nearOwner).result(emptyMap(), emptyList(), true, start)
        assertEquals(CarConcern.TRACKER_OWNER_NEAR, r.items.single().concern)
        assertEquals(VerdictTone.WARN, r.verdict.tone)
    }

    @Test fun aLaterAdvertThatSaysLessDoesNotHideTheTag() {
        val r = sweep()
        r.add(listOf(contact(tag, -60, start + 999_000)), CarStop.BOOT)
        assertEquals(CarConcern.TRACKER, r.result(emptyMap(), emptyList(), true, start).items.single().concern)
    }

    @Test fun thingsMarkedMineAreNamedNotListed() {
        for (d in listOf(device(tag, own = true), device(tag, trusted = true))) {
            val r = sweep().result(mapOf(tag to d), emptyList(), true, start)
            assertTrue(r.items.isEmpty())
            assertEquals(1, r.leftOut.size)
            assertEquals(VerdictTone.UNKNOWN, r.verdict.tone)
            assertEquals(VerdictTone.UNKNOWN, carHub(r.log, "Mon").tone)
        }
    }

    @Test fun signalsFromBeforeTheSweepAndRepeatedOnesDontCount() {
        val r = CarSweepRecorder(start)
        r.add(listOf(contact(tag, -50, start - 1, separated, TrackerType.APPLE_FIND_MY)), CarStop.FRONT)
        assertEquals(0, r.result(emptyMap(), emptyList(), true, start).heard)
        repeat(4) { r.add(listOf(contact(tag, -50, start + 5, separated, TrackerType.APPLE_FIND_MY)), CarStop.FRONT) }
        assertEquals(1, r.result(emptyMap(), emptyList(), true, start).items.single().hits)
    }

    @Test fun skippedStopsAreSavedAndNotGreen() {
        val quiet = CarSweepRecorder(start)
        (CarStop.entries - CarStop.BOOT).forEachIndexed { i, s -> quiet.add(listOf(contact(other, -90, start + i)), s); quiet.done += s }
        val r = quiet.result(emptyMap(), emptyList(), true, start)
        assertEquals(listOf("Boot"), r.skipped)
        assertEquals(VerdictTone.WARN, carHub(r.log, "Mon").tone)
        quiet.done += CarStop.BOOT
        assertEquals(VerdictTone.GOOD, quiet.result(emptyMap(), emptyList(), true, start).verdict.tone)
        quiet.done -= CarStop.AWAY // only a comparison
        assertEquals(VerdictTone.GOOD, quiet.result(emptyMap(), emptyList(), true, start).verdict.tone)
    }

    @Test fun aTagHeardBeforeAnyPlaceWasDoneIsStillShownAndSaved() {
        val r = CarSweepRecorder(start)
        r.add(listOf(contact(tag, -80, start + 1, separated, TrackerType.APPLE_FIND_MY)), null)
        val result = r.result(emptyMap(), emptyList(), true, start)
        assertEquals(CarStop.ON_CAR.map { it.label }, result.skipped)
        assertEquals(VerdictTone.DANGER, carHub(result.log, "Mon").tone)
    }

    @Test fun aSweepThatCouldNotListenIsNotSavedAsDone() {
        val r = CarSweepRecorder(start)
        CarStop.entries.forEach { r.done += it }
        assertNull(r.result(emptyMap(), emptyList(), true, start).log)
        r.add(listOf(contact(other, -90, start + 1)), CarStop.FRONT)
        assertNull(r.result(emptyMap(), emptyList(), false, start).log)
        assertNotNull(r.result(emptyMap(), emptyList(), true, start).log)
    }

    /** Goes to every place; [heardAt] says where a Bluetooth signal comes in. */
    private fun walk(heardAt: (CarStop) -> Boolean): CarSweepRecorder {
        val r = CarSweepRecorder(start)
        var t = start
        for (stop in CarStop.entries) {
            t += 1_000
            r.startStop(t)
            if (heardAt(stop)) r.add(listOf(contact(other, -90, t + 500)), stop)
            assertEquals(heardAt(stop), r.endStop(stop))
        }
        return r
    }

    @Test fun aScanThatStallsAfterTheFirstPlaceIsNotGreen() {
        val r = walk { it == CarStop.AWAY || it == CarStop.FRONT }.result(emptyMap(), emptyList(), true, start)
        assertEquals("Right side (no Bluetooth heard)", r.skipped.first())
        assertEquals(CarStop.ON_CAR.size - 1, r.skipped.size)
        assertEquals(VerdictTone.WARN, r.verdict.tone)
        assertEquals(VerdictTone.WARN, carHub(r.log, "Mon").tone)
        assertEquals(VerdictTone.GOOD, walk { true }.result(emptyMap(), emptyList(), true, start).verdict.tone)
        assertEquals("the first place is meant to be quiet", VerdictTone.GOOD, walk { it != CarStop.AWAY }.result(emptyMap(), emptyList(), true, start).verdict.tone)
    }

    @Test fun aSilentSweepGetsAnAnswerButIsNotSaved() {
        val silent = walk { false }.result(emptyMap(), emptyList(), true, start)
        val onlyAway = walk { it == CarStop.AWAY }.result(emptyMap(), emptyList(), true, start)
        for (r in listOf(silent, onlyAway)) {
            assertNull(r.log)
            assertEquals(VerdictTone.WARN, r.verdict.tone)
            assertTrue("very quiet spot" in r.verdict.text)
        }
    }

    @Test fun checkingAQuietPlaceAgainCanCountIt() {
        val r = walk { it != CarStop.BOOT }
        r.startStop(start + 90_000)
        r.add(listOf(contact(other, -90, start + 91_000)), CarStop.BOOT)
        assertTrue(r.endStop(CarStop.BOOT))
        assertEquals(VerdictTone.GOOD, r.result(emptyMap(), emptyList(), true, start).verdict.tone)
    }

    @Test fun onlyBluetoothHeardDuringTheStopCounts() {
        val r = CarSweepRecorder(start)
        r.startStop(start + 5_000)
        r.add(listOf(contact(other, -90, start + 4_900), contact(tag, -50, start + 6_000, band = Band.WIFI)), CarStop.FRONT)
        assertTrue(!r.endStop(CarStop.FRONT))
        // Listening began again after a restart: what came before doesn't count.
        r.add(listOf(contact(other, -90, start + 7_000)), CarStop.FRONT)
        r.startStop(start + 8_000)
        assertTrue(!r.endStop(CarStop.FRONT))
    }

    @Test fun remembersAnAddressFromAnEarlierSweep() {
        val saved = sweep().result(emptyMap(), emptyList(), true, start).log!!
        val events = listOf(EventEntity(kind = CheckKinds.CAR, timestampMs = 77, detail = saved), EventEntity(kind = CheckKinds.ROOM, timestampMs = 99, detail = tag))
        assertEquals(77L, sweep().result(emptyMap(), events, true, start).items.single().earlierSweepMs)
    }

    @Test fun wifiGetsNoPlace() {
        val r = CarSweepRecorder(start)
        CarStop.entries.forEachIndexed { i, s -> r.add(listOf(contact(other, -40, start + i, band = Band.WIFI)), s); r.done += s }
        assertNull(r.result(emptyMap(), emptyList(), true, start).items.single().shape)
    }
}
