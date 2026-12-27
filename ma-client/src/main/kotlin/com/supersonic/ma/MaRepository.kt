package com.supersonic.ma

import com.supersonic.ma.model.MaLoginResponse
import com.supersonic.ma.model.MaMediaItem
import com.supersonic.ma.model.MaMediaType
import com.supersonic.ma.model.MaPlayer
import com.supersonic.ma.model.MaPlayerState
import com.supersonic.ma.model.MaQueue
import com.supersonic.ma.model.MaQueueItem
import com.supersonic.ma.model.MaQueueOption
import com.supersonic.ma.model.MaSearchResult
import com.supersonic.ma.model.MaServerInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

data class MaUiState(
    val connectionState: MaConnectionState = MaConnectionState.Disconnected,
    val serverInfo: MaServerInfo? = null,
    val players: List<MaPlayer> = emptyList(),
    val allPlayers: Map<String, MaPlayer> = emptyMap(),
    val queues: Map<String, MaQueue> = emptyMap(),
    val activePlayerId: String? = null,
    val activeQueueItems: List<MaQueueItem> = emptyList(),
    val httpBaseUrl: String = "",
    val lastError: String? = null,
) {
    val selectedPlayer: MaPlayer?
        get() = players.firstOrNull { it.playerId == activePlayerId }
            ?: players.firstOrNull { it.state == MaPlayerState.PLAYING }
            ?: players.firstOrNull()

    val selectedQueue: MaQueue?
        get() {
            val player = selectedPlayer ?: return null
            val groupId = player.activeGroup?.takeIf { it.isNotBlank() }
            return (groupId?.let { queues[it] }) ?: queues[player.playerId]
        }

    /** Individual member speakers when the selected player is a group or syncgroup. */
    val selectedGroupMembers: List<MaPlayer>
        get() {
            val player = selectedPlayer ?: return emptyList()
            val leader = when {
                !player.groupMembers.isNullOrEmpty() &&
                    (player.type == "group" || player.groupMembers.size > 1) -> player
                !player.activeGroup.isNullOrBlank() -> allPlayers[player.activeGroup] ?: player
                !player.syncedTo.isNullOrBlank() -> allPlayers[player.syncedTo] ?: player
                else -> player
            }
            val memberIds = LinkedHashSet<String>()
            leader.groupMembers?.let { memberIds.addAll(it) }
            allPlayers.values
                .filter { it.syncedTo == leader.playerId }
                .forEach { memberIds.add(it.playerId) }
            if (leader.type == "group") {
                memberIds.remove(leader.playerId)
            }
            if (memberIds.isEmpty()) return emptyList()
            if (leader.type != "group" && memberIds.size <= 1) return emptyList()
            return memberIds
                .mapNotNull { allPlayers[it] }
                .sortedBy { it.label.lowercase() }
        }

    fun resolveArtworkUrl(item: MaMediaItem?, size: Int = MaImageResolver.DEFAULT_SIZE_PX): String? {
        return MaImageResolver.resolve(
            httpBaseUrl = httpBaseUrl,
            image = item?.bestImage,
            schemaVersion = serverInfo?.schemaVersion,
            size = size,
        )
    }

    fun resolveArtworkUrl(queueItem: MaQueueItem?, size: Int = MaImageResolver.DEFAULT_SIZE_PX): String? {
        if (queueItem == null) return null
        MaImageResolver.resolveRawUrl(httpBaseUrl, queueItem.streamMetadataImageUrl)?.let { return it }
        return MaImageResolver.resolve(
            httpBaseUrl = httpBaseUrl,
            image = queueItem.bestImage,
            schemaVersion = serverInfo?.schemaVersion,
            size = size,
        )
    }

    fun resolveCurrentArtworkUrl(size: Int = MaImageResolver.DEFAULT_SIZE_PX): String? {
        val queue = selectedQueue
        resolveArtworkUrl(queue?.currentItem, size)?.let { return it }
        return MaImageResolver.resolveRawUrl(httpBaseUrl, selectedPlayer?.currentMedia?.imageUrl)
    }
}

