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
    }
}
