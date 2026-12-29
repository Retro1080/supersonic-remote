package com.supersonic.remote

import androidx.multidex.MultiDexApplication
import com.supersonic.ha.HaConnectionConfig
import com.supersonic.ha.HaRepository
import com.supersonic.ma.MaConnectionConfig
import com.supersonic.ma.MaRepository
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.config.RemoteConfigStore
import com.supersonic.remote.hardware.LedController
import com.supersonic.remote.hardware.StatusBarBridge
import com.supersonic.remote.hdmi.HdmiDisplayController
import com.supersonic.remote.net.NetworkMonitor
import com.supersonic.remote.net.OkHttpFactory
import com.supersonic.remote.ota.OtaManager
import com.supersonic.remote.ui.icons.MdiIconRegistry
import com.supersonic.remote.ui.images.ArtworkLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class AppContainer(private val app: SupersonicRemoteApp) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val configStore = RemoteConfigStore(app)
    val mdiIcons = MdiIconRegistry(app)

    private val _configFlow = MutableStateFlow(loadInitialConfig())
    val configFlow: StateFlow<RemoteConfig> = _configFlow.asStateFlow()

    private val _activeRoomFlow = MutableStateFlow(_configFlow.value.defaultRoom)
    val activeRoomFlow: StateFlow<String> = _activeRoomFlow.asStateFlow()

    @Volatile
    private var currentAllowInsecureTls: Boolean = _configFlow.value.allowInsecureTls

    @Volatile
    var wsOkHttpClient: OkHttpClient = OkHttpFactory.buildWebSocketClient(currentAllowInsecureTls)
        private set

    @Volatile
    var httpClient: OkHttpClient = OkHttpFactory.buildHttpClient(wsOkHttpClient)
        private set

    @Volatile
    var artworkLoader: ArtworkLoader = ArtworkLoader(app, httpClient)
        private set

    @Volatile
    var haRepository: HaRepository = createHaRepository(wsOkHttpClient)
        private set

    @Volatile
    var maRepository: MaRepository = createMaRepository(wsOkHttpClient)
        private set

    @Volatile
    var ledController: LedController = LedController(haRepository, maRepository, appScope)
        private set

    @Volatile
    var statusBarBridge: StatusBarBridge = createStatusBarBridge()
        private set

    val hdmiController = HdmiDisplayController(
        context = app,
        configFlow = configFlow,
        haRepositoryProvider = { haRepository },
        maRepositoryProvider = { maRepository },
        httpClientProvider = { httpClient },
        mdiIcons = mdiIcons,
        scope = appScope,
    )

    val otaManager = OtaManager(app, configStore, configFlow, appScope)

    private val networkMonitor = NetworkMonitor(app) {
        haRepository.reconnectNow()
        maRepository.reconnectNow()
        hdmiController.triggerRefresh()
        otaManager.maybeAutoCheck()
    }

    init {
        connectWithConfig(_configFlow.value)
        statusBarBridge.start()
        hdmiController.start()
        networkMonitor.start()
        appScope.launch {
            delay(5_000L)
            otaManager.maybeAutoCheck()
        }
    }

    private fun loadInitialConfig(): RemoteConfig {
        val stored = configStore.load()
        if (stored.hasAnyServer) return stored
        return configStore.importFromSdCard().getOrNull()?.first ?: stored
    }

    private fun createHaRepository(client: OkHttpClient): HaRepository =
        HaRepository(
            okHttpClient = client,
            onFavoritesChanged = { favs ->
                val updated = configStore.update { it.copy(favoriteEntityIds = favs) }
                _configFlow.value = updated
            },
        )

    private fun createMaRepository(client: OkHttpClient): MaRepository =
        MaRepository(
            okHttpClient = client,
            onTokenReceived = { token ->
                val updated = configStore.update { it.copy(maToken = token) }
                _configFlow.value = updated
            },
            onActivePlayerChanged = { playerId ->
                val updated = configStore.update { it.copy(defaultPlayerId = playerId) }
                _configFlow.value = updated
            },
        )

    private fun createStatusBarBridge(): StatusBarBridge =
        StatusBarBridge(
            context = app,
            configFlow = configFlow,
            haRepository = haRepository,
            maRepository = maRepository,
            activeRoomFlow = activeRoomFlow,
            scope = appScope,
        )

    fun setActiveRoomTitle(title: String) {
        _activeRoomFlow.value = title
    }

    fun applyConfig(newConfig: RemoteConfig, rebuildNetwork: Boolean = false) {
        configStore.save(newConfig)
        _configFlow.value = newConfig

        if (rebuildNetwork || newConfig.allowInsecureTls != currentAllowInsecureTls) {
            currentAllowInsecureTls = newConfig.allowInsecureTls
            statusBarBridge.stop()
            ledController.stop()
            haRepository.close()
            maRepository.close()
            wsOkHttpClient = OkHttpFactory.buildWebSocketClient(currentAllowInsecureTls)
            httpClient = OkHttpFactory.buildHttpClient(wsOkHttpClient)
            artworkLoader = ArtworkLoader(app, httpClient)
            haRepository = createHaRepository(wsOkHttpClient)
            maRepository = createMaRepository(wsOkHttpClient)
            ledController = LedController(haRepository, maRepository, appScope)
            statusBarBridge = createStatusBarBridge()
            statusBarBridge.start()
        }
        connectWithConfig(newConfig)
        hdmiController.triggerRefresh()
    }

    private fun connectWithConfig(cfg: RemoteConfig) {
        if (cfg.hasHaConfig) {
            haRepository.connect(
                config = HaConnectionConfig(
                    baseUrl = cfg.haUrl,
                    token = cfg.haToken,
                    dashboardPath = cfg.haDashboard,
                ),
                favorites = cfg.favoriteEntityIds,
                alertEntityId = cfg.ledAlertEntity,
            )
        } else {
            haRepository.disconnect()
        }

        ledController.configure(
            mode = cfg.ledMode,
            entityId = cfg.ledAlertEntity,
            hasHaConfig = cfg.hasHaConfig,
            hasMaConfig = cfg.hasMaConfig,
        )

        if (cfg.hasMaConfig) {
            maRepository.connect(
                config = MaConnectionConfig(
                    baseUrl = cfg.maUrl,
                    token = cfg.maToken,
                    username = cfg.maUsername,
                    password = cfg.maPassword,
                ),
                defaultPlayerId = cfg.defaultPlayerId,
            )
        } else {
            maRepository.disconnect()
        }
    }

    fun getCurrentConfig(): RemoteConfig = _configFlow.value
}

class SupersonicRemoteApp : MultiDexApplication() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
