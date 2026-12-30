package com.rfwatch.core.cs.spy

import java.time.ZoneId
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A paired device as Android lists it. [address] stays in memory: only a salted hash of it is kept or shown. */
class SeenPaired(val address: String, val name: String?, val deviceClass: Int?)

/** [isNew]: not there at an earlier check. Kept as it was at first sight, so that a scan doesn't use it up before anyone looks. */
@Serializable
data class SavedPaired(val id: String, val firstSeenMs: Long, val isNew: Boolean, val mine: Boolean = false)

/** What RF Watch remembers about paired devices. No names and no addresses. */
@Serializable
data class PairedFile(
    /** Random and only on this phone. Without it nobody can try addresses until one gives the same [SavedPaired.id]. */
    val salt: String,
    val devices: List<SavedPaired> = emptyList(),
    /** Null: never looked, so there is nothing to compare with. */
    val firstCheckMs: Long? = null,
) {
    /**
     * After a check that found [seen]. A device that was unpaired is forgotten, so it is new when it comes back, unless the
     * owner said it is theirs.
     */
    fun checked(seen: List<SeenPaired>, nowMs: Long): PairedFile {
        val known = devices.associateBy { it.id }
        val here = seen.map { PairedRules.id(salt, it.address) }.distinct()
        return copy(
            devices = here.map { known[it] ?: SavedPaired(it, nowMs, isNew = firstCheckMs != null) } + devices.filter { it.mine && it.id !in here },
            firstCheckMs = firstCheckMs ?: nowMs,
        )
    }

    fun marked(id: String, mine: Boolean) = copy(devices = devices.map { if (it.id == id) it.copy(mine = mine) else it })

    /** [seen] for the screens, new ones first. Call it on what [checked] gave. */
    fun show(seen: List<SeenPaired>): List<PairedDevice> {
        val known = devices.associateBy { it.id }
        return seen.mapNotNull { s ->
            val d = known[PairedRules.id(salt, s.address)] ?: return@mapNotNull null
            PairedDevice(d.id, PairedRules.name(s.name), PairedRules.kind(s.deviceClass, s.name), d.firstSeenMs, d.isNew && !d.mine, d.mine)
        }.distinctBy { it.id }.sortedWith(compareBy<PairedDevice> { !it.isNew }.thenBy { it.mine }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.orEmpty() }.thenBy { it.id })
    }

    fun encode(): String = json.encodeToString(Envelope.serializer(), Envelope(VERSION, this))

    @Serializable
    private data class Envelope(val version: Int, val data: PairedFile)

    companion object {
        const val VERSION = 1
        const val UNREADABLE = "What RF Watch remembered about your paired devices can't be opened any more."
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        fun decode(text: String): Reading<PairedFile> = try {
            val root = json.parseToJsonElement(text).jsonObject
            if (root["version"]?.jsonPrimitive?.intOrNull != VERSION) Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
            else Reading.Read(json.decodeFromJsonElement<Envelope>(root).data)
        } catch (_: IllegalArgumentException) {
            Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, UNREADABLE)
        }
    }
}

object PairedRules {
    fun id(salt: String, address: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt.toByteArray(), "HmacSHA256")) }
        return mac.doFinal(address.uppercase(java.util.Locale.ROOT).toByteArray()).take(16).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
    }

    /** Whoever owns the device chose its name, so it is cleaned like an app's. Null when nothing readable is left. */
    fun name(raw: String?): String? = AppRules.name(raw, "").ifEmpty { null }

    /** By the numbers in Android's BluetoothClass.Device. A small tag has none, so only there its name decides. */
    fun kind(deviceClass: Int?, name: String? = null): PairedKind = when (deviceClass) {
        HANDS_FREE, CAR_AUDIO -> PairedKind.CAR
        HEADSET, HEADPHONES -> PairedKind.HEADPHONES
        LOUDSPEAKER, PORTABLE_AUDIO, HIFI -> PairedKind.SPEAKER
        WRIST_WATCH -> PairedKind.WATCH
        else -> when (deviceClass?.and(MAJOR)) {
            0x100 -> PairedKind.COMPUTER
            0x200 -> PairedKind.PHONE
            0x500 -> PairedKind.KEYBOARD_OR_MOUSE
            else -> if (name != null && TAG.containsMatchIn(name)) PairedKind.TRACKER else PairedKind.OTHER
        }
    }

    private const val MAJOR = 0x1F00
    private const val HEADSET = 0x404
    private const val HANDS_FREE = 0x408
    private const val LOUDSPEAKER = 0x414
    private const val HEADPHONES = 0x418
    private const val PORTABLE_AUDIO = 0x41C
    private const val CAR_AUDIO = 0x420
    private const val HIFI = 0x428
    private const val WRIST_WATCH = 0x704
    private val TAG = Regex("smart ?tag|airtag|\\btile\\b|chipolo", RegexOption.IGNORE_CASE)
}

