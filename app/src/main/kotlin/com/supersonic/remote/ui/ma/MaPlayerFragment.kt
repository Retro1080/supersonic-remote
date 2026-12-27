package com.supersonic.remote.ui.ma

import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.supersonic.ma.MaConnectionState
import com.supersonic.ma.MaUiState
import com.supersonic.ma.model.MaPlayer
import com.supersonic.ma.model.MaPlayerState
import com.supersonic.ma.model.MaQueueItem
import com.supersonic.ma.model.MaRepeatMode
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.databinding.FragmentMaPlayerBinding
import com.supersonic.remote.ui.images.ArtworkLoader
import kotlinx.coroutines.launch

class MaPlayerFragment : Fragment() {
    private var _binding: FragmentMaPlayerBinding? = null
    private val binding get() = _binding!!

    private val app get() = (requireActivity().application as SupersonicRemoteApp).container
    private val tickHandler = Handler(Looper.getMainLooper())
    private var showingQueue = false
    private var userSeeking = false
    private var userAdjustingVolume = false
    private var latestState: MaUiState = MaUiState()
    private val memberRowViews = LinkedHashMap<String, MemberVolumeRow>()
    private val activeMemberSliders = mutableSetOf<String>()

    private lateinit var queueAdapter: QueueAdapter

