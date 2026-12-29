package com.supersonic.ha

import com.supersonic.ha.model.HaEntity
import com.supersonic.ha.model.HaPercentageSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HaPercentageSpecTest {

    @Test
    fun light_dimmableOnAndOff_andExcludesOnOffOnly() {
        val dimmableOn = HaEntity(
            entityId = "light.living_room",
            state = "on",
            attributes = mapOf(
                "brightness" to JsonPrimitive(128),
                "supported_color_modes" to JsonArray(listOf(JsonPrimitive("brightness"))),
            ),
        )
        val specOn = HaPercentageSpec.from(dimmableOn)
        assertNotNull(specOn)
        assertEquals(HaPercentageSpec.Kind.LIGHT_BRIGHTNESS, specOn!!.kind)
        assertEquals(50, specOn.percent)
        assertEquals("50%", specOn.label)

        val dimmableOff = dimmableOn.copy(state = "off", attributes = mapOf("supported_color_modes" to JsonArray(listOf(JsonPrimitive("color_temp")))))
        val specOff = HaPercentageSpec.from(dimmableOff)
        assertNotNull(specOff)
        assertEquals(0, specOff!!.percent)
        assertEquals("Off", specOff.label)

        val relayLight = HaEntity(
            entityId = "light.porch_relay",
            state = "on",
            attributes = mapOf("supported_color_modes" to JsonArray(listOf(JsonPrimitive("onoff")))),
        )
        assertNull(HaPercentageSpec.from(relayLight))
    }

    @Test
    fun cover_and_valve_positions() {
        val blinds = HaEntity(
            entityId = "cover.bedroom_blinds",
            state = "open",
            attributes = mapOf("current_position" to JsonPrimitive(35)),
        )
        val coverSpec = HaPercentageSpec.from(blinds)
        assertNotNull(coverSpec)
        assertEquals(HaPercentageSpec.Kind.COVER_POSITION, coverSpec!!.kind)
        assertEquals(35, coverSpec.percent)
        assertEquals("35%", coverSpec.label)
        assertEquals("Closed", coverSpec.formatLabel(0))

        val valve = HaEntity(
            entityId = "valve.garden",
            state = "closed",
            attributes = mapOf("current_position" to JsonPrimitive(0)),
        )
        val valveSpec = HaPercentageSpec.from(valve)
        assertNotNull(valveSpec)
        assertEquals(HaPercentageSpec.Kind.VALVE_POSITION, valveSpec!!.kind)
        assertEquals(0, valveSpec.percent)
        assertEquals("Closed", valveSpec.label)
    }

    @Test
    fun mediaPlayer_usesVolumeLevel() {
        val speaker = HaEntity(
            entityId = "media_player.kitchen",
            state = "playing",
            attributes = mapOf("volume_level" to JsonPrimitive(0.42)),
        )
        val spec = HaPercentageSpec.from(speaker)
        assertNotNull(spec)
        assertEquals(HaPercentageSpec.Kind.MEDIA_VOLUME, spec!!.kind)
        assertEquals(42, spec.percent)
        assertEquals("Vol 42%", spec.label)
    }

    @Test
    fun fan_and_number_mapping() {
        val fan = HaEntity(
            entityId = "fan.office",
            state = "on",
            attributes = mapOf("percentage" to JsonPrimitive(66)),
        )
        val fanSpec = HaPercentageSpec.from(fan)
        assertNotNull(fanSpec)
        assertEquals(66, fanSpec!!.percent)

        val num = HaEntity(
            entityId = "input_number.dimmer_floor",
            state = "25",
            attributes = mapOf(
                "min" to JsonPrimitive(0),
                "max" to JsonPrimitive(50),
                "step" to JsonPrimitive(5),
                "unit_of_measurement" to JsonPrimitive("%"),
            ),
        )
        val numSpec = HaPercentageSpec.from(num)
        assertNotNull(numSpec)
        assertEquals(50, numSpec!!.percent)
        assertEquals(40.0, numSpec.mappedNumberValue(80), 0.001)
        assertEquals("40%", numSpec.formatLabel(80))
    }

    @Test
    fun switches_and_unavailable_returnNull() {
        val sw = HaEntity(entityId = "switch.lamp", state = "on")
        assertNull(HaPercentageSpec.from(sw))

        val unavailable = HaEntity(
            entityId = "light.offline",
            state = "unavailable",
            attributes = mapOf("supported_color_modes" to JsonArray(listOf(JsonPrimitive("brightness")))),
        )
        assertNull(HaPercentageSpec.from(unavailable))
    }
}
