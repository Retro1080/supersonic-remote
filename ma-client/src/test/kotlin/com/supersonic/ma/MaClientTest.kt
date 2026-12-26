package com.supersonic.ma

import com.supersonic.ma.model.MaMediaImage
import com.supersonic.ma.model.MaPlayerState
import com.supersonic.ma.model.MaQueueOption
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class MaClientTest {
    private lateinit var server: MockWebServer
    private lateinit var okHttp: OkHttpClient
    private val receivedCommands = CopyOnWriteArrayList<JsonObject>()
    @Volatile
    private var serverSocket: WebSocket? = null

    @Before
    fun setUp() {
        receivedCommands.clear()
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
    fun `token handshake loads players queues and applies live events`() = runBlocking {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSocket = webSocket
                        webSocket.send(
                            """{"server_id":"ma-1","server_version":"2.10.0","schema_version":63,"name":"Home MA"}""",
                        )
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val req = maJson.decodeFromString<JsonObject>(text)
                        receivedCommands.add(req)
                        val msgId = req["message_id"]!!.jsonPrimitive.content
                        when (req["command"]?.jsonPrimitive?.contentOrNull) {
                            "auth" -> webSocket.send(
                                """{"message_id":"$msgId","result":{"user":{"user_id":"u1","username":"remote","role":"admin"}}}""",
                            )
                            "players/all" -> webSocket.send(
                                """{"message_id":"$msgId","result":[
                                    {"player_id":"kitchen","display_name":"Kitchen","available":true,"enabled":true,"state":"playing","volume_level":40,"group_members":["kitchen","dining"],"group_volume":50},
                                    {"player_id":"office","display_name":"Office","available":true,"enabled":true,"state":"idle","volume_level":25}
                                ]}""",
                            )
                            "player_queues/all" -> webSocket.send(
                                """{"message_id":"$msgId","result":[
                                    {"queue_id":"kitchen","available":true,"items":2,"shuffle_enabled":false,"repeat_mode":"off","elapsed_time":12.5,"state":"playing"}
                                ]}""",
                            )
                            "player_queues/items" -> webSocket.send(
                                """{"message_id":"$msgId","result":[
                                    {"queue_item_id":"q1","name":"Track One","duration":180.0}
                                ]}""",
                            )
                            else -> webSocket.send("""{"message_id":"$msgId","result":{}}""")
                        }
                    }
                },
            ),
        )

        val repo = MaRepository(okHttp)
        try {
            val baseUrl = "http://127.0.0.1:${server.port}"
            repo.connect(MaConnectionConfig(baseUrl = baseUrl, token = "secret-tok"), defaultPlayerId = "kitchen")

            withTimeout(5_000) {
                repo.state.first {
                    it.connectionState is MaConnectionState.Connected &&
                        it.players.size == 2 &&
                        it.activeQueueItems.size == 1
                }
            }

            assertEquals("2.10.0", repo.state.value.serverInfo?.serverVersion)
            assertEquals("kitchen", repo.state.value.selectedPlayer?.playerId)
            assertEquals("Track One", repo.state.value.activeQueueItems.first().displayTitle)

            // Live player update + queue time update
            serverSocket?.send(
                """{"event":"player_updated","object_id":"office","data":{"player_id":"office","display_name":"Office","available":true,"enabled":true,"state":"playing","volume_level":60}}""",
            )
            serverSocket?.send(
                """{"event":"queue_time_updated","object_id":"kitchen","data":45.0}""",
            )

            withTimeout(5_000) {
                repo.state.first {
                    it.players.firstOrNull { p -> p.playerId == "office" }?.state == MaPlayerState.PLAYING &&
                        it.queues["kitchen"]?.elapsedTime == 45.0
                }
            }

            // Grouped leader volume step should call players/cmd/group_volume
            val stepResult = repo.stepVolume(5)
            assertTrue(stepResult.isSuccess)
            assertEquals(55, stepResult.getOrNull())
            val groupVolCmd = receivedCommands.last { it["command"]?.jsonPrimitive?.contentOrNull == "players/cmd/group_volume" }
            assertEquals(55, groupVolCmd["args"]!!.jsonObject["volume_level"]!!.jsonPrimitive.content.toInt())

            // Single player volume step should call players/cmd/volume_set
            repo.selectPlayer("office")
            val officeStep = repo.stepVolume(-10)
            assertEquals(50, officeStep.getOrNull())
            val singleVolCmd = receivedCommands.last { it["command"]?.jsonPrimitive?.contentOrNull == "players/cmd/volume_set" }
            assertEquals("office", singleVolCmd["args"]!!.jsonObject["player_id"]!!.jsonPrimitive.content)
            assertEquals(50, singleVolCmd["args"]!!.jsonObject["volume_level"]!!.jsonPrimitive.content.toInt())

            // play_media command payload
            val item = com.supersonic.ma.model.MaMediaItem(
                itemId = "42",
                provider = "library",
                name = "Test Album",
                mediaType = "album",
                uri = "library://album/42",
            )
            assertTrue(repo.playItem(item, MaQueueOption.NEXT).isSuccess)
            val playCmd = receivedCommands.last { it["command"]?.jsonPrimitive?.contentOrNull == "player_queues/play_media" }
            assertEquals("next", playCmd["args"]!!.jsonObject["option"]!!.jsonPrimitive.content)
        } finally {
            repo.close()
        }
    }

    @Test
    fun `username password login obtains token and authenticates`() = runBlocking {
        var savedToken: String? = null
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSocket = webSocket
                        webSocket.send("""{"server_id":"ma-2","schema_version":63}""")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val req = maJson.decodeFromString<JsonObject>(text)
                        val msgId = req["message_id"]!!.jsonPrimitive.content
                        when (req["command"]?.jsonPrimitive?.contentOrNull) {
                            "auth/login" -> webSocket.send(
                                """{"message_id":"$msgId","result":{"success":true,"access_token":"minted-123","user":{"username":"alice"}}}""",
                            )
                            "auth" -> {
                                val tok = req["args"]!!.jsonObject["token"]!!.jsonPrimitive.content
                                assertEquals("minted-123", tok)
                                webSocket.send("""{"message_id":"$msgId","result":{"user":{"username":"alice"}}}""")
                            }
                            else -> webSocket.send("""{"message_id":"$msgId","result":[]}""")
                        }
                    }
                },
            ),
        )

        val client = MaClient(okHttp, onTokenReceived = { savedToken = it })
        try {
            client.connect(
                MaConnectionConfig(
                    baseUrl = "http://127.0.0.1:${server.port}",
                    username = "alice",
                    password = "pw",
                ),
            )
            withTimeout(5_000) {
                client.connectionState.first { it is MaConnectionState.Connected }
            }
            assertEquals("minted-123", savedToken)
        } finally {
            client.close()
        }
    }

    @Test
    fun `image resolver supports opaque proxy legacy proxy and direct urls`() {
        val direct = MaMediaImage(path = "https://cdn.example.com/art.jpg", provider = "spotify", remotelyAccessible = true)
        assertEquals("https://cdn.example.com/art.jpg", MaImageResolver.resolve("http://ma:8095", direct, 63))

        val opaque = MaMediaImage(path = "/local/a.jpg", provider = "fs", proxyId = "abc 123")
        val opaqueUrl = MaImageResolver.resolve("http://ma:8095/", opaque, 63, size = 256)
        assertEquals("http://ma:8095/imageproxy/abc%20123?size=256&checksum=", opaqueUrl)

        val legacy = MaMediaImage(path = "/local/a b.jpg", provider = "fs--1")
        val legacyUrl = MaImageResolver.resolve("http://ma:8095", legacy, 25, size = 128)
        assertNotNull(legacyUrl)
        assertTrue(legacyUrl!!.startsWith("http://ma:8095/imageproxy?path="))
        assertTrue(legacyUrl.contains("size=128"))

        assertEquals("ws://192.168.1.5:8095/ma/ws", MaConnectionConfig("http://192.168.1.5:8095/ma/").wsUrl)
        assertEquals("wss://ma.home/ws", MaConnectionConfig("https://ma.home/ws").wsUrl)
    }
}
