package com.supersonic.ha.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

data class HaEntity(
    val entityId: String,
    val state: String,
    val attributes: Map<String, JsonElement> = emptyMap(),
    val lastChangedEpochSec: Long? = null,
    val lastUpdatedEpochSec: Long? = null,
) {
    val domain: String
        get() = entityId.substringBefore('.', "")

    val friendlyName: String
        get() = stringAttr("friendly_name")?.takeIf { it.isNotBlank() }
            ?: entityId.substringAfter('.').replace('_', ' ')
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

    val icon: String?
        get() = stringAttr("icon")

    val unitOfMeasurement: String?
        get() = stringAttr("unit_of_measurement")

    val entityPicture: String?
        get() = stringAttr("entity_picture")

    val isUnavailable: Boolean
        get() = state == "unavailable" || state == "unknown"

    val isOn: Boolean
        get() = state in ACTIVE_STATES

    val brightness: Int?
        get() = intAttr("brightness")

    val colorTempKelvin: Int?
        get() = intAttr("color_temp_kelvin")

    val minColorTempKelvin: Int
        get() = intAttr("min_color_temp_kelvin") ?: 2000

    val maxColorTempKelvin: Int
        get() = intAttr("max_color_temp_kelvin") ?: 6500

    val supportedColorModes: List<String>
        get() = stringListAttr("supported_color_modes")

    val rgbColor: Triple<Int, Int, Int>?
        get() {
            val arr = attributes["rgb_color"] as? JsonArray ?: return null
            if (arr.size < 3) return null
            val r = (arr[0] as? JsonPrimitive)?.intOrNull ?: return null
            val g = (arr[1] as? JsonPrimitive)?.intOrNull ?: return null
            val b = (arr[2] as? JsonPrimitive)?.intOrNull ?: return null
            return Triple(r, g, b)
        }

    val currentTemperature: Double?
        get() = doubleAttr("current_temperature")

    val targetTemperature: Double?
        get() = doubleAttr("temperature")

    val minTemp: Double
        get() = doubleAttr("min_temp") ?: 10.0

    val maxTemp: Double
        get() = doubleAttr("max_temp") ?: 30.0

    val targetTempStep: Double
        get() = doubleAttr("target_temp_step") ?: 0.5

    val hvacModes: List<String>
        get() = stringListAttr("hvac_modes")

    val currentPosition: Int?
        get() = intAttr("current_position")

    val percentage: Int?
        get() = intAttr("percentage")

    val mediaTitle: String?
        get() = stringAttr("media_title")

    val mediaArtist: String?
        get() = stringAttr("media_artist")

    val volumeLevel: Double?
        get() = doubleAttr("volume_level")

    fun stringAttr(key: String): String? {
        val el = attributes[key] ?: return null
        if (el is JsonNull) return null
        return (el as? JsonPrimitive)?.contentOrNull
    }

    fun intAttr(key: String): Int? {
        val el = attributes[key] as? JsonPrimitive ?: return null
        return el.intOrNull ?: el.doubleOrNull?.toInt()
    }

    fun doubleAttr(key: String): Double? {
        val el = attributes[key] as? JsonPrimitive ?: return null
        return el.doubleOrNull
    }

    fun stringListAttr(key: String): List<String> {
        val arr = attributes[key] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }

    fun formattedState(): String {
        if (isUnavailable) return state.replaceFirstChar { it.titlecase() }
        val unit = unitOfMeasurement
        return when {
            domain == "light" && state == "on" && brightness != null -> {
                val pct = ((brightness!! * 100.0) / 255.0).toInt().coerceIn(0, 100)
                "$pct%"
            }
            domain == "fan" && state == "on" && percentage != null -> "${percentage}%"
            domain == "cover" && currentPosition != null -> {
                if (state == "closed") "Closed" else "${currentPosition}%"
            }
            domain == "climate" -> {
                val target = targetTemperature?.let { " → ${formatTemp(it)}" }.orEmpty()
                "${state.replace('_', ' ').replaceFirstChar { it.titlecase() }}$target"
            }
            !unit.isNullOrBlank() -> "$state $unit"
            else -> state.replace('_', ' ').replaceFirstChar { it.titlecase() }
        }
    }

    companion object {
        private val ACTIVE_STATES = setOf(
            "on",
            "playing",
            "open",
            "unlocked",
            "home",
            "heat",
            "cool",
            "heat_cool",
            "auto",
            "cleaning",
            "armed_home",
            "armed_away",
            "armed_night",
        )

        fun formatTemp(value: Double): String =
            if (value % 1.0 == 0.0) "${value.toInt()}°" else String.format("%.1f°", value)
    }
}

