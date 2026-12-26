package com.supersonic.remote.ui.ma

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.supersonic.ma.MaConnectionState
import com.supersonic.ma.MaUiState
import com.supersonic.ma.model.MaMediaItem
import com.supersonic.ma.model.MaMediaType
import com.supersonic.ma.model.MaQueueOption
import com.supersonic.remote.R
import com.supersonic.remote.SupersonicRemoteApp
import com.supersonic.remote.databinding.FragmentMaLibraryBinding
import com.supersonic.remote.ui.common.TabChipAdapter
import com.supersonic.remote.ui.common.TabChipItem
import com.supersonic.remote.ui.images.ArtworkLoader
import kotlinx.coroutines.launch

class MaLibraryFragment : Fragment() {
    private var _binding: FragmentMaLibraryBinding? = null
    private val binding get() = _binding!!

    private val app get() = (requireActivity().application as SupersonicRemoteApp).container

    private data class Category(val id: String, val label: String, val kind: String, val favOnly: Boolean = false)
    private data class DrillFrame(val title: String, val items: List<MaMediaItem>)

    private val categories = listOf(
        Category("playlists", "Playlists", "playlists"),
        Category("albums", "Albums", "albums"),
        Category("artists", "Artists", "artists"),
        Category("tracks", "Tracks", "tracks"),
        Category("radios", "Radio", "radios"),
        Category("favorites", "Favorites", "tracks", favOnly = true),
    )

    private var selectedCategoryIdx = 0
    private var libraryOnly = false
    private var latestState: MaUiState = MaUiState()
    private var wasConnected = false
    private val drillStack = ArrayDeque<DrillFrame>()

    private lateinit var categoryAdapter: TabChipAdapter
    private lateinit var mediaAdapter: MediaAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentMaLibraryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        categoryAdapter = TabChipAdapter { idx, _ ->
            selectedCategoryIdx = idx
            categoryAdapter.setSelected(idx)
            drillStack.clear()
            binding.breadcrumbBar.visibility = View.GONE
            loadCategory(categories[idx])
        }
        binding.libraryCategories.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.libraryCategories.adapter = categoryAdapter
        categoryAdapter.submit(categories.map { TabChipItem(it.id, it.label) }, 0)

        mediaAdapter = MediaAdapter(
            artworkLoader = app.artworkLoader,
            stateProvider = { latestState },
            onClick = { item -> handleItemClick(item) },
            onMenuClick = { item -> showItemActions(item) },
        )
        binding.libraryList.layoutManager = LinearLayoutManager(requireContext())
        binding.libraryList.adapter = mediaAdapter
        binding.libraryList.itemAnimator = null

        binding.breadcrumbBack.setOnClickListener { popDrilldown() }

