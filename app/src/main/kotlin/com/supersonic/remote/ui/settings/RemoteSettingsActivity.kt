package com.supersonic.remote.ui.settings

import android.os.Bundle
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.databinding.DialogSettingsBinding
import kotlinx.coroutines.launch

class RemoteSettingsActivity : AppCompatActivity() {
    private lateinit var binding: DialogSettingsBinding
    private val app get() = (application as SupersonicRemoteApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = DialogSettingsBinding.inflate(layoutInflater)
        binding.root.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_root))
        setContentView(
            binding.root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        populateFields(app.getCurrentConfig())
        renderDiagnostics()

        binding.btnImportSd.setOnClickListener {
            app.configStore.importFromSdCard().fold(
                onSuccess = { (cfg, path) ->
                    populateFields(cfg)
                    app.applyConfig(cfg, rebuildNetwork = true)
                    Toast.makeText(this, "Imported $path", Toast.LENGTH_SHORT).show()
                    renderDiagnostics()
                },
                onFailure = { err ->
                    Toast.makeText(this, err.message, Toast.LENGTH_LONG).show()
                },
            )
        }

        binding.btnExportSd.setOnClickListener {
            app.configStore.exportToSdCard(app.getCurrentConfig()).fold(
                onSuccess = { path ->
                    Toast.makeText(this, "Exported $path", Toast.LENGTH_SHORT).show()
                },
                onFailure = { err ->
                    Toast.makeText(this, "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                },
            )
        }

        binding.btnMaLogin.setOnClickListener {
            val maUrl = binding.inputMaUrl.text?.toString().orEmpty()
            val user = binding.inputMaUser.text?.toString().orEmpty()
            val pass = binding.inputMaPass.text?.toString().orEmpty()
            if (maUrl.isBlank() || user.isBlank() || pass.isBlank()) {
                Toast.makeText(this, "Enter MA URL, username, and password", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnMaLogin.isEnabled = false
            lifecycleScope.launch {
                val res = app.maRepository.loginForToken(maUrl, user, pass)
                if (isFinishing) return@launch
                binding.btnMaLogin.isEnabled = true
                res.fold(
                    onSuccess = { token ->
                        binding.inputMaToken.setText(token)
                        Toast.makeText(this@RemoteSettingsActivity, "MA token received!", Toast.LENGTH_SHORT).show()
                    },
                    onFailure = { err ->
                        Toast.makeText(
                            this@RemoteSettingsActivity,
                            "Login failed: ${err.message}",
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                )
            }
        }

        binding.btnHdmiSettings.setOnClickListener {
            startActivity(android.content.Intent(this, HdmiSettingsActivity::class.java))
        }

        binding.btnSettingsCancel.setOnClickListener { finish() }
        binding.btnSettingsSave.setOnClickListener {
            val current = app.getCurrentConfig()
            val next = current.copy(
                haUrl = binding.inputHaUrl.text?.toString()?.trim().orEmpty(),
                haToken = binding.inputHaToken.text?.toString()?.trim().orEmpty(),
                haDashboard = binding.inputHaDashboard.text?.toString()?.trim().orEmpty(),
                maUrl = binding.inputMaUrl.text?.toString()?.trim().orEmpty(),
                maToken = binding.inputMaToken.text?.toString()?.trim().orEmpty(),
                maUsername = binding.inputMaUser.text?.toString()?.trim().orEmpty(),
                maPassword = binding.inputMaPass.text?.toString().orEmpty(),
                allowInsecureTls = binding.checkAllowInsecureTls.isChecked,
                ledAlertEntity = binding.inputLedEntity.text?.toString()?.trim().orEmpty(),
                keepScreenOn = binding.checkKeepScreenOn.isChecked,
            )
            app.applyConfig(next, rebuildNetwork = next.allowInsecureTls != current.allowInsecureTls)
            Toast.makeText(this, "Saved & reconnecting", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun populateFields(cfg: RemoteConfig) {
        binding.inputHaUrl.setText(cfg.haUrl)
        binding.inputHaToken.setText(cfg.haToken)
        binding.inputHaDashboard.setText(cfg.haDashboard)
        binding.inputMaUrl.setText(cfg.maUrl)
        binding.inputMaToken.setText(cfg.maToken)
        binding.inputMaUser.setText(cfg.maUsername)
        binding.inputMaPass.setText(cfg.maPassword)
        binding.inputLedEntity.setText(cfg.ledAlertEntity)
        binding.checkAllowInsecureTls.isChecked = cfg.allowInsecureTls
        binding.checkKeepScreenOn.isChecked = cfg.keepScreenOn
    }

    private fun renderDiagnostics() {
        val ha = app.haRepository.state.value
        val ma = app.maRepository.state.value
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        binding.diagStatusText.text = buildString {
            append("HA: ${ha.connectionState.javaClass.simpleName}")
            ha.haVersion?.let { append(" (v$it)") }
            append(" · ${ha.entities.size} entities\n")
            append("MA: ${ma.connectionState.javaClass.simpleName}")
            ma.serverInfo?.serverVersion?.let { append(" (v$it") }
            ma.serverInfo?.schemaVersion?.let { append(", schema $it)") }
                ?: if (ma.serverInfo?.serverVersion != null) append(")") else Unit
            append(" · ${ma.players.size} speakers\n")
            append("Dalvik Heap: ${usedMb} / ${maxMb} MB")
        }
    }
}
