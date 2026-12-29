package com.supersonic.remote.ui.settings

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.databinding.ActivityHdmiSettingsBinding
import com.supersonic.remote.hdmi.HdmiSource
import com.supersonic.remote.hdmi.HdmiStatus
import kotlinx.coroutines.launch
import java.util.Locale

class HdmiSettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityHdmiSettingsBinding
    private val app get() = (application as SupersonicRemoteApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHdmiSettingsBinding.inflate(layoutInflater)
        setContentView(
            binding.root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val current = app.getCurrentConfig()
        binding.checkHdmiEnabled.isChecked = current.hdmiEnabled
        val checkedId = when (current.hdmiMode) {
            RemoteConfig.HDMI_MODE_LOVELACE -> R.id.radioHdmiLovelace
            RemoteConfig.HDMI_MODE_MAGIC_MIRROR -> R.id.radioHdmiMagicMirror
            else -> R.id.radioHdmiAuto
        }
        binding.hdmiModeGroup.check(checkedId)
        binding.inputHdmiRendererUrl.setText(current.hdmiRendererUrl)
        binding.inputHdmiDashboardPath.setText(current.hdmiDashboardPath)
        binding.inputHdmiRefreshSec.setText(current.hdmiRefreshIntervalSec.toString())
        binding.inputHdmiZoom.setText(String.format(Locale.US, "%.2f", current.hdmiZoom))
        binding.inputHdmiWeatherEntity.setText(current.hdmiWeatherEntity)

        updateSectionVisibility(checkedId)
        populateWeatherSuggestions()

        binding.hdmiModeGroup.setOnCheckedChangeListener { _, id ->
            updateSectionVisibility(id)
        }

        lifecycleScope.launch {
            app.hdmiController.status.collect { status ->
                renderStatus(status)
            }
        }

        binding.btnTestRenderer.setOnClickListener {
            val url = binding.inputHdmiRendererUrl.text?.toString()?.trim().orEmpty()
            if (url.isEmpty()) {
                Toast.makeText(this, "Enter the HDMI Renderer add-on URL first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnTestRenderer.isEnabled = false
            binding.btnTestRenderer.text = "Testing..."
            lifecycleScope.launch {
                val res = app.hdmiController.testRendererHealth(url)
                if (isFinishing) return@launch
                binding.btnTestRenderer.isEnabled = true
                binding.btnTestRenderer.text = "Test Renderer Connection"
                res.fold(
                    onSuccess = { body ->
                        Toast.makeText(
                            this@HdmiSettingsActivity,
                            "Renderer connected: ${body.take(80)}",
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                    onFailure = { err ->
                        Toast.makeText(
                            this@HdmiSettingsActivity,
                            "Connection failed: ${err.message}",
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                )
            }
        }

        binding.btnHdmiCancel.setOnClickListener { finish() }
        binding.btnHdmiSave.setOnClickListener {
            val latest = app.getCurrentConfig()
            val mode = when (binding.hdmiModeGroup.checkedRadioButtonId) {
                R.id.radioHdmiLovelace -> RemoteConfig.HDMI_MODE_LOVELACE
                R.id.radioHdmiMagicMirror -> RemoteConfig.HDMI_MODE_MAGIC_MIRROR
                else -> RemoteConfig.HDMI_MODE_AUTO
            }
            val rendererUrl = binding.inputHdmiRendererUrl.text?.toString()?.trim().orEmpty()
            val dashboardPath = binding.inputHdmiDashboardPath.text?.toString()?.trim()
                ?.ifEmpty { RemoteConfig.DEFAULT_HDMI_DASHBOARD_PATH }
                ?: RemoteConfig.DEFAULT_HDMI_DASHBOARD_PATH
            val refreshSec = binding.inputHdmiRefreshSec.text?.toString()?.trim()?.toIntOrNull()
                ?.coerceIn(1, 60)
                ?: RemoteConfig.DEFAULT_HDMI_REFRESH_SEC
            val zoom = binding.inputHdmiZoom.text?.toString()?.trim()?.toFloatOrNull()
                ?.coerceIn(0.5f, 2.5f)
                ?: RemoteConfig.DEFAULT_HDMI_ZOOM
            val weatherEntity = binding.inputHdmiWeatherEntity.text?.toString()?.trim().orEmpty()

            val next = latest.copy(
                hdmiEnabled = binding.checkHdmiEnabled.isChecked,
                hdmiMode = mode,
                hdmiRendererUrl = rendererUrl,
                hdmiDashboardPath = dashboardPath,
                hdmiRefreshIntervalSec = refreshSec,
                hdmiZoom = zoom,
                hdmiWeatherEntity = weatherEntity,
            )
            app.applyConfig(next, rebuildNetwork = false)
            Toast.makeText(this, "HDMI settings saved", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun renderStatus(status: HdmiStatus) {
        val sb = StringBuilder()
        if (!status.available) {
            sb.append("Hardware: /dev/graphics/fb1 not available")
        } else {
            val cableLabel = if (status.cableConnected) "Connected" else "Disconnected"
            val outputLabel = if (status.outputActive) {
                "Active (${status.width}×${status.height})"
            } else {
                "Off"
            }
            val sourceLabel = when (status.activeSource) {
                HdmiSource.LOVELACE -> "Lovelace Renderer"
                HdmiSource.MAGIC_MIRROR -> "Magic Mirror"
                HdmiSource.OFF -> "None"
            }
            sb.append("Cable: ").append(cableLabel)
                .append(" · Output: ").append(outputLabel)
                .append("\nSource: ").append(sourceLabel)
            status.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                sb.append("\nLast note: ").append(err)
            }
        }
        binding.hdmiStatusText.text = sb.toString()
    }

    private fun updateSectionVisibility(checkedId: Int) {
        val showLovelace = checkedId == R.id.radioHdmiAuto || checkedId == R.id.radioHdmiLovelace
        val showMagicMirror = checkedId == R.id.radioHdmiAuto || checkedId == R.id.radioHdmiMagicMirror
        binding.lovelaceSection.visibility = if (showLovelace) View.VISIBLE else View.GONE
        binding.magicMirrorSection.visibility = if (showMagicMirror) View.VISIBLE else View.GONE
    }

    private fun populateWeatherSuggestions() {
        val weatherEntities = app.haRepository.state.value.entities.values
            .filter { it.domain == "weather" }
            .sortedBy { it.friendlyName }
        if (weatherEntities.isEmpty()) return

        binding.hdmiWeatherSuggestionsLabel.visibility = View.VISIBLE
        val container = binding.hdmiWeatherSuggestionsContainer
        container.removeAllViews()
        val margin = (4 * resources.displayMetrics.density).toInt()
        val height = (38 * resources.displayMetrics.density).toInt()

        for (entity in weatherEntities) {
            val btn = Button(this).apply {
                text = "${entity.friendlyName} (${entity.entityId})"
                textSize = 12f
                isAllCaps = false
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setBackgroundResource(R.drawable.bg_chip)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    height,
                ).apply {
                    topMargin = margin
                    bottomMargin = margin
                }
                setOnClickListener {
                    binding.inputHdmiWeatherEntity.setText(entity.entityId)
                }
            }
            container.addView(btn)
        }
    }
}
