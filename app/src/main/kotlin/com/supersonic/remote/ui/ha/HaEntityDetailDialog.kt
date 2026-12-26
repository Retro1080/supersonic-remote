package com.supersonic.remote.ui.ha

import android.app.Dialog
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.supersonic.ha.model.HaEntity
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.databinding.DialogHaEntityDetailBinding
import kotlinx.coroutines.launch

class HaEntityDetailDialog : DialogFragment() {
    private var _binding: DialogHaEntityDetailBinding? = null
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
        _binding = DialogHaEntityDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val entityId = arguments?.getString(ARG_ENTITY_ID).orEmpty()
        binding.detailIcon.typeface = app.mdiIcons.typeface
        binding.detailFavBtn.typeface = app.mdiIcons.typeface
        binding.detailCloseBtn.setOnClickListener { dismiss() }

        val haState = app.haRepository.state.value
        val entity = haState.entities[entityId]
        if (entity == null) {
            binding.detailTitle.text = entityId
            binding.detailSubtitle.text = "Entity unavailable"
            return
        }

        binding.detailIcon.text = app.mdiIcons.glyphFor(entity.icon, entity.domain, entity.isOn)
        binding.detailTitle.text = entity.friendlyName
        binding.detailSubtitle.text = "${entity.entityId} · ${entity.formattedState()}"

        updateFavIcon(entityId)
        binding.detailFavBtn.setOnClickListener {
            app.haRepository.toggleFavorite(entityId)
            updateFavIcon(entityId)
        }