class MaRepository(
    private val okHttpClient: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onTokenReceived: (String) -> Unit = {},
    private val onActivePlayerChanged: (String) -> Unit = {},
) {
    val client = MaClient(okHttpClient, scope, onTokenReceived)

    private val _state = MutableStateFlow(MaUiState())
    val state: StateFlow<MaUiState> = _state.asStateFlow()

    @Volatile
    private var preferredPlayerId: String? = null

    @Volatile
    private var rawPlayers: Map<String, MaPlayer> = emptyMap()

    @Volatile
    private var lastConfig: MaConnectionConfig? = null

    init {
        scope.launch {
            client.connectionState.collect { conn ->
                _state.update {
                    it.copy(
                        connectionState = conn,
                        lastError = when (conn) {
                            is MaConnectionState.AuthError -> conn.message
                            is MaConnectionState.Error -> conn.message
                            else -> null
                        },
                    )
                }
                if (conn is MaConnectionState.Connected) {
                    loadInitialState()
                }
            }
        }
        scope.launch {
            client.serverInfo.collect { info ->
                _state.update { it.copy(serverInfo = info) }
            }
        }
        scope.launch {
            client.events.collect { event ->
                handleEvent(event)
            }
        }
    }

    fun connect(config: MaConnectionConfig, defaultPlayerId: String? = null) {
        lastConfig = config
        if (!defaultPlayerId.isNullOrBlank()) {
            preferredPlayerId = defaultPlayerId
        }
        _state.update { it.copy(httpBaseUrl = config.httpBaseUrl) }
        client.connect(config)
    }

    fun disconnect() {
        client.disconnect()
    }

    fun reconnectNow() {
        client.reconnectNow()
    }

    fun selectPlayer(playerId: String) {
        preferredPlayerId = playerId
        onActivePlayerChanged(playerId)
        _state.update { it.copy(activePlayerId = playerId) }
        scope.launch {
            refreshActiveQueueItems()
        }
    }

    suspend fun loginForToken(baseUrl: String, username: String, password: String): Result<String> {
        val cfg = MaConnectionConfig(baseUrl = baseUrl, deviceName = "HTC Supersonic")
        if (!cfg.isConfigured) return Result.failure(MaRpcException("Invalid MA URL"))
        val tokenDeferred = CompletableDeferred<Result<String>>()
        val req = try {
            Request.Builder().url(cfg.wsUrl).build()
        } catch (e: IllegalArgumentException) {
            return Result.failure(MaRpcException("Invalid MA URL: ${cfg.wsUrl}"))
        }
        val loginReq = MaRequests.login(username, password, cfg.deviceName)
        val wsRef = AtomicReference<WebSocket?>(null)
        val ws = okHttpClient.newWebSocket(
            req,
            object : WebSocketListener() {
                private var sent = false
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = runCatching { maJson.decodeFromString<kotlinx.serialization.json.JsonObject>(text) }.getOrNull()
                        ?: return
                    if (!sent && obj.containsKey("server_id")) {
                        sent = true
                        webSocket.send(maJson.encodeToString(MaRequest.serializer(), loginReq))
                        return
                    }
                    val id = obj["message_id"]?.let { runCatching { it.toString().trim('"') }.getOrNull() }
                    if (id == loginReq.messageId) {
                        val resEl = obj["result"]
                        val login = resEl?.let {
                            runCatching { maJson.decodeFromJsonElement(MaLoginResponse.serializer(), it) }.getOrNull()
                        }
                        val token = login?.token
                        if (login?.success == true && !token.isNullOrBlank()) {
                            tokenDeferred.complete(Result.success(token))
                        } else {
                            val errMsg = login?.error
                                ?: obj["details"]?.toString()?.trim('"')
                                ?: "Login rejected"
                            tokenDeferred.complete(Result.failure(MaRpcException(errMsg)))
                        }
                        webSocket.close(1000, "Done")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!tokenDeferred.isCompleted) {
                        tokenDeferred.complete(Result.failure(MaRpcException(t.message ?: "Connection failed")))
                    }
                }
            },
        )
        wsRef.set(ws)
        val result = withTimeoutOrNull(12_000L) { tokenDeferred.await() }
            ?: Result.failure(MaRpcException("Login timed out"))
        wsRef.get()?.close(1000, "Done")
        return result
    }

    suspend fun loadInitialState() {
        val playersRes = client.sendForList<MaPlayer>(MaRequests.playersAll())
        val queuesRes = client.sendForList<MaQueue>(MaRequests.queuesAll())

        playersRes.onSuccess { list ->
            rawPlayers = list.associateBy { it.playerId }
        }
        val visible = filterAndSortPlayers(rawPlayers.values)
        val queueMap = queuesRes.getOrNull()?.associateBy { it.queueId }.orEmpty()

        val chosenId = pickActivePlayerId(visible, _state.value.activePlayerId)
        _state.update {
            it.copy(
                players = visible,
                allPlayers = rawPlayers,
                queues = if (queuesRes.isSuccess) queueMap else it.queues,
                activePlayerId = chosenId,
                lastError = playersRes.exceptionOrNull()?.message,
            )
        }
        refreshActiveQueueItems()
    }

    suspend fun refreshActiveQueueItems() {
        val queue = _state.value.selectedQueue ?: run {
            _state.update { it.copy(activeQueueItems = emptyList()) }
            return
        }
        client.sendForList<MaQueueItem>(MaRequests.queueItems(queue.queueId, limit = 100, offset = 0))
            .onSuccess { items ->
                if (_state.value.selectedQueue?.queueId == queue.queueId) {
                    _state.update { it.copy(activeQueueItems = items) }
                }
            }
    }

    suspend fun playPause(): Result<Unit> {
        val player = _state.value.selectedPlayer ?: return Result.failure(MaRpcException("No player selected"))
        val targetId = player.activeGroup?.takeIf { it.isNotBlank() } ?: player.playerId
        return client.sendRequest(MaRequests.playerCmd(targetId, "play_pause")).map {}
    }

    suspend fun next(): Result<Unit> {
        val player = _state.value.selectedPlayer ?: return Result.failure(MaRpcException("No player selected"))
        val targetId = player.activeGroup?.takeIf { it.isNotBlank() } ?: player.playerId
        return client.sendRequest(MaRequests.playerCmd(targetId, "next")).map {}
    }

    suspend fun previous(): Result<Unit> {
        val player = _state.value.selectedPlayer ?: return Result.failure(MaRpcException("No player selected"))
        val targetId = player.activeGroup?.takeIf { it.isNotBlank() } ?: player.playerId
        return client.sendRequest(MaRequests.playerCmd(targetId, "previous")).map {}
    }

    suspend fun seekTo(seconds: Long): Result<Unit> {
        val player = _state.value.selectedPlayer ?: return Result.failure(MaRpcException("No player selected"))
        val targetId = player.activeGroup?.takeIf { it.isNotBlank() } ?: player.playerId
        return client.sendRequest(MaRequests.seek(targetId, seconds)).map {}
    }

    /** Steps active speaker (or group leader) volume by [delta], returning the new volume (0..100). */
    suspend fun stepVolume(delta: Int): Result<Int> {
        val player = _state.value.selectedPlayer ?: return Result.failure(MaRpcException("No player selected"))
        val current = player.effectiveVolume.toInt()
        val next = (current + delta).coerceIn(0, 100)
        val res = if (player.isGroupedLeader) {
            client.sendRequest(MaRequests.setGroupVolume(player.playerId, next))
        } else {
            client.sendRequest(MaRequests.setVolume(player.playerId, next))
        }
        return res.map {
            // Optimistically update local player volume for snappy hardware rocker response.
            val updated = if (player.isGroupedLeader) {
                player.copy(groupVolume = next.toFloat())
            } else {
                player.copy(volumeLevel = next.toFloat())
            }
            applyPlayerUpdate(updated)
            next
        }
    }

    suspend fun setPlayerVolume(playerId: String, level: Int): Result<Unit> {
        val player = rawPlayers[playerId]
        val clamped = level.coerceIn(0, 100)
        val res = if (player?.isGroupedLeader == true) {
            client.sendRequest(MaRequests.setGroupVolume(playerId, clamped))
        } else {
            client.sendRequest(MaRequests.setVolume(playerId, clamped))
        }
        return res.map {
            player?.let { p ->
                applyPlayerUpdate(
                    if (p.isGroupedLeader) p.copy(groupVolume = clamped.toFloat())
                    else p.copy(volumeLevel = clamped.toFloat()),
                )
            }
        }
    }

    suspend fun toggleMute(playerId: String): Result<Unit> {
        val player = rawPlayers[playerId] ?: _state.value.selectedPlayer
            ?: return Result.failure(MaRpcException("No player"))
        val nextMuted = !player.effectiveMuted
        return if (player.isGroupedLeader) {
            client.sendRequest(MaRequests.setGroupMute(player.playerId, nextMuted)).map {}
        } else {
            client.sendRequest(MaRequests.setMute(player.playerId, nextMuted)).map {}
        }
    }

    /** Always sets an individual speaker's own volume, even if it is a syncgroup leader. */
    suspend fun setIndividualPlayerVolume(playerId: String, level: Int): Result<Unit> {
        val player = rawPlayers[playerId]
        val clamped = level.coerceIn(0, 100)
        return client.sendRequest(MaRequests.setVolume(playerId, clamped)).map {
            player?.let { p -> applyPlayerUpdate(p.copy(volumeLevel = clamped.toFloat())) }
        }
    }

    /** Always toggles an individual speaker's own mute state, even if it is a syncgroup leader. */
    suspend fun toggleIndividualMute(playerId: String): Result<Unit> {
        val player = rawPlayers[playerId] ?: return Result.failure(MaRpcException("Unknown player"))
        val nextMuted = !(player.volumeMuted ?: false)
        return client.sendRequest(MaRequests.setMute(playerId, nextMuted)).map {
            applyPlayerUpdate(player.copy(volumeMuted = nextMuted))
        }
    }

    suspend fun togglePower(playerId: String): Result<Unit> {
        val player = rawPlayers[playerId] ?: return Result.failure(MaRpcException("Unknown player"))
        val next = !(player.powered ?: true)
        return client.sendRequest(MaRequests.setPower(playerId, next)).map {}
    }

    suspend fun toggleShuffle(): Result<Unit> {
        val queue = _state.value.selectedQueue ?: return Result.failure(MaRpcException("No active queue"))
        return client.sendRequest(MaRequests.setShuffle(queue.queueId, !queue.shuffleEnabled)).map {}
    }

    suspend fun cycleRepeat(): Result<Unit> {
        val queue = _state.value.selectedQueue ?: return Result.failure(MaRpcException("No active queue"))
        return client.sendRequest(MaRequests.setRepeat(queue.queueId, queue.parsedRepeatMode.next())).map {}
    }

    suspend fun setGroupMembership(leaderId: String, memberId: String, joined: Boolean): Result<Unit> {
        return if (joined) {
            client.sendRequest(MaRequests.setGroupMembers(leaderId, addIds = listOf(memberId))).map {}
        } else {
            client.sendRequest(MaRequests.ungroup(memberId)).map {}
        }
    }

    suspend fun playQueueIndex(queueItemId: String): Result<Unit> {
        val queue = _state.value.selectedQueue ?: return Result.failure(MaRpcException("No active queue"))
        return client.sendRequest(MaRequests.playIndex(queue.queueId, queueItemId)).map {}
    }

    suspend fun removeQueueItem(queueItemId: String): Result<Unit> {
        val queue = _state.value.selectedQueue ?: return Result.failure(MaRpcException("No active queue"))
        return client.sendRequest(MaRequests.deleteQueueItem(queue.queueId, queueItemId)).map {}
    }

    suspend fun clearQueue(): Result<Unit> {
        val queue = _state.value.selectedQueue ?: return Result.failure(MaRpcException("No active queue"))
        return client.sendRequest(MaRequests.clearQueue(queue.queueId)).map {}
    }

    suspend fun transferQueue(targetPlayerId: String): Result<Unit> {
        val queue = _state.value.selectedQueue ?: return Result.failure(MaRpcException("No active queue"))
        val res = client.sendRequest(MaRequests.transferQueue(queue.queueId, targetPlayerId, true))
        if (res.isSuccess) {
            selectPlayer(targetPlayerId)
        }
        return res.map {}
    }

    suspend fun browseLibrary(
        kind: String,
        offset: Int = 0,
        limit: Int = 50,
        favoriteOnly: Boolean = false,
    ): Result<List<MaMediaItem>> {
        val fav = if (favoriteOnly) true else null
        return client.sendForList(MaRequests.listLibrary(kind, limit = limit, offset = offset, favorite = fav))
    }

    suspend fun getSubItems(item: MaMediaItem): Result<List<MaMediaItem>> {
        val req = when (item.parsedMediaType) {
            MaMediaType.ALBUM -> MaRequests.albumTracks(item.itemId, item.provider)
            MaMediaType.PLAYLIST -> MaRequests.playlistTracks(item.itemId, item.provider)
            MaMediaType.ARTIST -> MaRequests.artistAlbums(item.itemId, item.provider)
            else -> return Result.success(emptyList())
        }
        return client.sendForList(req)
    }

    suspend fun getArtistTracks(item: MaMediaItem): Result<List<MaMediaItem>> {
        return client.sendForList(MaRequests.artistTracks(item.itemId, item.provider))
    }

    suspend fun search(query: String, libraryOnly: Boolean = false): Result<MaSearchResult> {
        return client.sendForResult<MaSearchResult>(
            MaRequests.search(query, libraryOnly = libraryOnly),
        ).map { it ?: MaSearchResult() }
    }

    suspend fun playItem(item: MaMediaItem, option: MaQueueOption = MaQueueOption.PLAY): Result<Unit> {
        val player = _state.value.selectedPlayer ?: return Result.failure(MaRpcException("No player selected"))
        val targetId = player.activeGroup?.takeIf { it.isNotBlank() } ?: player.playerId
        return client.sendRequest(MaRequests.playMedia(targetId, listOf(item.resolvedUri), option)).map {}
    }

    suspend fun toggleFavorite(item: MaMediaItem): Result<Boolean> {
        val currentlyFav = item.favorite == true
        return if (currentlyFav) {
            client.sendRequest(MaRequests.removeFavorite(item.itemId, item.parsedMediaType)).map { false }
        } else {
            client.sendRequest(MaRequests.addFavorite(item.resolvedUri)).map { true }
        }
    }

    suspend fun toggleCurrentFavorite(): Result<Boolean> {
        val item = _state.value.selectedQueue?.currentItem?.mediaItem
            ?: return Result.failure(MaRpcException("No media item playing"))
        return toggleFavorite(item)
    }

    fun close() {
        client.close()
        scope.cancel()
    }

    private fun handleEvent(event: MaEvent) {
        when (event) {
            is MaEvent.PlayerAdded -> applyPlayerUpdate(event.player)
            is MaEvent.PlayerUpdated -> applyPlayerUpdate(event.player)
            is MaEvent.PlayerRemoved -> {
                rawPlayers = rawPlayers - event.playerId
                val visible = filterAndSortPlayers(rawPlayers.values)
                _state.update {
                    it.copy(
                        players = visible,
                        allPlayers = rawPlayers,
                        activePlayerId = pickActivePlayerId(visible, it.activePlayerId),
                    )
                }
            }
            is MaEvent.QueueAdded -> _state.update {
                it.copy(queues = it.queues + (event.queue.queueId to event.queue))
            }
            is MaEvent.QueueUpdated -> _state.update {
                it.copy(queues = it.queues + (event.queue.queueId to event.queue))
            }
            is MaEvent.QueueItemsUpdated -> {
                event.queue?.let { q ->
                    _state.update { it.copy(queues = it.queues + (q.queueId to q)) }
                }
                if (_state.value.selectedQueue?.queueId == event.queueId) {
                    scope.launch { refreshActiveQueueItems() }
                }
            }
            is MaEvent.QueueTimeUpdated -> _state.update { st ->
                val existing = st.queues[event.queueId] ?: return@update st
                val nowSec = System.currentTimeMillis() / 1000.0
                val updated = existing.copy(
                    elapsedTime = event.elapsedTime,
                    elapsedTimeLastUpdated = nowSec,
                )
                st.copy(queues = st.queues + (event.queueId to updated))
            }
        }
    }

    private fun applyPlayerUpdate(player: MaPlayer) {
        rawPlayers = rawPlayers + (player.playerId to player)
        val visible = filterAndSortPlayers(rawPlayers.values)
        _state.update {
            it.copy(
                players = visible,
                allPlayers = rawPlayers,
                activePlayerId = pickActivePlayerId(visible, it.activePlayerId),
            )
        }
    }

    private fun filterAndSortPlayers(all: Collection<MaPlayer>): List<MaPlayer> =
        all.filter { it.enabled && it.hidden != true && it.hideInUi != true }
            .sortedWith(compareByDescending<MaPlayer> { it.available }.thenBy { it.label.lowercase() })

    private fun pickActivePlayerId(players: List<MaPlayer>, currentId: String?): String? {
        if (players.isEmpty()) return null
        val pref = preferredPlayerId
        if (pref != null && players.any { it.playerId == pref }) return pref
        if (currentId != null && players.any { it.playerId == currentId }) return currentId
        return players.firstOrNull { it.state == MaPlayerState.PLAYING }?.playerId
            ?: players.firstOrNull { it.available }?.playerId
            ?: players.first().playerId
    }
}
