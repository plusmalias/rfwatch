package com.rfwatch.core.cs

enum class CameraFind(internal val saved: String) { NOTHING("nothing seen"), UNSURE("something unclear"), CAMERA("a camera found") }

/** Whether the person saw a TV remote's infrared through this phone's camera. */
enum class InfraredTest(internal val saved: String) {
    NOT_TRIED("infrared not tested"), SEEN("infrared seen in test"), NOT_SEEN("infrared not seen in test")
}

/** One finished look round a room with the phone's camera. The seconds only count while the picture could show something. */
data class CameraCheck(
    val found: CameraFind, val looked: Set<Int>, val irSeconds: Int, val lensSeconds: Int, val infrared: InfraredTest, val note: String = "",
) {
    /** "Nothing seen" needs a real look; something that was seen is always worth saving. */
    val canSave: Boolean get() = found != CameraFind.NOTHING || (looked.isNotEmpty() && irSeconds + lensSeconds >= MIN_SECONDS)

    companion object {
        const val MIN_SECONDS = 20
        /** Everyday things cameras are sold inside, or that give one a view of a bed or bathroom. */
        val PLACES = listOf(
            "Smoke alarm and ceiling", "Clock, radio or speaker", "Chargers, sockets and power strips", "TV and boxes near it",
            "Mirrors and picture frames", "Lamps and light fittings", "Air vents and wall holes", "Shelves, plants, toys and books",
            "Bathroom: fan, shower, hooks, bottles",
        )
    }
}

/** The saved line of a camera check and its reader. The note is free text, so only the fixed start is read back. */
object CameraCheckLog {
    data class Saved(val found: CameraFind, val looked: Int, val places: Int)

    fun line(c: CameraCheck): String = buildString {
        append("Camera check: ${c.found.saved}, ${c.looked.size} of ${CameraCheck.PLACES.size} places looked at. ")
        append("Infrared view ${c.irSeconds} s (${c.infrared.saved}), lens view ${c.lensSeconds} s.")
        val missed = CameraCheck.PLACES.filterIndexed { i, _ -> i !in c.looked }
        if (missed.isNotEmpty()) append(" Not looked at: ${missed.joinToString("; ")}.")
        val note = c.note.replace(Regex("\\p{Cntrl}+"), " ").trim().take(300)
        if (note.isNotEmpty()) append(" Note: $note")
    }

    fun read(detail: String): Saved? {
        val (found, looked, places) = START.find(detail)?.destructured ?: return null
        return Saved(
            CameraFind.entries.first { it.saved == found }, looked.toIntOrNull() ?: return null, places.toIntOrNull() ?: return null,
        )
    }

    private val START = Regex("^Camera check: (${CameraFind.entries.joinToString("|") { it.saved }}), (\\d+) of (\\d+) places looked at\\.")
}
