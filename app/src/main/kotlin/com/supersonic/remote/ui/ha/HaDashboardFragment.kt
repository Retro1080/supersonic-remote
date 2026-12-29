package com.supersonic.remote.ui.ha

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.supersonic.ha.HaConnectionState
import com.supersonic.ha.HaUiState
import com.supersonic.ha.model.HaDashboardItem
import com.supersonic.ha.model.HaEntity
import com.supersonic.ha.model.HaPercentageSpec
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.databinding.FragmentHaDashboardBinding
import com.supersonic.remote.ui.common.TabChipAdapter
import com.supersonic.remote.ui.common.TabChipItem
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class HaDashboardFragment : Fragment() {
    private var _binding: FragmentHaDashboardBinding? = null
    private val binding get() = _binding!!

    private lateinit var tabAdapter: TabChipAdapter
    private lateinit var gridAdapter: HaDashboardAdapter
    private var selectedTabIndex: Int = 0
    private var lastTabIds: List<String> = emptyList()
    private var latestState: HaUiState = HaUiState()

    private val app get() = (requireActivity().application as SupersonicRemoteApp).container

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentHaDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        tabAdapter = TabChipAdapter { index, _ ->
            selectedTabIndex = index
            tabAdapter.setSelected(index)
            renderGrid(latestState)
        }
        binding.haTabStrip.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.haTabStrip.adapter = tabAdapter

        gridAdapter = HaDashboardAdapter(
            mdiIcons = app.mdiIcons,
            onTileClick = { _, entity -> handleTileTap(entity) },
            onTileLongClick = { _, entity ->
                if (entity.domain == "media_player") {
                    HaMediaPlayerDialog.show(parentFragmentManager, entity.entityId)
                } else {
                    HaEntityDetailDialog.show(parentFragmentManager, entity.entityId)
                }
            },
            onTilePercentageChange = { entity, spec, newPercent ->
                applyPercentageChange(entity, spec, newPercent)
            },
            onClimateStep = { entity, delta -> stepClimate(entity, delta) },
            onClimateClick = { entity -> HaEntityDetailDialog.show(parentFragmentManager, entity.entityId) },
        )

        val gridLayout = GridLayoutManager(requireContext(), 2)
        gridLayout.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = gridAdapter.getSpanSize(position)
        }
        binding.haGrid.layoutManager = gridLayout
        binding.haGrid.adapter = gridAdapter
        binding.haGrid.itemAnimator = null // Avoid animation churn on single-core Scorpion CPU.

        binding.haSwipeRefresh.setOnRefreshListener {
            viewLifecycleOwner.lifecycleScope.launch {
                app.haRepository.refresh()
                binding.haSwipeRefresh.isRefreshing = false
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.haRepository.state.collect { st ->
                    latestState = st
                    renderState(st)
                }
            }
        }
    }

    private fun renderState(st: HaUiState) {
        val cfg = app.getCurrentConfig()
        val banner = binding.haStatusBanner
        when (val conn = st.connectionState) {
            is HaConnectionState.Connected -> banner.visibility = View.GONE
            is HaConnectionState.Connecting, is HaConnectionState.Authenticating -> {
                banner.visibility = View.VISIBLE
                banner.text = "Connecting to Home Assistant…"
            }
            is HaConnectionState.AuthError -> {
                banner.visibility = View.VISIBLE
                banner.text = "HA Auth Error: ${conn.message}"
            }
            is HaConnectionState.Error -> {
                banner.visibility = View.VISIBLE
                banner.text = "HA Offline: ${conn.message}"
            }
            is HaConnectionState.Disconnected -> {
                banner.visibility = View.GONE
            }
        }

        if (!cfg.hasHaConfig) {
            binding.haEmptyView.visibility = View.VISIBLE
            binding.haGrid.visibility = View.GONE
            binding.haTabStrip.visibility = View.GONE
            return
        }

        binding.haEmptyView.visibility = View.GONE
        binding.haGrid.visibility = View.VISIBLE
        binding.haTabStrip.visibility = if (st.dashboard.tabs.size > 1) View.VISIBLE else View.GONE

        val tabIds = st.dashboard.tabs.map { it.id }
        if (tabIds != lastTabIds) {
            lastTabIds = tabIds
            val defaultRoom = cfg.defaultRoom.trim()
            val matchedIndex = if (defaultRoom.isNotEmpty()) {
                st.dashboard.tabs.indexOfFirst {
                    it.id.equals(defaultRoom, ignoreCase = true) ||
                        it.title.equals(defaultRoom, ignoreCase = true)
                }
            } else {
                -1
            }
            selectedTabIndex = if (matchedIndex >= 0) {
                matchedIndex
            } else {
                selectedTabIndex.coerceIn(0, maxOf(0, tabIds.size - 1))
            }
            tabAdapter.submit(
                st.dashboard.tabs.map { TabChipItem(it.id, it.title) },
                selectedTabIndex,
            )
        }
        renderGrid(st)
    }

    private fun renderGrid(st: HaUiState) {
        val tab = st.dashboard.tabs.getOrNull(selectedTabIndex)
        if (tab == null) {
            app.setActiveRoomTitle("")
            gridAdapter.submitList(emptyList())
            return
        }
        app.setActiveRoomTitle(tab.title)
        val rows = tab.items.map { item ->
            val entity = when (item) {
                is HaDashboardItem.EntityTile -> st.entities[item.entityId]
                is HaDashboardItem.ClimateCard -> st.entities[item.entityId]
                is HaDashboardItem.SectionHeader -> null
            }
            HaRowModel(item, entity)
        }
        gridAdapter.submitList(rows)
    }

    private fun handleTileTap(entity: HaEntity) {
        if (entity.domain == "media_player") {
            HaMediaPlayerDialog.show(parentFragmentManager, entity.entityId)
            return
        }
        if (entity.domain == "sensor" || entity.domain == "binary_sensor" ||
            entity.domain == "alarm_control_panel" || entity.domain == "climate"
        ) {
            HaEntityDetailDialog.show(parentFragmentManager, entity.entityId)
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            app.haRepository.toggleEntity(entity)
        }
    }

    private fun applyPercentageChange(entity: HaEntity, spec: HaPercentageSpec, newPercent: Int) {
        val clamped = newPercent.coerceIn(0, 100)
        viewLifecycleOwner.lifecycleScope.launch {
            when (spec.kind) {
                HaPercentageSpec.Kind.LIGHT_BRIGHTNESS -> {
                    val brightness = ((clamped * 255.0) / 100.0).roundToInt().coerceIn(0, 255)
                    app.haRepository.setLightBrightness(entity.entityId, brightness)
                }
                HaPercentageSpec.Kind.COVER_POSITION -> {
                    app.haRepository.setCoverPosition(entity.entityId, clamped)
                }
                HaPercentageSpec.Kind.VALVE_POSITION -> {
                    app.haRepository.setValvePosition(entity.entityId, clamped)
                }
                HaPercentageSpec.Kind.FAN_SPEED -> {
                    app.haRepository.setFanPercentage(entity.entityId, clamped)
                }
                HaPercentageSpec.Kind.MEDIA_VOLUME -> {
                    app.haRepository.mediaPlayerAction(entity.entityId, "volume_set", clamped / 100.0)
                }
                HaPercentageSpec.Kind.NUMBER_VALUE -> {
                    app.haRepository.setNumberValue(entity.domain, entity.entityId, spec.mappedNumberValue(clamped))
                }
            }
        }
    }

    private fun stepClimate(entity: HaEntity, delta: Double) {
        val current = entity.targetTemperature ?: entity.currentTemperature ?: 20.0
        val next = (current + delta).coerceIn(entity.minTemp, entity.maxTemp)
        viewLifecycleOwner.lifecycleScope.launch {
            app.haRepository.setClimateTemp(entity.entityId, next)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
