package com.rfwatch.app.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanHelpersTest {

    @Test fun unavailableIntCellIdIsNotARealCell() {
        assertNull(cellIdOrNull(Int.MAX_VALUE))
        assertEquals(12_345L, cellIdOrNull(12_345))
    }

    @Test fun enabledServiceBelongsOnlyToItsOwnPackage() {
        val setting = "com.example.android/.Reader:org.sample.app/org.sample.app.Service"
        assertTrue(hasEnabledComponent(setting, "com.example.android"))
        assertTrue(hasEnabledComponent(setting, "org.sample.app"))
        assertFalse(hasEnabledComponent(setting, "android"))
        assertFalse(hasEnabledComponent("", "android"))
    }
}
