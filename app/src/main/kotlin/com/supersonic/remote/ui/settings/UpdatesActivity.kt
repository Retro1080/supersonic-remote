package com.supersonic.remote.ui.settings

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.databinding.ActivityUpdatesBinding
import com.supersonic.remote.ota.OtaKind
import com.supersonic.remote.ota.OtaReleaseCandidate
import com.supersonic.remote.ota.OtaUiState
import com.supersonic.remote.ota.VerifiedDownload
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class UpdatesActivity : AppCompatActivity() {
    private lateinit var binding: ActivityUpdatesBinding
    private val app get() = (application as SupersonicRemoteApp).container
    private var confirmDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUpdatesBinding.inflate(layoutInflater)
        setContentView(
            binding.root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        binding.checkOtaAutoCheck.isChecked = app.getCurrentConfig().otaAutoCheck
        binding.checkOtaAutoCheck.setOnCheckedChangeListener { _, checked ->
            val next = app.getCurrentConfig().copy(otaAutoCheck = checked)
            app.applyConfig(next, rebuildNetwork = false)
        }

        binding.btnCheckUpdates.setOnClickListener {
            app.otaManager.checkForUpdates(manual = true)
        }

        binding.btnBackupConfig.setOnClickListener {
            app.configStore.exportToSdCard(app.getCurrentConfig()).fold(
                onSuccess = { path ->
                    Toast.makeText(this, "Backed up to $path", Toast.LENGTH_SHORT).show()
                },
                onFailure = { err ->
                    Toast.makeText(this, "Backup failed: ${err.message}", Toast.LENGTH_LONG).show()
                },
            )
        }

        binding.btnCancelDownload.setOnClickListener {
            app.otaManager.cancelDownload()
        }

        binding.btnFallbackInstaller.setOnClickListener {
            app.otaManager.launchFallbackInstaller()
        }

        binding.btnInstallAppUpdate.setOnClickListener {
            val candidate = app.otaManager.state.value.appRelease ?: return@setOnClickListener
            app.otaManager.startDownload(candidate)
        }

        binding.btnInstallRomUpdate.setOnClickListener {
            val candidate = app.otaManager.state.value.romRelease ?: return@setOnClickListener
            app.otaManager.startDownload(candidate)
        }

        binding.btnUpdatesClose.setOnClickListener { finish() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.otaManager.state.collect { state ->
                    render(state)
                }
            }
        }

        val st = app.otaManager.state.value
        if (!st.checking && st.appRelease == null && st.romRelease == null) {
            app.otaManager.checkForUpdates(manual = true)
        }
    }

    override fun onDestroy() {
        confirmDialog?.dismiss()
        confirmDialog = null
        super.onDestroy()
    }

    private fun render(state: OtaUiState) {
        val lastCheckedText = if (state.lastCheckedMs > 0L) {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(state.lastCheckedMs))
        } else {
            "Never"
        }
        binding.updatesInstalledCard.text = buildString {
            append("App: v${state.installed.appVersionName}\n")
            append("ROM: ${state.installed.romDisplay}")
            state.installed.romVersion?.let { append(" (${it})") }
            append("\nLast checked: $lastCheckedText")
        }

        val isBusy = state.busyKind != null
        binding.btnCheckUpdates.isEnabled = !state.checking && !isBusy
        binding.btnCheckUpdates.text = if (state.checking) "Checking…" else "Check Now"

        if (!state.errorMessage.isNullOrBlank()) {
            binding.updatesCheckError.visibility = View.VISIBLE
            binding.updatesCheckError.text = state.errorMessage
        } else {
            binding.updatesCheckError.visibility = View.GONE
        }

        if (isBusy || !state.statusText.isNullOrBlank()) {
            binding.otaProgressCard.visibility = View.VISIBLE
            binding.otaProgressStatus.text = state.statusText ?: "Working…"
            val pct = if (state.totalBytes > 0L) {
                ((state.downloadedBytes * 100L) / state.totalBytes).toInt().coerceIn(0, 100)
            } else {
                0
            }
            binding.otaProgressBar.isIndeterminate = state.totalBytes <= 0L && isBusy
            binding.otaProgressBar.progress = pct
            binding.otaProgressBytes.text = if (state.totalBytes > 0L) {
                "${formatBytes(state.downloadedBytes)} / ${formatBytes(state.totalBytes)} ($pct%)"
            } else if (state.downloadedBytes > 0L) {
                formatBytes(state.downloadedBytes)
            } else {
                ""
            }
            binding.btnCancelDownload.visibility = if (isBusy) View.VISIBLE else View.GONE
        } else {
            binding.otaProgressCard.visibility = View.GONE
        }

        if (!state.installError.isNullOrBlank()) {
            binding.otaInstallErrorCard.visibility = View.VISIBLE
            binding.otaInstallErrorText.text = state.installError
            binding.btnFallbackInstaller.visibility =
                if (state.fallbackApkFile != null) View.VISIBLE else View.GONE
        } else {
            binding.otaInstallErrorCard.visibility = View.GONE
            binding.btnFallbackInstaller.visibility = View.GONE
        }

        renderReleaseCard(
            candidate = state.appRelease,
            isBusy = isBusy,
            badgeView = binding.appUpdateBadge,
            metaView = binding.appUpdateMeta,
            notesView = binding.appUpdateNotes,
            button = binding.btnInstallAppUpdate,
            installLabel = "Download & Soft Reboot",
            reinstallLabel = "Reinstall & Soft Reboot",
            emptyText = "No published app releases (vX.Y.Z) found.",
        )

        renderReleaseCard(
            candidate = state.romRelease,
            isBusy = isBusy,
            badgeView = binding.romUpdateBadge,
            metaView = binding.romUpdateMeta,
            notesView = binding.romUpdateNotes,
            button = binding.btnInstallRomUpdate,
            installLabel = "Download & Flash ROM",
            reinstallLabel = "Reflash ROM",
            emptyText = "No published ROM releases (rom-YYYYMMDD) found.",
        )

        state.verifiedDownload?.let { verified ->
            if (confirmDialog?.isShowing != true) {
                showConfirmDialog(verified)
            }
        }
    }

    private fun renderReleaseCard(
        candidate: OtaReleaseCandidate?,
        isBusy: Boolean,
        badgeView: android.widget.TextView,
        metaView: android.widget.TextView,
        notesView: android.widget.TextView,
        button: android.widget.Button,
        installLabel: String,
        reinstallLabel: String,
        emptyText: String,
    ) {
        if (candidate == null) {
            badgeView.text = "—"
            badgeView.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            metaView.text = emptyText
            notesView.visibility = View.GONE
            button.isEnabled = false
            button.text = installLabel
            return
        }

        if (candidate.isNewer) {
            badgeView.text = "UPDATE AVAILABLE"
            badgeView.setTextColor(ContextCompat.getColor(this, R.color.status_connected))
            button.text = installLabel
        } else {
            badgeView.text = "UP TO DATE"
            badgeView.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            button.text = reinstallLabel
        }

        val sizeStr = if (candidate.assetSizeBytes > 0L) " · ${formatBytes(candidate.assetSizeBytes)}" else ""
        metaView.text = "${candidate.title} (${candidate.tagName})$sizeStr"
        if (candidate.notes.isNotBlank()) {
            notesView.visibility = View.VISIBLE
            notesView.text = candidate.notes.take(600)
        } else {
            notesView.visibility = View.GONE
        }
        button.isEnabled = !isBusy
    }

    private fun showConfirmDialog(verified: VerifiedDownload) {
        val candidate = verified.candidate
        val isApp = candidate.kind == OtaKind.APP
        val title = if (isApp) "Install App & Soft Reboot?" else "Flash ROM in TWRP?"
        val message = buildString {
            append("Release: ${candidate.title} (${candidate.tagName})\n")
            append("File: ${verified.file.name} (${formatBytes(verified.file.length())})\n")
            append("SHA-256: ${verified.sha256.take(16)}… (verified)\n")
            if (isApp) {
                append("\nAPK signature matches the installed launcher. Confirm to replace /system/priv-app/SupersonicRemote.apk and restart Zygote.")
            } else {
                append("\nConnection settings backed up to:\n${verified.backupPath}\n\nConfirm to stage OpenRecoveryScript and reboot into TWRP to flash this ROM.")
            }
            if (candidate.notes.isNotBlank()) {
                append("\n\nRelease notes:\n${candidate.notes.take(400)}")
            }
        }
        confirmDialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setNegativeButton(R.string.settings_cancel) { _, _ ->
                app.otaManager.clearVerifiedDownload()
            }
            .setPositiveButton(if (isApp) "Install & Soft Reboot" else "Reboot & Flash") { _, _ ->
                if (isApp) {
                    app.otaManager.confirmInstallApp(verified.file)
                } else {
                    app.otaManager.confirmInstallRom(verified.file)
                }
            }
            .show()
    }

    private fun formatBytes(bytes: Long): String {
        val kb = 1024.0
        val mb = kb * 1024.0
        return when {
            bytes >= mb -> "%.1f MB".format(bytes / mb)
            bytes >= kb -> "%.0f KB".format(bytes / kb)
            else -> "$bytes B"
        }
    }
}
