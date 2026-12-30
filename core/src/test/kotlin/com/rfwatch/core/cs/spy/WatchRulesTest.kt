package com.rfwatch.core.cs.spy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WatchRulesTest {
    private val t0 = 1_760_000_000_000L
    private val day = 24 * 3600_000L

    private fun app(pkg: String, cert: String? = "AA", system: Boolean = false, vararg on: Power) = AppProfile(
        packageName = pkg, label = "L$pkg", isSystem = system, certSha256 = listOfNotNull(cert), install = InstallInfo(InstallSource.PLAY, null, t0, t0),
        requested = setOf("x"), powers = Power.entries.associateWith { if (it in on) PowerState.ON else PowerState.OFF },
    )
    private fun snap(vararg apps: AppProfile, system: String = "b1") = ScanSnapshot.of(apps.toList(), emptyList(), t0, 1, system)
    private fun daily(old: ScanSnapshot, vararg now: AppProfile, system: String = "b1", listed: (AppProfile) -> Boolean = { false }) =
        WatchRules.daily(ScanDiff.diff(old, snap(*now, system = system)), now.toList(), listed).map { it.key }
    private fun finding(kind: WatchKind, pkg: String) = WatchFinding(WatchKey(kind, pkg), pkg)

    @Test fun `a service is the same one however it is written`() {
        assertEquals(setOf("a.b/a.b.Read", "c.d/x.Y"), WatchRules.components("a.b/.Read:c.d/x.Y"))
        assertEquals(WatchRules.components("a.b/.Read:c.d/x.Y"), WatchRules.components(" c.d/x.Y : a.b/a.b.Read::"))
        assertEquals(emptySet(), WatchRules.components(null))
        assertEquals(emptySet(), WatchRules.components("null:/x:a.b/"))
    }

    @Test fun `only a key that neither side knows is a new signer`() {
        assertTrue(ScanDiff.newSigner(listOf("AA"), listOf("BB")))
        assertFalse(ScanDiff.newSigner(listOf("AA"), listOf("BB", "AA")), "signed off by the old key")
        assertFalse(ScanDiff.newSigner(listOf("AA"), emptyList()), "not read")
        assertFalse(ScanDiff.newSigner(emptyList(), listOf("AA")), "not known before")
    }

    @Test fun `every power is found back by its words`() {
        for (p in Power.entries) assertEquals(p, ScanDiff.powerFor(ScanDiff.wordsFor(p)))
    }

    @Test fun `the daily check names apps, signatures, icons and special powers`() {
        val old = snap(app("a"), app("b"), app("c"), app("d"), app("gone"))
        assertEquals(
            setOf(
                WatchKey(WatchKind.ACCESSIBILITY_ON, "a"), WatchKey(WatchKind.POWER_ON, "a", Power.OVERLAY), WatchKey(WatchKind.NEW_SIGNER, "b"),
                WatchKey(WatchKind.ICON_GONE, "c"), WatchKey(WatchKind.NOTIFICATIONS_ON, "d"), WatchKey(WatchKind.APP_REMOVED, "gone"),
                WatchKey(WatchKind.APP_ADDED, "new"), WatchKey(WatchKind.ON_THE_LIST, "new"), WatchKey(WatchKind.POWER_ON, "new", Power.DEVICE_ADMIN),
            ),
            daily(
                old, app("a", on = arrayOf(Power.ACCESSIBILITY, Power.OVERLAY, Power.BROWSER)), app("b", "BB"), app("c").copy(icon = IconState.NONE),
                app("d", on = arrayOf(Power.NOTIFICATIONS)), app("new", on = arrayOf(Power.DEVICE_ADMIN)), listed = { it.packageName == "new" },
            ).toSet(),
        )
    }

    @Test fun `switching off, and what a system update brings, is no news`() {
        val old = snap(app("a", on = arrayOf(Power.ACCESSIBILITY, Power.NOTIFICATIONS)), app("s", system = true))
        assertEquals(emptyList(), daily(old, app("a"), app("s", system = true, on = arrayOf(Power.OVERLAY)), app("s2", system = true), system = "b2"))
    }

    @Test fun `a told change stays told while it is there or unread, and may be told again once it was gone`() {
        val a11y = finding(WatchKind.ACCESSIBILITY_ON, "a")
        val file = WatchFile().telling(listOf(a11y), t0)
        fun left(found: List<WatchFinding>, app: AppProfile, before: Set<WatchKey> = file.told) =
            WatchRules.stillTold(file, before, found, listOf(app), iconsRead = true).told
        assertEquals(file.told, left(listOf(a11y), app("a", on = arrayOf(Power.ACCESSIBILITY))))
        assertEquals(file.told, left(emptyList(), app("a").copy(powers = emptyMap())), "not read today")
        assertEquals(emptySet(), left(emptyList(), app("a")))
        assertEquals(file.told, left(emptyList(), app("a"), before = emptySet()), "told while the comparison ran")
    }

    @Test fun `notes are kept 90 days and at most 300, and the telling ones outlast ordinary installs`() {
        var file = WatchFile().telling(listOf(finding(WatchKind.ON_THE_LIST, "bad")), t0)
        for (i in 1..400) file = file.telling(listOf(finding(WatchKind.APP_ADDED, "p$i")), t0 + i)
        assertEquals(WatchFile.MAX_NOTES, file.notes.size)
        assertEquals("p400", file.notes.first().packageName)
        assertEquals("bad", file.notes.last().packageName)
        assertEquals(emptyList(), file.recent(t0 + 400 + 90 * day))
        assertTrue(WatchKey(WatchKind.ON_THE_LIST, "bad") in file.telling(emptyList(), t0 + 100 * day).told, "or the daily check would tell it again")
    }

    @Test fun `the file reads back, and a strange one is not taken for an empty one`() {
        val file = WatchFile(accessibility = setOf("a/a.B"), comparedMs = 5).telling(listOf(WatchFinding(WatchKey(WatchKind.POWER_ON, "a", Power.VPN), null)), t0)
        assertEquals(Reading.Read(file), WatchFile.decode(file.encode()))
        for (bad in listOf("", "{}", "not json", """{"version":99,"data":{}}""", """{"version":1}""", "[]")) assertIs<Reading.NotRead>(WatchFile.decode(bad), bad)
    }
}
