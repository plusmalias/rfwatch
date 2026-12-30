package com.rfwatch.core.cs

import com.rfwatch.core.id.DeviceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarSweepTest {
    private val address = "C0:00:00:00:00:01"

    private fun at(vararg r: Pair<CarStop, Int?>) = r.associate { (stop, rssi) -> stop to (rssi?.let { v -> List(5) { v } } ?: emptyList()) }

    @Test fun trackerIsRedUnlessItSaysItsOwnerIsNear() {
        fun c(state: TrackerState?) = CarSweep.concern(DeviceKind.TRACKER, true, state, -95)
        assertEquals(CarConcern.TRACKER, c(TrackerState.SEPARATED))
        assertEquals(CarConcern.TRACKER, c(TrackerState.UNKNOWN))
        assertEquals(CarConcern.TRACKER, c(null))
        assertEquals(CarConcern.TRACKER_OWNER_NEAR, c(TrackerState.NEARBY))
    }

    @Test fun gpsUnitsCountAtAnyStrengthAndUnknownOnesOnlyWhenStrong() {
        assertEquals(CarConcern.GPS, CarSweep.concern(DeviceKind.FLEET, false, null, -95))
        assertEquals(CarConcern.UNKNOWN_STRONG, CarSweep.concern(DeviceKind.UNKNOWN, false, null, -70))
        assertNull(CarSweep.concern(DeviceKind.UNKNOWN, false, null, -71))
        // A home-made tracker can use a chip that is also in cameras.
        assertEquals(CarConcern.UNKNOWN_STRONG, CarSweep.concern(DeviceKind.CAMERA_IOT, false, null, -40))
        assertNull(CarSweep.concern(DeviceKind.CAMERA_IOT, false, null, -71))
        assertNull(CarSweep.concern(DeviceKind.VEHICLE, false, null, -40)) // tyre sensors, the car itself
    }

    @Test fun readsTheOwnerStateFromTheRawAdvert() {
        val separated = "1EFF4C0012191000" + "00".repeat(23)
        assertEquals(TrackerState.SEPARATED, CarSweep.trackerState(separated, address))
        assertEquals(TrackerState.NEARBY, CarSweep.trackerState("07FF4C0012021000", address))
        assertNull(CarSweep.trackerState(null, address))
        assertNull(CarSweep.trackerState("", address))
        assertNull(CarSweep.trackerState("ABC", address))
        assertNull(CarSweep.trackerState("ZZZZ", address))
        assertNull(CarSweep.trackerState("020106", address))
    }

    @Test fun aSignalThatFadesFromOnePlaceIsStrongestThere() {
        val r = at(CarStop.AWAY to -90, CarStop.FRONT to -84, CarStop.RIGHT to -74, CarStop.BACK to -58, CarStop.LEFT to -75, CarStop.INSIDE to -72)
        assertEquals(CarShape.StrongestAt(CarStop.BACK), CarSweep.shape(r))
    }

    @Test fun aSignalThatNeverChangesMovesWithThePerson() {
        val r = at(CarStop.AWAY to -60, CarStop.FRONT to -62, CarStop.RIGHT to -59, CarStop.BACK to -61, CarStop.LEFT to -63)
        assertEquals(CarShape.SameEverywhere, CarSweep.shape(r))
        // Without the stop away from the car, the same readings could come from the middle of the car.
        assertEquals(CarShape.NoClearPlace, CarSweep.shape(r - CarStop.AWAY))
    }

    @Test fun aSignalStrongerAwayIsSaidToBe() {
        assertEquals(CarShape.StrongerAway, CarSweep.shape(at(CarStop.AWAY to -60, CarStop.FRONT to -75, CarStop.BACK to -80)))
        assertEquals(CarShape.StrongerAway, CarSweep.shape(at(CarStop.AWAY to -60, CarStop.FRONT to null)))
    }

    @Test fun fewReadingsBesideTheCarAreNotSilence() {
        val away = CarStop.AWAY to List(3) { -92 }
        assertEquals(CarShape.TooFew, CarSweep.shape(mapOf(away, CarStop.FRONT to listOf(-50, -50), CarStop.BACK to emptyList())))
        assertEquals(CarShape.TooFew, CarSweep.shape(mapOf(away))) // no place on the car was done
        assertEquals(CarShape.StrongerAway, CarSweep.shape(mapOf(away, CarStop.FRONT to emptyList(), CarStop.BACK to emptyList())))
    }

    @Test fun oneStopNeedsSilenceElsewhereToMeanAnything() {
        assertEquals(CarShape.OnlyAt(CarStop.LEFT), CarSweep.shape(at(CarStop.FRONT to null, CarStop.BACK to null, CarStop.LEFT to -80)))
        assertEquals(CarShape.TooFew, CarSweep.shape(at(CarStop.FRONT to null, CarStop.LEFT to -80)))
        assertEquals(CarShape.TooFew, CarSweep.shape(mapOf(CarStop.FRONT to listOf(-60, -61), CarStop.BACK to emptyList(), CarStop.LEFT to List(4) { -80 })))
        assertEquals(CarShape.TooFew, CarSweep.shape(emptyMap()))
        val alsoAway = mapOf(CarStop.AWAY to listOf(-85), CarStop.FRONT to emptyList(), CarStop.BACK to emptyList(), CarStop.LEFT to List(4) { -80 })
        assertEquals(CarShape.TooFew, CarSweep.shape(alsoAway))
    }

    @Test fun oneLoudReadingDoesNotMakeAPlaceStrongest() {
        val r = at(CarStop.FRONT to -75, CarStop.RIGHT to -76, CarStop.BACK to -74).toMutableMap()
        r[CarStop.LEFT] = listOf(-75, -76, -75, -45, -76)
        assertEquals(CarShape.NoClearPlace, CarSweep.shape(r))
    }
}
