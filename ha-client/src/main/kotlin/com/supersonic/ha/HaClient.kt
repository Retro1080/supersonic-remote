package com.supersonic.ha

import com.supersonic.ha.model.HaArea
import com.supersonic.ha.model.HaCompressedStateEvent
import com.supersonic.ha.model.HaDevice
import com.supersonic.ha.model.HaEntity
import com.supersonic.ha.model.HaEntityRegistryDisplayResponse
import com.supersonic.ha.model.HaEntityRegistryEntry
import com.supersonic.ha.model.HaEntityStateResponse
import com.supersonic.ha.model.toDisplayResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

sealed class HaConnectionState {
    object Disconnected : HaConnectionState()
    object Connecting : HaConnectionState()
    object Authenticating : HaConnectionState()
    object Connected : HaConnectionState()
    data class AuthError(val message: String) : HaConnectionState()
    data class Error(val message: String) : HaConnectionState()
}

class HaWsException(message: String) : Exception(message)

class HaClient(
    private val okHttpClient: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _connectionState = MutableStateFlow<HaConnectionState>(HaConnectionState.Disconnected)
    val connectionState: StateFlow<HaConnectionState> = _connectionState.asStateFlow()

    private val _haVersion = MutableStateFlow<String?>(null)
    val haVersion: StateFlow<String?> = _haVersion.asStateFlow()

    private val nextId = AtomicLong(1L)
    private val pendingRpcs = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
    private val subscriptions = ConcurrentHashMap<Long, (JsonObject) -> Unit>()
    private val connectionGen = AtomicInteger(0)
    private val stoppedByUser = AtomicBoolean(false)

    @Volatile
    private var config: HaConnectionConfig? = null

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var backoffMs: Long = INITIAL_BACKOFF_MS

    fun connect(newConfig: HaConnectionConfig) {
        config = newConfig
        stoppedByUser.set(false)
        backoffMs = INITIAL_BACKOFF_MS
        reconnectJob?.cancel()
        if (!newConfig.isConfigured) {
            closeSocket()
            _connectionState.value = HaConnectionState.Disconnected
            return
        }
        openSocket(newConfig)
    }

    fun disconnect() {
        stoppedByUser.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        closeSocket()
        _connectionState.value = HaConnectionState.Disconnected
    }

    fun reconnectNow() {
        val cfg = config ?: return
        if (stoppedByUser.get() || !cfg.isConfigured) return
        if (_connectionState.value is HaConnectionState.Connected ||
            _connectionState.value is HaConnectionState.Connecting ||
            _connectionState.value is HaConnectionState.Authenticating
        ) {
            return
        }
        reconnectJob?.cancel()
        backoffMs = INITIAL_BACKOFF_MS
        openSocket(cfg)
    }

    suspend fun sendCommand(
        type: String,
        payload: Map<String, JsonElement> = emptyMap(),
        timeoutMs: Long = RPC_TIMEOUT_MS,
    ): Result<JsonObject> {
        val ws = socket ?: return Result.failure(HaWsException("Home Assistant is not connected"))
        val id = nextId.getAndIncrement()
        val msg = buildJsonObject {
            put("id", JsonPrimitive(id))
            put("type", JsonPrimitive(type))
            payload.forEach { (k, v) -> put(k, v) }
        }
        val deferred = CompletableDeferred<JsonObject>()
        pendingRpcs[id] = deferred
        if (!ws.send(haJson.encodeToString(msg))) {
            pendingRpcs.remove(id)
            return Result.failure(HaWsException("Failed to send $type"))
        }
        val response = withTimeoutOrNull(timeoutMs) {
            try {
                deferred.await()
            } catch (e: Throwable) {
                pendingRpcs.remove(id)
                return@withTimeoutOrNull null
            }
        }
        pendingRpcs.remove(id)
        if (response == null) {
            return Result.failure(HaWsException("Command timed out or connection closed: $type"))
        }
        val success = response["success"]?.jsonPrimitive?.booleanOrNull ?: true
        if (!success) {
            val errObj = response["error"] as? JsonObject
            val errMsg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
                ?: errObj?.get("code")?.jsonPrimitive?.contentOrNull
                ?: "Command failed: $type"
            return Result.failure(HaWsException(errMsg))
        }
        return Result.success(response)
    }

    suspend fun callService(
        domain: String,
        service: String,
        entityId: String? = null,
        serviceData: Map<String, JsonElement> = emptyMap(),
    ): Result<Boolean> {
        val payload = linkedMapOf<String, JsonElement>(
            "domain" to JsonPrimitive(domain),
            "service" to JsonPrimitive(service),
        )
        if (!entityId.isNullOrBlank()) {
            payload["target"] = buildJsonObject {
                put("entity_id", JsonPrimitive(entityId))
            }
        }
        if (serviceData.isNotEmpty()) {
            payload["service_data"] = buildJsonObject {
                serviceData.forEach { (k, v) -> put(k, v) }
            }
        }
        return sendCommand("call_service", payload).map { true }
    }

    suspend fun getLovelaceConfig(urlPath: String?): JsonObject? {
        val payload = if (urlPath.isNullOrBlank()) {
            emptyMap()
        } else {
            mapOf("url_path" to JsonPrimitive(urlPath))
        }
        val res = sendCommand("lovelace/config", payload).getOrNull() ?: return null
        return res["result"] as? JsonObject
    }

    suspend fun getAreas(): List<HaArea> {
        val res = sendCommand("config/area_registry/list").getOrNull() ?: return emptyList()
        val arr = res["result"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { runCatching { haJson.decodeFromJsonElement<HaArea>(it) }.getOrNull() }
    }

    suspend fun getDevices(): List<HaDevice> {
        val res = sendCommand("config/device_registry/list").getOrNull() ?: return emptyList()
        val arr = res["result"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { runCatching { haJson.decodeFromJsonElement<HaDevice>(it) }.getOrNull() }
    }

    suspend fun getEntityRegistryDisplay(): HaEntityRegistryDisplayResponse? {
        val displayRes = sendCommand("config/entity_registry/list_for_display").getOrNull()
        val resultObj = displayRes?.get("result") as? JsonObject
        if (resultObj != null) {
            val parsed = runCatching {
                haJson.decodeFromJsonElement<HaEntityRegistryDisplayResponse>(resultObj)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        // Fallback for older HA instances without list_for_display.
        val fullRes = sendCommand("config/entity_registry/list").getOrNull() ?: return null
        val arr = fullRes["result"] as? JsonArray ?: return null
        val entries = arr.mapNotNull {
            runCatching { haJson.decodeFromJsonElement<HaEntityRegistryEntry>(it) }.getOrNull()
        }
        return entries.toDisplayResponse()
    }

    suspend fun getStates(): List<HaEntity> {
        val res = sendCommand("get_states").getOrNull() ?: return emptyList()
        val arr = res["result"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull {
            runCatching { haJson.decodeFromJsonElement<HaEntityStateResponse>(it).toEntity() }.getOrNull()
        }
    }

    suspend fun subscribeEntities(
        entityIds: Set<String>?,
        onEvent: (HaCompressedStateEvent) -> Unit,
    ): Result<Long> {
        val ws = socket ?: return Result.failure(HaWsException("Home Assistant is not connected"))
        val id = nextId.getAndIncrement()
        val msg = buildJsonObject {
            put("id", JsonPrimitive(id))
            put("type", JsonPrimitive("subscribe_entities"))
            if (!entityIds.isNullOrEmpty()) {
                put("entity_ids", JsonArray(entityIds.map(::JsonPrimitive)))
            }
        }
        val deferred = CompletableDeferred<JsonObject>()
        pendingRpcs[id] = deferred
        subscriptions[id] = { eventObj ->
            val parsed = runCatching {
                haJson.decodeFromJsonElement<HaCompressedStateEvent>(eventObj)
            }.getOrNull()
            if (parsed != null) onEvent(parsed)
        }
        if (!ws.send(haJson.encodeToString(msg))) {
            pendingRpcs.remove(id)
            subscriptions.remove(id)
            return Result.failure(HaWsException("Failed to send subscribe_entities"))
        }
        val response = withTimeoutOrNull(RPC_TIMEOUT_MS) {
            try {
                deferred.await()
            } catch (e: Throwable) {
                null
            }
        }
        pendingRpcs.remove(id)
        val success = response?.get("success")?.jsonPrimitive?.booleanOrNull ?: false
        if (!success) {
            subscriptions.remove(id)
            val errMsg = (response?.get("error") as? JsonObject)
                ?.get("message")?.jsonPrimitive?.contentOrNull
                ?: "subscribe_entities failed"
            return Result.failure(HaWsException(errMsg))
        }
        return Result.success(id)
    }

    suspend fun subscribeStateChangedEvents(
        onStateChanged: (HaEntity?, String) -> Unit,
    ): Result<Long> {
        val ws = socket ?: return Result.failure(HaWsException("Home Assistant is not connected"))
        val id = nextId.getAndIncrement()
        val msg = buildJsonObject {
            put("id", JsonPrimitive(id))
            put("type", JsonPrimitive("subscribe_events"))
            put("event_type", JsonPrimitive("state_changed"))
        }
        val deferred = CompletableDeferred<JsonObject>()
        pendingRpcs[id] = deferred
        subscriptions[id] = { eventObj ->
            val data = eventObj["data"] as? JsonObject
            val entityId = data?.get("entity_id")?.jsonPrimitive?.contentOrNull
            if (entityId != null) {
                val newStateEl = data["new_state"]
                val newEntity = if (newStateEl == null || newStateEl is JsonNull) {
                    null
                } else {
                    runCatching { haJson.decodeFromJsonElement<HaEntityStateResponse>(newStateEl).toEntity() }
                        .getOrNull()
                }
                onStateChanged(newEntity, entityId)
            }
        }
        if (!ws.send(haJson.encodeToString(msg))) {
            pendingRpcs.remove(id)
            subscriptions.remove(id)
            return Result.failure(HaWsException("Failed to send subscribe_events"))
        }
        val response = withTimeoutOrNull(RPC_TIMEOUT_MS) {
            try {
                deferred.await()
            } catch (e: Throwable) {
                null
            }
        }
        pendingRpcs.remove(id)
        val success = response?.get("success")?.jsonPrimitive?.booleanOrNull ?: false
        if (!success) {
            subscriptions.remove(id)
            return Result.failure(HaWsException("subscribe_events failed"))
        }
        return Result.success(id)
    }

    suspend fun unsubscribe(subscriptionId: Long) {
        subscriptions.remove(subscriptionId)
        sendCommand("unsubscribe_events", mapOf("subscription" to JsonPrimitive(subscriptionId)))
    }

    fun close() {
        disconnect()
        scope.cancel()
    }

    private fun openSocket(cfg: HaConnectionConfig) {
        closeSocket()
        val gen = connectionGen.incrementAndGet()
        _connectionState.value = HaConnectionState.Connecting

        val request = try {
            Request.Builder().url(cfg.wsUrl).build()
        } catch (e: IllegalArgumentException) {
            _connectionState.value = HaConnectionState.Error("Invalid HA URL: ${cfg.wsUrl}")
            return
        }

        socket = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (gen != connectionGen.get()) {
                        webSocket.close(1000, "Superseded")
                    }
                    // Wait for auth_required message from HA server.
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (gen != connectionGen.get()) return
                    handleMessage(gen, cfg, webSocket, text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (gen != connectionGen.get()) return
                    onSocketLost(reason.ifBlank { "Closed ($code)" })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (gen != connectionGen.get()) return
                    onSocketLost(t.message ?: t.javaClass.simpleName)
                }
            },
        )
    }

    private fun closeSocket() {
        connectionGen.incrementAndGet()
        val old = socket
        socket = null
        subscriptions.clear()
        failAllPending("Connection closed")
        old?.close(1000, "Closing")
    }

    private fun onSocketLost(reason: String) {
        socket = null
        subscriptions.clear()
        failAllPending(reason)
        if (stoppedByUser.get()) {
            _connectionState.value = HaConnectionState.Disconnected
            return
        }
        if (_connectionState.value is HaConnectionState.AuthError) return
        _connectionState.value = HaConnectionState.Error(reason)
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (stoppedByUser.get()) return
        val cfg = config ?: return
        if (!cfg.isConfigured) return
        val waitMs = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(waitMs)
            if (!stoppedByUser.get()) {
                openSocket(cfg)
            }
        }
    }

    private fun failAllPending(reason: String) {
        val err = HaWsException(reason)
        val it = pendingRpcs.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            entry.value.completeExceptionally(err)
            it.remove()
        }
    }

    private fun handleMessage(gen: Int, cfg: HaConnectionConfig, webSocket: WebSocket, text: String) {
        val obj = runCatching { haJson.decodeFromString<JsonObject>(text) }.getOrNull() ?: return
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return

        when (type) {
            "auth_required" -> {
                _connectionState.value = HaConnectionState.Authenticating
                val authMsg = buildJsonObject {
                    put("type", JsonPrimitive("auth"))
                    put("access_token", JsonPrimitive(cfg.token))
                }
                webSocket.send(haJson.encodeToString(authMsg))
            }
            "auth_ok" -> {
                if (gen != connectionGen.get()) return
                backoffMs = INITIAL_BACKOFF_MS
                _haVersion.value = obj["ha_version"]?.jsonPrimitive?.contentOrNull
                _connectionState.value = HaConnectionState.Connected
            }
            "auth_invalid" -> {
                if (gen != connectionGen.get()) return
                val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: "Invalid access token"
                _connectionState.value = HaConnectionState.AuthError(msg)
                webSocket.close(1000, "Auth invalid")
            }
            "result" -> {
                val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return
                pendingRpcs[id]?.complete(obj)
            }
            "event" -> {
                val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return
                val eventObj = obj["event"] as? JsonObject ?: return
                subscriptions[id]?.invoke(eventObj)
            }
        }
    }

    companion object {
        private const val RPC_TIMEOUT_MS = 15_000L
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L
    }
}
