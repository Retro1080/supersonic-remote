package com.supersonic.remote.ui.images

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.Executors

/**
 * Lightweight OkHttp 3.12 artwork fetcher sized for the Supersonic's 424 MB RAM / Dalvik heap.
 * Decodes images using RGB_565 (2 bytes/px) and power-of-2 downsampling to prevent OOMs.
 */
class ArtworkLoader(
    context: Context,
    baseClient: OkHttpClient,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)

    private val httpClient: OkHttpClient = baseClient.newBuilder()
        .cache(Cache(File(context.cacheDir, "artwork_http_cache"), DISK_CACHE_BYTES))
        .build()

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(computeCacheSizeBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.rowBytes * value.height
    }

    fun load(
        imageView: ImageView,
        url: String?,
        targetPx: Int = DEFAULT_TARGET_PX,
        placeholderResId: Int = 0,
    ) {
        val cleanUrl = url?.trim().orEmpty()
        imageView.tag = cleanUrl
        if (cleanUrl.isEmpty()) {
            if (placeholderResId != 0) imageView.setImageResource(placeholderResId)
            else imageView.setImageDrawable(null)
            return
        }

        val cacheKey = "$cleanUrl@$targetPx"
        memoryCache.get(cacheKey)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }

        if (placeholderResId != 0) {
            imageView.setImageResource(placeholderResId)
        }

        executor.execute {
            val bitmap = fetchAndDecode(cleanUrl, targetPx)
            if (bitmap != null) {
                memoryCache.put(cacheKey, bitmap)
                mainHandler.post {
                    if (imageView.tag == cleanUrl) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    private fun fetchAndDecode(url: String, targetPx: Int): Bitmap? = runCatching {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val bytes = resp.body()?.bytes() ?: return@use null
            decodeSampledRgb565(bytes, targetPx)
        }
    }.getOrNull()

    private fun decodeSampledRgb565(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while ((maxDim / sampleSize) > targetPx * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
            inDither = true
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    private fun computeCacheSizeBytes(): Int {
        val maxMemory = Runtime.getRuntime().maxMemory().toInt()
        val twelfth = maxMemory / 12
        return minOf(MAX_MEM_CACHE_BYTES, maxOf(2 * 1024 * 1024, twelfth))
    }

    companion object {
        const val DEFAULT_TARGET_PX = 256
        private const val DISK_CACHE_BYTES = 20L * 1024L * 1024L
        private const val MAX_MEM_CACHE_BYTES = 8 * 1024 * 1024
    }
}
