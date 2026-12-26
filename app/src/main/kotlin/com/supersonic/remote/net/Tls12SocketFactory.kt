package com.supersonic.remote.net

import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Forces TLSv1.2 (and TLSv1.1) on SSLSockets created on Android 4.1–4.4 (API 16–20),
 * where OpenSSL/Conscrypt supports TLS 1.2 but leaves it disabled by default.
 */
class Tls12SocketFactory(
    private val delegate: SSLSocketFactory,
) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket? =
        patch(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(host: String?, port: Int): Socket? =
        patch(delegate.createSocket(host, port))

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket? =
        patch(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress?, port: Int): Socket? =
        patch(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket? = patch(delegate.createSocket(address, port, localAddress, localPort))

    private fun patch(socket: Socket?): Socket? {
        if (socket is SSLSocket) {
            val supported = socket.supportedProtocols.toSet()
            val desired = listOf("TLSv1.2", "TLSv1.1", "TLSv1").filter { it in supported }
            if (desired.isNotEmpty()) {
                socket.enabledProtocols = desired.toTypedArray()
            }
        }
        return socket
    }
}