        populateDomainControls(binding.detailControlsContainer, entity)
    }

    private fun updateFavIcon(entityId: String) {
        val isFav = entityId in app.haRepository.state.value.favoriteEntityIds
        binding.detailFavBtn.text = app.mdiIcons.glyphFor(if (isFav) "star" else "star-outline")
    }

    private fun populateDomainControls(container: LinearLayout, entity: HaEntity) {
        when (entity.domain) {
            "light" -> addLightControls(container, entity)
            "climate" -> addClimateControls(container, entity)
            "cover" -> addCoverControls(container, entity)
            "fan" -> addFanControls(container, entity)
            "lock" -> addLockControls(container, entity)
            "vacuum" -> addVacuumControls(container, entity)
            "alarm_control_panel" -> addAlarmControls(container, entity)
            "media_player" -> addMediaControls(container, entity)
            "switch", "input_boolean", "scene", "script", "button" -> {
                container.addView(makeActionButton(if (entity.isOn) "Turn Off" else "Activate") {
                    lifecycleScope.launch { app.haRepository.toggleEntity(entity) }
                    dismiss()
                })
            }
            else -> {
                val info = TextView(requireContext()).apply {
                    text = "State: ${entity.formattedState()}"
                    textSize = 14f
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    setPadding(0, dp(4), 0, dp(4))
                }
                container.addView(info)
            }
        }
    }

    private fun addLightControls(container: LinearLayout, entity: HaEntity) {
        val powerRow = makeRow()
        powerRow.addView(makeActionButton("Turn On", 1f) {
            lifecycleScope.launch { app.haRepository.setLightPower(entity.entityId, true) }
        })
        powerRow.addView(makeActionButton("Turn Off", 1f) {
            lifecycleScope.launch { app.haRepository.setLightPower(entity.entityId, false) }
        })
        container.addView(powerRow)

        val modes = entity.supportedColorModes
        if (modes.isEmpty() || modes.any { it != "onoff" }) {
            val brightnessLabel = makeLabel("Brightness")
            val brightnessBar = SeekBar(requireContext()).apply {
                max = 255
                progress = entity.brightness ?: if (entity.isOn) 255 else 0
                setOnSeekBarChangeListener(onStopListener { value ->
                    brightnessLabel.text = "Brightness: ${(value * 100) / 255}%"
                    lifecycleScope.launch { app.haRepository.setLightBrightness(entity.entityId, value) }
                })
            }
            brightnessLabel.text = "Brightness: ${(brightnessBar.progress * 100) / 255}%"
            container.addView(brightnessLabel)
            container.addView(brightnessBar)
        }

        if ("color_temp" in modes || entity.colorTempKelvin != null) {
            val minK = entity.minColorTempKelvin
            val maxK = entity.maxColorTempKelvin.coerceAtLeast(minK + 500)
            val currentK = (entity.colorTempKelvin ?: ((minK + maxK) / 2)).coerceIn(minK, maxK)
            val tempLabel = makeLabel("Color Temp: ${currentK}K")
            // Manual offset because SeekBar.setMin requires API 26.
            val tempBar = SeekBar(requireContext()).apply {
                max = maxK - minK
                progress = currentK - minK
                setOnSeekBarChangeListener(onStopListener { value ->
                    val kelvin = minK + value
                    tempLabel.text = "Color Temp: ${kelvin}K"
                    lifecycleScope.launch { app.haRepository.setLightColorTemp(entity.entityId, kelvin) }
                })
            }
            container.addView(tempLabel)
            container.addView(tempBar)
        }

        if (modes.any { it in setOf("rgb", "rgbw", "rgbww", "hs", "xy") } || entity.rgbColor != null) {
            container.addView(makeLabel("Color Presets"))
            val swatches = listOf(
                Triple(255, 197, 143), // Warm white
                Triple(255, 100, 60),  // Coral
                Triple(255, 220, 80),  // Amber
                Triple(80, 220, 140),  // Mint
                Triple(60, 170, 255),  // Sky
                Triple(180, 100, 255), // Violet
            )
            val row = makeRow()
            for ((r, g, b) in swatches) {
                val swatch = View(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                        setMargins(dp(3), dp(4), dp(3), dp(4))
                    }
                    setBackgroundColor(Color.rgb(r, g, b))
                    setOnClickListener {
                        lifecycleScope.launch { app.haRepository.setLightRgb(entity.entityId, r, g, b) }
                    }
                }
                row.addView(swatch)
            }
            container.addView(row)
        }
    }

    private fun addClimateControls(container: LinearLayout, entity: HaEntity) {
        val currentTarget = entity.targetTemperature ?: entity.currentTemperature ?: 20.0
        val tempLabel = makeLabel("Target: ${HaEntity.formatTemp(currentTarget)}")
        container.addView(tempLabel)

        var shownTarget = currentTarget
        val row = makeRow()
        row.addView(makeActionButton("−", 1f) {
            shownTarget = (shownTarget - entity.targetTempStep).coerceIn(entity.minTemp, entity.maxTemp)
            tempLabel.text = "Target: ${HaEntity.formatTemp(shownTarget)}"
            lifecycleScope.launch { app.haRepository.setClimateTemp(entity.entityId, shownTarget) }
        })
        row.addView(makeActionButton("+", 1f) {
            shownTarget = (shownTarget + entity.targetTempStep).coerceIn(entity.minTemp, entity.maxTemp)
            tempLabel.text = "Target: ${HaEntity.formatTemp(shownTarget)}"
            lifecycleScope.launch { app.haRepository.setClimateTemp(entity.entityId, shownTarget) }
        })
        container.addView(row)

        val modes = entity.hvacModes
        if (modes.isNotEmpty()) {
            container.addView(makeLabel("HVAC Mode"))
            var modeRow = makeRow()
            modes.forEachIndexed { idx, mode ->
                if (idx > 0 && idx % 3 == 0) {
                    container.addView(modeRow)
                    modeRow = makeRow()
                }
                val active = mode == entity.state
                val btn = makeActionButton(
                    mode.replace('_', ' ').replaceFirstChar { it.titlecase() },
                    1f,
                    highlight = active,
                ) {
                    lifecycleScope.launch { app.haRepository.setClimateHvacMode(entity.entityId, mode) }
                    dismiss()
                }
                modeRow.addView(btn)
            }
            container.addView(modeRow)
        }
    }

    private fun addCoverControls(container: LinearLayout, entity: HaEntity) {
        val row = makeRow()
        row.addView(makeActionButton("Open", 1f) {
            lifecycleScope.launch { app.haRepository.coverAction(entity.entityId, "open_cover") }
        })
        row.addView(makeActionButton("Stop", 1f) {
            lifecycleScope.launch { app.haRepository.coverAction(entity.entityId, "stop_cover") }
        })
        row.addView(makeActionButton("Close", 1f) {
            lifecycleScope.launch { app.haRepository.coverAction(entity.entityId, "close_cover") }
        })
        container.addView(row)

        val posLabel = makeLabel("Position: ${entity.currentPosition ?: 0}%")
        val posBar = SeekBar(requireContext()).apply {
            max = 100
            progress = entity.currentPosition ?: 0
            setOnSeekBarChangeListener(onStopListener { value ->
                posLabel.text = "Position: $value%"
                lifecycleScope.launch { app.haRepository.setCoverPosition(entity.entityId, value) }
            })
        }
        container.addView(posLabel)
        container.addView(posBar)
    }

    private fun addFanControls(container: LinearLayout, entity: HaEntity) {
        val row = makeRow()
        row.addView(makeActionButton("On", 1f) {
            lifecycleScope.launch { app.haRepository.setFanPercentage(entity.entityId, entity.percentage ?: 50) }
        })
        row.addView(makeActionButton("Off", 1f) {
            lifecycleScope.launch { app.haRepository.setFanPercentage(entity.entityId, 0) }
        })
        container.addView(row)

        val pctLabel = makeLabel("Speed: ${entity.percentage ?: 0}%")
        val pctBar = SeekBar(requireContext()).apply {
            max = 100
            progress = entity.percentage ?: 0
            setOnSeekBarChangeListener(onStopListener { value ->
                pctLabel.text = "Speed: $value%"
                lifecycleScope.launch { app.haRepository.setFanPercentage(entity.entityId, value) }
            })
        }
        container.addView(pctLabel)
        container.addView(pctBar)
    }

    private fun addLockControls(container: LinearLayout, entity: HaEntity) {
        val row = makeRow()
        row.addView(makeActionButton("Lock", 1f, highlight = entity.state == "locked") {
            lifecycleScope.launch { app.haRepository.lockAction(entity.entityId, true) }
            dismiss()
        })
        row.addView(makeActionButton("Unlock", 1f, highlight = entity.state == "unlocked") {
            lifecycleScope.launch { app.haRepository.lockAction(entity.entityId, false) }
            dismiss()
        })
        container.addView(row)
    }

    private fun addVacuumControls(container: LinearLayout, entity: HaEntity) {
        val r1 = makeRow()
        r1.addView(makeActionButton("Start", 1f) {
            lifecycleScope.launch { app.haRepository.vacuumAction(entity.entityId, "start") }
        })
        r1.addView(makeActionButton("Pause", 1f) {
            lifecycleScope.launch { app.haRepository.vacuumAction(entity.entityId, "pause") }
        })
        container.addView(r1)
        val r2 = makeRow()
        r2.addView(makeActionButton("Dock", 1f) {
            lifecycleScope.launch { app.haRepository.vacuumAction(entity.entityId, "return_to_base") }
        })
        r2.addView(makeActionButton("Locate", 1f) {
            lifecycleScope.launch { app.haRepository.vacuumAction(entity.entityId, "locate") }
        })
        container.addView(r2)
    }

    private fun addAlarmControls(container: LinearLayout, entity: HaEntity) {
        val pinInput = EditText(requireContext()).apply {
            hint = "PIN code (if required)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setBackgroundResource(R.drawable.bg_input)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        container.addView(pinInput)
        val row = makeRow()
        row.addView(makeActionButton("Home", 1f) {
            lifecycleScope.launch {
                app.haRepository.alarmAction(entity.entityId, "alarm_arm_home", pinInput.text?.toString())
            }
            dismiss()
        })
        row.addView(makeActionButton("Away", 1f) {
            lifecycleScope.launch {
                app.haRepository.alarmAction(entity.entityId, "alarm_arm_away", pinInput.text?.toString())
            }
            dismiss()
        })
        row.addView(makeActionButton("Disarm", 1f) {
            lifecycleScope.launch {
                app.haRepository.alarmAction(entity.entityId, "alarm_disarm", pinInput.text?.toString())
            }
            dismiss()
        })
        container.addView(row)
    }

    private fun addMediaControls(container: LinearLayout, entity: HaEntity) {
        val track = listOfNotNull(entity.mediaTitle, entity.mediaArtist).joinToString(" — ")
        if (track.isNotBlank()) {
            container.addView(makeLabel(track))
        }
        val row = makeRow()
        row.addView(makeActionButton("Prev", 1f) {
            lifecycleScope.launch { app.haRepository.mediaPlayerAction(entity.entityId, "media_previous_track") }
        })
        row.addView(makeActionButton("Play/Pause", 1.2f) {
            lifecycleScope.launch { app.haRepository.mediaPlayerAction(entity.entityId, "media_play_pause") }
        })
        row.addView(makeActionButton("Next", 1f) {
            lifecycleScope.launch { app.haRepository.mediaPlayerAction(entity.entityId, "media_next_track") }
        })
        container.addView(row)

        val volPct = ((entity.volumeLevel ?: 0.0) * 100).toInt().coerceIn(0, 100)
        val volLabel = makeLabel("Volume: $volPct%")
        val volBar = SeekBar(requireContext()).apply {
            max = 100
            progress = volPct
            setOnSeekBarChangeListener(onStopListener { value ->
                volLabel.text = "Volume: $value%"
                lifecycleScope.launch {
                    app.haRepository.mediaPlayerAction(entity.entityId, "volume_set", value / 100.0)
                }
            })
        }
        container.addView(volLabel)
        container.addView(volBar)
    }

    private fun makeRow(): LinearLayout = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        }
    }

    private fun makeLabel(text: String): TextView = TextView(requireContext()).apply {
        this.text = text
        textSize = 12f
        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        setPadding(0, dp(8), 0, dp(2))
    }

    private fun makeActionButton(
        label: String,
        weight: Float = 0f,
        highlight: Boolean = false,
        onClick: () -> Unit,
    ): Button = Button(requireContext()).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(
            ContextCompat.getColor(
                context,
                if (highlight) R.color.text_on_accent else R.color.text_primary,
            ),
        )
        setBackgroundResource(if (highlight) R.drawable.bg_chip_selected else R.drawable.bg_chip)
        layoutParams = if (weight > 0f) {
            LinearLayout.LayoutParams(0, dp(38), weight).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)).apply {
                topMargin = dp(4)
            }
        }
        setOnClickListener { onClick() }
    }

    private fun onStopListener(onCommit: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            seekBar?.let { onCommit(it.progress) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_ENTITY_ID = "entity_id"
        fun show(fm: FragmentManager, entityId: String) {
            HaEntityDetailDialog().apply {
                arguments = Bundle().apply { putString(ARG_ENTITY_ID, entityId) }
            }.show(fm, "ha_entity_detail")
        }
    }
}
