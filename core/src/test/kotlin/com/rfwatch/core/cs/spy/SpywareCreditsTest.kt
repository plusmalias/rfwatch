package com.rfwatch.core.cs.spy

import org.junit.Assert.assertTrue
import org.junit.Test

class SpywareCreditsTest {
    @Test fun everyListIsCreditedAndTheLicenceTextsComeLast() {
        val all = SpywareCredits.all()
        for (who in listOf("Echap", "Exodus Privacy", "App Manager", "GrapheneOS Auditor", "Universal Android Debloater", "AppVerifier", "microG"))
            assertTrue("no credit for $who", all.any { who in it })
        val mit = all.indexOf("MIT LICENCE")
        assertTrue(mit > all.indexOfFirst { "GrapheneOS Auditor" in it })
        assertTrue(all.drop(mit).any { "Permission is hereby granted" in it })
        assertTrue("shown as plain text", all.none { "**" in it || it.startsWith("## ") || it.isBlank() })
    }
}
