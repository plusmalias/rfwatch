package com.rfwatch.core.cs.spy

import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PairedDevicesTest {
    private val t0 = 1_760_000_000_000L
    private val day = 24 * 3600_000L
    private val car = SeenPaired("00:00:5E:00:53:01", "My car", 0x420)
    private val buds = SeenPaired("00:00:5E:00:53:02", "Buds", 0x418)
    private val file = PairedFile("salt")
    private fun PairedFile.new(vararg s: SeenPaired) = show(s.toList()).filter { it.isNew }.map { it.name }

    @Test fun `nothing is new at the first check`() {
        val f = file.checked(listOf(car, buds), t0)
        assertEquals(emptyList(), f.new(car, buds))
        assertEquals(t0, f.firstCheckMs)
    }

    @Test fun `none paired at the first check still makes the next one new`() {
        assertEquals(listOf<String?>("My car"), file.checked(emptyList(), t0).checked(listOf(car), t0 + day).new(car))
    }

    @Test fun `a new one stays new at later checks until it is marked`() {
        var f = file.checked(listOf(car), t0).checked(listOf(car, buds), t0 + day)
        repeat(5) { f = f.checked(listOf(car, buds), t0 + (2 + it) * day) }
        val shown = f.show(listOf(car, buds))
        assertEquals("Buds", shown.first().name, "new ones first")
        assertTrue(shown.first().isNew)
        assertEquals(t0 + day, shown.first().firstSeenMs)
        val marked = f.marked(shown.first().id, true)
        assertEquals(emptyList(), marked.new(car, buds))
        assertEquals(listOf<String?>("Buds"), marked.marked(shown.first().id, false).new(car, buds))
    }

    @Test fun `one that was unpaired is new again and one of yours is not`() {
        val both = file.checked(listOf(car, buds), t0)
        val f = both.marked(PairedRules.id("salt", car.address), true).checked(emptyList(), t0 + day).checked(listOf(car, buds), t0 + 2 * day)
        assertEquals(listOf<String?>("Buds"), f.new(car, buds))
        assertTrue(f.show(listOf(car)).single().mine)
    }

    @Test fun `a clock set back hides no new device`() {
        val f = file.checked(listOf(car), t0).checked(listOf(car, buds), t0 - 400 * day)
        assertEquals(listOf<String?>("Buds"), f.new(car, buds))
        assertTrue("clock was changed" in PairedWords.line(f.show(listOf(car)).single(), t0 - 400 * day, ZoneOffset.UTC))
    }

    @Test fun `the address and the name are nowhere in what is kept`() {
        val f = file.checked(listOf(car), t0)
        for (part in listOf(car.address, "5E:00", "My car")) assertFalse(part.lowercase() in f.encode().lowercase())
        assertFalse(car.address in f.show(listOf(car)).toString())
        assertNotEquals(PairedRules.id("salt", car.address), PairedRules.id("other", car.address))
        assertEquals(PairedRules.id("salt", "aa:bb"), PairedRules.id("salt", "AA:BB"))
        assertEquals(f, assertIs<Reading.Read<PairedFile>>(PairedFile.decode(f.encode())).value)
    }

    @Test fun `a damaged or newer file is not an empty one`() {
        for (bad in listOf("", "{}", "null", "[]", """{"version":2,"data":{"salt":"x"}}""", """{"version":1}"""))
            assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, assertIs<Reading.NotRead>(PairedFile.decode(bad), bad).why)
    }

    @Test fun `the kind comes from what the device says`() {
        assertEquals(PairedKind.CAR, PairedRules.kind(0x408))
        assertEquals(PairedKind.HEADPHONES, PairedRules.kind(0x404))
        assertEquals(PairedKind.SPEAKER, PairedRules.kind(0x414))
        assertEquals(PairedKind.WATCH, PairedRules.kind(0x704))
        assertEquals(PairedKind.PHONE, PairedRules.kind(0x20C))
        assertEquals(PairedKind.COMPUTER, PairedRules.kind(0x10C))
        assertEquals(PairedKind.KEYBOARD_OR_MOUSE, PairedRules.kind(0x540))
        assertEquals(PairedKind.TRACKER, PairedRules.kind(0x1F00, "Smart Tag"))
        assertEquals(PairedKind.PHONE, PairedRules.kind(0x20C, "AirTag"), "a name can't turn a phone into a tag")
        assertEquals(PairedKind.OTHER, PairedRules.kind(null, "Reptiles"))
    }

    @Test fun `a hostile name can't take over the screen`() {
        assertNull(PairedRules.name(null))
        assertNull(PairedRules.name("\u202E \n"))
        assertEquals("a b", PairedRules.name("a\n\n\u202Eb"))
        assertTrue(PairedRules.name("x".repeat(5000))!!.length < 200)
    }

    @Test fun `couldn't check never reads as none`() {
        for (why in WhyNot.entries) {
            val said = PairedWords.summary(Reading.NotRead(why))
            assertTrue(said.startsWith("Couldn't check"), said)
            assertFalse("No Bluetooth devices" in said)
        }
        assertEquals("No Bluetooth devices are paired with this phone", PairedWords.summary(Reading.Read(emptyList())))
        val f = file.checked(listOf(car), t0).checked(listOf(car, buds), t0 + day)
        assertEquals("2 devices paired, 1 new", PairedWords.summary(Reading.Read(f.show(listOf(car, buds)))))
        assertTrue("can't tell which are new" in PairedWords.compared(Reading.NotRead(WhyNot.NEEDS_PERMISSION), t0))
    }
}
