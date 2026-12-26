package com.supersonic.remote.ui.ma

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.supersonic.ma.MaUiState
import com.supersonic.ma.model.MaPlayer
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.databinding.DialogMaPlayerPickerBinding
import com.supersonic.remote.ui.icons.MdiIconRegistry
import kotlinx.coroutines.launch

class MaPlayerPickerDialog : DialogFragment() {
    private var _binding: DialogMaPlayerPickerBinding? = null
    private val binding get() = _binding!!

    private val app get() = (requireActivity().application as SupersonicRemoteApp).container
    private lateinit var adapter: PickerAdapter

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        setStyle(STYLE_NO_TITLE, R.style.Theme_SupersonicRemote_Dialog)
        return super.onCreateDialog(savedInstanceState)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogMaPlayerPickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = PickerAdapter(
            mdiIcons = app.mdiIcons,
            onSelect = { player ->
                app.maRepository.selectPlayer(player.playerId)
                dismiss()
            },
            onPower = { player ->
                lifecycleScope.launch { app.maRepository.togglePower(player.playerId) }
            },
            onVolume = { player, vol ->
                lifecycleScope.launch { app.maRepository.setPlayerVolume(player.playerId, vol) }
            },
            onGroupToggle = { leaderId, memberId, checked ->
                lifecycleScope.launch {
                    app.maRepository.setGroupMembership(leaderId, memberId, checked)
                }
            },
        )
        binding.pickerList.layoutManager = LinearLayoutManager(requireContext())
        binding.pickerList.adapter = adapter
        binding.pickerCloseBtn.setOnClickListener { dismiss() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.maRepository.state.collect { st ->
                    adapter.submit(st)
                }
            }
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

    private class PickerAdapter(
        private val mdiIcons: MdiIconRegistry,
        private val onSelect: (MaPlayer) -> Unit,
        private val onPower: (MaPlayer) -> Unit,
        private val onVolume: (MaPlayer, Int) -> Unit,
        private val onGroupToggle: (String, String, Boolean) -> Unit,
    ) : RecyclerView.Adapter<PickerAdapter.VH>() {

        private var players: List<MaPlayer> = emptyList()
        private var activePlayer: MaPlayer? = null

        fun submit(state: MaUiState) {
            players = state.players
            activePlayer = state.selectedPlayer
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_ma_player_picker, parent, false)
            return VH(view, mdiIcons)
        }

        override fun getItemCount(): Int = players.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = players[position]
            val active = activePlayer
            val isActive = active?.playerId == p.playerId
            val ctx = holder.root.context

            holder.root.setBackgroundResource(if (isActive) R.drawable.bg_card_ha_active else R.drawable.bg_card_tile)
            holder.root.alpha = if (p.available) 1f else 0.5f
            holder.icon.text = mdiIcons.glyphFor(p.icon ?: "speaker")
            holder.icon.setTextColor(
                ContextCompat.getColor(ctx, if (isActive) R.color.accent_ma else R.color.text_secondary),
            )
            holder.name.text = p.label
            holder.state.text = buildString {
                append(p.state?.name?.lowercase()?.replaceFirstChar { it.titlecase() } ?: "Idle")
                if (!p.available) append(" · Offline")
                if (p.isGroupedLeader) append(" · Group (${p.groupMembers?.size ?: 0})")
                p.syncedTo?.let { append(" · Synced") }
            }

            if (p.canControlPower) {
                holder.power.visibility = View.VISIBLE
                holder.power.text = mdiIcons.glyphFor("power")
                holder.power.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (p.powered == true) R.color.accent_ma else R.color.text_muted,
                    ),
                )
                holder.power.setOnClickListener { onPower(p) }
            } else {
                holder.power.visibility = View.GONE
            }

            val vol = p.effectiveVolume.toInt().coerceIn(0, 100)
            holder.volBar.setOnSeekBarChangeListener(null)
            holder.volBar.progress = vol
            holder.volText.text = "$vol%"
            holder.volBar.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) holder.volText.text = "$progress%"
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        seekBar?.let { onVolume(p, it.progress) }
                    }
                },
            )

            val canGroup = active != null && !isActive &&
                (active.canGroupWith?.contains(p.playerId) == true || p.syncedTo == active.playerId)
            if (canGroup && active != null) {
                holder.groupCheck.visibility = View.VISIBLE
                holder.groupCheck.setOnCheckedChangeListener(null)
                val isMember = active.groupMembers?.contains(p.playerId) == true || p.syncedTo == active.playerId
                holder.groupCheck.isChecked = isMember
                holder.groupCheck.setOnCheckedChangeListener { _, checked ->
                    onGroupToggle(active.playerId, p.playerId, checked)
                }
            } else {
                holder.groupCheck.visibility = View.GONE
                holder.groupCheck.setOnCheckedChangeListener(null)
            }

            holder.root.setOnClickListener { onSelect(p) }
        }

        class VH(val root: View, mdiIcons: MdiIconRegistry) : RecyclerView.ViewHolder(root) {
            val icon: TextView = root.findViewById(R.id.pickerIcon)
            val name: TextView = root.findViewById(R.id.pickerName)
            val state: TextView = root.findViewById(R.id.pickerState)
            val power: TextView = root.findViewById(R.id.pickerPowerBtn)
            val volBar: SeekBar = root.findViewById(R.id.pickerVolume)
            val volText: TextView = root.findViewById(R.id.pickerVolumeText)
            val groupCheck: CheckBox = root.findViewById(R.id.pickerGroupCheck)

            init {
                icon.typeface = mdiIcons.typeface
                power.typeface = mdiIcons.typeface
            }
        }
    }

    companion object {
        fun show(fm: FragmentManager) {
            MaPlayerPickerDialog().show(fm, "ma_player_picker")
        }
    }
}
