package com.rfwatch.core.rules

import com.rfwatch.core.detect.FingerprintDb.Grade
import com.rfwatch.core.id.Makers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ordinary names must not be called a camera, and camera default names still must. All names are invented. */
class CameraNamesTest {
    private val engine = RuleEngine(RulePacks.loadBuiltin())
    private fun wifi(ssid: String) = engine.evaluate(DeviceFacts(null, ssid, null)).filter { it.category == RuleCategory.CAMERA_IOT }
    private fun bluetooth(name: String) = engine.evaluate(DeviceFacts(null, null, name)).filter { it.category == RuleCategory.CAMERA_IOT }

    @Test fun ordinaryNetworksAreNotCameras() {
        for (s in listOf(
            "Webcam-Office", "BaseCamp WiFi", "BootCamp Gym", "GlamCamp", "TheCamp", "CityCampus", "EastCampus-Guest", "Decameron Guest", "McCamey Home",
            "HipCamp Guest", "PhilipCampbell", "PhilipCameron", "IPCampus", "HD-Campus", "HDCAFE", "HDFCBANK", "WISP-P2P-Tower1", "SQ1 Cafe", "MV2 Home", "A9 Apartments", "A9 Campground",
            "SmartCampus", "MiniCamper", "Hidden Campground", "Smoke Camp BBQ",
            "Arlo Hotel Guest", "Arlo's iPhone", "Arlo\u2019s iPhone", "Arlo-Guest-5G", "Blink Fitness", "Blink Charging", "Blink-182", "Blink-Guest-5G", "Swann's iPhone", "Swann Family", "Kami Sushi",
        )) {
            assertEquals(s, emptyList<RuleHit>(), wifi(s))
            assertNull(s, Makers.wifi(s, null))
        }
    }

    @Test fun cameraSetupNetworksAreStillStronglyMatched() {
        for (s in listOf(
            "NETCAM_1234", "WebCam_12", "IPCAM-1", "IPCAMERA_A1B2", "MyIPCam", "SPYCAM", "MiniCam-Pro", "MiniCamPro", "WIFICAM", "HDCAM-01", "HD-1A2B", "HD12AB_x", "P2P-1A2B3C", "SQ11_HD", "SQ23",
            "CAM-1", "MV12345678", "ANRAN_1", "A9_1234", "LookCam_01",
        )) assertTrue(s, wifi(s).any { it.threat == Threat.PRIORITY })
        for (s in listOf("Arlo_VMB_1234567", "Blink-1A2B", "BLINK_12AB34", "Swann-SW12345", "SwannCam", "Arlo Camera", "Reolink_1", "Lorex_1", "WyzeCam_1", "eufy Security")) {
            assertTrue(s, wifi(s).any { it.ruleId == "security_camera_brands" })
        }
        for (s in listOf(
            "Arlo_VMB_1234567", "Blink-1A2B", "Swann-SW12345", "SwannCam", "Reolink_1", "Wyze_Cam_1", "Hidden-Cam", "HiddenCamera", "UsbCam", "SmartCam_1", "MiniCamPro", "SQ11_HD", "V380_1",
        )) assertEquals(s, Grade.ALERT, Makers.wifi(s, null)?.grade)
    }

    @Test fun unprovenNamesAreOnlyWorthALook() {
        for (s in listOf("SQ42", "YG7", "YG-12AB", "MV2", "HD-ABCD", "NetCam-Garage")) {
            assertEquals(s, listOf("possible_camera_ssid"), wifi(s).map { it.ruleId })
            assertEquals(s, Threat.NOTABLE, wifi(s).single().threat)
        }
        assertEquals(listOf("camera_brand_other_gear"), wifi("eufy RoboVac").map { it.ruleId })
        assertEquals("notice", Makers.wifi("eufy RoboVac", null)?.kind)
        assertEquals(listOf("tuya_smartlife"), wifi("A91234").map { it.ruleId })
    }

    @Test fun ordinaryBluetoothNamesAreNotCameras() {
        for (n in listOf(
            "Webcam-Office", "Carlos's phone", "Carlos iPhone", "Marlow", "Charlotte", "Praxis scale", "Taxis Radio", "Earring-1", "Spring-01", "String-Lights",
            "Blinky", "Blinkist", "Metapod", "Galaxy Buds-2", "EarBuds-2C4F", "AirPods-2", "LEDs-2", "Kids-2", "Riyadh-Office", "Buddh-1", "MiniPC-Office",
            "Arlo's iPhone", "Blink Fitness", "Blink Charging", "Arlo Hotel",
        )) assertEquals(n, emptyList<RuleHit>(), bluetooth(n))
    }

    @Test fun cameraBluetoothNamesStillMatch() {
        for (n in listOf(
            "Arlo Pro", "my-arlo", "BackyardArlo", "Carlos Arlo cam", "AXIS M30", "Blink", "Blink-1A2B", "BlinkMini", "Ring-a1b2c3", "Swann_1", "Tapo_C200", "eufyCam", "WyzeCam",
        )) assertTrue(n, bluetooth(n).isNotEmpty())
        for (n in listOf("DS-2CD2043", "HIK-1234", "DH-IPC-HFW", "IPC-227E", "Cam DS-2DE")) assertTrue(n, bluetooth(n).any { it.threat == Threat.PRIORITY })
    }

    @Test fun otherPacksStillMatchInsideWords() {
        val pack = RulePack("t", "t", RuleCategory.TRACKER, rules = listOf(Rule("t", "t", nameSubstrings = listOf("tag"))))
        assertEquals(1, RuleEngine(listOf(pack)).evaluate(DeviceFacts(null, null, "vintage")).size)
    }
}