        binding.libraryOnlyToggle.setOnClickListener {
            libraryOnly = !libraryOnly
            binding.libraryOnlyToggle.setBackgroundResource(
                if (libraryOnly) R.drawable.bg_chip_selected else R.drawable.bg_chip,
            )
            binding.libraryOnlyToggle.setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    if (libraryOnly) R.color.text_on_accent else R.color.text_secondary,
                ),
            )
            val q = binding.searchInput.text?.toString()?.trim().orEmpty()
            if (q.isNotEmpty()) runSearch(q)
        }

        binding.searchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val query = v.text?.toString()?.trim().orEmpty()
                if (query.isNotEmpty()) {
                    runSearch(query)
                } else {
                    loadCategory(categories[selectedCategoryIdx])
                }
                hideKeyboard(v)
                true
            } else {
                false
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.maRepository.state.collect { st ->
                    latestState = st
                    val connected = st.connectionState is MaConnectionState.Connected
                    if (connected && !wasConnected) {
                        wasConnected = true
                        if (drillStack.isEmpty()) {
                            loadCategory(categories[selectedCategoryIdx])
                        }
                    } else if (!connected) {
                        wasConnected = false
                    }
                }
            }
        }
    }

    fun focusSearch() {
        val b = _binding ?: return
        b.searchInput.requestFocus()
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(b.searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Returns true if a drilldown level was popped. */
    fun handleBack(): Boolean {
        if (drillStack.isEmpty()) return false
        popDrilldown()
        return true
    }

    private fun popDrilldown() {
        if (drillStack.isNotEmpty()) {
            drillStack.removeLast()
        }
        val b = _binding ?: return
        val top = drillStack.lastOrNull()
        if (top == null) {
            b.breadcrumbBar.visibility = View.GONE
            loadCategory(categories[selectedCategoryIdx])
        } else {
            b.breadcrumbBar.visibility = View.VISIBLE
            b.breadcrumbTitle.text = top.title
            mediaAdapter.submit(top.items)
        }
    }

    private fun loadCategory(category: Category) {
        if (latestState.connectionState !is MaConnectionState.Connected) {
            showEmpty("Connect to Music Assistant to browse ${category.label.lowercase()}.")
            return
        }
        setLoading(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val res = app.maRepository.browseLibrary(
                kind = category.kind,
                offset = 0,
                limit = 60,
                favoriteOnly = category.favOnly,
            )
            if (_binding == null) return@launch
            setLoading(false)
            res.fold(
                onSuccess = { list ->
                    if (list.isEmpty()) showEmpty("No ${category.label.lowercase()} found.")
                    else showItems(list)
                },
                onFailure = { showEmpty("Failed: ${it.message}") },
            )
        }
    }

    private fun runSearch(query: String) {
        if (latestState.connectionState !is MaConnectionState.Connected) {
            showEmpty("Music Assistant is not connected.")
            return
        }
        drillStack.clear()
        binding.breadcrumbBar.visibility = View.GONE
        setLoading(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val res = app.maRepository.search(query, libraryOnly)
            if (_binding == null) return@launch
            setLoading(false)
            res.fold(
                onSuccess = { sr ->
                    val combined = sr.tracks + sr.albums + sr.artists + sr.playlists + sr.radio
                    if (combined.isEmpty()) showEmpty("No results for \"$query\"")
                    else showItems(combined)
                },
                onFailure = { showEmpty("Search failed: ${it.message}") },
            )
        }
    }

    private fun handleItemClick(item: MaMediaItem) {
        when (item.parsedMediaType) {
            MaMediaType.ALBUM, MaMediaType.PLAYLIST, MaMediaType.ARTIST -> {
                setLoading(true)
                viewLifecycleOwner.lifecycleScope.launch {
                    val res = app.maRepository.getSubItems(item)
                    if (_binding == null) return@launch
                    setLoading(false)
                    res.onSuccess { sub ->
                        if (sub.isEmpty()) {
                            playWithToast(item, MaQueueOption.PLAY)
                        } else {
                            drillStack.addLast(DrillFrame(item.name, sub))
                            binding.breadcrumbBar.visibility = View.VISIBLE
                            binding.breadcrumbTitle.text = item.name
                            showItems(sub)
                        }
                    }.onFailure {
                        showEmpty("Failed to open: ${it.message}")
                    }
                }
            }
            else -> playWithToast(item, MaQueueOption.PLAY)
        }
    }

    private fun showItemActions(item: MaMediaItem) {
        val favLabel = if (item.favorite == true) "Remove Favorite" else "Add Favorite"
        val options = arrayOf("Play Now", "Play Next", "Add to Queue", "Replace Queue", favLabel)
        AlertDialog.Builder(requireContext())
            .setTitle(item.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> playWithToast(item, MaQueueOption.PLAY)
                    1 -> playWithToast(item, MaQueueOption.NEXT)
                    2 -> playWithToast(item, MaQueueOption.ADD)
                    3 -> playWithToast(item, MaQueueOption.REPLACE)
                    4 -> viewLifecycleOwner.lifecycleScope.launch {
                        app.maRepository.toggleFavorite(item)
                        Toast.makeText(context, "Updated favorite", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun playWithToast(item: MaMediaItem, option: MaQueueOption) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = app.maRepository.playItem(item, option)
            if (isAdded) {
                val msg = if (res.isSuccess) "Queued: ${item.name}" else "Failed: ${res.exceptionOrNull()?.message}"
                Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        binding.libraryLoading.visibility = if (loading) View.VISIBLE else View.GONE
        if (loading) binding.libraryEmpty.visibility = View.GONE
    }

    private fun showEmpty(text: String) {
        mediaAdapter.submit(emptyList())
        binding.libraryEmpty.text = text
        binding.libraryEmpty.visibility = View.VISIBLE
    }

    private fun showItems(items: List<MaMediaItem>) {
        binding.libraryEmpty.visibility = View.GONE
        mediaAdapter.submit(items)
        binding.libraryList.scrollToPosition(0)
    }

    private fun hideKeyboard(view: View) {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class MediaAdapter(
        private val artworkLoader: ArtworkLoader,
        private val stateProvider: () -> MaUiState,
        private val onClick: (MaMediaItem) -> Unit,
        private val onMenuClick: (MaMediaItem) -> Unit,
    ) : RecyclerView.Adapter<MediaAdapter.VH>() {

        private var items: List<MaMediaItem> = emptyList()

        fun submit(newItems: List<MaMediaItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_ma_media, parent, false)
            return VH(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.name
            val typeLabel = item.mediaType.replace('_', ' ').replaceFirstChar { it.titlecase() }
            holder.subtitle.text = listOf(typeLabel, item.artistLine)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            val url = stateProvider().resolveArtworkUrl(item, 128)
            artworkLoader.load(holder.thumb, url, 128)
            holder.itemView.setOnClickListener { onClick(item) }
            holder.itemView.setOnLongClickListener {
                onMenuClick(item)
                true
            }
            holder.overflow.setOnClickListener { onMenuClick(item) }
        }

        class VH(root: View) : RecyclerView.ViewHolder(root) {
            val thumb: ImageView = root.findViewById(R.id.mediaThumb)
            val title: TextView = root.findViewById(R.id.mediaTitle)
            val subtitle: TextView = root.findViewById(R.id.mediaSubtitle)
            val overflow: TextView = root.findViewById(R.id.mediaOverflow)
        }
    }
}
