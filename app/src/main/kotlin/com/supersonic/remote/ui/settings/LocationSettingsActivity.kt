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
import com.supersonic.remote.databinding.ActivityLocationSettingsBinding

class LocationSettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLocationSettingsBinding
    private val app get() = (application as SupersonicRemoteApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLocationSettingsBinding.inflate(layoutInflater)
        setContentView(
            binding.root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val current = app.getCurrentConfig()
        binding.inputDefaultDashboard.setText(current.haDashboard)
        binding.inputDefaultRoom.setText(current.defaultRoom)

        populateRoomSuggestions()

        binding.btnLocationCancel.setOnClickListener { finish() }
        binding.btnLocationSave.setOnClickListener {
            val latest = app.getCurrentConfig()
            val nextDashboard = binding.inputDefaultDashboard.text?.toString()?.trim().orEmpty()
            val nextRoom = binding.inputDefaultRoom.text?.toString()?.trim().orEmpty()
            val next = latest.copy(
                haDashboard = nextDashboard,
                defaultRoom = nextRoom,
            )
            app.applyConfig(next, rebuildNetwork = false)
            Toast.makeText(this, "Location settings saved", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun populateRoomSuggestions() {
        val tabs = app.haRepository.state.value.dashboard.tabs
        if (tabs.isEmpty()) return

        binding.roomSuggestionsLabel.visibility = View.VISIBLE
        val container = binding.roomSuggestionsContainer
        container.removeAllViews()
        val margin = (4 * resources.displayMetrics.density).toInt()
        val height = (38 * resources.displayMetrics.density).toInt()

        for (tab in tabs) {
            val btn = Button(this).apply {
                text = tab.title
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
                    binding.inputDefaultRoom.setText(tab.title)
                }
            }
            container.addView(btn)
        }
    }
}
