package com.supersonic.remote.net

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager

/**
 * API-19-compatible connectivity watcher using CONNECTIVITY_ACTION broadcast
 * to trigger immediate WebSocket reconnects when Wi-Fi returns.
 */
class NetworkMonitor(
    context: Context,
    private val onNetworkAvailable: () -> Unit,
) {
    private val appContext = context.applicationContext
    private var registered = false
    private var lastConnected = isConnected()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val connected = isConnected()
            if (connected && !lastConnected) {
                onNetworkAvailable()
            }
            lastConnected = connected
        }
    }

    @Suppress("DEPRECATION")
    fun start() {
        if (registered) return
        val filter = IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION)
        runCatching {
            appContext.registerReceiver(receiver, filter)
            registered = true
        }
    }

    fun stop() {
        if (!registered) return
        runCatching { appContext.unregisterReceiver(receiver) }
        registered = false
    }

    @Suppress("DEPRECATION")
    private fun isConnected(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        cm?.activeNetworkInfo?.isConnected == true
    }.getOrDefault(false)
}
