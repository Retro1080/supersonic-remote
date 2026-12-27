package com.supersonic.remote.ota

import android.content.Context
import android.net.ConnectivityManager
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.config.RemoteConfigStore
import com.supersonic.remote.net.OkHttpFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class OtaUiState(
    val installed: InstalledVersions,
    val checking: Boolean = false,
    val lastCheckedMs: Long = 0L,
    val appRelease: OtaReleaseCandidate? = null,
    val romRelease: OtaReleaseCandidate? = null,
    val errorMessage: String? = null,
    val busyKind: OtaKind? = null,
    val statusText: String? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val verifiedDownload: VerifiedDownload? = null,
    val installError: String? = null,
    val fallbackApkFile: File? = null,
    val dismissedBannerSignature: String? = null,
) {
    val hasAppUpdate: Boolean get() = appRelease?.isNewer == true
    val hasRomUpdate: Boolean get() = romRelease?.isNewer == true
    val hasAnyUpdate: Boolean get() = hasAppUpdate || hasRomUpdate

    val bannerSignature: String?
        get() {
            if (!hasAnyUpdate) return null
            val appTag = if (hasAppUpdate) appRelease?.tagName.orEmpty() else ""
            val romTag = if (hasRomUpdate) romRelease?.tagName.orEmpty() else ""
            return "$appTag|$romTag"
        }

    val shouldShowBanner: Boolean
        get() = bannerSignature != null && bannerSignature != dismissedBannerSignature
}

