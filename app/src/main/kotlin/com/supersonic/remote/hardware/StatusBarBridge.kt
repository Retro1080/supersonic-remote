package com.supersonic.remote.hardware

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.supersonic.ha.HaConnectionState
import com.supersonic.ha.HaRepository
import com.supersonic.ha.HaUiState
import com.supersonic.ma.MaConnectionState
import com.supersonic.ma.MaRepository
import com.supersonic.ma.MaUiState
import com.supersonic.ma.model.MaPlayerState
import com.supersonic.remote.R
import com.supersonic.remote.config.RemoteConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Broadcasts live remote status (active room / now playing track) and HA/MA connection indicator
 * state to the custom KitKat SystemUI status bar.
 */
class StatusBarBridge(
    private val context: Context,
    private val configFlow: StateFlow<RemoteConfig>,
    private val haRepository: HaRepository,
    private val maRepository: MaRepository,
    private val activeRoomFlow: StateFlow<String>,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null
    private var receiverRegistered = false

    @Volatile
    private var lastSnapshot: StatusSnapshot? = null

    private val queryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == ACTION_STATUS_BAR_QUERY) {
                lastSnapshot?.let { sendUpdate(it) }
            }
        }
    }

    fun start() {
        if (!receiverRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    context,
                    queryReceiver,
                    IntentFilter(ACTION_STATUS_BAR_QUERY),
                    ContextCompat.RECEIVER_EXPORTED,
                )
                receiverRegistered = true
            }
        }
        job?.cancel()
        job = scope.launch {
            combine(
                configFlow,
                haRepository.state,
                maRepository.state,
                activeRoomFlow,
            ) { cfg, haState, maState, activeRoom ->
                buildSnapshot(cfg, haState, maState, activeRoom)
            }.collect { snapshot ->
                if (snapshot != lastSnapshot) {
                    lastSnapshot = snapshot
                    sendUpdate(snapshot)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(queryReceiver) }
            receiverRegistered = false
        }
    }

    private fun buildSnapshot(
        cfg: RemoteConfig,
        haState: HaUiState,
        maState: MaUiState,
        activeRoom: String,
    ): StatusSnapshot {
        val statusText = buildStatusText(cfg, maState, activeRoom)
        val haColor = ContextCompat.getColor(context, haColorRes(haState.connectionState))
        val maColor = ContextCompat.getColor(context, maColorRes(maState.connectionState))
        return StatusSnapshot(
            statusText = statusText,
            showIndicators = cfg.effectiveShowConnectionIndicators,
            haColor = haColor,
            maColor = maColor,
        )
    }

    private fun buildStatusText(
        cfg: RemoteConfig,
        maState: MaUiState,
        activeRoom: String,
    ): String {
        val player = maState.selectedPlayer
        val queue = maState.selectedQueue
        val isPlaying = player != null && (queue?.state ?: player.state) == MaPlayerState.PLAYING
        if (isPlaying) {
            val item = queue?.currentItem
            val title = item?.displayTitle?.takeIf { it.isNotBlank() }
                ?: player?.currentMedia?.title?.takeIf { it.isNotBlank() }
            val artist = item?.displayArtist?.takeIf { it.isNotBlank() }
                ?: player?.currentMedia?.artist?.takeIf { it.isNotBlank() }
            if (!title.isNullOrBlank()) {
                return if (!artist.isNullOrBlank()) "♪ $title — $artist" else "♪ $title"
            }
        }
        val room = activeRoom.trim().ifEmpty { cfg.defaultRoom.trim() }
        return room.ifEmpty { "Supersonic" }
    }

    private fun haColorRes(state: HaConnectionState): Int = when (state) {
        is HaConnectionState.Connected -> R.color.status_connected
        is HaConnectionState.Connecting,
        is HaConnectionState.Authenticating -> R.color.status_connecting
        is HaConnectionState.AuthError,
        is HaConnectionState.Error -> R.color.status_error
        is HaConnectionState.Disconnected -> R.color.status_disconnected
    }

    private fun maColorRes(state: MaConnectionState): Int = when (state) {
        is MaConnectionState.Connected -> R.color.status_connected
        is MaConnectionState.Connecting,
        is MaConnectionState.Authenticating -> R.color.status_connecting
        is MaConnectionState.AuthError,
        is MaConnectionState.Error -> R.color.status_error
        is MaConnectionState.Disconnected -> R.color.status_disconnected
    }

    private fun sendUpdate(snapshot: StatusSnapshot) {
        val intent = Intent(ACTION_STATUS_BAR_UPDATE).apply {
            putExtra(EXTRA_STATUS_TEXT, snapshot.statusText)
            putExtra(EXTRA_SHOW_INDICATORS, snapshot.showIndicators)
            putExtra(EXTRA_HA_COLOR, snapshot.haColor)
            putExtra(EXTRA_MA_COLOR, snapshot.maColor)
        }
        context.sendBroadcast(intent)
    }

    private data class StatusSnapshot(
        val statusText: String,
        val showIndicators: Boolean,
        val haColor: Int,
        val maColor: Int,
    )

    companion object {
        const val ACTION_STATUS_BAR_UPDATE = "com.supersonic.remote.ACTION_STATUS_BAR_UPDATE"
        const val ACTION_STATUS_BAR_QUERY = "com.supersonic.remote.ACTION_STATUS_BAR_QUERY"
        const val EXTRA_STATUS_TEXT = "status_text"
        const val EXTRA_SHOW_INDICATORS = "show_indicators"
        const val EXTRA_HA_COLOR = "ha_color"
        const val EXTRA_MA_COLOR = "ma_color"
    }
}
