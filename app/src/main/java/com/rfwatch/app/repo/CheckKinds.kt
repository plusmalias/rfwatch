package com.rfwatch.app.repo

/** Event-log kinds written by the checks on the Protect page. Saved rows use these names, so never rename one. */
object CheckKinds {
    const val SPYWARE = "STALKERWARE_SCAN"
    const val CAMERA = "CAMERA_CHECK"
    const val ROOM = "ROOM_SWEEP"
    const val SKIMMER = "SKIMMER_CHECK"
    const val ULTRASONIC = "ULTRASONIC_CHECK"
    const val MAGNETIC = "MAG_SWEEP"
    const val CAR = "CAR_SWEEP"

    val ALL = listOf(SPYWARE, CAMERA, ROOM, SKIMMER, ULTRASONIC, MAGNETIC, CAR)
}
