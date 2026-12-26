package com.supersonic.remote.ui.ha

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.supersonic.ha.model.HaEntity
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.databinding.DialogHaMediaPlayerBinding
import com.supersonic.remote.databinding.PageHaMediaControlsBinding
import com.supersonic.remote.databinding.PageHaMediaTrackBinding
import kotlinx.coroutines.launch

class HaMediaPlayerDialog : DialogFragment() {
    private var _binding: DialogHaMediaPlayerBinding? = null
    private val binding get() = _binding!!

    private val app get() = (requireActivity().application as SupersonicRemoteApp).container
    private var entityId: String = ""
    private var trackBinding: PageHaMediaTrackBinding? = null
    private var controlsBinding: PageHaMediaControlsBinding? = null
    private var isDraggingVolume = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        setStyle(STYLE_NO_TITLE, R.style.Theme_SupersonicRemote_Dialog)
        return super.onCreateDialog(savedInstanceState)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogHaMediaPlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        entityId = arguments?.getString(ARG_ENTITY_ID).orEmpty()
        binding.mediaDialogIcon.typeface = app.mdiIcons.typeface
        binding.mediaDialogFavBtn.typeface = app.mdiIcons.typeface
        binding.mediaDialogCloseBtn.setOnClickListener { dismiss() }

        binding.mediaDialogFavBtn.setOnClickListener {
            app.haRepository.toggleFavorite(entityId)
            updateFavIcon()
        }

        binding.dotTrack.setOnClickListener { binding.mediaPager.setCurrentItem(PAGE_TRACK, true) }
        binding.dotControls.setOnClickListener { binding.mediaPager.setCurrentItem(PAGE_CONTROLS, true) }

