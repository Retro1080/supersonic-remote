package com.supersonic.remote.net

import android.os.Build
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object OkHttpFactory {
    fun buildWebSocketClient(allowInsecureTls: Boolean): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            // Must be 0 for long-lived WebSockets on OkHttp 3.12.x.
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)

        applyTls(builder, allowInsecureTls)
        return builder.build()
    }

    fun buildHttpClient(sharedWsClient: OkHttpClient): OkHttpClient =
        sharedWsClient.newBuilder()
            .readTimeout(15, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()

    private fun applyTls(builder: OkHttpClient.Builder, allowInsecureTls: Boolean) {
        val trustManager: X509TrustManager = if (allowInsecureTls) {
            insecureTrustManager()
        } else {
            systemTrustManager() ?: return
        }

        if (allowInsecureTls) {
            builder.hostnameVerifier(HostnameVerifier { _, _ -> true })
        }

        if (allowInsecureTls || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            runCatching {
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
                val factory = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                    Tls12SocketFactory(sslContext.socketFactory)
                } else {
                    sslContext.socketFactory
                }
                builder.sslSocketFactory(factory, trustManager)

                val cs = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                    .tlsVersions(TlsVersion.TLS_1_2, TlsVersion.TLS_1_1, TlsVersion.TLS_1_0)
                    .build()
                builder.connectionSpecs(listOf(cs, ConnectionSpec.CLEARTEXT))
            }
        }
    }

    private fun systemTrustManager(): X509TrustManager? = runCatching {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }.getOrNull()

    private fun insecureTrustManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
