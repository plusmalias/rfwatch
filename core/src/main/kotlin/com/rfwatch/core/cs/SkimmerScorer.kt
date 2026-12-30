package com.rfwatch.core.cs

import com.rfwatch.core.id.VendorDb

enum class SkimmerLevel { HIGH, MEDIUM, LOW }

data class SkimmerAssessment(
    val address: String,
    val name: String?,
    val score: Int,
    val level: SkimmerLevel,
    /** Each line is a signed point contribution with the reason, e.g. "+45 name 'HC-05' …". */
    val reasons: List<String>,
    val vendor: String?,
)

/**
 * Scores a device found by an on-demand Bluetooth search at a fuel pump / ATM for how closely it
 * matches the Bluetooth modules found in card skimmers.
 *
 * Basis: the Bluetana study (Bhaskar et al., "Please Pay Inside", USENIX Security 2019), 87 skimmers:
 * all had an uncategorised device class; 58 had a Roving Networks address and nearly all others an
 * HC-05/06 address made from a date (20:YY:MM); 59 kept the module's default name, 18 showed no name
 * and 4 posed as a mobile phone. Harmless products use the same modules and can look identical (45 of
 * 757 inspections had such a device and no skimmer), so HIGH means "have staff check it", not proof.
 * The study knew of no fuel-pump skimmer using a BLE module, so those never score above MEDIUM.
 */
object SkimmerScorer {

