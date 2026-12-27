package com.supersonic.remote.ui.settings

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.databinding.DialogSettingsBinding
import kotlinx.coroutines.launch

class SettingsDialogFragment : DialogFragment() {
    private var _binding: DialogSettingsBinding? = null
    private val binding get() = _binding!!

    private val app get() = (requireActivity().application as SupersonicRemoteApp).container

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        setStyle(STYLE_NO_TITLE, R.style.Theme_SupersonicRemote_Dialog)
        return super.onCreateDialog(savedInstanceState)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        populateFields(app.getCurrentConfig())
        renderDiagnostics()

        binding.btnImportSd.setOnClickListener {
            app.configStore.importFromSdCard().fold(
                onSuccess = { (cfg, path) ->
                    populateFields(cfg)
                    app.applyConfig(cfg, rebuildNetwork = true)
                    Toast.makeText(requireContext(), "Imported $path", Toast.LENGTH_SHORT).show()
                    renderDiagnostics()
                },
                onFailure = { err ->
                    Toast.makeText(requireContext(), err.message, Toast.LENGTH_LONG).show()
                },
            )
        }

        binding.btnExportSd.setOnClickListener {
            app.configStore.exportToSdCard(app.getCurrentConfig()).fold(
                onSuccess = { path ->
                    Toast.makeText(requireContext(), "Exported $path", Toast.LENGTH_SHORT).show()
                },
                onFailure = { err ->
                    Toast.makeText(requireContext(), "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                },
            )
        }

        binding.btnMaLogin.setOnClickListener {
            val maUrl = binding.inputMaUrl.text?.toString().orEmpty()
            val user = binding.inputMaUser.text?.toString().orEmpty()
            val pass = binding.inputMaPass.text?.toString().orEmpty()
            if (maUrl.isBlank() || user.isBlank() || pass.isBlank()) {
                Toast.makeText(requireContext(), "Enter MA URL, username, and password", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnMaLogin.isEnabled = false
            lifecycleScope.launch {
                val res = app.maRepository.loginForToken(maUrl, user, pass)
                if (_binding == null) return@launch
                binding.btnMaLogin.isEnabled = true
                res.fold(
                    onSuccess = { token ->
                        binding.inputMaToken.setText(token)
                        Toast.makeText(requireContext(), "MA token received!", Toast.LENGTH_SHORT).show()
                    },
                    onFailure = { err ->
                        Toast.makeText(requireContext(), "Login failed: ${err.message}", Toast.LENGTH_LONG).show()
                    },
                )
            }
        }

        binding.btnSettingsCancel.setOnClickListener { dismiss() }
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
            Toast.makeText(requireContext(), "Saved & reconnecting", Toast.LENGTH_SHORT).show()
            dismiss()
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

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.94f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        fun show(fm: FragmentManager) {
            SettingsDialogFragment().show(fm, "settings_dialog")
        }
    }
}
