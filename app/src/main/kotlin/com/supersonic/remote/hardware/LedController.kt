package com.supersonic.remote.hardware

import com.supersonic.ha.HaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * Optional HTC Supersonic amber notification LED integration via sysfs.
 * Fails silently when unprivileged or running on non-Supersonic hardware.
 */
class LedController(
    private val haRepository: HaRepository,
    private val scope: CoroutineScope,
) {
    private var watchJob: Job? = null
    private var lastAlertState: Boolean? = null

    fun observeAlertEntity(entityId: String?) {
        watchJob?.cancel()
        lastAlertState = null
        val target = entityId?.trim().orEmpty()
        if (target.isEmpty()) {
            writeLed(false)
            return
        }
        watchJob = scope.launch(Dispatchers.IO) {
            haRepository.state
                .map { st -> st.entities[target]?.isOn == true }
                .distinctUntilChanged()
                .collect { active ->
                    if (lastAlertState != active) {
                        lastAlertState = active
                        writeLed(active)
                    }
                }
        }
    }

    private fun writeLed(blink: Boolean) {
        runCatching {
            val blinkFile = File(AMBER_BLINK_PATH)
            val brightFile = File(AMBER_BRIGHTNESS_PATH)
            if (blinkFile.canWrite()) {
                blinkFile.writeText(if (blink) "1" else "0")
            }
            if (brightFile.canWrite()) {
                brightFile.writeText(if (blink) "255" else "0")
            }
        }
    }

    fun stop() {
        watchJob?.cancel()
        watchJob = null
    }

    companion object {
        private const val AMBER_BLINK_PATH = "/sys/class/leds/amber/blink"
        private const val AMBER_BRIGHTNESS_PATH = "/sys/class/leds/amber/brightness"
    }
}
