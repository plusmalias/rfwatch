package com.rfwatch.app.ui.screens

/** Protect page lines for the camera finder and room sweep, read back from the event log. Null when never run. */
internal fun cameraHub(detail: String?, at: String): Verdict? = detail?.let { Verdict("Last check $at", VerdictTone.UNKNOWN) }

internal fun roomHub(detail: String?, at: String): Verdict? = detail?.let { Verdict("Last sweep $at", VerdictTone.UNKNOWN) }