    private val progressTicker = object : Runnable {
        override fun run() {
            updateElapsedDisplay(latestState)
            tickHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentMaPlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val tf = app.mdiIcons.typeface
        binding.btnShuffle.typeface = tf
        binding.btnPrev.typeface = tf
        binding.btnPlayPause.typeface = tf
        binding.btnNext.typeface = tf
        binding.btnRepeat.typeface = tf
        binding.btnFavorite.typeface = tf
        binding.btnMute.typeface = tf
        binding.btnGroupVolumes.typeface = tf

        binding.btnPrev.text = app.mdiIcons.glyphFor("skip-previous")
        binding.btnNext.text = app.mdiIcons.glyphFor("skip-next")
        binding.btnShuffle.text = app.mdiIcons.glyphFor("shuffle")
        binding.btnGroupVolumes.text = app.mdiIcons.glyphFor("speaker-multiple")

        binding.segNowPlaying.setOnClickListener { setShowingQueue(false) }
        binding.segQueue.setOnClickListener { setShowingQueue(true) }
        binding.playerSelectorPill.setOnClickListener { MaPlayerPickerDialog.show(parentFragmentManager) }
        binding.btnGroupVolumes.setOnClickListener {
            binding.nowPlayingPanel.post {
                binding.nowPlayingPanel.smoothScrollTo(0, binding.groupMembersSection.top)
            }
        }

        binding.btnPlayPause.setOnClickListener { lifecycleScope.launch { app.maRepository.playPause() } }
        binding.btnPrev.setOnClickListener { lifecycleScope.launch { app.maRepository.previous() } }
        binding.btnNext.setOnClickListener { lifecycleScope.launch { app.maRepository.next() } }
        binding.btnShuffle.setOnClickListener { lifecycleScope.launch { app.maRepository.toggleShuffle() } }
        binding.btnRepeat.setOnClickListener { lifecycleScope.launch { app.maRepository.cycleRepeat() } }
        binding.btnFavorite.setOnClickListener { lifecycleScope.launch { app.maRepository.toggleCurrentFavorite() } }
        binding.btnMute.setOnClickListener {
            val pid = latestState.selectedPlayer?.playerId ?: return@setOnClickListener
            lifecycleScope.launch { app.maRepository.toggleMute(pid) }
        }

        binding.progressSeekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) binding.elapsedLabel.text = formatTime(progress)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    userSeeking = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val pos = seekBar?.progress?.toLong() ?: 0L
                    userSeeking = false
                    lifecycleScope.launch { app.maRepository.seekTo(pos) }
                }
            },
        )

        binding.volumeSeekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) binding.volumeLabel.text = "$progress%"
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    userAdjustingVolume = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val pid = latestState.selectedPlayer?.playerId
                    val vol = seekBar?.progress ?: 0
                    userAdjustingVolume = false
                    if (pid != null) {
                        lifecycleScope.launch { app.maRepository.setPlayerVolume(pid, vol) }
                    }
                }
            },
        )

        queueAdapter = QueueAdapter(
            artworkLoader = app.artworkLoader,
            stateProvider = { latestState },
            onItemClick = { item ->
                lifecycleScope.launch { app.maRepository.playQueueIndex(item.queueItemId) }
            },
            onItemRemove = { item ->
                lifecycleScope.launch { app.maRepository.removeQueueItem(item.queueItemId) }
            },
        )
        binding.queueList.layoutManager = LinearLayoutManager(requireContext())
        binding.queueList.adapter = queueAdapter
        binding.queueList.itemAnimator = null

        binding.btnClearQueue.setOnClickListener {
            lifecycleScope.launch { app.maRepository.clearQueue() }
        }
        binding.btnTransferQueue.setOnClickListener { showTransferDialog() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.maRepository.state.collect { st ->
                    latestState = st
                    renderState(st)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tickHandler.post(progressTicker)
    }

    override fun onPause() {
        super.onPause()
        tickHandler.removeCallbacks(progressTicker)
    }

    private fun setShowingQueue(showQueue: Boolean) {
        showingQueue = showQueue
        binding.nowPlayingPanel.visibility = if (showQueue) View.GONE else View.VISIBLE
        binding.queuePanel.visibility = if (showQueue) View.VISIBLE else View.GONE

        val ctx = requireContext()
        if (showQueue) {
            binding.segQueue.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.segQueue.setTextColor(ContextCompat.getColor(ctx, R.color.text_on_accent))
            binding.segNowPlaying.background = null
            binding.segNowPlaying.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        } else {
            binding.segNowPlaying.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.segNowPlaying.setTextColor(ContextCompat.getColor(ctx, R.color.text_on_accent))
            binding.segQueue.background = null
            binding.segQueue.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        }
    }

    private fun renderState(st: MaUiState) {
        val ctx = requireContext()
        val banner = binding.maStatusBanner
        when (val conn = st.connectionState) {
            is MaConnectionState.Connected -> banner.visibility = View.GONE
            is MaConnectionState.Connecting, is MaConnectionState.Authenticating -> {
                banner.visibility = View.VISIBLE
                banner.text = "Connecting to Music Assistant…"
            }
            is MaConnectionState.AuthError -> {
                banner.visibility = View.VISIBLE
                banner.text = "MA Auth Error: ${conn.message}"
            }
            is MaConnectionState.Error -> {
                banner.visibility = View.VISIBLE
                banner.text = "MA Offline: ${conn.message}"
            }
            is MaConnectionState.Disconnected -> {
                banner.visibility = View.VISIBLE
                banner.text = getString(R.string.ma_empty_hint)
            }
        }

        val player = st.selectedPlayer
        val queue = st.selectedQueue
        val count = queue?.items ?: st.activeQueueItems.size
        binding.segQueue.text = if (count > 0) "${getString(R.string.ma_queue)} ($count)" else getString(R.string.ma_queue)
        binding.queueCountLabel.text = "$count item(s)"

        if (player == null) {
            binding.playerSelectorPill.text = getString(R.string.status_no_speaker)
            binding.trackTitle.text = "No speaker connected"
            binding.trackSubtitle.text = ""
            binding.btnPlayPause.text = app.mdiIcons.glyphFor("play")
            binding.btnMute.text = app.mdiIcons.glyphFor("volume-high")
            binding.btnRepeat.text = app.mdiIcons.glyphFor("repeat")
            binding.btnFavorite.text = app.mdiIcons.glyphFor("heart-outline")
            renderGroupMemberVolumes(emptyList())
            queueAdapter.submit(emptyList(), null)
            return
        }

        val groupMembers = st.selectedGroupMembers
        val groupSuffix = if (groupMembers.isNotEmpty()) {
            " (${groupMembers.size})"
        } else if (player.isGroupedLeader) {
            " (+${(player.groupMembers?.size ?: 1) - 1})"
        } else {
            ""
        }
        binding.playerSelectorPill.text = "${player.label}$groupSuffix · ${player.effectiveVolume.toInt()}%"

        val currentItem = queue?.currentItem
        val media = player.currentMedia
        val title = currentItem?.displayTitle?.takeIf { it.isNotBlank() }
            ?: media?.title?.takeIf { it.isNotBlank() }
            ?: "Nothing playing"
        val artist = currentItem?.displayArtist?.takeIf { it.isNotBlank() }
            ?: media?.artist.orEmpty()
        val album = currentItem?.mediaItem?.album?.name ?: media?.album.orEmpty()
        val subtitle = listOf(artist, album).filter { it.isNotBlank() }.joinToString(" · ")

        binding.trackTitle.text = title
        binding.trackSubtitle.text = subtitle

        val artUrl = st.resolveCurrentArtworkUrl(ArtworkLoader.DEFAULT_TARGET_PX)
        app.artworkLoader.load(binding.albumArt, artUrl, ArtworkLoader.DEFAULT_TARGET_PX)

        val isPlaying = (queue?.state ?: player.state) == MaPlayerState.PLAYING
        binding.btnPlayPause.text = app.mdiIcons.glyphFor(if (isPlaying) "pause" else "play")

        val shuffleOn = queue?.shuffleEnabled == true
        binding.btnShuffle.setTextColor(
            ContextCompat.getColor(ctx, if (shuffleOn) R.color.accent_ma else R.color.text_secondary),
        )

        val repeatMode = queue?.parsedRepeatMode ?: MaRepeatMode.OFF
        binding.btnRepeat.text = app.mdiIcons.glyphFor(
            if (repeatMode == MaRepeatMode.ONE) "repeat-once" else "repeat",
        )
        binding.btnRepeat.setTextColor(
            ContextCompat.getColor(ctx, if (repeatMode != MaRepeatMode.OFF) R.color.accent_ma else R.color.text_secondary),
        )

        val isFav = currentItem?.mediaItem?.favorite == true
        binding.btnFavorite.text = app.mdiIcons.glyphFor(if (isFav) "heart" else "heart-outline")
        binding.btnFavorite.setTextColor(
            ContextCompat.getColor(ctx, if (isFav) R.color.accent_ma else R.color.text_secondary),
        )

        val muted = player.effectiveMuted
        binding.btnMute.text = app.mdiIcons.glyphFor(if (muted) "volume-off" else "volume-high")
        if (!userAdjustingVolume) {
            val vol = player.effectiveVolume.toInt().coerceIn(0, 100)
            binding.volumeSeekBar.progress = vol
            binding.volumeLabel.text = "$vol%"
        }

        renderGroupMemberVolumes(groupMembers)
        updateElapsedDisplay(st)
        queueAdapter.submit(st.activeQueueItems, currentItem?.queueItemId)
    }

    private fun renderGroupMemberVolumes(members: List<MaPlayer>) {
        if (members.isEmpty()) {
            binding.btnGroupVolumes.visibility = View.GONE
            binding.groupMembersSection.visibility = View.GONE
            if (memberRowViews.isNotEmpty()) {
                binding.groupMembersContainer.removeAllViews()
                memberRowViews.clear()
                activeMemberSliders.clear()
            }
            return
        }

        binding.btnGroupVolumes.visibility = View.VISIBLE
        binding.groupMembersSection.visibility = View.VISIBLE

        val memberIds = members.map { it.playerId }
        if (memberRowViews.keys.toList() != memberIds) {
            binding.groupMembersContainer.removeAllViews()
            memberRowViews.clear()
            activeMemberSliders.retainAll(memberIds.toSet())
            val inflater = LayoutInflater.from(requireContext())
            for (member in members) {
                val rowView = inflater.inflate(
                    R.layout.item_ma_group_member_volume,
                    binding.groupMembersContainer,
                    false,
                )
                val row = MemberVolumeRow(rowView, app.mdiIcons.typeface)
                val pid = member.playerId
                row.muteBtn.setOnClickListener {
                    lifecycleScope.launch { app.maRepository.toggleIndividualMute(pid) }
                }
                row.seekBar.setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                            if (fromUser) row.volumeLabel.text = "$progress%"
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) {
                            activeMemberSliders.add(pid)
                        }

                        override fun onStopTrackingTouch(seekBar: SeekBar?) {
                            activeMemberSliders.remove(pid)
                            val vol = seekBar?.progress ?: 0
                            lifecycleScope.launch { app.maRepository.setIndividualPlayerVolume(pid, vol) }
                        }
                    },
                )
                binding.groupMembersContainer.addView(rowView)
                memberRowViews[pid] = row
            }
        }

        val ctx = requireContext()
        for (member in members) {
            val row = memberRowViews[member.playerId] ?: continue
            row.root.alpha = if (member.available) 1f else 0.5f
            row.name.text = member.label
            val isMuted = member.volumeMuted == true
            row.muteBtn.text = app.mdiIcons.glyphFor(if (isMuted) "volume-off" else "volume-high")
            row.muteBtn.setTextColor(
                ContextCompat.getColor(ctx, if (isMuted) R.color.danger else R.color.text_secondary),
            )
            if (!activeMemberSliders.contains(member.playerId)) {
                val vol = (member.volumeLevel ?: 0f).toInt().coerceIn(0, 100)
                row.seekBar.progress = vol
                row.volumeLabel.text = "$vol%"
            }
        }
    }

    private fun updateElapsedDisplay(st: MaUiState) {
        if (_binding == null || userSeeking) return
        val queue = st.selectedQueue
        val player = st.selectedPlayer
        val duration = (queue?.currentItem?.displayDurationSec ?: player?.currentMedia?.duration ?: 0.0).toInt()
        val baseElapsed = queue?.elapsedTime ?: player?.currentMedia?.elapsedTime ?: 0.0
        val lastUpdated = queue?.elapsedTimeLastUpdated ?: player?.currentMedia?.elapsedTimeLastUpdated
        val isPlaying = (queue?.state ?: player?.state) == MaPlayerState.PLAYING

        val liveElapsed = if (isPlaying && lastUpdated != null && lastUpdated > 0) {
            val delta = (System.currentTimeMillis() / 1000.0) - lastUpdated
            (baseElapsed + delta.coerceAtLeast(0.0)).toInt()
        } else {
            baseElapsed.toInt()
        }

        val clampedElapsed = if (duration > 0) liveElapsed.coerceIn(0, duration) else liveElapsed.coerceAtLeast(0)
        binding.progressSeekBar.max = maxOf(1, duration)
        binding.progressSeekBar.progress = clampedElapsed
        binding.elapsedLabel.text = formatTime(clampedElapsed)
        binding.durationLabel.text = formatTime(duration)
    }

    private fun showTransferDialog() {
        val currentId = latestState.selectedPlayer?.playerId
        val targets = latestState.players.filter { it.playerId != currentId && it.available }
        if (targets.isEmpty()) return
        val names = targets.map { it.label }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle("Transfer Queue To…")
            .setItems(names) { _, which ->
                val target = targets[which]
                lifecycleScope.launch { app.maRepository.transferQueue(target.playerId) }
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .show()
    }

    private fun formatTime(totalSeconds: Int): String {
        val s = totalSeconds.coerceAtLeast(0)
        val mins = s / 60
        val secs = s % 60
        return "%d:%02d".format(mins, secs)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        tickHandler.removeCallbacks(progressTicker)
        memberRowViews.clear()
        activeMemberSliders.clear()
        _binding = null
    }

    private class MemberVolumeRow(val root: View, iconTypeface: android.graphics.Typeface) {
        val name: TextView = root.findViewById(R.id.memberName)
        val volumeLabel: TextView = root.findViewById(R.id.memberVolumeLabel)
        val muteBtn: TextView = root.findViewById(R.id.memberMuteBtn)
        val seekBar: SeekBar = root.findViewById(R.id.memberVolumeSeekBar)

        init {
            muteBtn.typeface = iconTypeface
        }
    }

    private class QueueAdapter(
        private val artworkLoader: ArtworkLoader,
        private val stateProvider: () -> MaUiState,
        private val onItemClick: (MaQueueItem) -> Unit,
        private val onItemRemove: (MaQueueItem) -> Unit,
    ) : RecyclerView.Adapter<QueueAdapter.VH>() {

        private var items: List<MaQueueItem> = emptyList()
        private var currentItemId: String? = null

        fun submit(newItems: List<MaQueueItem>, activeQueueItemId: String?) {
            items = newItems
            currentItemId = activeQueueItemId
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_ma_queue, parent, false)
            return VH(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val isCurrent = item.queueItemId == currentItemId
            val ctx = holder.root.context
            holder.title.text = item.displayTitle
            holder.title.setTextColor(
                ContextCompat.getColor(ctx, if (isCurrent) R.color.accent_ma else R.color.text_primary),
            )
            holder.subtitle.text = item.displayArtist.ifBlank {
                if (item.displayDurationSec > 0) "%d:%02d".format(item.displayDurationSec.toInt() / 60, item.displayDurationSec.toInt() % 60)
                else ""
            }
            val url = stateProvider().resolveArtworkUrl(item, 96)
            artworkLoader.load(holder.thumb, url, 96)
            holder.root.setOnClickListener { onItemClick(item) }
            holder.remove.setOnClickListener { onItemRemove(item) }
        }

        class VH(val root: View) : RecyclerView.ViewHolder(root) {
            val thumb: android.widget.ImageView = root.findViewById(R.id.queueThumb)
            val title: TextView = root.findViewById(R.id.queueTitle)
            val subtitle: TextView = root.findViewById(R.id.queueSubtitle)
            val remove: TextView = root.findViewById(R.id.queueRemoveBtn)
        }
    }
}
