package com.rfwatch.app.ui.screens

import com.rfwatch.core.cs.CameraCheckLog
import com.rfwatch.core.cs.CameraFind
import com.rfwatch.core.cs.InfraredTest
import com.rfwatch.core.cs.RoomGrade
import com.rfwatch.core.cs.RoomSignal
import com.rfwatch.core.cs.RoomSweepLog
import com.rfwatch.core.cs.RoomSweepResult
import com.rfwatch.core.cs.SpotFrame
import com.rfwatch.core.cs.SpotShape
import com.rfwatch.core.cs.SpotState
import com.rfwatch.core.cs.TorchTestResult
import com.rfwatch.core.cs.TrackedSpot

/*
 * Results of the camera finder and the room sweep. Neither is ever green: a phone can't show that a room has no camera.
 * The Protect page lines are read back from the event log and are null when the check was never run.
 */

internal fun cameraHub(detail: String?, at: String): Verdict? {
    detail ?: return null
    val s = CameraCheckLog.read(detail) ?: return Verdict("Last check $at: result can't be read. Check again", VerdictTone.WARN)
    return when (s.found) {
        CameraFind.CAMERA -> Verdict("$at: you found a camera. Tap for what to do", VerdictTone.DANGER)
        CameraFind.UNSURE -> Verdict("$at: you saw something to look at again", VerdictTone.WARN)
        CameraFind.NOTHING -> Verdict("$at: you saw nothing in ${s.looked} of ${s.places} places. One can be missed", VerdictTone.UNKNOWN)
    }
}

internal fun roomHub(detail: String?, at: String): Verdict? {
    detail ?: return null
    val s = RoomSweepLog.read(detail) ?: return Verdict("Last sweep $at: result can't be read. Sweep again", VerdictTone.WARN)
    val partly = if (s.complete) "" else ". Only partly checked"
    return when {
        s.cameras > 0 -> Verdict("$at: ${s.cameras} camera-like signal${plural(s.cameras)}$partly", if (s.close > 0) VerdictTone.DANGER else VerdictTone.WARN)
        s.toCheck > 0 -> Verdict("$at: ${s.toCheck} signal${plural(s.toCheck)} to check$partly", VerdictTone.WARN)
        !s.complete -> Verdict("$at: only partly checked. Sweep again", VerdictTone.WARN)
        s.mine > 0 -> Verdict("$at: nothing camera-like apart from ${s.mine} you marked as yours", VerdictTone.UNKNOWN)
        else -> Verdict("$at: no camera signals heard. Many cameras can't be heard", VerdictTone.UNKNOWN)
    }
}

/** What a finished sweep may say. [shown] are its signals without the [mine] ones marked as the person's own or trusted. */
internal fun roomVerdict(r: RoomSweepResult, shown: List<RoomSignal>, mine: Int = 0): Verdict {
    val cameras = shown.filter { it.grade == RoomGrade.CAMERA }
    val close = cameras.count { it.close }
    val check = shown.count { it.grade == RoomGrade.CHECK }
    val gap = if (r.complete) "" else " " + roomGap(r)
    return when {
        close > 0 -> Verdict("$close camera-like signal${plural(close)} close by. Use Hunt to walk to ${if (close == 1) "it" else "them"}.$gap", VerdictTone.DANGER)
        cameras.isNotEmpty() -> Verdict("${cameras.size} faint camera-like signal${plural(cameras.size)}. It may be next door or outside, so check with Hunt.$gap", VerdictTone.WARN)
        check > 0 -> Verdict("$check signal${plural(check)} to check. Most turn out to be routers or smart-home devices.$gap", VerdictTone.WARN)
        !r.complete -> Verdict("Not checked. ${roomGap(r)}", VerdictTone.WARN)
        mine > 0 -> Verdict("Nothing camera-like apart from $mine marked as yours or trusted, listed below. If you didn't mark ${if (mine == 1) "it" else "them"}, someone else did: check ${if (mine == 1) "it" else "them"}. Many cameras can't be heard by a phone.", VerdictTone.UNKNOWN)
        else -> Verdict("No camera signals heard. That doesn't mean there is no camera: many can't be heard by a phone. Look around with the hidden camera finder too.", VerdictTone.UNKNOWN)
    }
}

