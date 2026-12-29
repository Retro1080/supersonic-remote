package com.supersonic.remote.hdmi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.util.Log
import com.supersonic.ha.HaRepository
import com.supersonic.ma.MaRepository
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.ui.icons.MdiIconRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.nio.ByteBuffer
import java.util.concurrent.Executors

enum class HdmiSource {
    OFF,
    LOVELACE,
    MAGIC_MIRROR,
}

data class HdmiStatus(
    val available: Boolean = false,
    val cableConnected: Boolean = false,
    val outputActive: Boolean = false,
    val activeSource: HdmiSource = HdmiSource.OFF,
    val width: Int = 0,
    val height: Int = 0,
    val lastError: String? = null,
    val lastFrameAtMs: Long = 0L,
)

/**
 * Manages the HTC Supersonic HDMI output (`/dev/graphics/fb1`) lifecycle:
 *  - Auto-detects HDMI cable attach/detach and opens/closes `/dev/graphics/fb1`
 *  - Polls the `supersonic_hdmi_renderer` HA add-on for Lovelace JPEG frames (with ETag caching)
 *  - Falls back to the native Magic Mirror renderer when no renderer URL is configured or reachable
 *  - Releases framebuffer RAM immediately when undocked or disabled
 */
class HdmiDisplayController(
    context: Context,
    private val configFlow: StateFlow<RemoteConfig>,
    private val haRepositoryProvider: () -> HaRepository,
    private val maRepositoryProvider: () -> MaRepository,
    private val httpClientProvider: () -> OkHttpClient,
    mdiIcons: MdiIconRegistry,
    private val scope: CoroutineScope,
) {
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SupersonicHdmi").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val magicMirror = MagicMirrorRenderer(context, mdiIcons, httpClientProvider)
    private val lovelaceClient = LovelaceFrameClient(httpClientProvider)

    private val _status = MutableStateFlow(HdmiStatus(available = HdmiFramebuffer.isAvailable))
    val status: StateFlow<HdmiStatus> = _status.asStateFlow()

    @Volatile
    private var forceRefresh: Boolean = false

    private var loopJob: Job? = null

    fun start() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch(dispatcher) {
            runLoop()
        }
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
        scope.launch(dispatcher) {
            HdmiFramebuffer.close()
            magicMirror.release()
            _status.value = HdmiStatus(available = HdmiFramebuffer.isAvailable)
        }
    }

    fun triggerRefresh() {
        forceRefresh = true
    }

    suspend fun testRendererHealth(baseUrl: String): Result<String> = withContext(dispatcher) {
        lovelaceClient.checkHealth(baseUrl)
    }

    private suspend fun runLoop() {
        if (!HdmiFramebuffer.isAvailable) {
            Log.i(TAG, "HDMI framebuffer not available on this device")
            _status.value = HdmiStatus(available = false)
            return
        }

        var dims: HdmiFramebuffer.Dimensions? = null
        var frameBitmap: Bitmap? = null
        var frameCanvas: Canvas? = null
        var directBuffer: ByteBuffer? = null

        var activeSource = HdmiSource.OFF
        var lastEtag: String? = null
        var lastLovelaceKey: String? = null
        var lastLovelacePollMs = 0L
        var consecutiveLovelaceErrors = 0
        var nextLovelaceProbeAtMs = 0L
        var lastError: String? = null
        var lastMirrorSnapshot: MagicMirrorRenderer.MirrorSnapshot? = null
        var lastFrameAtMs = 0L

        fun tearDownFramebuffer() {
            if (dims != null) {
                HdmiFramebuffer.close()
                dims = null
            }
            frameBitmap?.recycle()
            frameBitmap = null
            frameCanvas = null
            directBuffer = null
            magicMirror.release()
            activeSource = HdmiSource.OFF
            lastEtag = null
            lastLovelaceKey = null
            lastMirrorSnapshot = null
            consecutiveLovelaceErrors = 0
            nextLovelaceProbeAtMs = 0L
        }

        try {
            while (scope.isActive) {
                val cfg = configFlow.value
                val cableConnected = HdmiFramebuffer.isCableConnected()

                if (!cfg.hdmiEnabled || !cableConnected) {
                    if (dims != null) {
                        Log.i(TAG, "Disabling HDMI output (enabled=${cfg.hdmiEnabled}, cable=$cableConnected)")
                        tearDownFramebuffer()
                    }
                    _status.value = HdmiStatus(
                        available = true,
                        cableConnected = cableConnected,
                        outputActive = false,
                        activeSource = HdmiSource.OFF,
                        lastError = null,
                        lastFrameAtMs = lastFrameAtMs,
                    )
                    delay(IDLE_POLL_MS)
                    continue
                }

                // Open /dev/graphics/fb1 when cable is connected & enabled.
                if (dims == null) {
                    val opened = HdmiFramebuffer.open(DEFAULT_WIDTH, DEFAULT_HEIGHT)
                    if (opened == null) {
                        lastError = "Unable to open /dev/graphics/fb1"
                        _status.value = HdmiStatus(
                            available = true,
                            cableConnected = true,
                            outputActive = false,
                            activeSource = HdmiSource.OFF,
                            lastError = lastError,
                        )
                        delay(ERROR_RETRY_MS)
                        continue
                    }
                    dims = opened
                    frameBitmap = Bitmap.createBitmap(opened.width, opened.height, Bitmap.Config.RGB_565)
                    frameCanvas = Canvas(frameBitmap!!)
                    directBuffer = ByteBuffer.allocateDirect(opened.width * opened.height * 2)
                    activeSource = HdmiSource.OFF
                    lastEtag = null
                    lastLovelaceKey = null
                    lastMirrorSnapshot = null
                    consecutiveLovelaceErrors = 0
                    nextLovelaceProbeAtMs = 0L
                    lastError = null
                    Log.i(TAG, "HDMI output active (${opened.width}x${opened.height})")
                }

                val currentDims = dims!!
                val bmp = frameBitmap!!
                val canvas = frameCanvas!!
                val buf = directBuffer!!
                val now = SystemClock.elapsedRealtime()
                val refreshRequested = forceRefresh
                if (refreshRequested) {
                    forceRefresh = false
                    lastEtag = null
                    lastMirrorSnapshot = null
                    nextLovelaceProbeAtMs = 0L
                }

                val wantsLovelace = cfg.hdmiMode == RemoteConfig.HDMI_MODE_LOVELACE ||
                    (cfg.hdmiMode == RemoteConfig.HDMI_MODE_AUTO && cfg.hasHdmiRenderer)
                val inFallbackCooldown = cfg.hdmiMode == RemoteConfig.HDMI_MODE_AUTO &&
                    consecutiveLovelaceErrors >= LOVELACE_FALLBACK_THRESHOLD &&
                    now < nextLovelaceProbeAtMs

                var renderedMagicMirror = false

                if (wantsLovelace && !inFallbackCooldown) {
                    val lovelaceKey = "${cfg.hdmiRendererUrl}|${cfg.hdmiDashboardPath}|${cfg.hdmiZoom}|${cfg.hdmiJpegQuality}"
                    if (lovelaceKey != lastLovelaceKey) {
                        lastLovelaceKey = lovelaceKey
                        lastEtag = null
                        lastLovelacePollMs = 0L
                        consecutiveLovelaceErrors = 0
                    }

                    val intervalMs = cfg.hdmiRefreshIntervalSec.coerceIn(1, 60) * 1000L
                    val shouldPoll = refreshRequested ||
                        activeSource != HdmiSource.LOVELACE ||
                        (now - lastLovelacePollMs) >= intervalMs

                    if (shouldPoll) {
                        lastLovelacePollMs = now
                        when (
                            val res = lovelaceClient.fetchFrameInto(
                                baseUrl = cfg.hdmiRendererUrl,
                                dashboardPath = cfg.hdmiDashboardPath,
                                width = currentDims.width,
                                height = currentDims.height,
                                zoom = cfg.hdmiZoom,
                                quality = cfg.hdmiJpegQuality,
                                targetBitmap = bmp,
                                lastEtag = lastEtag,
                            )
                        ) {
                            is LovelaceFrameClient.FrameResult.Updated -> {
                                consecutiveLovelaceErrors = 0
                                lastError = null
                                lastEtag = res.etag
                                lastMirrorSnapshot = null
                                if (HdmiFramebuffer.blitBitmap(bmp, buf)) {
                                    activeSource = HdmiSource.LOVELACE
                                    lastFrameAtMs = System.currentTimeMillis()
                                }
                            }
                            LovelaceFrameClient.FrameResult.NotModified -> {
                                consecutiveLovelaceErrors = 0
                                lastError = null
                                activeSource = HdmiSource.LOVELACE
                            }
                            is LovelaceFrameClient.FrameResult.Error -> {
                                consecutiveLovelaceErrors++
                                lastError = res.message
                                Log.w(TAG, "Lovelace frame fetch failed ($consecutiveLovelaceErrors): ${res.message}")
                                if (cfg.hdmiMode == RemoteConfig.HDMI_MODE_AUTO &&
                                    consecutiveLovelaceErrors >= LOVELACE_FALLBACK_THRESHOLD
                                ) {
                                    nextLovelaceProbeAtMs = now + LOVELACE_REPROBE_MS
                                    renderedMagicMirror = true
                                }
                            }
                        }
                    }
                } else {
                    if (!wantsLovelace) {
                        lastError = null
                    }
                    renderedMagicMirror = true
                }

                if (renderedMagicMirror) {
                    val snapshot = magicMirror.buildSnapshot(
                        cfg = cfg,
                        haState = haRepositoryProvider().state.value,
                        maState = maRepositoryProvider().state.value,
                    )
                    if (refreshRequested ||
                        activeSource != HdmiSource.MAGIC_MIRROR ||
                        snapshot != lastMirrorSnapshot
                    ) {
                        magicMirror.render(canvas, currentDims.width, currentDims.height, snapshot)
                        if (HdmiFramebuffer.blitBitmap(bmp, buf)) {
                            activeSource = HdmiSource.MAGIC_MIRROR
                            lastMirrorSnapshot = snapshot
                            lastEtag = null
                            lastFrameAtMs = System.currentTimeMillis()
                        }
                    }
                }

                _status.value = HdmiStatus(
                    available = true,
                    cableConnected = true,
                    outputActive = true,
                    activeSource = activeSource,
                    width = currentDims.width,
                    height = currentDims.height,
                    lastError = lastError,
                    lastFrameAtMs = lastFrameAtMs,
                )

                delay(ACTIVE_TICK_MS)
            }
        } finally {
            tearDownFramebuffer()
        }
    }

    companion object {
        private const val TAG = "HdmiDisplayController"
        private const val DEFAULT_WIDTH = 1280
        private const val DEFAULT_HEIGHT = 720
        private const val IDLE_POLL_MS = 2_000L
        private const val ACTIVE_TICK_MS = 500L
        private const val ERROR_RETRY_MS = 3_000L
        private const val LOVELACE_FALLBACK_THRESHOLD = 2
        private const val LOVELACE_REPROBE_MS = 30_000L
    }
}