/** Words for the paired devices page. */
object PairedWords {
    const val MEANING = "A paired device can connect without asking again. A car, headphones or a watch can often see calls and contacts, and a keyboard can type. " +
        "If you don't know one, you can remove it in the phone's Bluetooth settings."
    const val LIMITS = "The name and kind are what the device says about itself, so they can be wrong. " +
        "Devices signed in to your accounts instead of paired by Bluetooth aren't listed here."

    fun summary(r: Reading<List<PairedDevice>>): String = when (r) {
        is Reading.NotRead -> couldNot(r)
        is Reading.Read -> {
            val new = r.value.count { it.isNew }
            when {
                r.value.isEmpty() -> "No Bluetooth devices are paired with this phone"
                new > 0 -> "${devices(r.value.size)} paired, $new new"
                else -> "${devices(r.value.size)} paired"
            }
        }
    }

    fun couldNot(r: Reading.NotRead): String = "Couldn't check your paired devices. " + when (r.why) {
        WhyNot.BLUETOOTH_OFF -> "Bluetooth is off. Turn it on and look again."
        WhyNot.NEEDS_PERMISSION -> "RF Watch needs the Nearby devices permission for this."
        WhyNot.NOT_ON_THIS_PHONE -> "This phone has no Bluetooth that Android will show us."
        else -> "Try again in a moment."
    }

    /** Beside the list. [compared]: since when, or why not. Without this line, no "new" marks could pass for "none are new". */
    fun compared(compared: Reading<Long>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String = when (compared) {
        is Reading.Read ->
            if (compared.value > nowMs) "The phone's clock was changed since the first check. New devices are still marked."
            else "Devices paired since the first check, ${BackgroundWords.moment(compared.value, nowMs, zone)}, are marked as new."
        is Reading.NotRead -> when (compared.why) {
            WhyNot.FIRST_SCAN -> "There is nothing to compare with yet, so nothing is marked as new."
            WhyNot.NEEDS_PERMISSION -> "Remembering scans is switched off, so RF Watch can't tell which are new."
            else -> "RF Watch couldn't use what it remembered, so it can't be sure which are new. Marks you make now may not be kept."
        }
    }

    fun name(d: PairedDevice): String = d.name ?: "A device without a name"

    fun kind(k: PairedKind): String = when (k) {
        PairedKind.PHONE -> "Phone"
        PairedKind.COMPUTER -> "Computer"
        PairedKind.HEADPHONES -> "Headphones"
        PairedKind.SPEAKER -> "Speaker"
        PairedKind.CAR -> "Car or hands-free kit"
        PairedKind.WATCH -> "Watch"
        PairedKind.KEYBOARD_OR_MOUSE -> "Keyboard, mouse or controller"
        PairedKind.TRACKER -> "Tracker tag"
        PairedKind.OTHER -> "Kind not known"
    }

    /** The second line of a row. */
    fun line(d: PairedDevice, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val seen = if (d.firstSeenMs > nowMs) "When it was first seen isn't known, because the phone's clock was changed" else "First seen ${BackgroundWords.moment(d.firstSeenMs, nowMs, zone)}"
        return listOfNotNull(kind(d.kind), "New".takeIf { d.isNew }, "Yours".takeIf { d.mine }).joinToString(", ") + ". $seen."
    }

    private fun devices(n: Int) = if (n == 1) "1 device" else "$n devices"
}
