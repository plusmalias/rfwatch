package com.rfwatch.core.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CategoryTest {
    /** Kinds built from variables or outside a Finding(...) call, which the source scan below can't see. */
    private val known = listOf("gov_radio", "vhf_radio", "uhf_cb", "cell_sim", "follower", "fpv_video", "camera_analog", "camera_wifi",
        "cell_narrow", "cell_uplink", "tracker_burst", "rf_jammer", "rx_artefact")

    /** Every kind passed to Finding("key", "kind", ...) or Finding(..., kind = "...") anywhere in the code. */
    private fun scanned(): Set<String> {
        val call = Regex("""Finding\(""")
        val kind = Regex("""(?:kind\s*=\s*"|"\s*,\s*")([a-z][a-z0-9_]+)"\s*,""")
        val out = HashSet<String>()
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val s = f.readText()
            for (m in call.findAll(s)) kind.find(s.substring(m.range.last, minOf(s.length, m.range.last + 180)))?.let { out += it.groupValues[1] }
        }
        return out
    }

    @Test fun everyEmittedKindHasARealCategory() {
        val kinds = scanned()
        assertTrue("source scan found too few kinds: $kinds", kinds.size >= 3)
        for (k in kinds + known) assertNotEquals("kind '$k' has no category", Category.OTHER, Category.of(k))
    }

    @Test fun categoriesAreStrict() {
        assertEquals(Category.VHF, Category.of("vhf_radio"))
        assertEquals(Category.UHF_CB, Category.of("uhf_cb"))
        assertEquals(Category.FAKE_CELLS, Category.of("cell_sim"))
        assertEquals(Category.UPLINKS, Category.of("cell_uplink"))
        assertEquals(Category.JAMMING, Category.of("rf_jammer"))
        assertEquals(Category.GLASSES, Category.of("camera_glasses"))
        assertEquals("police radio keeps its emergency alerts", Tile.POLICE, Category.of("gov_radio").tile)
    }

    @Test fun deviceGroupsMapToCategories() {
        assertEquals(Category.PHONES, Category.ofGroup("Phones & tablets"))
        assertEquals(Category.TRACKERS, Category.ofGroup("Trackers"))
        assertEquals(Category.UNNAMED, Category.ofGroup("Unnamed"))
        assertEquals(Category.UNNAMED, Category.ofGroup(""))
    }

    @Test fun labelsAreUniqueAndTilesFit() {
        assertEquals(Category.entries.size, Category.entries.map { it.short }.toSet().size)
        assertEquals(Category.entries.size, Category.entries.map { it.title }.toSet().size)
        assertTrue(Tile.tiles.all { it.short.length <= 8 })
    }

    @Test fun signalTierSeparatesPassiveHintsFromAlerts() {
        val nonAlertNeighborCategories = listOf(
            Category.CAMERAS, Category.GLASSES, Category.FLEET,
            Category.AMBULANCE, Category.FIRE_RESCUE, Category.EMERGENCY,
            Category.VHF, Category.UHF_CB, Category.NEW_CELLS, Category.UPLINKS,
        )
        for (c in nonAlertNeighborCategories) {
            assertNotEquals("${c.name} should not be SignalTier.ALERT", SignalTier.ALERT, c.tier)
            assertTrue("${c.name} preserves legacy threat=true", c.threat)
        }
        val activeAlerts = listOf(
            Category.TRACKERS, Category.FOLLOWERS, Category.DRONES,
            Category.POLICE, Category.HACKING, Category.FAKE_CELLS, Category.JAMMING,
        )
        for (c in activeAlerts) {
            assertEquals("${c.name} should be SignalTier.ALERT", SignalTier.ALERT, c.tier)
        }
        for (c in Category.entries.filter { !it.threat }) {
            assertEquals("${c.name} should default to SignalTier.HINT", SignalTier.HINT, c.tier)
        }
    }
}
