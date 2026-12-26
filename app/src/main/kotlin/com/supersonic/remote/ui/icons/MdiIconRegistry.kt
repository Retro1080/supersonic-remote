package com.supersonic.remote.ui.icons

import android.content.Context
import android.graphics.Typeface
import org.json.JSONObject

class MdiIconRegistry(context: Context) {
    val typeface: Typeface = Typeface.createFromAsset(context.assets, FONT_ASSET_PATH)

    private val glyphsByName: HashMap<String, String> = HashMap(8000)

    init {
        runCatching {
            val raw = context.assets.open(CODEPOINTS_ASSET_PATH).bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
            val json = JSONObject(raw)
            val keys = json.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val hex = json.optString(name, "")
                if (hex.isNotEmpty()) {
                    val codePoint = hex.toIntOrNull(16) ?: continue
                    // MDI codepoints live in Plane 15 (0xF0000+); must emit UTF-16 surrogate pair.
                    glyphsByName[name] = String(Character.toChars(codePoint))
                }
            }
        }
    }

    fun glyphOrNull(rawIconName: String?): String? {
        if (rawIconName.isNullOrBlank()) return null
        val normalized = rawIconName.trim()
            .lowercase()
            .removePrefix("mdi:")
            .removePrefix("mdi-")
        return glyphsByName[normalized]
    }

    fun glyphFor(
        rawIconName: String?,
        fallbackDomain: String? = null,
        isOn: Boolean = false,
    ): String {
        glyphOrNull(rawIconName)?.let { return it }
        val fallbackName = domainFallbackIcon(fallbackDomain, isOn)
        return glyphsByName[fallbackName]
            ?: glyphsByName["circle-outline"]
            ?: "\u25CF"
    }

    private fun domainFallbackIcon(domain: String?, isOn: Boolean): String = when (domain?.lowercase()) {
        "light" -> if (isOn) "lightbulb-on" else "lightbulb-outline"
        "switch" -> if (isOn) "toggle-switch" else "toggle-switch-off-outline"
        "input_boolean" -> if (isOn) "check-circle-outline" else "circle-outline"
        "climate" -> "thermostat"
        "cover" -> if (isOn) "window-shutter-open" else "window-shutter"
        "fan" -> if (isOn) "fan" else "fan-off"
        "lock" -> if (isOn) "lock-open-variant" else "lock"
        "scene" -> "palette"
        "script" -> "script-text-play"
        "button" -> "gesture-tap-button"
        "vacuum" -> "robot-vacuum"
        "alarm_control_panel" -> if (isOn) "shield-home" else "shield-off-outline"
        "media_player" -> if (isOn) "cast-connected" else "cast"
        "sensor" -> "gauge"
        "binary_sensor" -> if (isOn) "radiobox-marked" else "radiobox-blank"
        else -> "home-outline"
    }

    companion object {
        private const val FONT_ASSET_PATH = "fonts/mdi_webfont.ttf"
        private const val CODEPOINTS_ASSET_PATH = "mdi_codepoints.json"
    }
}
