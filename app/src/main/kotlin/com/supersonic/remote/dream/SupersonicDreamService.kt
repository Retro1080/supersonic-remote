package com.supersonic.remote.dream

import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.supersonic.ha.HaUiState
import com.supersonic.ha.model.HaEntity
import com.supersonic.ma.MaUiState
import com.supersonic.ma.model.MaPlayerState
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.config.RemoteConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Android Daydream (Somnambulator) screensaver for Supersonic Remote.
 * Smoothly repositions clock + optional Home Assistant weather/entity or Music Assistant
 * now-playing info across the display for burn-in protection.
 */
class SupersonicDreamService : DreamService() {
    private val app get() = (application as SupersonicRemoteApp).container
    private val handler = Handler(Looper.getMainLooper())
    private val moveInterpolator = AccelerateDecelerateInterpolator()

    private var dreamScope: CoroutineScope? = null
    private var stateJob: Job? = null
    private var initializedPosition = false

    private lateinit var rootView: View
    private lateinit var contentView: View
    private lateinit var clockView: TextView
    private lateinit var dateView: TextView

    private lateinit var weatherSection: View
    private lateinit var weatherIcon: TextView
    private lateinit var weatherPrimary: TextView
    private lateinit var weatherSecondary: TextView

    private lateinit var musicSection: View
    private lateinit var musicArt: ImageView
    private lateinit var musicTitle: TextView
    private lateinit var musicArtist: TextView
    private lateinit var musicSpeaker: TextView

