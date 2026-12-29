package com.supersonic.remote.hdmi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import com.supersonic.ha.HaUiState
import com.supersonic.ha.model.HaEntity
import com.supersonic.ma.MaUiState
import com.supersonic.ma.model.MaPlayerState
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.ui.icons.MdiIconRegistry
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Renders the native Magic Mirror fallback onto a reusable RGB_565 framebuffer Bitmap.
 *
 * Layout: pure black background with time, date, and either the currently playing
 * Music Assistant track or Home Assistant weather centered in the middle of the screen.
 */
class MagicMirrorRenderer(
    private val context: Context,
    private val mdiIcons: MdiIconRegistry,
    private val httpClientProvider: () -> OkHttpClient,
) {
    data class MirrorSnapshot(
        val timeText: String,
        val dateText: String,
        val nowPlaying: NowPlayingInfo?,
        val weather: WeatherInfo?,
    )

    data class NowPlayingInfo(
        val title: String,
        val artist: String,
        val speaker: String,
        val artworkUrl: String?,
    )

    data class WeatherInfo(
        val iconGlyph: String,
        val isSunny: Boolean,
        val primaryText: String,
        val secondaryText: String,
    )

    private var cachedArtworkUrl: String? = null
    private var cachedArtworkBitmap: Bitmap? = null

    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }

    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A2F3A")
        strokeWidth = 2f
    }

    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val speakerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val weatherIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mdiIcons.typeface
        textAlign = Paint.Align.LEFT
    }

    private val weatherTempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }

    private val weatherSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val artBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    fun buildSnapshot(
        cfg: RemoteConfig,
        haState: HaUiState,
        maState: MaUiState,
        now: Date = Date(),
    ): MirrorSnapshot {
        val timePattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm"
        val timeText = SimpleDateFormat(timePattern, Locale.getDefault()).format(now)
        val dateText = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(now)

        val nowPlaying = resolveNowPlaying(maState)
        val weather = if (nowPlaying == null) resolveWeather(cfg, haState) else null

        return MirrorSnapshot(
            timeText = timeText,
            dateText = dateText,
            nowPlaying = nowPlaying,
            weather = weather,
        )
    }

    fun render(canvas: Canvas, width: Int, height: Int, snapshot: MirrorSnapshot) {
        // Pure black Magic Mirror background.
        canvas.drawColor(Color.BLACK)

        val scale = height / 720f
        val cx = width / 2f

        timePaint.textSize = 138f * scale
        datePaint.textSize = 34f * scale
        titlePaint.textSize = 38f * scale
        artistPaint.textSize = 27f * scale
        speakerPaint.textSize = 22f * scale
        weatherIconPaint.textSize = 68f * scale
        weatherTempPaint.textSize = 62f * scale
        weatherSubPaint.textSize = 26f * scale

        val hasLower = snapshot.nowPlaying != null || snapshot.weather != null
        val timeHeight = -timePaint.ascent() + timePaint.descent()
        val dateHeight = -datePaint.ascent() + datePaint.descent()
        val gapTimeDate = 10f * scale
        val gapDivider = 30f * scale
        val lowerHeight = when {
            snapshot.nowPlaying != null -> 124f * scale
            snapshot.weather != null -> 114f * scale
            else -> 0f
        }

        val totalBlockHeight = timeHeight + gapTimeDate + dateHeight +
            if (hasLower) (gapDivider * 2f + lowerHeight) else 0f

        var cursorY = (height - totalBlockHeight) / 2f

        // 1. Time
        val timeBaseline = cursorY - timePaint.ascent()
        canvas.drawText(snapshot.timeText, cx, timeBaseline, timePaint)
        cursorY += timeHeight + gapTimeDate

        // 2. Date
        val dateBaseline = cursorY - datePaint.ascent()
        canvas.drawText(snapshot.dateText, cx, dateBaseline, datePaint)
        cursorY += dateHeight

        if (!hasLower) return

        // 3. Subtle divider
        cursorY += gapDivider
        val dividerHalfW = 140f * scale
        canvas.drawLine(cx - dividerHalfW, cursorY, cx + dividerHalfW, cursorY, dividerPaint)
        cursorY += gapDivider

        // 4. Currently playing song OR weather (when idle)
        val playing = snapshot.nowPlaying
        val weather = snapshot.weather
        if (playing != null) {
            drawNowPlaying(canvas, width, cx, cursorY, scale, playing)
        } else if (weather != null) {
            drawWeather(canvas, cx, cursorY, scale, weather)
        }
    }

    fun release() {
        cachedArtworkBitmap?.recycle()
        cachedArtworkBitmap = null
        cachedArtworkUrl = null
    }

    private fun drawNowPlaying(
        canvas: Canvas,
        width: Int,
        cx: Float,
        topY: Float,
        scale: Float,
        info: NowPlayingInfo,
    ) {
        val art = fetchArtworkIfNeeded(info.artworkUrl)
        val artSize = 112f * scale
        val artGap = 26f * scale
        val maxTextWidth = (width * 0.62f).coerceAtLeast(360f * scale)

        val titleStr = TextUtils.ellipsize(info.title, titlePaint, maxTextWidth, TextUtils.TruncateAt.END).toString()
        val artistStr = if (info.artist.isNotBlank()) {
            TextUtils.ellipsize(info.artist, artistPaint, maxTextWidth, TextUtils.TruncateAt.END).toString()
        } else {
            ""
        }
        val speakerStr = TextUtils.ellipsize("♪ ${info.speaker}", speakerPaint, maxTextWidth, TextUtils.TruncateAt.END).toString()

        val textWidth = maxOf(
            titlePaint.measureText(titleStr),
            if (artistStr.isNotEmpty()) artistPaint.measureText(artistStr) else 0f,
            speakerPaint.measureText(speakerStr),
        )

        if (art != null) {
            val totalW = artSize + artGap + textWidth
            val startX = cx - totalW / 2f
            val artRect = RectF(startX, topY, startX + artSize, topY + artSize)
            canvas.drawBitmap(art, null, artRect, artPaint)
            canvas.drawRect(artRect, artBorderPaint)

            val textX = startX + artSize + artGap
            titlePaint.textAlign = Paint.Align.LEFT
            artistPaint.textAlign = Paint.Align.LEFT
            speakerPaint.textAlign = Paint.Align.LEFT
            drawNowPlayingLines(canvas, textX, topY + 6f * scale, scale, titleStr, artistStr, speakerStr)
        } else {
            titlePaint.textAlign = Paint.Align.CENTER
            artistPaint.textAlign = Paint.Align.CENTER
            speakerPaint.textAlign = Paint.Align.CENTER
            drawNowPlayingLines(canvas, cx, topY + 6f * scale, scale, titleStr, artistStr, speakerStr)
        }
    }

    private fun drawNowPlayingLines(
        canvas: Canvas,
        x: Float,
        startY: Float,
        scale: Float,
        title: String,
        artist: String,
        speaker: String,
    ) {
        var y = startY - titlePaint.ascent()
        canvas.drawText(title, x, y, titlePaint)
        y += titlePaint.descent() + 10f * scale

        if (artist.isNotEmpty()) {
            y -= artistPaint.ascent()
            canvas.drawText(artist, x, y, artistPaint)
            y += artistPaint.descent() + 10f * scale
        }

        y -= speakerPaint.ascent()
        canvas.drawText(speaker, x, y, speakerPaint)
    }

    private fun drawWeather(
        canvas: Canvas,
        cx: Float,
        topY: Float,
        scale: Float,
        info: WeatherInfo,
    ) {
        weatherIconPaint.color = if (info.isSunny) {
            Color.parseColor("#FBBF24")
        } else {
            Color.parseColor("#38BDF8")
        }

        val iconW = weatherIconPaint.measureText(info.iconGlyph)
        val tempW = weatherTempPaint.measureText(info.primaryText)
        val gap = 18f * scale
        val rowW = iconW + gap + tempW
        val startX = cx - rowW / 2f

        val iconBounds = Rect()
        weatherIconPaint.getTextBounds(info.iconGlyph, 0, info.iconGlyph.length, iconBounds)
        val rowCenterY = topY + 38f * scale
        val iconBaseline = rowCenterY - (iconBounds.top + iconBounds.bottom) / 2f
        val tempBaseline = rowCenterY - (weatherTempPaint.ascent() + weatherTempPaint.descent()) / 2f

        canvas.drawText(info.iconGlyph, startX, iconBaseline, weatherIconPaint)
        canvas.drawText(info.primaryText, startX + iconW + gap, tempBaseline, weatherTempPaint)

        if (info.secondaryText.isNotBlank()) {
            val subBaseline = topY + 86f * scale - weatherSubPaint.ascent()
            canvas.drawText(info.secondaryText, cx, subBaseline, weatherSubPaint)
        }
    }

    private fun resolveNowPlaying(maState: MaUiState): NowPlayingInfo? {
        val player = maState.selectedPlayer ?: return null
        val queue = maState.selectedQueue
        val state = queue?.state ?: player.state
        if (state != MaPlayerState.PLAYING) return null

        val item = queue?.currentItem
        val title = item?.displayTitle?.takeIf { it.isNotBlank() }
            ?: player.currentMedia?.title?.takeIf { it.isNotBlank() }
            ?: return null
        val artist = item?.displayArtist?.takeIf { it.isNotBlank() }
            ?: player.currentMedia?.artist.orEmpty()
        val artworkUrl = maState.resolveCurrentArtworkUrl(160)
        return NowPlayingInfo(
            title = title,
            artist = artist,
            speaker = player.label,
            artworkUrl = artworkUrl,
        )
    }

    private fun resolveWeather(cfg: RemoteConfig, haState: HaUiState): WeatherInfo? {
        val entity = resolveWeatherEntity(cfg, haState) ?: return null
        val condition = entity.state.lowercase(Locale.US)
        val iconGlyph = mdiIcons.glyphFor(weatherIconFor(condition))
        val temp = (entity.attributes["temperature"] as? JsonPrimitive)?.doubleOrNull
        val unit = (entity.attributes["temperature_unit"] as? JsonPrimitive)?.contentOrNull ?: "°"
        val humidity = (entity.attributes["humidity"] as? JsonPrimitive)?.doubleOrNull

        val primary = if (temp != null) {
            val formatted = if (temp % 1.0 == 0.0) {
                temp.roundToInt().toString()
            } else {
                String.format(Locale.US, "%.1f", temp)
            }
            "$formatted$unit"
        } else {
            formatCondition(condition)
        }

        val conditionLabel = formatCondition(condition)
        val secondary = if (humidity != null) {
            "$conditionLabel · ${humidity.roundToInt()}%"
        } else {
            conditionLabel
        }

        return WeatherInfo(
            iconGlyph = iconGlyph,
            isSunny = condition == "sunny",
            primaryText = primary,
            secondaryText = secondary,
        )
    }

    private fun resolveWeatherEntity(cfg: RemoteConfig, haState: HaUiState): HaEntity? {
        val preferred = cfg.hdmiWeatherEntity.trim().ifEmpty { cfg.screensaverWeatherEntity.trim() }
        if (preferred.isNotEmpty()) {
            haState.entities[preferred]?.let { return it }
        }
        return haState.entities.values
            .filter { it.domain == "weather" }
            .minByOrNull { it.entityId }
    }

    private fun fetchArtworkIfNeeded(url: String?): Bitmap? {
        if (url.isNullOrBlank()) {
            if (cachedArtworkUrl != null) {
                cachedArtworkBitmap?.recycle()
                cachedArtworkBitmap = null
                cachedArtworkUrl = null
            }
            return null
        }
        if (url == cachedArtworkUrl) {
            return cachedArtworkBitmap
        }
        cachedArtworkBitmap?.recycle()
        cachedArtworkBitmap = null
        cachedArtworkUrl = url

        val bmp = runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClientProvider().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body()?.bytes() ?: return@use null
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }
        }.getOrNull()
        cachedArtworkBitmap = bmp
        return bmp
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
}
