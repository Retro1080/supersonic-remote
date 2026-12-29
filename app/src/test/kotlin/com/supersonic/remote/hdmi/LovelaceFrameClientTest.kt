package com.supersonic.remote.hdmi

import com.supersonic.remote.config.RemoteConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LovelaceFrameClientTest {

    @Test
    fun normalizeBaseUrl_addsHttpAndTrimsTrailingSlashes() {
        assertEquals("http://192.168.1.10:8099", LovelaceFrameClient.normalizeBaseUrl("192.168.1.10:8099/"))
        assertEquals("https://ha.local:8099", LovelaceFrameClient.normalizeBaseUrl("  https://ha.local:8099/// "))
        assertNull(LovelaceFrameClient.normalizeBaseUrl("   "))
    }

    @Test
    fun buildFrameUrl_encodesPathAndClampsParameters() {
        val url = LovelaceFrameClient.buildFrameUrl(
            rawBaseUrl = "http://192.168.1.10:8099/",
            dashboardPath = "lovelace/living room",
            width = 1280,
            height = 720,
            zoom = 1.15f,
            quality = 82,
        )
        assertEquals(
            "http://192.168.1.10:8099/frame.jpg?path=%2Flovelace%2Fliving+room&w=1280&h=720&zoom=1.15&quality=82",
            url,
        )
    }

    @Test
    fun buildHealthUrl_appendsHealthPath() {
        assertEquals(
            "http://192.168.1.10:8099/health",
            LovelaceFrameClient.buildHealthUrl("192.168.1.10:8099"),
        )
    }

    @Test
    fun remoteConfig_hdmiDefaultsAndBackwardCompatibleJsonDecode() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<RemoteConfig>("""{"haUrl":"http://ha:8123","haToken":"abc"}""")
        assertTrue(legacy.hdmiEnabled)
        assertEquals(RemoteConfig.HDMI_MODE_AUTO, legacy.hdmiMode)
        assertEquals("", legacy.hdmiRendererUrl)
        assertFalse(legacy.hasHdmiRenderer)
        assertEquals("/lovelace/0", legacy.hdmiDashboardPath)
        assertEquals(3, legacy.hdmiRefreshIntervalSec)

        val updated = legacy.copy(hdmiRendererUrl = "http://ha:8099", hdmiDashboardPath = "/lovelace/tv")
        val roundTrip = json.decodeFromString<RemoteConfig>(json.encodeToString(updated))
        assertTrue(roundTrip.hasHdmiRenderer)
        assertEquals("http://ha:8099", roundTrip.hdmiRendererUrl)
        assertEquals("/lovelace/tv", roundTrip.hdmiDashboardPath)
    }
}
