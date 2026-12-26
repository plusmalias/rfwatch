package com.rfwatch.core.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AlertsTest {

    @Test fun alertPhrasesUseNeutralPlayFriendlyWording() {
        assertEquals(
            "Unusual cellular network parameter change",
            AlertPhrasing.phrase(AlertType.IMSI_CATCHER, null, 0.0),
        )
        assertEquals(
            "Unusual burst of Bluetooth advertising packets",
            AlertPhrasing.phrase(AlertType.BLE_SPAM, null, 0.0),
        )
        assertEquals(
            "Known RF/development tool signature nearby",
            AlertPhrasing.phrase(AlertType.ATTACK_TOOL, null, 0.0),
        )
        assertEquals(
            "Persistent nearby signal seen across multiple locations",
            AlertPhrasing.phrase(AlertType.POSSIBLE_FOLLOWER, null, 0.0),
        )
        assertEquals(
            "Possible emergency/fleet equipment seen across multiple locations",
            AlertPhrasing.phrase(AlertType.LAW_VEHICLE_FOLLOWING, null, 0.0),
        )
        assertEquals(
            "Generic UART-style Bluetooth module signature nearby",
            AlertPhrasing.phrase(AlertType.SKIMMER_SUSPECTED, null, 0.0),
        )
        assertEquals(
            "App with elevated background monitoring permissions found",
            AlertPhrasing.phrase(AlertType.STALKERWARE, null, 0.0),
        )
        assertEquals(
            "Unrecognized stationary radio signature during sweep",
            AlertPhrasing.phrase(AlertType.SWEEP_HIT, null, 0.0),
        )
    }

    @Test fun noAlertPhraseContainsAccusatoryTerms() {
        val banned = listOf(
            "surveillance device found",
            "imsi catcher",
            "hacking tool",
            "spam attack",
            "card skimmer",
            "stalkerware",
            "travelling with you",
        )
        for (type in AlertType.entries) {
            val lower = AlertPhrasing.phrase(type, null, 0.0).lowercase()
            for (term in banned) {
                assertFalse("${type.name} phrase contains '$term': $lower", term in lower)
            }
        }
    }
}
