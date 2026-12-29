package com.supersonic.remote.config

import kotlinx.serialization.Serializable

@Serializable
data class RemoteConfig(
    val haUrl: String = "",
    val haToken: String = "",
    val haDashboard: String = "supersonic",
    val defaultRoom: String = "",
    val maUrl: String = "",
    val maToken: String = "",
    val maUsername: String = "",
    val maPassword: String = "",
    val defaultPlayerId: String = "",
    val allowInsecureTls: Boolean = false,
    val ledMode: String = LED_MODE_ENTITY,
    val ledAlertEntity: String = "",
    val showConnectionIndicators: Boolean? = null,
    val screensaverMode: String = SCREENSAVER_MODE_AUTO,
    val screensaverWeatherEntity: String = "",
    val screensaverDimScreen: Boolean = true,
    val otaRepo: String = DEFAULT_OTA_REPO,
    val otaAutoCheck: Boolean = true,
    val keepScreenOn: Boolean = true,
    val favoriteEntityIds: Set<String> = emptySet(),
    val hdmiEnabled: Boolean = true,
    val hdmiMode: String = HDMI_MODE_AUTO,
    val hdmiRendererUrl: String = "",
    val hdmiDashboardPath: String = DEFAULT_HDMI_DASHBOARD_PATH,
    val hdmiRefreshIntervalSec: Int = DEFAULT_HDMI_REFRESH_SEC,
    val hdmiZoom: Float = DEFAULT_HDMI_ZOOM,
    val hdmiJpegQuality: Int = DEFAULT_HDMI_JPEG_QUALITY,
    val hdmiWeatherEntity: String = "",
) {
    val hasHaConfig: Boolean
        get() = haUrl.isNotBlank() && haToken.isNotBlank()

    val hasMaConfig: Boolean
        get() = maUrl.isNotBlank()

    val hasAnyServer: Boolean
        get() = hasHaConfig || hasMaConfig

    val hasHdmiRenderer: Boolean
        get() = hdmiRendererUrl.isNotBlank()

    val effectiveShowConnectionIndicators: Boolean
        get() = showConnectionIndicators ?: (ledMode != LED_MODE_CONNECTION)

    companion object {
        const val LED_MODE_ENTITY = "entity"
        const val LED_MODE_CONNECTION = "connection"

        const val SCREENSAVER_MODE_AUTO = "auto"
        const val SCREENSAVER_MODE_WEATHER = "weather"
        const val SCREENSAVER_MODE_MUSIC = "music"
        const val SCREENSAVER_MODE_CLOCK = "clock"

        const val HDMI_MODE_AUTO = "auto"
        const val HDMI_MODE_LOVELACE = "lovelace"
        const val HDMI_MODE_MAGIC_MIRROR = "magic_mirror"

        const val DEFAULT_HDMI_DASHBOARD_PATH = "/lovelace/0"
        const val DEFAULT_HDMI_REFRESH_SEC = 3
        const val DEFAULT_HDMI_ZOOM = 1.15f
        const val DEFAULT_HDMI_JPEG_QUALITY = 82

        const val DEFAULT_OTA_REPO = "Retro1080/supersonic-remote"
    }
}
