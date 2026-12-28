package com.rfwatch.app.repo

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.ObservationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingWritesTest {
    private fun device(id: String, own: Boolean = false) =
        DeviceEntity(id = id, band = "BLE", displayName = null, lastMac = id, firstSeenMs = 1, lastSeenMs = 2, lastRssi = -60, isOwnDevice = own)
    private fun obs(t: Long) = ObservationEntity(deviceId = "a", band = "BLE", rssi = -60, timestampMs = t)

    @Test fun batchThatWasNeverConfirmedIsOfferedAgain() {
        val p = PendingWrites()
        p.put(device("a", own = true)); p.add(obs(1))
        p.batch(); p.failed()
        val again = p.batch()
        assertTrue(again.devices.single().isOwnDevice)
        assertEquals(1, again.observations.size)
    }

    @Test fun changesMadeDuringAWriteStayQueued() {
        val p = PendingWrites()
        p.put(device("a")); p.put(device("b")); p.add(obs(1))
        val batch = p.batch()
        p.put(device("a", own = true)); p.add(obs(2))
        p.written(batch)
        val rest = p.batch()
        assertEquals(listOf("a"), rest.devices.map { it.id })
        assertTrue(rest.devices.single().isOwnDevice)
        assertEquals(listOf(2L), rest.observations.map { it.timestampMs })
    }

    @Test fun failedWritesKeepOnlyTheNewestObservations() {
        val p = PendingWrites(maxObservations = 2)
        (1L..4L).forEach { p.add(obs(it)) }
        p.failed()
        assertEquals(listOf(3L, 4L), p.batch().observations.map { it.timestampMs })
    }
}