@Serializable
data class HaArea(
    @SerialName("area_id") val areaId: String,
    @SerialName("name") val name: String,
    @SerialName("icon") val icon: String? = null,
)

@Serializable
data class HaDevice(
    @SerialName("id") val id: String,
    @SerialName("area_id") val areaId: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("name_by_user") val nameByUser: String? = null,
)

@Serializable
data class HaEntityRegistryDisplayResponse(
    @SerialName("entity_categories") val entityCategories: Map<Int, String> = emptyMap(),
    @SerialName("entities") val entities: List<HaEntityRegistryDisplayEntry> = emptyList(),
)

@Serializable
data class HaEntityRegistryDisplayEntry(
    @SerialName("ei") val entityId: String,
    @SerialName("pl") val platform: String? = null,
    @SerialName("ai") val areaId: String? = null,
    @SerialName("di") val deviceId: String? = null,
    @SerialName("ic") val icon: String? = null,
    @SerialName("ec") val entityCategory: Int? = null,
    @SerialName("hb") val hidden: Boolean = false,
    @SerialName("en") val name: String? = null,
)

@Serializable
data class HaEntityRegistryEntry(
    @SerialName("entity_id") val entityId: String,
    @SerialName("area_id") val areaId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("entity_category") val entityCategory: String? = null,
    @SerialName("hidden_by") val hiddenBy: String? = null,
    @SerialName("icon") val icon: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("disabled_by") val disabledBy: String? = null,
)

fun List<HaEntityRegistryEntry>.toDisplayResponse(): HaEntityRegistryDisplayResponse {
    val active = filter { it.disabledBy == null }
    val categories = active.mapNotNull { it.entityCategory }.distinct()
    return HaEntityRegistryDisplayResponse(
        entityCategories = categories.withIndex().associate { (i, c) -> i to c },
        entities = active.map { entry ->
            HaEntityRegistryDisplayEntry(
                entityId = entry.entityId,
                areaId = entry.areaId,
                deviceId = entry.deviceId,
                icon = entry.icon,
                entityCategory = entry.entityCategory?.let(categories::indexOf),
                hidden = entry.hiddenBy != null,
                name = entry.name ?: entry.originalName,
            )
        },
    )
}

@Serializable
data class HaCompressedStateEvent(
    @SerialName("a") val added: Map<String, HaCompressedState>? = null,
    @SerialName("c") val changed: Map<String, HaCompressedDiff>? = null,
    @SerialName("r") val removed: List<String>? = null,
)

@Serializable
data class HaCompressedDiff(
    @SerialName("+") val plus: HaCompressedState? = null,
    @SerialName("-") val minus: HaCompressedRemoved? = null,
)

@Serializable
data class HaCompressedState(
    @SerialName("s") val state: JsonElement? = null,
    @SerialName("a") val attributes: Map<String, JsonElement> = emptyMap(),
    @SerialName("lc") val lastChanged: Double? = null,
    @SerialName("lu") val lastUpdated: Double? = null,
) {
    fun stateAsString(): String {
        val el = state ?: return ""
        if (el is JsonNull) return ""
        return (el as? JsonPrimitive)?.contentOrNull ?: el.toString()
    }

    fun toEntity(entityId: String): HaEntity = HaEntity(
        entityId = entityId,
        state = stateAsString(),
        attributes = attributes,
        lastChangedEpochSec = lastChanged?.toLong(),
        lastUpdatedEpochSec = (lastUpdated ?: lastChanged)?.toLong(),
    )
}

@Serializable
data class HaCompressedRemoved(
    @SerialName("a") val attributes: List<String>? = null,
)

@Serializable
data class HaEntityStateResponse(
    @SerialName("entity_id") val entityId: String,
    @SerialName("state") val state: JsonElement? = null,
    @SerialName("attributes") val attributes: JsonObject = JsonObject(emptyMap()),
    @SerialName("last_changed") val lastChanged: String? = null,
    @SerialName("last_updated") val lastUpdated: String? = null,
) {
    fun toEntity(): HaEntity {
        val s = when (val el = state) {
            null, is JsonNull -> ""
            is JsonPrimitive -> el.contentOrNull ?: el.toString()
            else -> el.toString()
        }
        return HaEntity(
            entityId = entityId,
            state = s,
            attributes = attributes,
        )
    }
}
