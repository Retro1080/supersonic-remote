package com.supersonic.remote.hardware

import com.supersonic.ha.HaConnectionState
import com.supersonic.ha.HaRepository
import com.supersonic.ma.MaConnectionState
import com.supersonic.ma.MaRepository
import com.supersonic.remote.config.RemoteConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * HTC Supersonic notification LED integration via sysfs (amber + green).
 * Supports either Home Assistant entity alerts or server connection status.
 * Fails silently when unprivileged or running on non-Supersonic hardware.
 */
class LedController(
    private val haRepository: HaRepository,
    private val maRepository: MaRepository,
    private val scope: CoroutineScope,
) {
    private var watchJob: Job? = null

    fun configure(
        mode: String,
        entityId: String?,
        hasHaConfig: Boolean,
        hasMaConfig: Boolean,
    ) {
        watchJob?.cancel()
        if (mode == RemoteConfig.LED_MODE_CONNECTION) {
            observeConnectionStatus(hasHaConfig, hasMaConfig)
        } else {
            observeAlertEntity(entityId)
        }
    }

    private fun observeConnectionStatus(hasHaConfig: Boolean, hasMaConfig: Boolean) {
        if (!hasHaConfig && !hasMaConfig) {
            writeLeds(amberBlink = false, amberBright = 0, greenBright = 0)
            return
        }
        watchJob = scope.launch(Dispatchers.IO) {
            combine(haRepository.state, maRepository.state) { ha, ma ->
                val haOk = !hasHaConfig || ha.connectionState is HaConnectionState.Connected
                val maOk = !hasMaConfig || ma.connectionState is MaConnectionState.Connected
                haOk && maOk
            }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        writeLeds(amberBlink = false, amberBright = 0, greenBright = 255)
                    } else {
                        writeLeds(amberBlink = false, amberBright = 255, greenBright = 0)
                    }
                }
        }
    }

    private fun observeAlertEntity(entityId: String?) {
        val target = entityId?.trim().orEmpty()
        if (target.isEmpty()) {
            writeLeds(amberBlink = false, amberBright = 0, greenBright = 0)
            return
        }
        watchJob = scope.launch(Dispatchers.IO) {
            haRepository.state
                .map { st -> st.entities[target]?.isOn == true }
                .distinctUntilChanged()
                .collect { active ->
                    writeLeds(
                        amberBlink = active,
                        amberBright = if (active) 255 else 0,
                        greenBright = 0,
                    )
                }
        }
    }

    private fun writeLeds(amberBlink: Boolean, amberBright: Int, greenBright: Int) {
        runCatching {
            writeSysfs(GREEN_BLINK_PATH, "0")
            writeSysfs(GREEN_BRIGHTNESS_PATH, greenBright.toString())
            writeSysfs(AMBER_BLINK_PATH, if (amberBlink) "1" else "0")
            writeSysfs(AMBER_BRIGHTNESS_PATH, amberBright.toString())
        }
    }

    private fun writeSysfs(path: String, value: String) {
        val file = File(path)
        if (file.canWrite()) {
            file.writeText(value)
        }
    }

    fun stop() {
        watchJob?.cancel()
        watchJob = null
    }

    companion object {
        private const val AMBER_BLINK_PATH = "/sys/class/leds/amber/blink"
        private const val AMBER_BRIGHTNESS_PATH = "/sys/class/leds/amber/brightness"
        private const val GREEN_BLINK_PATH = "/sys/class/leds/green/blink"
        private const val GREEN_BRIGHTNESS_PATH = "/sys/class/leds/green/brightness"
    }
}
