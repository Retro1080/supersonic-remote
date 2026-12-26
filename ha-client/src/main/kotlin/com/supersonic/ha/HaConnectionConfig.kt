package com.supersonic.ha

data class HaConnectionConfig(
    val baseUrl: String,
    val token: String,
    val dashboardPath: String = "supersonic",
) {
    val httpBaseUrl: String = normalizeHttpBase(baseUrl)

    val wsUrl: String = buildWsUrl(httpBaseUrl)

    val isConfigured: Boolean
        get() = httpBaseUrl.isNotBlank() && token.isNotBlank()

    companion object {
        fun normalizeHttpBase(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            trimmed = when {
                trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
                trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                else -> "http://$trimmed"
            }
            trimmed = trimmed.trimEnd('/')
            if (trimmed.endsWith("/api/websocket", ignoreCase = true)) {
                trimmed = trimmed.dropLast("/api/websocket".length).trimEnd('/')
            }
            return trimmed
        }

        private fun buildWsUrl(httpBase: String): String {
            if (httpBase.isEmpty()) return ""
            val wsOrigin = when {
                httpBase.startsWith("https://", ignoreCase = true) -> "wss://" + httpBase.substring(8)
                httpBase.startsWith("http://", ignoreCase = true) -> "ws://" + httpBase.substring(7)
                else -> "ws://$httpBase"
            }
            return "$wsOrigin/api/websocket"
        }
    }
}
