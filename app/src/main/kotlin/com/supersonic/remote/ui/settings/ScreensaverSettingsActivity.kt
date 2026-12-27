package com.supersonic.remote.ui.settings

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.databinding.ActivityScreensaverSettingsBinding

class ScreensaverSettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityScreensaverSettingsBinding
    private val app get() = (application as SupersonicRemoteApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityScreensaverSettingsBinding.inflate(layoutInflater)
        setContentView(
            binding.root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val current = app.getCurrentConfig()
        val checkedId = when (current.screensaverMode) {
            RemoteConfig.SCREENSAVER_MODE_WEATHER -> R.id.radioModeWeather
            RemoteConfig.SCREENSAVER_MODE_MUSIC -> R.id.radioModeMusic
            RemoteConfig.SCREENSAVER_MODE_CLOCK -> R.id.radioModeClock
            else -> R.id.radioModeAuto
        }
        binding.screensaverModeGroup.check(checkedId)
        binding.inputWeatherEntity.setText(current.screensaverWeatherEntity)
        binding.checkDimScreen.isChecked = current.screensaverDimScreen
        updateWeatherSectionVisibility(checkedId)
        populateWeatherSuggestions()

        binding.screensaverModeGroup.setOnCheckedChangeListener { _, id ->
            updateWeatherSectionVisibility(id)
        }

        binding.btnScreensaverCancel.setOnClickListener { finish() }
        binding.btnScreensaverSave.setOnClickListener {
            val latest = app.getCurrentConfig()
            val mode = when (binding.screensaverModeGroup.checkedRadioButtonId) {
                R.id.radioModeWeather -> RemoteConfig.SCREENSAVER_MODE_WEATHER
                R.id.radioModeMusic -> RemoteConfig.SCREENSAVER_MODE_MUSIC
                R.id.radioModeClock -> RemoteConfig.SCREENSAVER_MODE_CLOCK
                else -> RemoteConfig.SCREENSAVER_MODE_AUTO
            }
            val weatherEntity = binding.inputWeatherEntity.text?.toString()?.trim().orEmpty()
            val next = latest.copy(
                screensaverMode = mode,
                screensaverWeatherEntity = weatherEntity,
                screensaverDimScreen = binding.checkDimScreen.isChecked,
            )
            app.applyConfig(next, rebuildNetwork = false)
            Toast.makeText(this, "Screensaver settings saved", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun updateWeatherSectionVisibility(checkedId: Int) {
        val showWeather = checkedId == R.id.radioModeAuto || checkedId == R.id.radioModeWeather
        binding.weatherEntitySection.visibility = if (showWeather) View.VISIBLE else View.GONE
    }

    private fun populateWeatherSuggestions() {
        val weatherEntities = app.haRepository.state.value.entities.values
            .filter { it.domain == "weather" }
            .sortedBy { it.friendlyName }
        if (weatherEntities.isEmpty()) return

        binding.weatherSuggestionsLabel.visibility = View.VISIBLE
        val container = binding.weatherSuggestionsContainer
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
                    binding.inputWeatherEntity.setText(entity.entityId)
                }
            }
            container.addView(btn)
        }
    }
}
