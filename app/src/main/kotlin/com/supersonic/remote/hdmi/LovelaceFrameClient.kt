package com.supersonic.remote.hdmi

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale

/**
 * HTTP client for the `supersonic_hdmi_renderer` Home Assistant App (Add-on).
 *
 * Fetches rendered Lovelace JPEG frames with ETag (`If-None-Match` / `304 Not Modified`)
 * support and decodes directly into a reusable RGB_565 Bitmap to keep KitKat heap flat.
 */
class LovelaceFrameClient(
    private val httpClientProvider: () -> OkHttpClient,
) {
    sealed class FrameResult {
        data class Updated(val etag: String?) : FrameResult()
        object NotModified : FrameResult()
        data class Error(val message: String) : FrameResult()
    }

    private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun checkHealth(baseUrl: String): Result<String> {
        val url = buildHealthUrl(baseUrl)
            ?: return Result.failure(IllegalArgumentException("Invalid renderer URL"))
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClientProvider().newCall(req).execute().use { resp ->
                val body = resp.body()?.string().orEmpty().trim()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code()}: ${body.take(120)}")
                }
                body.ifEmpty { "OK" }
            }
        }
    }

    fun fetchFrameInto(
        baseUrl: String,
        dashboardPath: String,
        width: Int,
        height: Int,
        zoom: Float,
        quality: Int,
        targetBitmap: Bitmap,
        lastEtag: String?,
    ): FrameResult {
        val url = buildFrameUrl(baseUrl, dashboardPath, width, height, zoom, quality)
            ?: return FrameResult.Error("Invalid renderer URL")

        return try {
            val reqBuilder = Request.Builder().url(url).get()
            if (!lastEtag.isNullOrBlank()) {
                reqBuilder.header("If-None-Match", lastEtag)
            }

            httpClientProvider().newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code() == 304) {
                    return FrameResult.NotModified
                }
                if (!resp.isSuccessful) {
                    return FrameResult.Error("Renderer HTTP ${resp.code()}")
                }
                val bytes = resp.body()?.bytes()
                    ?: return FrameResult.Error("Empty response from renderer")
                if (bytes.isEmpty()) {
                    return FrameResult.Error("Empty JPEG from renderer")
                }

                // Probe dimensions first so we can safely reuse targetBitmap via inBitmap when exact.
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    return FrameResult.Error("Invalid JPEG frame")
                }

                val etag = resp.header("ETag")
                if (bounds.outWidth == targetBitmap.width && bounds.outHeight == targetBitmap.height) {
                    val reuseOpts = BitmapFactory.Options().apply {
                        inPreferredConfig = Bitmap.Config.RGB_565
                        inMutable = true
                        inSampleSize = 1
                        inBitmap = targetBitmap
                    }
                    val decoded = try {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, reuseOpts)
                    } catch (_: IllegalArgumentException) {
                        // Fallback if KitKat rejects inBitmap for a specific JPEG subsampling.
                        null
                    }
                    if (decoded === targetBitmap) {
                        return FrameResult.Updated(etag)
                    }
                    decoded?.recycle()
                }

                // Fallback: decode to RGB_565 and draw/scale onto targetBitmap.
                val fallbackOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, fallbackOpts)
                    ?: return FrameResult.Error("Failed to decode JPEG frame")
                try {
                    val canvas = Canvas(targetBitmap)
                    canvas.drawColor(Color.BLACK)
                    canvas.drawBitmap(
                        decoded,
                        null,
                        Rect(0, 0, targetBitmap.width, targetBitmap.height),
                        scalePaint,
                    )
                } finally {
                    decoded.recycle()
                }
                FrameResult.Updated(etag)
            }
        } catch (t: Throwable) {
            FrameResult.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    companion object {
        fun normalizeBaseUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                return "http://$trimmed"
            }
            return trimmed
        }

        fun buildHealthUrl(rawBaseUrl: String): String? {
            val base = normalizeBaseUrl(rawBaseUrl) ?: return null
            return "$base/health"
        }

        fun buildFrameUrl(
            rawBaseUrl: String,
            dashboardPath: String,
            width: Int,
            height: Int,
            zoom: Float,
            quality: Int,
        ): String? {
            val base = normalizeBaseUrl(rawBaseUrl) ?: return null
            val cleanPath = dashboardPath.trim().ifEmpty { "/lovelace/0" }.let {
                if (it.startsWith("/")) it else "/$it"
            }
            val encodedPath = URLEncoder.encode(cleanPath, "UTF-8")
            val clampedZoom = zoom.coerceIn(0.5f, 2.5f)
            val clampedQuality = quality.coerceIn(30, 98)
            val zoomStr = String.format(Locale.US, "%.2f", clampedZoom)
            return "$base/frame.jpg?path=$encodedPath&w=$width&h=$height&zoom=$zoomStr&quality=$clampedQuality"
        }
    }
}