/** Why a sweep doesn't count as complete. */
internal fun roomGap(r: RoomSweepResult): String = when {
    r.clockMoved -> "The phone's clock changed during the sweep, so signals may have been missed. Sweep again."
    r.stoppedEarly -> "The sweep was stopped early, so there may be more. Sweep again for the full 2 minutes."
    !r.bleChecked && !r.wifiChecked -> "Too little Bluetooth and Wi-Fi could be heard. Check that Bluetooth, Wi-Fi, Location and monitoring are on, keep the screen on, then sweep again."
    !r.bleChecked -> "Bluetooth couldn't be heard for the whole sweep. Check that Bluetooth and monitoring are on, keep the screen on, then sweep again."
    !r.wifiChecked -> "Android gave too few fresh Wi-Fi lists. Check that Wi-Fi is on, wait 2 minutes, then sweep again."
    else -> ""
}

/** What to do now, by how far the sweep is. */
internal fun roomStep(elapsedMs: Long): String = when {
    elapsedMs < 20_000 -> "Stand in the middle of the room and hold the phone in front of you."
    elapsedMs < 80_000 -> "Walk slowly along the walls. Pause at sockets, shelves, the TV, smoke alarms and mirrors."
    else -> "Now the bed, the bathroom and any other corner you haven't been to."
}

private fun plural(n: Int) = if (n == 1) "" else "s"

internal enum class FinderMode(val label: String) { IR("In the dark: infrared"), LENS("With the torch: lens glints") }

internal enum class CameraState { STARTING, RUNNING, FAILED, NOT_ON_PHONE }

/** The infrared view needs a dark room: in daylight a small infrared light can't stand out. */
internal const val IR_MAX_BRIGHTNESS = 90

/** A lens glint must be well brighter than the rest of the picture. Above this there is no room left for that. */
internal const val LENS_MAX_BRIGHTNESS = 160

/** Whether this picture could have shown a hidden camera. Only such time counts as looking. */
internal fun pictureUsable(state: CameraState, blank: Boolean, mode: FinderMode, mean: Int, busy: Boolean = false, hasTorch: Boolean = true): Boolean =
    state == CameraState.RUNNING && !blank && !busy && (if (mode == FinderMode.LENS) hasTorch && mean <= LENS_MAX_BRIGHTNESS else mean <= IR_MAX_BRIGHTNESS)

/**
 * Infrared looking time and test result for the record. Time with a camera that failed the remote test is left out,
 * also when it was tested after looking.
 */
internal fun infraredLook(frontMs: Long, front: InfraredTest, backMs: Long, back: InfraredTest): Pair<Int, InfraredTest> {
    val f = if (front == InfraredTest.NOT_SEEN) 0L else frontMs
    val b = if (back == InfraredTest.NOT_SEEN) 0L else backMs
    val used = listOfNotNull(front.takeIf { f > 0 }, back.takeIf { b > 0 })
    val test = when {
        used.isEmpty() -> listOf(front, back).firstOrNull { it != InfraredTest.NOT_TRIED } ?: InfraredTest.NOT_TRIED
        InfraredTest.NOT_TRIED in used -> InfraredTest.NOT_TRIED // part of the time was with an untested camera
        else -> InfraredTest.SEEN
    }
    return ((f + b) / 1000).toInt() to test
}

/** A light that stays at one place on the screen for this long while the phone moves is a mark on the camera. */
internal const val STILL_ON_SCREEN_MS = 4_000L

