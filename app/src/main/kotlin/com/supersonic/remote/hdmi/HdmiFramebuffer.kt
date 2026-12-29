package com.supersonic.remote.hdmi

import android.graphics.Bitmap
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * Kotlin JNI bridge to `libsupersonic_hdmi.so` for HTC Supersonic `/dev/graphics/fb1`.
 *
 * All calls should be serialized on a single worker thread (handled by [HdmiDisplayController]).
 */
object HdmiFramebuffer {
    private const val TAG = "HdmiFramebuffer"
    private const val FB_DEV = "/dev/graphics/fb1"

    data class Dimensions(
        val width: Int,
        val height: Int,
        val stridePx: Int,
    )

    @Volatile
    private var nativeLoaded: Boolean = false

    @Volatile
    private var chmodAttempted: Boolean = false

    init {
        nativeLoaded = try {
            System.loadLibrary("supersonic_hdmi")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "libsupersonic_hdmi not loaded (expected on JVM unit tests): ${t.message}")
            false
        }
    }

    val isAvailable: Boolean
        get() = nativeLoaded && File(FB_DEV).exists()

    fun isCableConnected(): Boolean {
        if (!nativeLoaded) return false
        ensureDeviceAccessibleIfNeeded()
        return runCatching { nativeIsCableConnected() }.getOrDefault(false)
    }

    fun open(reqWidth: Int = 1280, reqHeight: Int = 720): Dimensions? {
        if (!nativeLoaded) return null
        ensureDeviceAccessibleIfNeeded()
        var dims = runCatching { nativeOpen(reqWidth, reqHeight) }.getOrNull()
        if (dims == null && !chmodAttempted) {
            tryChmodFb1()
            dims = runCatching { nativeOpen(reqWidth, reqHeight) }.getOrNull()
        }
        if (dims == null || dims.size < 3 || dims[0] <= 0 || dims[1] <= 0) {
            return null
        }
        return Dimensions(width = dims[0], height = dims[1], stridePx = dims[2])
    }

    fun blitBitmap(bitmap: Bitmap, reusableBuffer: ByteBuffer): Boolean {
        if (!nativeLoaded) return false
        if (bitmap.config != Bitmap.Config.RGB_565) {
            Log.e(TAG, "Expected RGB_565 bitmap, got ${bitmap.config}")
            return false
        }
        val needed = bitmap.width * bitmap.height * 2
        if (reusableBuffer.capacity() < needed) {
            Log.e(TAG, "Direct buffer too small: ${reusableBuffer.capacity()} < $needed")
            return false
        }
        reusableBuffer.rewind()
        bitmap.copyPixelsToBuffer(reusableBuffer)
        return runCatching {
            nativeBlitRgb565(reusableBuffer, bitmap.width, bitmap.height)
        }.getOrDefault(false)
    }

    fun close() {
        if (!nativeLoaded) return
        runCatching { nativeClose() }
    }

    private fun ensureDeviceAccessibleIfNeeded() {
        if (chmodAttempted) return
        val fb = File(FB_DEV)
        if (fb.exists() && (!fb.canRead() || !fb.canWrite())) {
            tryChmodFb1()
        }
    }

    private fun tryChmodFb1() {
        chmodAttempted = true
        runCatching {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", "chmod 0666 $FB_DEV"))
            proc.waitFor()
        }.onFailure {
            Log.w(TAG, "Fallback su chmod on $FB_DEV failed: ${it.message}")
        }
    }

    @JvmStatic
    private external fun nativeIsCableConnected(): Boolean

    @JvmStatic
    private external fun nativeOpen(reqWidth: Int, reqHeight: Int): IntArray?

    @JvmStatic
    private external fun nativeBlitRgb565(directBuf: ByteBuffer, srcWidth: Int, srcHeight: Int): Boolean

    @JvmStatic
    private external fun nativeClose()
}
