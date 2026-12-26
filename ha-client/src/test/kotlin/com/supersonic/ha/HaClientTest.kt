package com.supersonic.ha

import com.supersonic.ha.model.DashboardSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class HaClientTest {
    private lateinit var server: MockWebServer
    private lateinit var okHttp: OkHttpClient
    private val commands = CopyOnWriteArrayList<JsonObject>()
    @Volatile
    private var serverSocket: WebSocket? = null

    @Before
    fun setUp() {
        commands.clear()
        server = MockWebServer()
        server.start()
        okHttp = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    @After
    fun tearDown() {
        serverSocket?.close(1000, "done")
        server.shutdown()
        okHttp.dispatcher().executorService().shutdown()
    }

    @Test
    fun `authenticates loads lovelace applies compressed diffs and calls service`() = runBlocking {
        var subscribeId = -1L
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSocket = webSocket
                        webSocket.send("""{"type":"auth_required","ha_version":"2026.10.0"}""")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val obj = haJson.decodeFromString<JsonObject>(text)
                        commands.add(obj)
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull
                        if (type == "auth") {
                            assertEquals("ha-tok", obj["access_token"]?.jsonPrimitive?.contentOrNull)
                            webSocket.send("""{"type":"auth_ok","ha_version":"2026.10.0"}""")
                            return
                        }
                        val id = obj["id"]?.jsonPrimitive?.long ?: return
                        when (type) {
                            "lovelace/config" -> webSocket.send(
                                """{"id":$id,"type":"result","success":true,"result":{
                                    "views":[{"title":"Remote","path":"remote","cards":[
                                        {"type":"tile","entity":"light.desk"},
                                        {"type":"tile","entity":"sensor.temp"}
                                    ]}]
                                }}""",
                            )
                            "subscribe_entities" -> {
                                subscribeId = id
                                webSocket.send("""{"id":$id,"type":"result","success":true,"result":null}""")
                                webSocket.send(
                                    """{"id":$id,"type":"event","event":{"a":{
                                        "light.desk":{"s":"on","a":{"friendly_name":"Desk Lamp","brightness":128,"color_temp_kelvin":3000},"lc":1700000000.0},
                                        "sensor.temp":{"s":"21.5","a":{"friendly_name":"Temp","unit_of_measurement":"°C"},"lc":1700000000.0}
                                    }}}""",
                                )
                            }
                            "call_service" -> webSocket.send("""{"id":$id,"type":"result","success":true,"result":{"context":{}}}""")
                            else -> webSocket.send("""{"id":$id,"type":"result","success":true,"result":null}""")
                        }
                    }
                },
            ),
        )

        val repo = HaRepository(okHttp)
        try {
            repo.connect(HaConnectionConfig("http://127.0.0.1:${server.port}", "ha-tok", "supersonic"))

            withTimeout(5_000) {
                repo.state.first {
                    it.connectionState is HaConnectionState.Connected &&
                        it.dashboard.source == DashboardSource.LOVELACE &&
                        it.entities.size == 2
                }
            }

            assertEquals("2026.10.0", repo.state.value.haVersion)
            assertEquals("50%", repo.state.value.entities["light.desk"]?.formattedState())

            // Incremental compressed diff: update brightness, remove color_temp_kelvin, remove sensor.temp
            serverSocket?.send(
                """{"id":$subscribeId,"type":"event","event":{
                    "c":{"light.desk":{"+":{"s":"on","a":{"brightness":255}},"-":{"a":["color_temp_kelvin"]}}},
                    "r":["sensor.temp"]
                }}""",
            )
            withTimeout(5_000) {
                repo.state.first {
                    it.entities["light.desk"]?.brightness == 255 &&
                        !it.entities.containsKey("sensor.temp")
                }
            }
            assertNull(repo.state.value.entities["light.desk"]?.colorTempKelvin)
            assertEquals("Desk Lamp", repo.state.value.entities["light.desk"]?.friendlyName)

            val desk = repo.state.value.entities["light.desk"]!!
            assertTrue(repo.toggleEntity(desk).isSuccess)
            val svc = commands.last { it["type"]?.jsonPrimitive?.contentOrNull == "call_service" }
            assertEquals("light", svc["domain"]?.jsonPrimitive?.contentOrNull)
            assertEquals("toggle", svc["service"]?.jsonPrimitive?.contentOrNull)
            assertEquals("light.desk", svc["target"]!!.jsonObject["entity_id"]?.jsonPrimitive?.contentOrNull)
        } finally {
            repo.close()
        }
    }

    @Test
    fun `falls back to area dashboard when lovelace dashboard missing`() = runBlocking {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSocket = webSocket
                        webSocket.send("""{"type":"auth_required","ha_version":"2026.10.0"}""")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val obj = haJson.decodeFromString<JsonObject>(text)
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull
                        if (type == "auth") {
                            webSocket.send("""{"type":"auth_ok","ha_version":"2026.10.0"}""")
                            return
                        }
                        val id = obj["id"]?.jsonPrimitive?.long ?: return
                        when (type) {
                            "lovelace/config" -> webSocket.send(
                                """{"id":$id,"type":"result","success":false,"error":{"code":"config_not_found","message":"No config"}}""",
                            )
                            "config/area_registry/list" -> webSocket.send(
                                """{"id":$id,"type":"result","success":true,"result":[{"area_id":"kitchen","name":"Kitchen"}]}""",
                            )
                            "config/device_registry/list" -> webSocket.send(
                                """{"id":$id,"type":"result","success":true,"result":[]}""",
                            )
                            "config/entity_registry/list_for_display" -> webSocket.send(
                                """{"id":$id,"type":"result","success":true,"result":{
                                    "entity_categories":{"0":"diagnostic"},
                                    "entities":[
                                        {"ei":"light.kitchen_pendant","ai":"kitchen","en":"Pendant"},
                                        {"ei":"sensor.rssi","ai":"kitchen","ec":0}
                                    ]
                                }}""",
                            )
                            "subscribe_entities" -> {
                                webSocket.send("""{"id":$id,"type":"result","success":true,"result":null}""")
                                webSocket.send(
                                    """{"id":$id,"type":"event","event":{"a":{
                                        "light.kitchen_pendant":{"s":"off","a":{"friendly_name":"Kitchen Pendant"},"lc":1700000000.0},
                                        "sensor.rssi":{"s":"-55","a":{"friendly_name":"RSSI"},"lc":1700000000.0}
                                    }}}""",
                                )
                            }
                        }
                    }
                },
            ),
        )

        val repo = HaRepository(okHttp)
        try {
            repo.connect(HaConnectionConfig("http://127.0.0.1:${server.port}", "ha-tok", "supersonic"))
            withTimeout(5_000) {
                repo.state.first {
                    it.dashboard.source == DashboardSource.AREAS &&
                        it.dashboard.tabs.any { t -> t.title == "Kitchen" }
                }
            }
            val kitchen = repo.state.value.dashboard.tabs.first { it.title == "Kitchen" }
            // Diagnostic sensor should be excluded automatically.
            assertEquals(1, kitchen.items.size)
        } finally {
            repo.close()
        }
    }
}
