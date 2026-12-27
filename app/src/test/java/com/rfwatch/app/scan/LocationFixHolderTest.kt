package com.rfwatch.app.scan

import com.rfwatch.core.model.GpsFix
import org.junit.Assert.assertEquals
import org.junit.Test

class LocationFixHolderTest {

    private var now = 0L
    private val holder = LocationFixHolder { now }
    private fun gps(lat: Double, acc: Double = 3.0) = GpsFix(lat, 0.0, acc, 0, provider = "gps")
    private fun net(lat: Double, acc: Double = 100.0) = GpsFix(lat, 0.0, acc, 0, provider = "network")

    @Test fun roughNetworkFixDoesNotReplaceFreshGps() {
        holder.update(gps(1.0)); now = 1_000
        holder.update(net(2.0))
        assertEquals(1.0, holder.current!!.lat, 0.0)
    }

    @Test fun networkFixUsedWhenGpsIsStale() {
        holder.update(gps(1.0)); now = 6_000
        holder.update(net(2.0))
        assertEquals(2.0, holder.current!!.lat, 0.0)
    }

    @Test fun networkFixUsedWithoutAnyGps() {
        holder.update(net(2.0))
        assertEquals(2.0, holder.current!!.lat, 0.0)
    }

    @Test fun moreAccurateNetworkFixStillWins() {
        holder.update(gps(1.0, acc = 40.0)); now = 1_000
        holder.update(net(2.0, acc = 15.0))
        assertEquals(2.0, holder.current!!.lat, 0.0)
    }

    @Test fun fixExpiresWhenLocationStopsArriving() {
        holder.update(gps(1.0)); now = 119_000
        assertEquals(1.0, holder.current!!.lat, 0.0)
        now = 121_000
        assertEquals(null, holder.current)
        holder.update(net(2.0))
        assertEquals(2.0, holder.current!!.lat, 0.0)
    }

    @Test fun newGpsAlwaysReplaces() {
        holder.update(net(2.0)); now = 500
        holder.update(gps(1.0, acc = 30.0))
        assertEquals(1.0, holder.current!!.lat, 0.0)
    }

    @Test fun repeatedFixStaysCurrentWithoutCountingAsFreshGps() {
        val fix = gps(1.0)
        holder.update(fix)
        for (t in 100_000L..500_000L step 100_000L) { now = t; holder.update(fix) }
        assertEquals(1.0, holder.current!!.lat, 0.0)
        now = 501_000
        holder.update(net(2.0, acc = 30.0))
        assertEquals(2.0, holder.current!!.lat, 0.0)
    }

    @Test fun onlyAFixThatAgreesConfirmsTheHeldPlace() {
        val held = gps(0.0, acc = 5.0)
        assertEquals(true, LocationFixHolder.confirms(held, 0.0008, 0.0, 100.0)) // ~89 m away, +/-100 m
        assertEquals(false, LocationFixHolder.confirms(held, 0.0020, 0.0, 100.0)) // ~222 m away
        assertEquals(false, LocationFixHolder.confirms(held, 0.0, 0.0, 1_500.0)) // agrees with a whole suburb
    }
}