    private val MODULE_NAMES = listOf(
        Regex("^hc-?0[2-9]\\b", RegexOption.IGNORE_CASE) to "factory name of an HC-05/06 type serial module",
        Regex("^linvor$", RegexOption.IGNORE_CASE) to "factory name of early HC-06 modules",
        Regex("^bt0?4(-[ae])?$", RegexOption.IGNORE_CASE) to "factory name of BT04 serial modules",
        Regex("^jdy-3[0-4]", RegexOption.IGNORE_CASE) to "factory name of JDY-30/31 serial modules",
        Regex("^(rnbt|rn4[12]|firefly)-[0-9a-f]{4}$", RegexOption.IGNORE_CASE) to "factory name of a Roving Networks RN-41/42 module",
        Regex("^(spp-ca|bolutek|zs-040)$", RegexOption.IGNORE_CASE) to "factory name of a generic serial module",
    )
    private val BLE_MODULE_NAMES =
        Regex("^(hmsoft|(mlt-)?bt-?05(-a)?|at-09|cc41-a|hm-1[0-9]|jdy-(0[89]|1[0-9]|2[0-3]))\\b", RegexOption.IGNORE_CASE)
    private val GENERIC_SERIAL = Regex("(serial|spp|uart|bt-?module)", RegexOption.IGNORE_CASE)
    private val BENIGN_NAMES = Regex(
        "\\b(obd\\w*|elm327|vlink|vgate|car|printer|pos|scale|thermal|speaker|buds|watch|phone|tv|" +
            "tyro|ingenico|verifone|square|sumup|pax|eftpos|zebra|epson|clover|stripe|bambora|star)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val PHONE_NAMES = Regex("(phone|galaxy|\\bpixel\\b|samsung|huawei|xiaomi|redmi|oppo|nokia|motorola|\\bmoto\\b|oneplus)", RegexOption.IGNORE_CASE)

    private val MODULE_MAKER_OUIS = mapOf("98d331" to "Shenzhen Bolutek (HC-05/06 module maker)", "000666" to "Roving Networks (RN-41/42 module maker)")
    private val CLONE_PREFIXES = listOf(Regex("^98d3[0-9a-f]{2}"), Regex("^001403"), Regex("^002113"))
    /** HC-05/06 makers write the manufacturing date into the address: 20:YY:MM. Real makers own a few of the other 20:1x blocks. */
    private val DATE_PREFIX = Regex("^20(1[3-9]|2[0-9])(0[1-9]|1[0-2])")

    /** Major device classes from the Bluetooth Class of Device (bits 8–12). */
    private const val MAJOR_UNCATEGORIZED = 0x1F
    private const val MAJOR_MISC = 0x00
    private val EXCULPATORY_MAJORS = mapOf(
        0x01 to "computer",
        0x02 to "phone",
        0x04 to "audio/video",
        0x05 to "keyboard/mouse",
        0x06 to "imaging/printer",
        0x07 to "wearable",
    )

    /**
     * @param deviceClass the raw Class-of-Device value (null if unknown).
     * @param classicOnly true when the device was found by Classic discovery and is not a BLE device.
     * @param bleOnly true for a BLE-only device. It has no Class of Device, so a missing one means nothing.
     * @param paired true when this phone is paired with it, so it is most likely the person's own.
     */
    fun score(
        address: String, name: String?, deviceClass: Int?, rssi: Int, classicOnly: Boolean, bleOnly: Boolean = false, paired: Boolean = false,
    ): SkimmerAssessment {
        val reasons = ArrayList<String>()
        var score = 0
        var independentSignals = 0
        fun add(points: Int, why: String) { score += points; reasons += (if (points >= 0) "+$points " else "$points ") + why }

        val oui = address.filter { it.isLetterOrDigit() }.lowercase().take(6)
        val vendor = VendorDb.ouiVendor(address)
        val makerOui = MODULE_MAKER_OUIS[oui]
        val dateAddress = vendor == null && DATE_PREFIX.containsMatchIn(oui)
        val cloneAddress = CLONE_PREFIXES.any { it.containsMatchIn(oui) } && (vendor == null || !oui.startsWith("98d3"))
        val moduleAddress = makerOui != null || dateAddress || cloneAddress

        val trimmed = name?.trim().orEmpty()
        val moduleName = MODULE_NAMES.firstOrNull { it.first.containsMatchIn(trimmed) }
        val bleModuleName = BLE_MODULE_NAMES.containsMatchIn(trimmed)
        when {
            moduleName != null -> {
                independentSignals++
                add(45, "name \"$trimmed\" is the ${moduleName.second}. Skimmers have been found with names like this")
            }
            bleModuleName -> {
                independentSignals++
                add(45, "name \"$trimmed\" is the factory name of a cheap hobby Bluetooth module")
            }
            trimmed.isEmpty() -> add(10, "no name was heard (often just missed, but some skimmers show none)")
            GENERIC_SERIAL.containsMatchIn(trimmed) -> {
                independentSignals++
                add(25, "name \"$trimmed\" suggests a generic serial Bluetooth module")
            }
        }
        // A class of phone/computer already counts for it below; a phone never has a serial module's address.
        val major = deviceClass?.let { (it shr 8) and 0x1F }
        val posesAsPhone = moduleAddress && major !in EXCULPATORY_MAJORS && PHONE_NAMES.containsMatchIn(trimmed)
        if (posesAsPhone) {
            independentSignals++
            add(25, "named like a phone, but its address belongs to a serial module. Some skimmers were disguised this way")
        } else if (trimmed.isNotEmpty() && BENIGN_NAMES.containsMatchIn(trimmed) && moduleName == null && !bleModuleName) {
            add(-30, "name \"$trimmed\" looks like an ordinary product (OBD dongle, EFTPOS terminal, printer, audio, phone…)")
        }

        if (deviceClass != null && major != null) {
            when {
                major in EXCULPATORY_MAJORS -> add(-40, "device class says it is a ${EXCULPATORY_MAJORS[major]} (0x%06X)".format(deviceClass))
                bleOnly -> Unit
                major == MAJOR_UNCATEGORIZED || (major == MAJOR_MISC && deviceClass and 0x1FFC == 0) -> {
                    independentSignals++
                    add(20, "device class is uncategorised (0x%06X): it doesn't say what it is, like every skimmer in the main study".format(deviceClass))
                }
            }
        }

        when {
            makerOui != null -> {
                independentSignals++
                add(20, "address prefix ${address.take(8)} is registered to $makerOui")
            }
            dateAddress -> {
                independentSignals++
                add(20, "address starts with a date (${address.take(8)}), the way HC-05/06 modules are numbered")
            }
            cloneAddress -> {
                independentSignals++
                add(15, "address prefix ${address.take(8)} is a block commonly used by HC-05/06 clone modules (not registered to the module maker)")
            }
        }
        if (vendor != null && makerOui == null) reasons += "±0 address registered to $vendor"

        if (classicOnly) add(5, "Classic-only Bluetooth, like the modules found in skimmers")
        if (rssi >= -60) add(10, "very strong signal ($rssi dBm) — within a metre or two of you")
        else if (rssi >= -72) add(5, "strong signal ($rssi dBm) — close by")
        else if (moduleName != null || moduleAddress) reasons += "±0 weaker signal ($rssi dBm). It may be further away, or shut inside a metal case"
        if (paired) add(-60, "this phone is paired with it, so it is probably yours")

        val level = when {
            score >= 70 && independentSignals >= 2 && !bleOnly -> SkimmerLevel.HIGH
            score >= 45 -> SkimmerLevel.MEDIUM
            else -> SkimmerLevel.LOW
        }
        return SkimmerAssessment(address, name, score.coerceIn(0, 100), level, reasons, vendor)
    }
}
