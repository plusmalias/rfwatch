package com.rfwatch.core.cs.cell

/**
 * Maps common LTE EARFCN and 5G NR-ARFCN downlink channel numbers to human-readable
 * 3GPP band labels (e.g. "B28 · 700 MHz", "n78 · 3.5 GHz").
 */
object CellBand {
    fun describe(radio: RadioType, channel: Int?): String? {
        if (channel == null || channel < 0 || channel == Int.MAX_VALUE) return null
        return when (radio) {
            RadioType.LTE -> describeLteEarfcn(channel)
            RadioType.NR -> describeNrArfcn(channel)
            RadioType.GSM, RadioType.CDMA, RadioType.WCDMA, RadioType.UNKNOWN -> null
        }
    }

    private fun describeLteEarfcn(earfcn: Int): String? = when (earfcn) {
        in 0..599 -> "B1 · 2100 MHz"
        in 1200..1949 -> "B3 · 1800 MHz"
        in 2400..2649 -> "B5 · 850 MHz"
        in 2750..3449 -> "B7 · 2600 MHz"
        in 3450..3799 -> "B8 · 900 MHz"
        in 6150..6449 -> "B20 · 800 MHz"
        in 9210..9659 -> "B28 · 700 MHz"
        in 37750..38249 -> "B38 · 2600 MHz"
        in 38650..39649 -> "B40 · 2300 MHz"
        in 39650..41589 -> "B41 · 2500 MHz"
        in 66436..67335 -> "B66 · 1700/2100 MHz"
        in 68586..68935 -> "B71 · 600 MHz"
        else -> null
    }

    private fun describeNrArfcn(nrArfcn: Int): String? = when (nrArfcn) {
        in 151600..160600 -> "n28 · 700 MHz"
        in 173800..178800 -> "n5 · 850 MHz"
        in 185000..192000 -> "n8 · 900 MHz"
        in 361000..376000 -> "n3 · 1800 MHz"
        in 422000..434000 -> "n1 · 2100 MHz"
        // n7 (524000..538000) overlaps the upper edge of n41 (499200..537999); match n7 first.
        in 524000..538000 -> "n7 · 2600 MHz"
        in 499200..537999 -> "n41 · 2500 MHz"
        // n78 (620000..653333) is a subset of n77 (620000..680000); match n78 first.
        in 620000..653333 -> "n78 · 3.5 GHz"
        in 620000..680000 -> "n77 · 3.7 GHz"
        in 693334..733333 -> "n79 · 4.7 GHz"
        else -> null
    }
}

data class CellHistoryEntry(
    val radio: RadioType,
    val cellId: Long?,
    val areaCode: Int?,
    val pci: Int?,
    val channel: Int?,
    val signalDbm: Int,
    val timestampMs: Long,
)

data class CellHandover(
    val from: CellHistoryEntry,
    val to: CellHistoryEntry,
    val timestampMs: Long,
)
