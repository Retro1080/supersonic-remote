package com.supersonic.ha

import com.supersonic.ha.model.DashboardSource
import com.supersonic.ha.model.HaArea
import com.supersonic.ha.model.HaCompressedStateEvent
import com.supersonic.ha.model.HaDashboard
import com.supersonic.ha.model.HaDevice
import com.supersonic.ha.model.HaEntity
import com.supersonic.ha.model.HaEntityRegistryDisplayResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient

data class HaUiState(
    val connectionState: HaConnectionState = HaConnectionState.Disconnected,
    val haVersion: String? = null,
    val dashboard: HaDashboard = HaDashboard(DashboardSource.AREAS, emptyList()),
    val entities: Map<String, HaEntity> = emptyMap(),
    val favoriteEntityIds: Set<String> = emptySet(),
    val httpBaseUrl: String = "",
    val lastError: String? = null,
)

class HaRepository(
    okHttpClient: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onFavoritesChanged: (Set<String>) -> Unit = {},
) {
    val client = HaClient(okHttpClient, scope)

    private val _state = MutableStateFlow(HaUiState())
    val state: StateFlow<HaUiState> = _state.asStateFlow()

    @Volatile
    private var currentConfig: HaConnectionConfig? = null

    @Volatile
    private var ledAlertEntityId: String? = null

    @Volatile
    private var cachedAreas: List<HaArea> = emptyList()

    @Volatile
    private var cachedDevices: List<HaDevice> = emptyList()

    @Volatile
    private var cachedRegistry: HaEntityRegistryDisplayResponse? = null

    @Volatile
    private var activeSubId: Long? = null

    init {
        scope.launch {
            client.connectionState.collect { conn ->
                _state.update {
                    it.copy(
                        connectionState = conn,
                        lastError = when (conn) {
                            is HaConnectionState.AuthError -> conn.message
                            is HaConnectionState.Error -> conn.message
                            else -> null
                        },
                    )
                }
                if (conn is HaConnectionState.Connected) {
                    loadDashboardAndSubscribe()
                }
            }
        }
        scope.launch {
            client.haVersion.collect { v ->
                _state.update { it.copy(haVersion = v) }
            }
        }
    }

    fun connect(
        config: HaConnectionConfig,
        favorites: Set<String> = _state.value.favoriteEntityIds,
        alertEntityId: String? = null,
    ) {
        currentConfig = config
        ledAlertEntityId = alertEntityId?.takeIf { it.isNotBlank() }
        _state.update {
            it.copy(
                httpBaseUrl = config.httpBaseUrl,
                favoriteEntityIds = favorites,
            )
        }
        client.connect(config)
    }

    fun disconnect() {
        client.disconnect()
    }

    fun reconnectNow() {
        client.reconnectNow()
    }

    suspend fun refresh() {
        if (client.connectionState.value is HaConnectionState.Connected) {
            loadDashboardAndSubscribe()
        } else {
            reconnectNow()
        }
    }

    fun toggleFavorite(entityId: String) {
        val current = _state.value.favoriteEntityIds
        val updated = if (entityId in current) current - entityId else current + entityId
        onFavoritesChanged(updated)
        _state.update { st ->
            val newDashboard = if (st.dashboard.source == DashboardSource.AREAS) {
                AreaDashboardBuilder.build(cachedAreas, cachedDevices, cachedRegistry, st.entities, updated)
            } else {
                st.dashboard
            }
            st.copy(favoriteEntityIds = updated, dashboard = newDashboard)
        }
    }

    suspend fun loadDashboardAndSubscribe() {
        val cfg = currentConfig ?: return
        activeSubId?.let { prev ->
            activeSubId = null
            runCatching { client.unsubscribe(prev) }
        }

        val lovelaceDashboard = if (cfg.dashboardPath.isNotBlank()) {
            val raw = client.getLovelaceConfig(cfg.dashboardPath)
            raw?.let { LovelaceConfigParser.parse(it) }
        } else {
            null
        }

        if (lovelaceDashboard != null && !lovelaceDashboard.isEmpty) {
            val ids = LovelaceConfigParser.referencedEntityIds(lovelaceDashboard).toMutableSet()
            ledAlertEntityId?.let { ids.add(it) }
            _state.update { it.copy(dashboard = lovelaceDashboard, entities = emptyMap()) }
            subscribeWithFallback(ids)
        } else {
            cachedAreas = client.getAreas()
            cachedDevices = client.getDevices()
            cachedRegistry = client.getEntityRegistryDisplay()
            val placeholder = AreaDashboardBuilder.build(
                cachedAreas,
                cachedDevices,
                cachedRegistry,
                _state.value.entities,
                _state.value.favoriteEntityIds,
            )
            _state.update { it.copy(dashboard = placeholder) }
            subscribeWithFallback(entityIds = null, rebuildAreasAfterInitial = true)
        }
    }

    private suspend fun subscribeWithFallback(
        entityIds: Set<String>?,
        rebuildAreasAfterInitial: Boolean = false,
    ) {
        val subRes = client.subscribeEntities(entityIds) { event ->
            applyCompressedEvent(event, rebuildAreasAfterInitial)
        }
        if (subRes.isSuccess) {
            activeSubId = subRes.getOrNull()
            return
        }

        // Fallback for older HA servers without subscribe_entities.
        val initialStates = client.getStates()
            .filter { entityIds == null || it.entityId in entityIds }
            .associateBy { it.entityId }
        _state.update { st ->
            val dash = if (rebuildAreasAfterInitial) {
                AreaDashboardBuilder.build(cachedAreas, cachedDevices, cachedRegistry, initialStates, st.favoriteEntityIds)
            } else {
                st.dashboard
            }
            st.copy(entities = initialStates, dashboard = dash)
        }
        val evRes = client.subscribeStateChangedEvents { newEntity, entityId ->
            if (entityIds != null && entityId !in entityIds) return@subscribeStateChangedEvents
            _state.update { st ->
                val updated = if (newEntity == null) {
                    st.entities - entityId
                } else {
                    st.entities + (entityId to newEntity)
                }
                val dash = if (rebuildAreasAfterInitial && newEntity != null && entityId !in st.entities) {
                    AreaDashboardBuilder.build(cachedAreas, cachedDevices, cachedRegistry, updated, st.favoriteEntityIds)
                } else {
                    st.dashboard
                }
                st.copy(entities = updated, dashboard = dash)
            }
        }
        activeSubId = evRes.getOrNull()
    }

    private fun applyCompressedEvent(event: HaCompressedStateEvent, rebuildAreas: Boolean) {
        _state.update { st ->
            val next = st.entities.toMutableMap()
            var structureChanged = false

            event.added?.forEach { (id, comp) ->
                if (id !in next) structureChanged = true
                next[id] = comp.toEntity(id)
            }
            event.changed?.forEach { (id, diff) ->
                val existing = next[id]
                val attrs = existing?.attributes?.toMutableMap() ?: mutableMapOf()
                diff.minus?.attributes?.forEach { attrs.remove(it) }
                diff.plus?.attributes?.forEach { (k, v) -> attrs[k] = v }
                val newState = diff.plus?.state?.let { diff.plus.stateAsString() } ?: existing?.state.orEmpty()
                val lc = diff.plus?.lastChanged?.toLong() ?: existing?.lastChangedEpochSec
                val lu = diff.plus?.lastUpdated?.toLong() ?: existing?.lastUpdatedEpochSec
                if (existing == null) structureChanged = true
                next[id] = HaEntity(
                    entityId = id,
                    state = newState,
                    attributes = attrs,
                    lastChangedEpochSec = lc,
                    lastUpdatedEpochSec = lu,
                )
            }
            event.removed?.forEach { id ->
                if (next.remove(id) != null) structureChanged = true
            }

            val nextDashboard = if (rebuildAreas && st.dashboard.source == DashboardSource.AREAS && structureChanged) {
                AreaDashboardBuilder.build(cachedAreas, cachedDevices, cachedRegistry, next, st.favoriteEntityIds)
            } else {
                st.dashboard
            }
            st.copy(entities = next, dashboard = nextDashboard)
        }
    }

    // --- Domain Control Actions ---

    suspend fun toggleEntity(entity: HaEntity): Result<Boolean> {
        return when (entity.domain) {
            "light", "switch", "fan", "input_boolean" ->
                client.callService(entity.domain, "toggle", entity.entityId)
            "cover" -> {
                val svc = if (entity.state == "open" || entity.state == "opening") "close_cover" else "open_cover"
                client.callService("cover", svc, entity.entityId)
            }
            "lock" -> {
                val svc = if (entity.state == "locked") "unlock" else "lock"
                client.callService("lock", svc, entity.entityId)
            }
            "scene" -> client.callService("scene", "turn_on", entity.entityId)
            "script" -> client.callService("script", "turn_on", entity.entityId)
            "button" -> client.callService("button", "press", entity.entityId)
            "media_player" -> client.callService("media_player", "media_play_pause", entity.entityId)
            "vacuum" -> {
                val svc = if (entity.state == "cleaning") "return_to_base" else "start"
                client.callService("vacuum", svc, entity.entityId)
            }
            else -> Result.success(false)
        }
    }

    suspend fun setLightPower(entityId: String, on: Boolean): Result<Boolean> =
        client.callService("light", if (on) "turn_on" else "turn_off", entityId)

    suspend fun setLightBrightness(entityId: String, brightness: Int): Result<Boolean> {
        val clamped = brightness.coerceIn(0, 255)
        return if (clamped == 0) {
            client.callService("light", "turn_off", entityId)
        } else {
            client.callService("light", "turn_on", entityId, mapOf("brightness" to JsonPrimitive(clamped)))
        }
    }

    suspend fun setLightColorTemp(entityId: String, kelvin: Int): Result<Boolean> =
        client.callService("light", "turn_on", entityId, mapOf("color_temp_kelvin" to JsonPrimitive(kelvin)))

    suspend fun setLightRgb(entityId: String, r: Int, g: Int, b: Int): Result<Boolean> =
        client.callService(
            "light",
            "turn_on",
            entityId,
            mapOf("rgb_color" to JsonArray(listOf(JsonPrimitive(r), JsonPrimitive(g), JsonPrimitive(b)))),
        )

    suspend fun setClimateTemp(entityId: String, temperature: Double): Result<Boolean> =
        client.callService("climate", "set_temperature", entityId, mapOf("temperature" to JsonPrimitive(temperature)))

    suspend fun setClimateHvacMode(entityId: String, hvacMode: String): Result<Boolean> =
        client.callService("climate", "set_hvac_mode", entityId, mapOf("hvac_mode" to JsonPrimitive(hvacMode)))

    suspend fun setCoverPosition(entityId: String, position: Int): Result<Boolean> =
        client.callService("cover", "set_cover_position", entityId, mapOf("position" to JsonPrimitive(position.coerceIn(0, 100))))

    suspend fun coverAction(entityId: String, action: String): Result<Boolean> =
        client.callService("cover", action, entityId)

    suspend fun setFanPercentage(entityId: String, percentage: Int): Result<Boolean> {
        val clamped = percentage.coerceIn(0, 100)
        return if (clamped == 0) {
            client.callService("fan", "turn_off", entityId)
        } else {
            client.callService("fan", "set_percentage", entityId, mapOf("percentage" to JsonPrimitive(clamped)))
        }
    }

    suspend fun lockAction(entityId: String, lock: Boolean): Result<Boolean> =
        client.callService("lock", if (lock) "lock" else "unlock", entityId)

    suspend fun vacuumAction(entityId: String, action: String): Result<Boolean> =
        client.callService("vacuum", action, entityId)

    suspend fun alarmAction(entityId: String, action: String, code: String? = null): Result<Boolean> {
        val data = if (!code.isNullOrBlank()) mapOf("code" to JsonPrimitive(code)) else emptyMap()
        return client.callService("alarm_control_panel", action, entityId, data)
    }

    suspend fun mediaPlayerAction(entityId: String, action: String, volumeLevel: Double? = null): Result<Boolean> {
        val data = if (volumeLevel != null) {
            mapOf("volume_level" to JsonPrimitive(volumeLevel.coerceIn(0.0, 1.0)))
        } else {
            emptyMap()
        }
        return client.callService("media_player", action, entityId, data)
    }

    suspend fun setValvePosition(entityId: String, position: Int): Result<Boolean> =
        client.callService("valve", "set_valve_position", entityId, mapOf("position" to JsonPrimitive(position.coerceIn(0, 100))))

    suspend fun setNumberValue(domain: String, entityId: String, value: Double): Result<Boolean> =
        client.callService(domain, "set_value", entityId, mapOf("value" to JsonPrimitive(value)))

    fun close() {
        client.close()
        scope.cancel()
    }
}
