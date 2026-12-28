package com.rfwatch.app.alerts

import com.rfwatch.core.alerts.AlertType
import com.rfwatch.core.id.Makers
import com.rfwatch.core.rules.DeviceFacts
import com.rfwatch.core.rules.RuleEngine
import com.rfwatch.core.rules.RulePacks
import com.rfwatch.core.rules.Threat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertRulesTest {
    private val engine = RuleEngine(RulePacks.loadBuiltin())

    private fun choose(ssid: String?, mac: String = "02:00:00:00:00:01", rssi: Int = -60, own: Boolean = false) =
        deviceAlertType(engine.evaluate(DeviceFacts(mac, ssid, null)), "PRIORITY", rssi, trackerAlertConfirmed = false, ownAlertPath = own)

    @Test fun matchWithItsOwnAlertDoesNotAlsoRaiseThePriorityAlertEveryMinute() {
        // A police body camera known only to the fingerprint database: no rule hit, class PRIORITY. The same goes for a
        // drone known only by maker or name, which is listed and logged but by design raises no alert at all.
        assertNull(choose(null, own = true))
        // An attack tool from the rule pack.
        assertNull(choose("Pineapple_1234", own = true))
        // Camera glasses and plate readers have no other alert.
        assertEquals(AlertType.PRIORITY_NEARBY, choose(null))
    }

    @Test fun onlySpyCamHotspotsAlertFromFarAway() {
        val hikvision = "00:BC:99:00:00:01"
        assertNull("a neighbour's CCTV down the street", choose("Home", mac = hikvision, rssi = -88))
        assertEquals(AlertType.CAMERA_IOT_SIGNATURE, choose("Home", mac = hikvision, rssi = -60))
        assertEquals(AlertType.CAMERA_IOT_SIGNATURE, choose("lookcam_01", rssi = -88))
        assertEquals("spy-cam hotspot on Hikvision hardware", AlertType.CAMERA_IOT_SIGNATURE, choose("IPCAM-1", mac = hikvision, rssi = -88))
    }

    @Test fun followerAlertsAreQuietAndEmergencyOnesAreNot() {
        assertTrue(isQuietAlert(AlertType.TRACKER_FOLLOWING))
        assertTrue(isQuietAlert(AlertType.POSSIBLE_FOLLOWER))
        assertFalse(isQuietAlert(AlertType.LAW_ENFORCEMENT_SIGNATURE))
        assertFalse(isQuietAlert(AlertType.EMERGENCY_VEHICLE))
    }

    @Test fun ambulanceKnownOnlyToTheFingerprintDatabaseStillAlerts() {
        val hits = engine.evaluate(DeviceFacts("02:00:00:00:00:01", "AMBULANCE-12", null))
        val db = Makers.wifi("AMBULANCE-12", "02:00:00:00:00:01")!!
        assertTrue("no rule knows it", hits.isEmpty())
        assertEquals(db.label, emergencyHit(hits, db.kind, db.label)?.label)
        assertNull("these radios are also used by security and transport", emergencyHit(hits, "public_safety", ""))
        assertNull(emergencyHit(hits, null, ""))
        // A ventilator is common in hospitals: its rule only informs, and the database must not raise it.
        val ventilator = engine.evaluate(DeviceFacts("48:91:53:00:00:01", null, null))
        assertEquals(Threat.INFO, emergencyHit(ventilator, "ambulance", "Weinmann")?.threat)
    }

    @Test fun rotatingPhoneAddressesNeedLongerThanOneAddressLifeToCountAsFollowing() {
        val min = 60_000L
        val phone = "5A:00:00:00:00:01"
        assertFalse(followerHeardLongEnough("BLE", phone, known = false, spanMs = 15 * min))
        assertTrue("kept its address", followerHeardLongEnough("BLE", phone, known = false, spanMs = 20 * min))
        assertTrue("a tag", followerHeardLongEnough("BLE", phone, known = true, spanMs = 10 * min))
        assertTrue("fixed random address", followerHeardLongEnough("BLE", "C4:00:00:00:00:01", known = false, spanMs = 10 * min))
        assertTrue("maker address", followerHeardLongEnough("BLE", "50:C7:BF:00:00:01", known = false, spanMs = 10 * min))
        assertTrue("Wi-Fi", followerHeardLongEnough("WIFI", phone, known = false, spanMs = 10 * min))
    }

    @Test fun aFollowerIsRepeatedOnlyWhileItIsStillHeard() {
        val min = 60_000L
        fun due(now: Long, last: Long?, heard: Long) = followerAlertDue(now, last, heard, 30 * min)
        assertTrue("first alert", due(100 * min, null, 90 * min))
        assertFalse("within the cooldown", due(110 * min, 100 * min, 110 * min))
        assertFalse("last heard a minute after the alert", due(130 * min, 100 * min, 101 * min))
        assertTrue("still with the user", due(130 * min, 100 * min, 128 * min))
    }

    @Test fun trackIsReadUpToADayBackEvenWhenSomeTimesLieAhead() {
        val h = 3_600_000L
        assertEquals(990 * h..1_000 * h, followerTrackSpan(990 * h, 1_000 * h, nowMs = 1_000 * h, maxMs = 24 * h))
        assertEquals(976 * h..1_000 * h, followerTrackSpan(100 * h, 1_000 * h, nowMs = 1_000 * h, maxMs = 24 * h))
        // Heard three days ahead while the clock ran fast, then again after it was put right.
        val ahead = followerTrackSpan(100 * h, 1_072 * h, nowMs = 1_000 * h, maxMs = 24 * h)
        assertTrue("today's journey is read: $ahead", 999 * h in ahead)
    }

    @Test fun switchingPoliceAlertsOffDoesNotHideAFollower() {
        assertEquals(AlertType.LAW_VEHICLE_FOLLOWING, followerAlertType(law = true, lawAlertsOn = true))
        assertEquals(AlertType.POSSIBLE_FOLLOWER, followerAlertType(law = true, lawAlertsOn = false))
        assertEquals(AlertType.POSSIBLE_FOLLOWER, followerAlertType(law = false, lawAlertsOn = true))
    }
}
