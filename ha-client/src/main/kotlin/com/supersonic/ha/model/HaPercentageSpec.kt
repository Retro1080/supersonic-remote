package com.supersonic.ha.model

import kotlin.math.roundToInt

/**
 * Resolves whether an [HaEntity] can be controlled by a 0..100 percentage via
 * tile fill display and horizontal swipe-to-adjust.
 */
data class HaPercentageSpec(
    val kind: Kind,
    val percent: Int,
    val label: String,
    val minValue: Double = 0.0,
    val maxValue: Double = 100.0,
    val stepValue: Double = 1.0,
    val unit: String = "%",
) {
    enum class Kind {
        LIGHT_BRIGHTNESS,
        COVER_POSITION,
        VALVE_POSITION,
        FAN_SPEED,
        MEDIA_VOLUME,
        NUMBER_VALUE,
    }

    fun formatLabel(overridePercent: Int = percent): String {
        val clamped = overridePercent.coerceIn(0, 100)
        return when (kind) {
            Kind.MEDIA_VOLUME -> "Vol $clamped%"
            Kind.COVER_POSITION, Kind.VALVE_POSITION -> if (clamped == 0) "Closed" else "$clamped%"
            Kind.LIGHT_BRIGHTNESS, Kind.FAN_SPEED -> if (clamped == 0) "Off" else "$clamped%"
            Kind.NUMBER_VALUE -> {
                val mapped = mappedNumberValue(clamped)
                val formatted = if (mapped % 1.0 == 0.0) {
                    mapped.roundToInt().toString()
                } else {
                    String.format(java.util.Locale.US, "%.1f", mapped)
                }
                if (unit.isNotBlank()) "$formatted$unit" else "$clamped%"
            }
        }
    }

    fun mappedNumberValue(targetPercent: Int): Double {
        val clamped = targetPercent.coerceIn(0, 100)
        val raw = minValue + (clamped / 100.0) * (maxValue - minValue)
        val step = if (stepValue > 0.0) stepValue else 1.0
        val stepped = (raw / step).roundToInt() * step
        return stepped.coerceIn(minValue, maxValue)
    }

    companion object {
        private val DIMMABLE_COLOR_MODES = setOf(
            "brightness",
            "color_temp",
            "hs",
            "rgb",
            "rgbw",
            "rgbww",
            "xy",
            "white",
        )

        // Home Assistant supported_features bitmasks
        private const val COVER_SUPPORT_SET_POSITION = 4
        private const val FAN_SUPPORT_SET_SPEED = 1
        private const val MEDIA_SUPPORT_VOLUME_SET = 4
        private const val VALVE_SUPPORT_SET_POSITION = 4

        fun from(entity: HaEntity): HaPercentageSpec? {
            if (entity.isUnavailable) return null
            val supportedFeatures = entity.intAttr("supported_features") ?: 0

            return when (entity.domain) {
                "light" -> {
                    val modes = entity.supportedColorModes
                    val supportsBrightness = entity.brightness != null ||
                        modes.any { it in DIMMABLE_COLOR_MODES }
                    if (!supportsBrightness) return null
                    val pct = if (entity.isOn) {
                        val b = entity.brightness
                        if (b != null) ((b * 100.0) / 255.0).roundToInt().coerceIn(0, 100) else 100
                    } else {
                        0
                    }
                    HaPercentageSpec(Kind.LIGHT_BRIGHTNESS, pct, if (pct == 0) "Off" else "$pct%")
                }

                "cover" -> {
                    val pos = entity.currentPosition
                    val supportsPosition = pos != null || (supportedFeatures and COVER_SUPPORT_SET_POSITION) != 0
                    if (!supportsPosition) return null
                    val pct = (pos ?: if (entity.state == "open") 100 else 0).coerceIn(0, 100)
                    HaPercentageSpec(Kind.COVER_POSITION, pct, if (pct == 0) "Closed" else "$pct%")
                }

                "valve" -> {
                    val pos = entity.currentPosition
                    val supportsPosition = pos != null || (supportedFeatures and VALVE_SUPPORT_SET_POSITION) != 0
                    if (!supportsPosition) return null
                    val pct = (pos ?: if (entity.state == "open") 100 else 0).coerceIn(0, 100)
                    HaPercentageSpec(Kind.VALVE_POSITION, pct, if (pct == 0) "Closed" else "$pct%")
                }

                "fan" -> {
                    val fanPct = entity.percentage
                    val supportsSpeed = fanPct != null || (supportedFeatures and FAN_SUPPORT_SET_SPEED) != 0
                    if (!supportsSpeed) return null
                    val pct = if (entity.isOn) (fanPct ?: 100).coerceIn(0, 100) else 0
                    HaPercentageSpec(Kind.FAN_SPEED, pct, if (pct == 0) "Off" else "$pct%")
                }

                "media_player" -> {
                    val vol = entity.volumeLevel
                    val supportsVol = vol != null || (supportedFeatures and MEDIA_SUPPORT_VOLUME_SET) != 0
                    if (!supportsVol) return null
                    val pct = ((vol ?: 0.0) * 100.0).roundToInt().coerceIn(0, 100)
                    HaPercentageSpec(Kind.MEDIA_VOLUME, pct, "Vol $pct%")
                }

                "input_number", "number" -> {
                    val min = entity.doubleAttr("min") ?: return null
                    val max = entity.doubleAttr("max") ?: return null
                    if (max <= min) return null
                    val current = entity.state.toDoubleOrNull() ?: return null
                    val step = entity.doubleAttr("step") ?: 1.0
                    val unit = entity.unitOfMeasurement.orEmpty()
                    val pct = (((current - min) / (max - min)) * 100.0).roundToInt().coerceIn(0, 100)
                    val spec = HaPercentageSpec(
                        kind = Kind.NUMBER_VALUE,
                        percent = pct,
                        label = "",
                        minValue = min,
                        maxValue = max,
                        stepValue = step,
                        unit = unit,
                    )
                    spec.copy(label = spec.formatLabel(pct))
                }

                else -> null
            }
        }
    }
}
