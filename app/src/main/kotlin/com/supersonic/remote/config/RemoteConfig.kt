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
) {
    val hasHaConfig: Boolean
        get() = haUrl.isNotBlank() && haToken.isNotBlank()

    val hasMaConfig: Boolean
        get() = maUrl.isNotBlank()

    val hasAnyServer: Boolean
        get() = hasHaConfig || hasMaConfig

    val effectiveShowConnectionIndicators: Boolean
        get() = showConnectionIndicators ?: (ledMode != LED_MODE_CONNECTION)

    companion object {
        const val LED_MODE_ENTITY = "entity"
        const val LED_MODE_CONNECTION = "connection"

        const val SCREENSAVER_MODE_AUTO = "auto"
        const val SCREENSAVER_MODE_WEATHER = "weather"
        const val SCREENSAVER_MODE_MUSIC = "music"
        const val SCREENSAVER_MODE_CLOCK = "clock"

        const val DEFAULT_OTA_REPO = "Retro1080/supersonic-remote"
    }
}
