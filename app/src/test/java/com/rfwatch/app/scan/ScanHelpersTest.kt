package com.rfwatch.app.scan

import com.rfwatch.core.cs.spy.PowerRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScanHelpersTest {

    @Test fun unavailableIntCellIdIsNotARealCell() {
        assertNull(cellIdOrNull(Int.MAX_VALUE))
        assertEquals(12_345L, cellIdOrNull(12_345))
    }

    @Test fun enabledServiceBelongsOnlyToItsOwnPackage() {
        val on = "com.example.android/.Reader:org.sample.app/org.sample.app.Service".split(':').mapNotNull(PowerRules::packageIn)
        assertEquals(listOf("com.example.android", "org.sample.app"), on)
        assertNull(PowerRules.packageIn(""))
    }
}
