package com.supersonic.ha

import com.supersonic.ha.model.DashboardSource
import com.supersonic.ha.model.HaDashboardItem
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LovelaceConfigParserTest {
    @Test
    fun `parses classic and sections views with nested containers`() {
        val json = """
            {
              "views": [
                {
                  "title": "Main",
                  "path": "main",
                  "icon": "mdi:home",
                  "sections": [
                    {
                      "title": "Living Room",
                      "cards": [
                        {"type": "heading", "heading": "Lighting"},
                        {"type": "tile", "entity": "light.living_main", "name": "Ceiling"},
                        {"type": "thermostat", "entity": "climate.living"},
                        {
                          "type": "grid",
                          "cards": [
                            {"type": "button", "entity": "scene.movie"},
                            {"type": "light", "entity": "light.lamp"}
                          ]
                        }
                      ]
                    }
                  ]
                },
                {
                  "title": "Security",
                  "path": "security",
                  "cards": [
                    {
                      "type": "entities",
                      "title": "Doors",
                      "entities": [
                        "lock.front_door",
                        {"entity": "binary_sensor.garage", "name": "Garage Door", "icon": "mdi:garage"}
                      ]
                    },
                    {
                      "type": "conditional",
                      "conditions": [],
                      "card": {"type": "media-control", "entity": "media_player.tv"}
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = LovelaceConfigParser.parse(haJson.decodeFromString<JsonObject>(json))
        assertNotNull(parsed)
        assertEquals(DashboardSource.LOVELACE, parsed!!.source)
        assertEquals(2, parsed.tabs.size)

        val mainItems = parsed.tabs[0].items
        assertTrue(mainItems[0] is HaDashboardItem.SectionHeader)
        assertEquals("Living Room", (mainItems[0] as HaDashboardItem.SectionHeader).title)
        assertTrue(mainItems[1] is HaDashboardItem.SectionHeader)
        assertEquals("Lighting", (mainItems[1] as HaDashboardItem.SectionHeader).title)
        assertEquals("light.living_main", (mainItems[2] as HaDashboardItem.EntityTile).entityId)
        assertEquals("Ceiling", (mainItems[2] as HaDashboardItem.EntityTile).customName)
        assertTrue(mainItems[3] is HaDashboardItem.ClimateCard)
        assertEquals("scene.movie", (mainItems[4] as HaDashboardItem.EntityTile).entityId)
        assertEquals("light.lamp", (mainItems[5] as HaDashboardItem.EntityTile).entityId)

        val secItems = parsed.tabs[1].items
        assertEquals("Doors", (secItems[0] as HaDashboardItem.SectionHeader).title)
        assertEquals("lock.front_door", (secItems[1] as HaDashboardItem.EntityTile).entityId)
        assertEquals("Garage Door", (secItems[2] as HaDashboardItem.EntityTile).customName)
        assertTrue((secItems[3] as HaDashboardItem.EntityTile).spanFullWidth)

        val ids = LovelaceConfigParser.referencedEntityIds(parsed)
        assertEquals(
            setOf(
                "light.living_main",
                "climate.living",
                "scene.movie",
                "light.lamp",
                "lock.front_door",
                "binary_sensor.garage",
                "media_player.tv",
            ),
            ids,
        )
    }

    @Test
    fun `normalizes HA websocket urls`() {
        assertEquals("ws://192.168.1.10:8123/api/websocket", HaConnectionConfig("http://192.168.1.10:8123/", "t").wsUrl)
        assertEquals("wss://ha.example.com/api/websocket", HaConnectionConfig("https://ha.example.com/api/websocket", "t").wsUrl)
    }
}
