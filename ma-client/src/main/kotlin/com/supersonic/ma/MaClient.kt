package com.supersonic.ma

import com.supersonic.ma.model.MaAuthResponse
import com.supersonic.ma.model.MaLoginResponse
import com.supersonic.ma.model.MaPlayer
import com.supersonic.ma.model.MaQueue
import com.supersonic.ma.model.MaServerInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed class MaConnectionState {
    object Disconnected : MaConnectionState()
    object Connecting : MaConnectionState()
    object Authenticating : MaConnectionState()
    object Connected : MaConnectionState()
    data class AuthError(val message: String) : MaConnectionState()
    data class Error(val message: String) : MaConnectionState()
}

sealed class MaEvent {
    data class PlayerAdded(val player: MaPlayer) : MaEvent()
    data class PlayerUpdated(val player: MaPlayer) : MaEvent()
    data class PlayerRemoved(val playerId: String) : MaEvent()
    data class QueueAdded(val queue: MaQueue) : MaEvent()
    data class QueueUpdated(val queue: MaQueue) : MaEvent()
    data class QueueItemsUpdated(val queueId: String, val queue: MaQueue?) : MaEvent()
    data class QueueTimeUpdated(val queueId: String, val elapsedTime: Double) : MaEvent()
}

class MaRpcException(message: String) : Exception(message)

