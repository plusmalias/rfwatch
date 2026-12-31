package com.rfwatch.app.repo

import com.rfwatch.app.data.DeviceEntity
import com.rfwatch.app.data.ObservationEntity
import com.rfwatch.app.ui.screens.categoryOf
import com.rfwatch.core.detect.Category
import com.rfwatch.core.id.RemoteIdInfo
import com.rfwatch.core.map.Layer
import com.rfwatch.core.map.MapAgg
import com.rfwatch.core.map.MapItem
import com.rfwatch.core.model.Band

/**
 * A saved device as the Map shows it, or null when no place is known. [heard] is newest first.
 * It gets its category where the Devices tab does, so that every tab sorts it the same way. Only a drone that sends its own
 * position is always a drone, as on Radar: the advert saved last may have been one that doesn't say so.
 */
internal fun mapItemOf(d: DeviceEntity, heard: List<ObservationEntity>, live: LiveContact?, rid: RemoteIdInfo?): MapItem? {
    val layer = if (d.band == Band.WIFI.name) Layer.WIFI else Layer.BLE
    val label = d.nickname?.takeIf { it.isNotBlank() }
        ?: d.displayName?.takeIf { it.isNotBlank() && it != d.id }
        ?: d.model?.let { m -> d.brand?.takeIf { !m.contains(it, ignoreCase = true) }?.let { "$it $m" } ?: m }
        ?: d.brand?.let { "$it device" }
        ?: if (layer == Layer.WIFI) "(hidden network)" else "Unknown Bluetooth device"
    val adv = buildList {
        live?.txPower1m?.let { add("tx:$it") }
        d.wifiSecurity?.takeIf { it.isNotBlank() }?.let { add(it) }
        d.wifiBand?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (live?.phy?.isNotEmpty() == true && live.phy != "LE 1M") add(live.phy)
    }.joinToString(" · ")
    val detail = live?.detail?.takeIf { it.isNotBlank() } ?: d.category?.takeIf { it.isNotBlank() } ?: ""
    fun add(to: MapItem?, rssi: Int, lat: Double, lon: Double, atMs: Long, accuracyM: Double?) = MapAgg.merge(
        to, layer, d.id, label, d.kind.orEmpty(), d.brand, detail, rssi, lat, lon, atMs / 1000.0,
        accM = accuracyM ?: 15.0, adv = adv, exactLat = rid?.lat ?: 0.0, exactLon = rid?.lon ?: 0.0,
    )
    var item: MapItem? = null
    // Oldest first, for the position worked out from several hearings.
    for (o in heard.asReversed()) item = add(item, o.rssi, o.lat ?: continue, o.lon ?: continue, o.timestampMs, o.gpsAccuracyM)
    if (item == null) {
        item = add(null, d.lastRssi, rid?.lat ?: d.observedLat ?: return null, rid?.lon ?: d.observedLon ?: return null, d.lastSeenMs, d.observedAccuracyM)
    }
    return item.copy(known = if (rid != null) Category.DRONES else categoryOf(d))
}