/** The line under the picture. Nothing seen is never good news here, only "nothing in view". */
internal fun finderStatus(state: CameraState, blank: Boolean, mode: FinderMode, frame: SpotFrame?, spots: List<TrackedSpot>, infrared: InfraredTest): Verdict {
    val steady = spots.filter { it.state == SpotState.STEADY }
    return when {
        state == CameraState.NOT_ON_PHONE -> Verdict("This phone doesn't have the camera this view needs, so nothing is being checked. Try the other view.", VerdictTone.WARN)
        state == CameraState.FAILED -> Verdict("The camera isn't running, so nothing is being checked. Another app may be using it, or camera access is turned off.", VerdictTone.WARN)
        state == CameraState.STARTING || frame == null -> Verdict("Starting the camera…", VerdictTone.UNKNOWN)
        blank -> Verdict("The picture is completely black. If it stays black with a light on, camera access is turned off in Android's quick settings and nothing is being checked.", VerdictTone.WARN)
        mode == FinderMode.IR && frame.mean > IR_MAX_BRIGHTNESS -> Verdict("Too bright to see infrared. Turn the lights off and close the curtains.", VerdictTone.WARN)
        mode == FinderMode.LENS && frame.mean > LENS_MAX_BRIGHTNESS -> Verdict("Too bright here to see a glint. Dim the room, or point away from windows and lamps.", VerdictTone.WARN)
        frame.busy -> Verdict("Too many small lights to tell apart. Cover or switch off screens and string lights, or go closer to one thing at a time.", VerdictTone.WARN)
        steady.isNotEmpty() && steady.all { it.stillMs >= STILL_ON_SCREEN_MS } -> Verdict("This light isn't moving on the screen. Move the phone a little: if the circle stays put, it's a mark on this phone's camera. If it moves with the room, look closer.", VerdictTone.WARN)
        steady.any { it.blob.shape == SpotShape.CLUSTER } -> Verdict("A group of small steady lights, circled red. Night-vision cameras have a ring like this. Go and look at what's there.", VerdictTone.DANGER)
        steady.any { it.blob.shape == SpotShape.GLOW } -> Verdict("A steady round light, circled red. It may be a lamp, or infrared lights up close. Step back and look at what's there.", VerdictTone.WARN)
        steady.isNotEmpty() -> Verdict("${steady.size} small steady light${plural(steady.size)}, circled red. Go and look at what's there.", VerdictTone.DANGER)
        spots.any { it.state == SpotState.FLASHING } -> Verdict("A flashing or flickering light. Often a TV remote, router or alarm sensor, but a faint infrared light can flicker here too. Go and look at what it is.", VerdictTone.WARN)
        spots.isNotEmpty() -> Verdict("A light just appeared. Hold the phone steady for a second.", VerdictTone.UNKNOWN)
        mode == FinderMode.IR && infrared == InfraredTest.NOT_SEEN -> Verdict("Nothing in view, but this camera didn't show the remote's infrared. It may not show a night-vision camera either.", VerdictTone.WARN)
        frame.bigLights > 0 -> Verdict("Only large bright areas in view. A camera next to a lamp, window or screen can't be seen. Switch it off or cover it.", VerdictTone.UNKNOWN)
        else -> Verdict("No small lights in view right now. Move slowly.", VerdictTone.UNKNOWN)
    }
}

internal fun torchTestText(r: TorchTestResult?): String = when {
    r == null -> "Couldn't tell. Hold the phone still with the light in view, then try again."
    r.wentOut > 0 && r.stayedLit > 0 -> "${r.wentOut} went out with the torch: a reflection, like a lens, glass or metal. ${r.stayedLit} stayed lit: a light of its own."
    r.wentOut > 0 -> "It went out with the torch, so it's a reflection. That can be a camera lens, but also glass, a screw or shiny plastic. Look closely."
    else -> "It stayed lit without the torch, so it's a light of its own, not a lens glint. Check what it belongs to."
}
