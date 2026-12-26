package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkimmerScorerTest {

    @Test fun classicHc05AtThePumpIsHigh() {
        val a = SkimmerScorer.score("98:D3:31:F5:12:34", "HC-05", 0x001F00, -58, classicOnly = true)
        assertEquals(SkimmerLevel.HIGH, a.level)
        assertTrue(a.reasons.any { it.contains("Bolutek") })
        assertTrue(a.reasons.any { it.contains("uncategorised") })
    }

    @Test fun cloneModuleWithDefaultNameIsAtLeastMedium() {
        val a = SkimmerScorer.score("20:16:04:11:22:33", "HC-06", null, -75, classicOnly = true)
        assertTrue(a.level != SkimmerLevel.LOW)
    }

    @Test fun phoneOrHeadphonesAreLow() {
        assertEquals(SkimmerLevel.LOW, SkimmerScorer.score("3C:2E:F9:11:22:33", "Jo's iPhone", 0x5A020C, -55, false).level)
        assertEquals(SkimmerLevel.LOW, SkimmerScorer.score("00:1B:66:11:22:33", "WH-1000XM4", 0x240404, -55, true).level)
    }

    @Test fun obdDongleWithModuleClassIsNotHigh() {
        val a = SkimmerScorer.score("00:1D:A5:11:22:33", "OBDII", 0x001F00, -60, true)
        assertTrue(a.level != SkimmerLevel.HIGH)
    }

    @Test fun eftposPrintersAndImagingClassAreLowAndWordBoundariesHold() {
        for (brand in listOf("Tyro CounterTop", "Ingenico iCMP", "Verifone V400m", "Square Reader", "SumUp", "PAX A920", "EFTPOS", "Zebra ZQ520", "Epson TM-T88", "Clover Flex", "Stripe M2", "Bambora", "Star TSP100")) {
            val a = SkimmerScorer.score("AA:BB:CC:11:22:33", brand, 0x001F00, -55, true)
            assertEquals("expected LOW for $brand", SkimmerLevel.LOW, a.level)
        }
        val imaging = SkimmerScorer.score("AA:BB:CC:11:22:33", "Device", 0x000680, -55, true)
        assertEquals(SkimmerLevel.LOW, imaging.level)
        // Word boundaries prevent "car" matching "CARD" or "star" matching "START".
        val cardReader = SkimmerScorer.score("AA:BB:CC:11:22:33", "CARD-SERIAL", 0x001F00, -55, true)
        assertTrue(cardReader.reasons.none { it.contains("looks like an ordinary product") })
    }
}
