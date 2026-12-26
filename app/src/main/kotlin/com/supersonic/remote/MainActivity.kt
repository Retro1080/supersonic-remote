package com.supersonic.remote

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.supersonic.ha.HaConnectionState
import com.supersonic.ma.MaConnectionState
import com.supersonic.ma.MaUiState
import com.supersonic.ma.model.MaPlayerState
import com.supersonic.remote.databinding.ActivityMainBinding
import com.supersonic.remote.ui.ha.HaDashboardFragment
import com.supersonic.remote.ui.ma.MaLibraryFragment
import com.supersonic.remote.ui.ma.MaPlayerFragment
import com.supersonic.remote.ui.ma.MaPlayerPickerDialog
import com.supersonic.remote.ui.settings.RemoteSettingsActivity
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val app get() = (application as SupersonicRemoteApp).container
    private val hudHandler = Handler(Looper.getMainLooper())
    private val hideHudRunnable = Runnable { binding.volumeHud.visibility = View.GONE }

    private lateinit var haFragment: HaDashboardFragment
    private lateinit var maPlayerFragment: MaPlayerFragment
    private lateinit var maLibraryFragment: MaLibraryFragment
    private var activeTab = TAB_HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupIcons()
        setupFragments(savedInstanceState)
        setupListeners()
        setupBackNavigation()
        observeState()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Pressing the Supersonic hardware Home capacitive key toggles HA <-> MA Now Playing.
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            val target = if (activeTab == TAB_HOME) TAB_MUSIC else TAB_HOME
            selectTab(target)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (app.maRepository.state.value.selectedPlayer != null) {
                    stepHardwareVolume(+VOLUME_STEP)
                    true
                } else {
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (app.maRepository.state.value.selectedPlayer != null) {
                    stepHardwareVolume(-VOLUME_STEP)
                    true
                } else {
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_MENU -> {
                MaPlayerPickerDialog.show(supportFragmentManager)
                true
            }
            KeyEvent.KEYCODE_SEARCH -> {
                selectTab(TAB_LIBRARY)
                binding.root.post { maLibraryFragment.focusSearch() }
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (activeTab == TAB_LIBRARY && maLibraryFragment.handleBack()) {
                        return
                    }
                    if (activeTab != TAB_HOME) {
                        selectTab(TAB_HOME)
                        return
                    }
                    // As a kiosk HOME launcher, ignore root Back so the remote never exits unexpectedly.
                }
            },
        )
    }

    private fun setupIcons() {
        val tf = app.mdiIcons.typeface
        binding.speakerChipIcon.typeface = tf
        binding.settingsButton.typeface = tf
        binding.miniPlayPause.typeface = tf
        binding.miniNext.typeface = tf
        binding.tabHomeIcon.typeface = tf
        binding.tabMusicIcon.typeface = tf
        binding.tabLibraryIcon.typeface = tf

        binding.speakerChipIcon.text = app.mdiIcons.glyphFor("speaker")
        binding.settingsButton.text = app.mdiIcons.glyphFor("cog")
        binding.miniNext.text = app.mdiIcons.glyphFor("skip-next")
        binding.tabHomeIcon.text = app.mdiIcons.glyphFor("home")
        binding.tabMusicIcon.text = app.mdiIcons.glyphFor("music-circle")
        binding.tabLibraryIcon.text = app.mdiIcons.glyphFor("bookshelf")
    }

    private fun setupFragments(savedInstanceState: Bundle?) {
        val fm = supportFragmentManager
        if (savedInstanceState == null) {
            haFragment = HaDashboardFragment()
            maPlayerFragment = MaPlayerFragment()
            maLibraryFragment = MaLibraryFragment()
            fm.beginTransaction()
                .add(R.id.fragmentContainer, maLibraryFragment, TAG_LIBRARY).hide(maLibraryFragment)
                .add(R.id.fragmentContainer, maPlayerFragment, TAG_MUSIC).hide(maPlayerFragment)
                .add(R.id.fragmentContainer, haFragment, TAG_HOME)
                .commit()
        } else {
            haFragment = fm.findFragmentByTag(TAG_HOME) as? HaDashboardFragment ?: HaDashboardFragment()
            maPlayerFragment = fm.findFragmentByTag(TAG_MUSIC) as? MaPlayerFragment ?: MaPlayerFragment()
            maLibraryFragment = fm.findFragmentByTag(TAG_LIBRARY) as? MaLibraryFragment ?: MaLibraryFragment()
            activeTab = savedInstanceState.getInt(KEY_ACTIVE_TAB, TAB_HOME)
        }
        selectTab(activeTab)
    }

    private fun setupListeners() {
        binding.speakerChip.setOnClickListener { MaPlayerPickerDialog.show(supportFragmentManager) }
        binding.settingsButton.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }.onFailure {
                startActivity(Intent(this, RemoteSettingsActivity::class.java))
            }
        }
        binding.tabHome.setOnClickListener { selectTab(TAB_HOME) }
        binding.tabMusic.setOnClickListener { selectTab(TAB_MUSIC) }
        binding.tabLibrary.setOnClickListener { selectTab(TAB_LIBRARY) }

        binding.miniPlayerBar.setOnClickListener { selectTab(TAB_MUSIC) }
        binding.miniPlayPause.setOnClickListener {
            lifecycleScope.launch { app.maRepository.playPause() }
        }
        binding.miniNext.setOnClickListener {
            lifecycleScope.launch { app.maRepository.next() }
        }
    }

    private fun selectTab(tab: Int) {
        activeTab = tab
        val tx = supportFragmentManager.beginTransaction()
        val targets: List<Pair<Int, Fragment>> = listOf(
            TAB_HOME to haFragment,
            TAB_MUSIC to maPlayerFragment,
            TAB_LIBRARY to maLibraryFragment,
        )
        for ((id, frag) in targets) {
            if (id == tab) tx.show(frag) else tx.hide(frag)
        }
        tx.commitAllowingStateLoss()

        val activeHaColor = ContextCompat.getColor(this, R.color.accent_ha)
        val activeMaColor = ContextCompat.getColor(this, R.color.accent_ma)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_muted)

        val homeColor = if (tab == TAB_HOME) activeHaColor else inactiveColor
        val musicColor = if (tab == TAB_MUSIC) activeMaColor else inactiveColor
        val libColor = if (tab == TAB_LIBRARY) activeMaColor else inactiveColor

        binding.tabHomeIcon.setTextColor(homeColor)
        binding.tabHomeLabel.setTextColor(homeColor)
        binding.tabMusicIcon.setTextColor(musicColor)
        binding.tabMusicLabel.setTextColor(musicColor)
        binding.tabLibraryIcon.setTextColor(libColor)
        binding.tabLibraryLabel.setTextColor(libColor)

        updateMiniPlayerVisibility(app.maRepository.state.value)
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.configFlow.collect { cfg ->
                        if (cfg.keepScreenOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                        binding.connectionIndicators.visibility =
                            if (cfg.effectiveShowConnectionIndicators) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    app.haRepository.state.collect { st ->
                        val colorRes = when (st.connectionState) {
                            is HaConnectionState.Connected -> R.color.status_connected
                            is HaConnectionState.Connecting,
                            is HaConnectionState.Authenticating -> R.color.status_connecting
                            is HaConnectionState.AuthError,
                            is HaConnectionState.Error -> R.color.status_error
                            is HaConnectionState.Disconnected -> R.color.status_disconnected
                        }
                        tintDot(binding.haDot, colorRes)
                    }
                }
                launch {
                    app.maRepository.state.collect { st ->
                        val colorRes = when (st.connectionState) {
                            is MaConnectionState.Connected -> R.color.status_connected
                            is MaConnectionState.Connecting,
                            is MaConnectionState.Authenticating -> R.color.status_connecting
                            is MaConnectionState.AuthError,
                            is MaConnectionState.Error -> R.color.status_error
                            is MaConnectionState.Disconnected -> R.color.status_disconnected
                        }
                        tintDot(binding.maDot, colorRes)
                        renderMaChrome(st)
                    }
                }
            }
        }
    }

    private fun tintDot(view: View, colorRes: Int) {
        val bg = view.background ?: return
        val wrapped = DrawableCompat.wrap(bg.mutate())
        DrawableCompat.setTint(wrapped, ContextCompat.getColor(this, colorRes))
        view.background = wrapped
    }

    private fun renderMaChrome(st: MaUiState) {
        val player = st.selectedPlayer
        if (player == null) {
            binding.speakerChipText.text = getString(R.string.status_no_speaker)
            binding.miniPlayerBar.visibility = View.GONE
            return
        }
        binding.speakerChipText.text = player.label
        val queue = st.selectedQueue
        val item = queue?.currentItem
        val title = item?.displayTitle?.takeIf { it.isNotBlank() }
            ?: player.currentMedia?.title?.takeIf { it.isNotBlank() }
            ?: player.label
        val artist = item?.displayArtist?.takeIf { it.isNotBlank() }
            ?: player.currentMedia?.artist.orEmpty()
        binding.miniTitle.text = title
        binding.miniSubtitle.text = artist.ifBlank { player.label }

        val isPlaying = (queue?.state ?: player.state) == MaPlayerState.PLAYING
        binding.miniPlayPause.text = app.mdiIcons.glyphFor(if (isPlaying) "pause" else "play")

        val artUrl = st.resolveCurrentArtworkUrl(96)
        app.artworkLoader.load(binding.miniArt, artUrl, 96)
        updateMiniPlayerVisibility(st)
    }

    private fun updateMiniPlayerVisibility(st: MaUiState) {
        val show = activeTab != TAB_MUSIC && st.selectedPlayer != null
        binding.miniPlayerBar.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun stepHardwareVolume(delta: Int) {
        val playerName = app.maRepository.state.value.selectedPlayer?.label ?: "Speaker"
        lifecycleScope.launch {
            val res = app.maRepository.stepVolume(delta)
            res.onSuccess { newVol ->
                showVolumeHud(playerName, newVol)
            }
        }
    }

    private fun showVolumeHud(name: String, volume: Int) {
        binding.volumeHudTitle.text = "$name · $volume%"
        binding.volumeHudBar.progress = volume.coerceIn(0, 100)
        binding.volumeHud.visibility = View.VISIBLE
        hudHandler.removeCallbacks(hideHudRunnable)
        hudHandler.postDelayed(hideHudRunnable, 1500L)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_ACTIVE_TAB, activeTab)
    }

    companion object {
        private const val TAB_HOME = 0
        private const val TAB_MUSIC = 1
        private const val TAB_LIBRARY = 2
        private const val TAG_HOME = "tab_home"
        private const val TAG_MUSIC = "tab_music"
        private const val TAG_LIBRARY = "tab_library"
        private const val KEY_ACTIVE_TAB = "active_tab"
        private const val VOLUME_STEP = 5
    }
}