        binding.mediaPager.adapter = MediaPagesAdapter()
        binding.mediaPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updatePageDots(position)
            }
        })
        updatePageDots(PAGE_TRACK)
        updateFavIcon()

        app.haRepository.state.value.entities[entityId]?.let { bindEntity(it) }
            ?: run {
                binding.mediaDialogTitle.text = entityId
                binding.mediaDialogState.text = "Entity unavailable"
            }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.haRepository.state.collect { st ->
                    st.entities[entityId]?.let { bindEntity(it) }
                    updateFavIcon()
                }
            }
        }
    }

    private fun updateFavIcon() {
        val isFav = entityId in app.haRepository.state.value.favoriteEntityIds
        binding.mediaDialogFavBtn.text = app.mdiIcons.glyphFor(if (isFav) "star" else "star-outline")
    }

    private fun updatePageDots(activePage: Int) {
        tintDot(binding.dotTrack, if (activePage == PAGE_TRACK) R.color.accent_ha else R.color.text_muted)
        tintDot(binding.dotControls, if (activePage == PAGE_CONTROLS) R.color.accent_ha else R.color.text_muted)
    }

    private fun tintDot(view: View, colorRes: Int) {
        val bg = view.background ?: return
        val wrapped = DrawableCompat.wrap(bg.mutate())
        DrawableCompat.setTint(wrapped, ContextCompat.getColor(requireContext(), colorRes))
        view.background = wrapped
    }

    private fun bindEntity(entity: HaEntity) {
        binding.mediaDialogIcon.text = app.mdiIcons.glyphFor(entity.icon, entity.domain, entity.isOn)
        binding.mediaDialogTitle.text = entity.friendlyName
        binding.mediaDialogState.text = entity.formattedState()

        trackBinding?.let { tb -> bindTrackPage(tb, entity) }
        controlsBinding?.let { cb -> bindControlsPage(cb, entity) }
    }

    private fun bindTrackPage(tb: PageHaMediaTrackBinding, entity: HaEntity) {
        tb.trackArtPlaceholder.typeface = app.mdiIcons.typeface
        tb.trackArtPlaceholder.text = app.mdiIcons.glyphFor("music-note")

        val title = entity.mediaTitle?.takeIf { it.isNotBlank() }
            ?: if (entity.state == "playing") "Playing" else "Nothing playing"
        val artist = entity.mediaArtist?.takeIf { it.isNotBlank() }.orEmpty()
        val album = entity.stringAttr("media_album_name")?.takeIf { it.isNotBlank() }.orEmpty()

        tb.trackTitle.text = title
        tb.trackArtist.text = artist
        tb.trackArtist.visibility = if (artist.isNotEmpty()) View.VISIBLE else View.GONE
        tb.trackAlbum.text = album
        tb.trackAlbum.visibility = if (album.isNotEmpty()) View.VISIBLE else View.GONE

        val artUrl = resolveArtworkUrl(entity.entityPicture)
        app.artworkLoader.load(tb.trackArtImage, artUrl, 320)
    }

    private fun bindControlsPage(cb: PageHaMediaControlsBinding, entity: HaEntity) {
        val tf = app.mdiIcons.typeface
        cb.btnMediaPrev.typeface = tf
        cb.btnMediaPlayPause.typeface = tf
        cb.btnMediaNext.typeface = tf
        cb.btnMediaPrev.text = app.mdiIcons.glyphFor("skip-previous")
        cb.btnMediaPlayPause.text = app.mdiIcons.glyphFor(if (entity.state == "playing") "pause" else "play")
        cb.btnMediaNext.text = app.mdiIcons.glyphFor("skip-next")

        val mini = listOfNotNull(
            entity.mediaTitle?.takeIf { it.isNotBlank() },
            entity.mediaArtist?.takeIf { it.isNotBlank() },
        ).joinToString(" — ")
        cb.controlsMiniTrack.text = mini.ifBlank { entity.formattedState() }

        if (!isDraggingVolume) {
            val volPct = ((entity.volumeLevel ?: 0.0) * 100).toInt().coerceIn(0, 100)
            cb.controlsVolumeLabel.text = "Volume: $volPct%"
            cb.controlsVolumeBar.progress = volPct
        }
    }

    private fun resolveArtworkUrl(raw: String?): String? {
        val path = raw?.trim().orEmpty()
        if (path.isEmpty()) return null
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val base = app.getCurrentConfig().haUrl.trim().trimEnd('/')
        if (base.isEmpty()) return null
        return if (path.startsWith("/")) "$base$path" else "$base/$path"
    }

    private inner class MediaPagesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount(): Int = 2

        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == PAGE_TRACK) {
                val tb = PageHaMediaTrackBinding.inflate(inflater, parent, false)
                tb.swipeToControlsHint.setOnClickListener {
                    binding.mediaPager.setCurrentItem(PAGE_CONTROLS, true)
                }
                trackBinding = tb
                object : RecyclerView.ViewHolder(tb.root) {}
            } else {
                val cb = PageHaMediaControlsBinding.inflate(inflater, parent, false)
                cb.swipeToTrackHint.setOnClickListener {
                    binding.mediaPager.setCurrentItem(PAGE_TRACK, true)
                }
                cb.btnMediaPrev.setOnClickListener {
                    lifecycleScope.launch { app.haRepository.mediaPlayerAction(entityId, "media_previous_track") }
                }
                cb.btnMediaPlayPause.setOnClickListener {
                    lifecycleScope.launch { app.haRepository.mediaPlayerAction(entityId, "media_play_pause") }
                }
                cb.btnMediaNext.setOnClickListener {
                    lifecycleScope.launch { app.haRepository.mediaPlayerAction(entityId, "media_next_track") }
                }
                cb.btnMediaPowerOn.setOnClickListener {
                    lifecycleScope.launch { app.haRepository.mediaPlayerAction(entityId, "turn_on") }
                }
                cb.btnMediaPowerOff.setOnClickListener {
                    lifecycleScope.launch { app.haRepository.mediaPlayerAction(entityId, "turn_off") }
                }
                cb.controlsVolumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) cb.controlsVolumeLabel.text = "Volume: $progress%"
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar?) {
                        isDraggingVolume = true
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        isDraggingVolume = false
                        val value = seekBar?.progress ?: return
                        cb.controlsVolumeLabel.text = "Volume: $value%"
                        lifecycleScope.launch {
                            app.haRepository.mediaPlayerAction(entityId, "volume_set", value / 100.0)
                        }
                    }
                })
                controlsBinding = cb
                object : RecyclerView.ViewHolder(cb.root) {}
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val entity = app.haRepository.state.value.entities[entityId] ?: return
            if (position == PAGE_TRACK) {
                trackBinding?.let { bindTrackPage(it, entity) }
            } else {
                controlsBinding?.let { bindControlsPage(it, entity) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    override fun onDestroyView() {
        trackBinding = null
        controlsBinding = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_ENTITY_ID = "entity_id"
        private const val PAGE_TRACK = 0
        private const val PAGE_CONTROLS = 1

        fun show(fm: FragmentManager, entityId: String) {
            HaMediaPlayerDialog().apply {
                arguments = Bundle().apply { putString(ARG_ENTITY_ID, entityId) }
            }.show(fm, "ha_media_player_dialog")
        }
    }
}