class MaClient(
    private val okHttpClient: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onTokenReceived: (String) -> Unit = {},
) {
    private val _connectionState = MutableStateFlow<MaConnectionState>(MaConnectionState.Disconnected)
    val connectionState: StateFlow<MaConnectionState> = _connectionState.asStateFlow()

    private val _serverInfo = MutableStateFlow<MaServerInfo?>(null)
    val serverInfo: StateFlow<MaServerInfo?> = _serverInfo.asStateFlow()

    private val _events = MutableSharedFlow<MaEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<MaEvent> = _events.asSharedFlow()

    private val pendingRpcs = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val connectionGen = AtomicInteger(0)
    private val stoppedByUser = AtomicBoolean(false)

    @Volatile
    private var config: MaConnectionConfig? = null

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var backoffMs: Long = INITIAL_BACKOFF_MS

    @Volatile
    private var authInProgress = false

    fun connect(newConfig: MaConnectionConfig) {
        config = newConfig
        stoppedByUser.set(false)
        backoffMs = INITIAL_BACKOFF_MS
        reconnectJob?.cancel()
        if (!newConfig.isConfigured) {
            closeSocket()
            _connectionState.value = MaConnectionState.Disconnected
            return
        }
        openSocket(newConfig)
    }

    fun disconnect() {
        stoppedByUser.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        closeSocket()
        _connectionState.value = MaConnectionState.Disconnected
    }

    fun reconnectNow() {
        val cfg = config ?: return
        if (stoppedByUser.get() || !cfg.isConfigured) return
        if (_connectionState.value is MaConnectionState.Connected ||
            _connectionState.value is MaConnectionState.Connecting ||
            _connectionState.value is MaConnectionState.Authenticating
        ) {
            return
        }
        reconnectJob?.cancel()
        backoffMs = INITIAL_BACKOFF_MS
        openSocket(cfg)
    }

    suspend fun sendRequest(request: MaRequest, timeoutMs: Long = RPC_TIMEOUT_MS): Result<JsonObject> {
        val ws = socket ?: return Result.failure(MaRpcException("Music Assistant is not connected"))
        val deferred = CompletableDeferred<JsonObject>()
        pendingRpcs[request.messageId] = deferred
        val payload = maJson.encodeToString(request)
        if (!ws.send(payload)) {
            pendingRpcs.remove(request.messageId)
            return Result.failure(MaRpcException("Failed to send ${request.command}"))
        }
        val response = withTimeoutOrNull(timeoutMs) {
            try {
                deferred.await()
            } catch (e: Throwable) {
                pendingRpcs.remove(request.messageId)
                return@withTimeoutOrNull null
            }
        }
        pendingRpcs.remove(request.messageId)
        if (response == null) {
            return Result.failure(MaRpcException("Request timed out or connection closed: ${request.command}"))
        }
        if (response.containsKey("error_code")) {
            val errorText = response["details"]?.jsonPrimitive?.contentOrNull
                ?: response["error"]?.jsonPrimitive?.contentOrNull
                ?: "Server error ${response["error_code"]}"
            return Result.failure(MaRpcException(errorText))
        }
        return Result.success(response)
    }

    suspend inline fun <reified T : Any> sendForResult(request: MaRequest): Result<T?> {
        val response = sendRequest(request).getOrElse { return Result.failure(it) }
        val resultEl: JsonElement = response["result"] ?: return Result.success(null)
        if (resultEl is JsonNull) return Result.success(null)
        return runCatching { maJson.decodeFromJsonElement<T>(resultEl) }
    }

    suspend inline fun <reified T : Any> sendForList(request: MaRequest): Result<List<T>> {
        val response = sendRequest(request).getOrElse { return Result.failure(it) }
        val resultEl = response["result"] ?: return Result.success(emptyList())
        if (resultEl is JsonNull) return Result.success(emptyList())
        if (resultEl !is JsonArray) return Result.success(emptyList())
        val parsed = resultEl.mapNotNull { elem ->
            runCatching { maJson.decodeFromJsonElement<T>(elem) }.getOrNull()
        }
        return Result.success(parsed)
    }

    fun close() {
        disconnect()
        scope.cancel()
    }

    private fun openSocket(cfg: MaConnectionConfig) {
        closeSocket()
        val gen = connectionGen.incrementAndGet()
        authInProgress = false
        _connectionState.value = MaConnectionState.Connecting

        val request = try {
            Request.Builder().url(cfg.wsUrl).build()
        } catch (e: IllegalArgumentException) {
            _connectionState.value = MaConnectionState.Error("Invalid MA URL: ${cfg.wsUrl}")
            return
        }

        socket = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (gen != connectionGen.get()) {
                        webSocket.close(1000, "Superseded")
                        return
                    }
                    // Wait for ServerInfo handshake before authenticating.
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (gen != connectionGen.get()) return
                    scope.launch {
                        handleMessage(gen, cfg, text)
                    }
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
        failAllPending("Connection closed")
        old?.close(1000, "Closing")
    }

    private fun onSocketLost(reason: String) {
        socket = null
        authInProgress = false
        failAllPending(reason)
        if (stoppedByUser.get()) {
            _connectionState.value = MaConnectionState.Disconnected
            return
        }
        val current = _connectionState.value
        if (current is MaConnectionState.AuthError) {
            // Do not spin-retry rejected credentials.
            return
        }
        _connectionState.value = MaConnectionState.Error(reason)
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
        val err = MaRpcException(reason)
        val iterator = pendingRpcs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            entry.value.completeExceptionally(err)
            iterator.remove()
        }
    }

    private suspend fun handleMessage(gen: Int, cfg: MaConnectionConfig, text: String) {
        val obj = runCatching { maJson.decodeFromString<JsonObject>(text) }.getOrNull() ?: return

        val msgId = obj["message_id"]?.jsonPrimitive?.contentOrNull
        if (msgId != null) {
            val waiter = pendingRpcs[msgId]
            if (waiter != null) {
                waiter.complete(obj)
                return
            }
        }

        if (obj.containsKey("server_id")) {
            val info = runCatching { maJson.decodeFromJsonElement<MaServerInfo>(obj) }.getOrNull()
            if (info != null) {
                _serverInfo.value = info
                if (!authInProgress && gen == connectionGen.get()) {
                    authInProgress = true
                    performAuth(gen, cfg)
                }
            }
            return
        }

        if (obj.containsKey("event")) {
            parseEvent(obj)?.let { _events.emit(it) }
        }
    }

    private suspend fun performAuth(gen: Int, cfg: MaConnectionConfig) {
        _connectionState.value = MaConnectionState.Authenticating
        val token = cfg.token?.trim().orEmpty()
        val username = cfg.username?.trim().orEmpty()
        val password = cfg.password.orEmpty()

        when {
            token.isNotEmpty() -> {
                val res = sendRequest(MaRequests.auth(token, cfg.deviceName))
                if (gen != connectionGen.get()) return
                res.fold(
                    onSuccess = {
                        backoffMs = INITIAL_BACKOFF_MS
                        _connectionState.value = MaConnectionState.Connected
                    },
                    onFailure = { err ->
                        val msg = err.message.orEmpty()
                        if (msg.contains("unknown", ignoreCase = true) ||
                            msg.contains("not found", ignoreCase = true)
                        ) {
                            // Older unauthenticated MA server without `auth` command.
                            backoffMs = INITIAL_BACKOFF_MS
                            _connectionState.value = MaConnectionState.Connected
                        } else {
                            _connectionState.value = MaConnectionState.AuthError(msg.ifBlank { "Token rejected" })
                        }
                    },
                )
            }

            username.isNotEmpty() && password.isNotEmpty() -> {
                val loginRes = sendForResult<MaLoginResponse>(MaRequests.login(username, password, cfg.deviceName))
                if (gen != connectionGen.get()) return
                val loginData = loginRes.getOrElse { err ->
                    _connectionState.value = MaConnectionState.AuthError(err.message ?: "Login failed")
                    return
                }
                val newToken = loginData?.token
                if (loginData == null || !loginData.success || newToken.isNullOrBlank()) {
                    _connectionState.value = MaConnectionState.AuthError(
                        loginData?.error ?: "Invalid username or password",
                    )
                    return
                }
                onTokenReceived(newToken)
                val authRes = sendForResult<MaAuthResponse>(MaRequests.auth(newToken, cfg.deviceName))
                if (gen != connectionGen.get()) return
                authRes.fold(
                    onSuccess = {
                        backoffMs = INITIAL_BACKOFF_MS
                        _connectionState.value = MaConnectionState.Connected
                    },
                    onFailure = { err ->
                        _connectionState.value = MaConnectionState.AuthError(err.message ?: "Auth failed")
                    },
                )
            }

            else -> {
                // Attempt unauthenticated access (legacy LAN servers).
                val probe = sendRequest(MaRequests.playersAll())
                if (gen != connectionGen.get()) return
                probe.fold(
                    onSuccess = {
                        backoffMs = INITIAL_BACKOFF_MS
                        _connectionState.value = MaConnectionState.Connected
                    },
                    onFailure = { err ->
                        _connectionState.value = MaConnectionState.AuthError(
                            err.message ?: "Authentication required",
                        )
                    },
                )
            }
        }
    }

    private fun parseEvent(obj: JsonObject): MaEvent? {
        val type = obj["event"]?.jsonPrimitive?.contentOrNull ?: return null
        val objectId = obj["object_id"]?.jsonPrimitive?.contentOrNull
        val data = obj["data"] ?: return null
        return runCatching {
            when (type) {
                "player_added" -> MaEvent.PlayerAdded(maJson.decodeFromJsonElement(data))
                "player_updated" -> MaEvent.PlayerUpdated(maJson.decodeFromJsonElement(data))
                "player_removed" -> {
                    val id = objectId ?: data.jsonPrimitive.contentOrNull ?: return null
                    MaEvent.PlayerRemoved(id)
                }
                "queue_added" -> MaEvent.QueueAdded(maJson.decodeFromJsonElement(data))
                "queue_updated" -> MaEvent.QueueUpdated(maJson.decodeFromJsonElement(data))
                "queue_items_updated" -> {
                    val queue = runCatching { maJson.decodeFromJsonElement<MaQueue>(data) }.getOrNull()
                    val qid = objectId ?: queue?.queueId ?: return null
                    MaEvent.QueueItemsUpdated(qid, queue)
                }
                "queue_time_updated" -> {
                    val qid = objectId ?: return null
                    val elapsed = data.jsonPrimitive.contentOrNull?.toDoubleOrNull() ?: return null
                    MaEvent.QueueTimeUpdated(qid, elapsed)
                }
                else -> null
            }
        }.getOrNull()
    }

    companion object {
        private const val RPC_TIMEOUT_MS = 15_000L
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L
    }
}