class OtaManager(
    private val context: Context,
    private val configStore: RemoteConfigStore,
    private val configFlow: StateFlow<RemoteConfig>,
    private val scope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    // Always validate TLS strictly against GitHub even if allowInsecureTls is enabled for LAN HA/MA.
    private val githubClient: OkHttpClient = OkHttpFactory.buildWebSocketClient(allowInsecureTls = false)
        .newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(0, TimeUnit.MILLISECONDS)
        .build()

    val installer = OtaInstaller(context, configStore, githubClient)

    private val _state = MutableStateFlow(
        OtaUiState(
            installed = installer.readInstalledVersions(),
            lastCheckedMs = prefs.getLong(KEY_LAST_CHECK_MS, 0L),
            dismissedBannerSignature = prefs.getString(KEY_DISMISSED_BANNER, null),
        ),
    )
    val state: StateFlow<OtaUiState> = _state.asStateFlow()

    private var downloadJob: Job? = null

    fun maybeAutoCheck() {
        val cfg = configFlow.value
        if (!cfg.otaAutoCheck) return
        if (!isWifiConnected()) return
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (System.currentTimeMillis() - last < AUTO_CHECK_INTERVAL_MS) return
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        if (_state.value.checking) return
        val repo = configFlow.value.otaRepo.trim().ifEmpty { RemoteConfig.DEFAULT_OTA_REPO }
        val installed = installer.readInstalledVersions()
        _state.update {
            it.copy(
                installed = installed,
                checking = true,
                errorMessage = if (manual) null else it.errorMessage,
            )
        }

        scope.launch {
            val res = runCatching { fetchReleases(repo) }
            val now = System.currentTimeMillis()
            res.fold(
                onSuccess = { releases ->
                    prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()
                    val appCandidate = OtaVersionParser.selectLatestAppRelease(releases, installed.appSemVer)
                    val romCandidate = OtaVersionParser.selectLatestRomRelease(releases, installed.romVersion)
                    _state.update {
                        it.copy(
                            installed = installed,
                            checking = false,
                            lastCheckedMs = now,
                            appRelease = appCandidate,
                            romRelease = romCandidate,
                            errorMessage = null,
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            checking = false,
                            errorMessage = if (manual) (err.message ?: "Failed to check releases") else it.errorMessage,
                        )
                    }
                },
            )
        }
    }

    fun dismissBannerForCurrentAvailable() {
        val sig = _state.value.bannerSignature ?: return
        prefs.edit().putString(KEY_DISMISSED_BANNER, sig).apply()
        _state.update { it.copy(dismissedBannerSignature = sig) }
    }

    fun startDownload(candidate: OtaReleaseCandidate) {
        if (downloadJob?.isActive == true) return
        val cfg = configFlow.value
        _state.update {
            it.copy(
                busyKind = candidate.kind,
                statusText = "Preparing ${candidate.assetName}…",
                downloadedBytes = 0L,
                totalBytes = candidate.assetSizeBytes,
                verifiedDownload = null,
                installError = null,
                fallbackApkFile = null,
            )
        }
        downloadJob = scope.launch {
            val res = installer.downloadAndVerify(
                candidate = candidate,
                currentConfig = cfg,
                onStatus = { status ->
                    _state.update { it.copy(statusText = status) }
                },
                onProgress = { dl, total ->
                    _state.update { it.copy(downloadedBytes = dl, totalBytes = total) }
                },
            )
            res.fold(
                onSuccess = { verified ->
                    _state.update {
                        it.copy(
                            busyKind = null,
                            statusText = null,
                            verifiedDownload = verified,
                        )
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) {
                        _state.update {
                            it.copy(
                                busyKind = null,
                                statusText = null,
                                downloadedBytes = 0L,
                                totalBytes = 0L,
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                busyKind = null,
                                statusText = null,
                                installError = err.message ?: "Download failed",
                            )
                        }
                    }
                },
            )
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun clearVerifiedDownload() {
        _state.update { it.copy(verifiedDownload = null) }
    }

    fun confirmInstallApp(apkFile: File) {
        if (_state.value.busyKind != null) return
        val cfg = configFlow.value
        _state.update {
            it.copy(
                busyKind = OtaKind.APP,
                statusText = "Installing APK & soft rebooting…",
                verifiedDownload = null,
                installError = null,
                fallbackApkFile = null,
            )
        }
        scope.launch {
            val res = installer.installAppOtaAndSoftReboot(apkFile, cfg)
            res.fold(
                onSuccess = {
                    _state.update {
                        it.copy(
                            busyKind = null,
                            statusText = "Soft rebooting…",
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            busyKind = null,
                            statusText = null,
                            installError = err.message ?: "App install failed",
                            fallbackApkFile = apkFile.takeIf { f -> f.exists() },
                        )
                    }
                },
            )
        }
    }

    fun confirmInstallRom(zipFile: File) {
        if (_state.value.busyKind != null) return
        val cfg = configFlow.value
        _state.update {
            it.copy(
                busyKind = OtaKind.ROM,
                statusText = "Backing up config & rebooting to TWRP…",
                verifiedDownload = null,
                installError = null,
                fallbackApkFile = null,
            )
        }
        scope.launch {
            val res = installer.installRomOtaInTwrp(zipFile, cfg)
            res.fold(
                onSuccess = { backupPath ->
                    _state.update {
                        it.copy(
                            busyKind = null,
                            statusText = "Config saved to $backupPath. Rebooting to TWRP…",
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            busyKind = null,
                            statusText = null,
                            installError = err.message ?: "ROM install failed",
                        )
                    }
                },
            )
        }
    }

    fun launchFallbackInstaller() {
        val file = _state.value.fallbackApkFile ?: return
        installer.launchPackageInstallerFallback(file).onFailure { err ->
            _state.update { it.copy(installError = "Fallback installer failed: ${err.message}") }
        }
    }

    private fun fetchReleases(repo: String): List<GithubReleaseDto> {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases?per_page=20")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "SupersonicRemote-OTA")
            .build()
        githubClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("GitHub API error: HTTP ${resp.code()}")
            }
            val body = resp.body()?.string().orEmpty()
            return json.decodeFromString(body)
        }
    }

    @Suppress("DEPRECATION")
    private fun isWifiConnected(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val info = cm.activeNetworkInfo
        info != null && info.isConnected && info.type == ConnectivityManager.TYPE_WIFI
    }.getOrDefault(false)

    companion object {
        private const val PREFS_NAME = "supersonic_ota_prefs"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_DISMISSED_BANNER = "dismissed_banner"
        private const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }
}
