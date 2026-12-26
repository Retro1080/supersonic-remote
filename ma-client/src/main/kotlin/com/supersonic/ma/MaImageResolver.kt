package com.supersonic.ma

import com.supersonic.ma.model.MaMediaImage
import java.net.URLEncoder

object MaImageResolver {
    const val DEFAULT_SIZE_PX = 256
    private const val OPAQUE_PROXY_MIN_SCHEMA = 31

    fun resolve(
        httpBaseUrl: String,
        image: MaMediaImage?,
        schemaVersion: Int? = null,
        size: Int = DEFAULT_SIZE_PX,
    ): String? {
        if (image == null || image.path.isBlank()) return null
        if (image.remotelyAccessible &&
            (image.path.startsWith("http://", ignoreCase = true) ||
                image.path.startsWith("https://", ignoreCase = true))
        ) {
            return image.path
        }
        val base = httpBaseUrl.trimEnd('/')
        if (base.isEmpty()) return null

        val proxyId = image.proxyId?.takeIf { it.isNotBlank() }
        return if (proxyId != null && (schemaVersion ?: 0) >= OPAQUE_PROXY_MIN_SCHEMA) {
            "$base/imageproxy/${encodeSegment(proxyId)}?size=$size&checksum="
        } else {
            val encodedPath = encodeQuery(image.path)
            val encodedProvider = encodeQuery(image.provider)
            "$base/imageproxy?path=$encodedPath&provider=$encodedProvider&size=$size&checksum="
        }
    }

    fun resolveRawUrl(httpBaseUrl: String, rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val base = httpBaseUrl.trimEnd('/')
        if (base.isEmpty()) return null
        return if (trimmed.startsWith("/")) "$base$trimmed" else "$base/$trimmed"
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
