package com.supersonic.remote.ui.settings

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.databinding.ActivityNotificationLedSettingsBinding

class NotificationLedSettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityNotificationLedSettingsBinding
    private val app get() = (application as SupersonicRemoteApp).container
    private var indicatorsManuallyToggled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNotificationLedSettingsBinding.inflate(layoutInflater)
        setContentView(
            binding.root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val current = app.getCurrentConfig()
        val isConnection = current.ledMode == RemoteConfig.LED_MODE_CONNECTION
        binding.ledModeGroup.check(if (isConnection) R.id.radioLedConnection else R.id.radioLedEntity)
        binding.inputLedAlertEntity.setText(current.ledAlertEntity)
        binding.ledEntitySection.visibility = if (isConnection) View.GONE else View.VISIBLE
        binding.checkShowConnectionIndicators.isChecked = current.effectiveShowConnectionIndicators

        binding.checkShowConnectionIndicators.setOnClickListener {
            indicatorsManuallyToggled = true
        }

        binding.ledModeGroup.setOnCheckedChangeListener { _, checkedId ->
            val entityMode = checkedId == R.id.radioLedEntity
            binding.ledEntitySection.visibility = if (entityMode) View.VISIBLE else View.GONE
            if (!indicatorsManuallyToggled) {
                binding.checkShowConnectionIndicators.isChecked = entityMode
            }
        }

        binding.btnLedCancel.setOnClickListener { finish() }
        binding.btnLedSave.setOnClickListener {
            val latest = app.getCurrentConfig()
            val mode = if (binding.ledModeGroup.checkedRadioButtonId == R.id.radioLedConnection) {
                RemoteConfig.LED_MODE_CONNECTION
            } else {
                RemoteConfig.LED_MODE_ENTITY
            }
            val entity = binding.inputLedAlertEntity.text?.toString()?.trim().orEmpty()
            val next = latest.copy(
                ledMode = mode,
                ledAlertEntity = entity,
                showConnectionIndicators = binding.checkShowConnectionIndicators.isChecked,
            )
            app.applyConfig(next, rebuildNetwork = false)
            Toast.makeText(this, "Notification LED settings saved", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
