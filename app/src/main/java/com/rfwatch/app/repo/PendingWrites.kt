package com.rfwatch.app.repo

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.ObservationEntity

/**
 * Rows waiting for the next write-behind flush. A batch stays here until [written] confirms it, so
 * a failed write is retried by the next flush instead of being lost. Not thread-safe: ingest thread only.
 */
internal class PendingWrites(private val maxObservations: Int = 20_000) {

    class Batch(val devices: List<DeviceEntity>, val observations: List<ObservationEntity>) {
        val isEmpty get() = devices.isEmpty() && observations.isEmpty()
    }

    private val devices = LinkedHashMap<String, DeviceEntity>()
    private val observations = ArrayList<ObservationEntity>()

    fun put(device: DeviceEntity) { devices[device.id] = device }
    fun add(observation: ObservationEntity) { observations += observation }

    fun batch() = Batch(devices.values.toList(), observations.toList())

    /** Drops [batch]; anything added or changed since it was taken stays queued. */
    fun written(batch: Batch) {
        batch.devices.forEach { if (devices[it.id] === it) devices.remove(it.id) }
        observations.subList(0, batch.observations.size).clear()
    }

    /** After a failed write: bounds memory if the storage stays unwritable, dropping the oldest rows. */
    fun failed() {
        val excess = observations.size - maxObservations
        if (excess > 0) observations.subList(0, excess).clear()
    }

    fun clear() { devices.clear(); observations.clear() }
}