    private val clockTicker = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, CLOCK_UPDATE_MS)
        }
    }

    private val moveTicker = object : Runnable {
        override fun run() {
            glideToRandomPosition(animate = true)
            handler.postDelayed(this, MOVE_INTERVAL_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val cfg = app.getCurrentConfig()
        isInteractive = false
        isFullscreen = true
        isScreenBright = !cfg.screensaverDimScreen

        setContentView(R.layout.dream_supersonic)

        rootView = findViewById(R.id.dreamRoot)
        contentView = findViewById(R.id.dreamContent)
        clockView = findViewById(R.id.dreamClock)
        dateView = findViewById(R.id.dreamDate)

        weatherSection = findViewById(R.id.dreamWeatherSection)
        weatherIcon = findViewById(R.id.dreamWeatherIcon)
        weatherPrimary = findViewById(R.id.dreamWeatherPrimary)
        weatherSecondary = findViewById(R.id.dreamWeatherSecondary)

        musicSection = findViewById(R.id.dreamMusicSection)
        musicArt = findViewById(R.id.dreamMusicArt)
        musicTitle = findViewById(R.id.dreamMusicTitle)
        musicArtist = findViewById(R.id.dreamMusicArtist)
        musicSpeaker = findViewById(R.id.dreamMusicSpeaker)

        weatherIcon.typeface = app.mdiIcons.typeface
        updateClock()

        contentView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!initializedPosition) {
                initializedPosition = true
                glideToRandomPosition(animate = false)
            } else {
                clampCurrentPosition()
            }
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        updateClock()
        handler.removeCallbacks(clockTicker)
        handler.removeCallbacks(moveTicker)
        handler.postDelayed(clockTicker, CLOCK_UPDATE_MS)
        handler.postDelayed(moveTicker, MOVE_INTERVAL_MS)

        dreamScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        dreamScope = scope
        stateJob = scope.launch {
            combine(
                app.configFlow,
                app.haRepository.state,
                app.maRepository.state,
            ) { cfg, haState, maState ->
                Triple(cfg, haState, maState)
            }.collect { (cfg, haState, maState) ->
                isScreenBright = !cfg.screensaverDimScreen
                renderContent(cfg, haState, maState)
            }
        }
    }

    override fun onDreamingStopped() {
        stopTimersAndObservers()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        stopTimersAndObservers()
        super.onDetachedFromWindow()
    }

    private fun stopTimersAndObservers() {
        handler.removeCallbacks(clockTicker)
        handler.removeCallbacks(moveTicker)
        if (::contentView.isInitialized) {
            contentView.animate().cancel()
        }
        stateJob?.cancel()
        stateJob = null
        dreamScope?.cancel()
        dreamScope = null
    }

    private fun updateClock() {
        if (!::clockView.isInitialized) return
        val now = Date()
        val timePattern = if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm"
        clockView.text = SimpleDateFormat(timePattern, Locale.getDefault()).format(now)
        dateView.text = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(now)
    }

    private fun renderContent(cfg: RemoteConfig, haState: HaUiState, maState: MaUiState) {
        val maPlaying = hasActiveMusic(maState, requirePlaying = true)
        val maAvailable = hasActiveMusic(maState, requirePlaying = false)
        val weatherEntity = resolveWeatherOrEntity(cfg, haState)

        val showMusic: Boolean
        val showWeather: Boolean
        when (cfg.screensaverMode) {
            RemoteConfig.SCREENSAVER_MODE_CLOCK -> {
                showMusic = false
                showWeather = false
            }
            RemoteConfig.SCREENSAVER_MODE_MUSIC -> {
                showMusic = maAvailable
                showWeather = false
            }
            RemoteConfig.SCREENSAVER_MODE_WEATHER -> {
                showMusic = false
                showWeather = weatherEntity != null
            }
            else -> { // SCREENSAVER_MODE_AUTO
                if (maPlaying) {
                    showMusic = true
                    showWeather = false
                } else {
                    showMusic = false
                    showWeather = weatherEntity != null
                }
            }
        }

        if (showMusic) {
            bindMusic(maState)
            musicSection.visibility = View.VISIBLE
            weatherSection.visibility = View.GONE
        } else if (showWeather && weatherEntity != null) {
            bindWeatherOrEntity(weatherEntity)
            weatherSection.visibility = View.VISIBLE
            musicSection.visibility = View.GONE
        } else {
            musicSection.visibility = View.GONE
            weatherSection.visibility = View.GONE
        }
    }

    private fun hasActiveMusic(maState: MaUiState, requirePlaying: Boolean): Boolean {
        val player = maState.selectedPlayer ?: return false
        val queue = maState.selectedQueue
        val state = queue?.state ?: player.state
        if (requirePlaying && state != MaPlayerState.PLAYING) return false
        if (!requirePlaying && state != MaPlayerState.PLAYING && state != MaPlayerState.PAUSED) {
            return false
        }
        val title = queue?.currentItem?.displayTitle?.takeIf { it.isNotBlank() }
            ?: player.currentMedia?.title?.takeIf { it.isNotBlank() }
        return !title.isNullOrBlank()
    }

    private fun bindMusic(maState: MaUiState) {
        val player = maState.selectedPlayer ?: return
        val queue = maState.selectedQueue
        val item = queue?.currentItem
        val title = item?.displayTitle?.takeIf { it.isNotBlank() }
            ?: player.currentMedia?.title?.takeIf { it.isNotBlank() }
            ?: player.label
        val artist = item?.displayArtist?.takeIf { it.isNotBlank() }
            ?: player.currentMedia?.artist.orEmpty()
        val isPlaying = (queue?.state ?: player.state) == MaPlayerState.PLAYING

        musicTitle.text = title
        musicArtist.text = artist
        musicArtist.visibility = if (artist.isNotBlank()) View.VISIBLE else View.GONE
        musicSpeaker.text = if (isPlaying) "♪ ${player.label}" else "❚❚ ${player.label}"

        val artUrl = maState.resolveCurrentArtworkUrl(96)
        app.artworkLoader.load(musicArt, artUrl, 96)
    }

    private fun resolveWeatherOrEntity(cfg: RemoteConfig, haState: HaUiState): HaEntity? {
        val targetId = cfg.screensaverWeatherEntity.trim()
        if (targetId.isNotEmpty()) {
            return haState.entities[targetId]
        }
        return haState.entities.values
            .filter { it.domain == "weather" }
            .minByOrNull { it.entityId }
    }

    private fun bindWeatherOrEntity(entity: HaEntity) {
        if (entity.domain == "weather") {
            val condition = entity.state.lowercase(Locale.US)
            val iconName = weatherIconFor(condition)
            weatherIcon.text = app.mdiIcons.glyphFor(iconName)
            weatherIcon.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (condition == "sunny") R.color.accent_light else R.color.accent_ha,
                ),
            )

            val temp = (entity.attributes["temperature"] as? JsonPrimitive)?.doubleOrNull
            val unit = (entity.attributes["temperature_unit"] as? JsonPrimitive)?.contentOrNull ?: "°"
            val humidity = (entity.attributes["humidity"] as? JsonPrimitive)?.doubleOrNull

            weatherPrimary.text = if (temp != null) {
                val formattedTemp = if (temp % 1.0 == 0.0) {
                    temp.roundToInt().toString()
                } else {
                    String.format(Locale.US, "%.1f", temp)
                }
                "$formattedTemp$unit"
            } else {
                formatCondition(condition)
            }

            val conditionLabel = formatCondition(condition)
            weatherSecondary.text = if (humidity != null) {
                "$conditionLabel · ${humidity.roundToInt()}%"
            } else {
                conditionLabel
            }
        } else {
            val iconName = entity.icon?.removePrefix("mdi:") ?: "home-assistant"
            weatherIcon.text = app.mdiIcons.glyphFor(iconName)
            weatherIcon.setTextColor(ContextCompat.getColor(this, R.color.accent_ha))

            val unit = entity.unitOfMeasurement?.takeIf { it.isNotBlank() }
            weatherPrimary.text = if (unit != null) "${entity.state} $unit" else entity.state
            weatherSecondary.text = entity.friendlyName
        }
    }

    private fun weatherIconFor(condition: String): String = when (condition) {
        "sunny" -> "weather-sunny"
        "clear-night" -> "weather-night"
        "partlycloudy" -> "weather-partly-cloudy"
        "cloudy" -> "weather-cloudy"
        "rainy" -> "weather-rainy"
        "pouring" -> "weather-pouring"
        "lightning" -> "weather-lightning"
        "lightning-rainy" -> "weather-lightning-rainy"
        "snowy" -> "weather-snowy"
        "snowy-rainy" -> "weather-snowy-rainy"
        "fog" -> "weather-fog"
        "windy", "windy-variant" -> "weather-windy"
        "hail" -> "weather-hail"
        else -> "weather-cloudy"
    }

    private fun formatCondition(condition: String): String = when (condition) {
        "partlycloudy" -> "Partly Cloudy"
        "clear-night" -> "Clear Night"
        "lightning-rainy" -> "Thunderstorm"
        "snowy-rainy" -> "Sleet"
        "windy-variant" -> "Windy"
        else -> condition.replace('-', ' ').replace('_', ' ')
            .split(' ')
            .joinToString(" ") { part ->
                part.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
            }
    }

    private fun glideToRandomPosition(animate: Boolean) {
        if (!::rootView.isInitialized || !::contentView.isInitialized) return
        val rootW = rootView.width
        val rootH = rootView.height
        val contentW = contentView.width
        val contentH = contentView.height
        if (rootW <= 0 || rootH <= 0 || contentW <= 0 || contentH <= 0) return

        val margin = (EDGE_MARGIN_DP * resources.displayMetrics.density)
        val maxX = (rootW - contentW - margin).coerceAtLeast(margin)
        val maxY = (rootH - contentH - margin).coerceAtLeast(margin)
        val curX = contentView.x
        val curY = contentView.y
        val minTravel = minOf(rootW, rootH) * 0.25f

        var nextX = margin
        var nextY = margin
        repeat(6) {
            nextX = if (maxX > margin) Random.nextFloat() * (maxX - margin) + margin else margin
            nextY = if (maxY > margin) Random.nextFloat() * (maxY - margin) + margin else margin
            if (!animate || hypot((nextX - curX).toDouble(), (nextY - curY).toDouble()) >= minTravel) {
                return@repeat
            }
        }

        contentView.animate().cancel()
        if (animate) {
            contentView.animate()
                .x(nextX)
                .y(nextY)
                .setDuration(MOVE_DURATION_MS)
                .setInterpolator(moveInterpolator)
                .start()
        } else {
            contentView.x = nextX
            contentView.y = nextY
        }
    }

    private fun clampCurrentPosition() {
        val rootW = rootView.width
        val rootH = rootView.height
        val contentW = contentView.width
        val contentH = contentView.height
        if (rootW <= 0 || rootH <= 0 || contentW <= 0 || contentH <= 0) return

        val margin = (EDGE_MARGIN_DP * resources.displayMetrics.density)
        val maxX = (rootW - contentW - margin).coerceAtLeast(margin)
        val maxY = (rootH - contentH - margin).coerceAtLeast(margin)
        contentView.x = contentView.x.coerceIn(margin, maxX)
        contentView.y = contentView.y.coerceIn(margin, maxY)
    }

    companion object {
        private const val CLOCK_UPDATE_MS = 1_000L
        private const val MOVE_INTERVAL_MS = 12_000L
        private const val MOVE_DURATION_MS = 2_600L
        private const val EDGE_MARGIN_DP = 16
    }
}
