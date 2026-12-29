package com.rfwatch.app.scan.spy

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordFilesTest {
    @Test fun fileNameGivesNothingAway() =
        assertEquals("phone-record-2026-12-29-1405.html", RecordFiles.fileName(1_798_513_509_000L, ZoneId.of("Australia/Sydney")))
}
