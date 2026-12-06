package com.harsh.shah.saavnmp3.activities

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.text.format.DateUtils
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import com.harsh.shah.saavnmp3.BaseApplicationClass
import com.harsh.shah.saavnmp3.R
import com.harsh.shah.saavnmp3.adapters.ActivityMainAlbumItemAdapter
import com.harsh.shah.saavnmp3.adapters.ActivityMainArtistsItemAdapter
import com.harsh.shah.saavnmp3.adapters.ActivityMainPlaylistAdapter
import com.harsh.shah.saavnmp3.adapters.ActivityMainPopularSongs
import com.harsh.shah.saavnmp3.adapters.SavedLibrariesAdapter
import com.harsh.shah.saavnmp3.databinding.ActivityMainBinding
import com.harsh.shah.saavnmp3.model.AlbumItem
import com.harsh.shah.saavnmp3.network.ApiManager
import com.harsh.shah.saavnmp3.network.NetworkChangeReceiver
import com.harsh.shah.saavnmp3.network.NetworkChangeReceiver.NetworkStatusListener
import com.harsh.shah.saavnmp3.network.utility.RequestNetwork
import com.harsh.shah.saavnmp3.records.AlbumsSearch
import com.harsh.shah.saavnmp3.records.ArtistsSearch
import com.harsh.shah.saavnmp3.records.PlaylistsSearch
import com.harsh.shah.saavnmp3.records.SongSearch
import com.harsh.shah.saavnmp3.utils.DynamicPlaylistManager
import com.harsh.shah.saavnmp3.utils.MiniPlayerHelper
import com.harsh.shah.saavnmp3.utils.MusicPlayerManager
import com.harsh.shah.saavnmp3.utils.QueueTrack
import com.harsh.shah.saavnmp3.utils.RecommendationManager
import com.harsh.shah.saavnmp3.utils.RecommendationManager.toHomeAlbumItem
import com.harsh.shah.saavnmp3.utils.SharedPreferenceManager
import com.harsh.shah.saavnmp3.utils.SuperMixManager
import com.harsh.shah.saavnmp3.utils.SuperMixResult
import com.harsh.shah.saavnmp3.utils.ThemeManager
import com.harsh.shah.saavnmp3.utils.ErrorReports
import com.harsh.shah.saavnmp3.utils.UpdateUtil
import com.harsh.shah.saavnmp3.utils.attachSnapHelper
import com.harsh.shah.saavnmp3.utils.toQueueTrack
import com.yarolegovich.slidingrootnav.SlidingRootNav
import com.yarolegovich.slidingrootnav.SlidingRootNavBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.everything.android.ui.overscroll.OverScrollDecoratorHelper
import org.json.JSONException
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private var requestStoragePermission: ActivityResultLauncher<Array<String>>? = null
    private val TAG = "MainActivity"
    private var binding: ActivityMainBinding? = null
    private var baseApplicationClass: BaseApplicationClass? = null
    val songs: MutableList<AlbumItem?> = ArrayList()
    val artists: MutableList<ArtistsSearch.Data.Results?> = ArrayList()
    val albums: MutableList<AlbumItem?> = ArrayList()
    val playlists: MutableList<AlbumItem?> = ArrayList()
    private var currentRecommendedItems: List<AlbumItem> = emptyList()
    private var currentSuperMix: SuperMixResult? = null
    private var homeLoadJob: Job? = null
    private var superMixJob: Job? = null
    private var recJob: Job? = null

    var networkChangeReceiver: NetworkChangeReceiver =
        NetworkChangeReceiver(object : NetworkStatusListener {
            override fun onNetworkConnected() {
                if (songs.isEmpty() || artists.isEmpty() || albums.isEmpty() || playlists.isEmpty()) showData()
            }

            override fun onNetworkDisconnected() {
                if (songs.isEmpty() || artists.isEmpty() || albums.isEmpty() || playlists.isEmpty()) showOfflineData()
                Snackbar.make(binding!!.getRoot(), "No Internet Connection", Snackbar.LENGTH_LONG)
                    .show()
            }
        })

    private var slidingRootNavBuilder: SlidingRootNav? = null

    private var currentThemeConfig: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        currentThemeConfig = ThemeManager.getThemeConfig(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding!!.getRoot())
        MiniPlayerHelper.initMiniPlayer(this)

        baseApplicationClass = applicationContext as BaseApplicationClass?
        BaseApplicationClass.currentActivity = this
        BaseApplicationClass.updateTheme()

        slidingRootNavBuilder = SlidingRootNavBuilder(this)
            .withMenuLayout(R.layout.main_drawer_layout)
            .withContentClickableWhenMenuOpened(false)
            .withDragDistance(250)
            .inject()
        registerBackNavigation()

        // Set version text in the drawer layout
        updateVersionTextInDrawer()

        onDrawerItemsClicked()
        setupLanguageFilterChips()

        binding!!.profileIcon.setOnClickListener {
            slidingRootNavBuilder!!.openMenu(
                true
            )
        }

        val span: Int = calculateNoOfColumns(this, 200f)
        binding!!.playlistRecyclerView.setLayoutManager(GridLayoutManager(this, span))

        binding!!.popularSongsRecyclerView.setLayoutManager(
            LinearLayoutManager(
                this,
                LinearLayoutManager.HORIZONTAL,
                false
            )
        )
        binding!!.popularArtistsRecyclerView.setLayoutManager(
            LinearLayoutManager(
                this,
                LinearLayoutManager.HORIZONTAL,
                false
            )
        )
        binding!!.popularAlbumsRecyclerView.setLayoutManager(
            LinearLayoutManager(
                this,
                LinearLayoutManager.HORIZONTAL,
                false
            )
        )
        binding!!.savedRecyclerView.setLayoutManager(
            LinearLayoutManager(
                this,
                LinearLayoutManager.HORIZONTAL,
                false
            )
        )

        binding!!.recentlyPlayedRecyclerView.setLayoutManager(
            LinearLayoutManager(
                this,
                LinearLayoutManager.HORIZONTAL,
                false
            )
        )
        binding!!.recommendedRecyclerView.setLayoutManager(
            LinearLayoutManager(
                this,
                LinearLayoutManager.HORIZONTAL,
                false
            )
        )

        // Snap helpers — smooth magnetic scroll on all horizontal lists
        binding!!.recentlyPlayedRecyclerView.attachSnapHelper()
        binding!!.recommendedRecyclerView.attachSnapHelper()
        binding!!.popularSongsRecyclerView.attachSnapHelper()
        binding!!.popularArtistsRecyclerView.attachSnapHelper()
        binding!!.popularAlbumsRecyclerView.attachSnapHelper()
        binding!!.savedRecyclerView.attachSnapHelper()

        binding!!.recentlyPlayedRecyclerView.let {
            OverScrollDecoratorHelper.setUpOverScroll(
                it,
                OverScrollDecoratorHelper.ORIENTATION_HORIZONTAL
            )
        }
        binding!!.recommendedRecyclerView.let {
            OverScrollDecoratorHelper.setUpOverScroll(
                it,
                OverScrollDecoratorHelper.ORIENTATION_HORIZONTAL
            )
        }
        OverScrollDecoratorHelper.setUpOverScroll(
            binding!!.popularSongsRecyclerView,
            OverScrollDecoratorHelper.ORIENTATION_HORIZONTAL
        )
        OverScrollDecoratorHelper.setUpOverScroll(
            binding!!.popularArtistsRecyclerView,
            OverScrollDecoratorHelper.ORIENTATION_HORIZONTAL
        )
        OverScrollDecoratorHelper.setUpOverScroll(
            binding!!.popularAlbumsRecyclerView,
            OverScrollDecoratorHelper.ORIENTATION_HORIZONTAL
        )
        OverScrollDecoratorHelper.setUpOverScroll(
            binding!!.savedRecyclerView,
            OverScrollDecoratorHelper.ORIENTATION_HORIZONTAL
        )

        binding!!.refreshLayout.setOnRefreshListener {
            showShimmerData()
            showData(forceRefresh = true)
            binding!!.refreshLayout.isRefreshing = false
        }

        setupHomeActionButtons()
        showShimmerData()
        showData(forceRefresh = false)

        showSavedLibrariesData()

        askNotificationPermission()

        requestStoragePermission =
            registerForActivityResult(RequestMultiplePermissions()) { result ->
                if (result.containsValue(false)) {
                    Toast.makeText(this, "Storage Permission Denied", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Storage Permission Granted", Toast.LENGTH_SHORT).show()
                }
            }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) {
            requestStoragePermission()
        }

        UpdateUtil.checkForUpdates(this)
    }

    private fun setupHomeActionButtons() {
        binding?.superMixCard?.setOnClickListener {
            startActivity(
                Intent(this, ListActivity::class.java).putExtra("type", "super_mix")
            )
        }

        binding?.superMixRefreshBtn?.setOnClickListener { view ->
            view.animate().rotationBy(360f).setDuration(450).start()
            loadSuperMix(forceRefresh = true)
        }

        binding?.superMixPlayBtn?.setOnClickListener {
            val cachedOrCurrent = currentSuperMix ?: SuperMixManager.getCachedSuperMix(this)
            if (cachedOrCurrent != null && cachedOrCurrent.tracks.isNotEmpty()) {
                val queue = cachedOrCurrent.tracks.map { it.toQueueTrack() }
                val firstId = MusicPlayerManager.setQueue(queue, 0) ?: return@setOnClickListener
                startActivity(Intent(this, MusicOverviewActivity::class.java).putExtra("id", firstId))
            } else {
                Toast.makeText(this, "Building My Super Mix...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val built = SuperMixManager.getOrBuildSuperMix(this@MainActivity, forceRefresh = false)
                    if (isFinishing || isDestroyed) return@launch
                    bindSuperMixResult(built)
                    if (built.tracks.isNotEmpty()) {
                        val queue = built.tracks.map { it.toQueueTrack() }
                        val firstId = MusicPlayerManager.setQueue(queue, 0) ?: return@launch
                        startActivity(Intent(this@MainActivity, MusicOverviewActivity::class.java).putExtra("id", firstId))
                    } else {
                        Toast.makeText(this@MainActivity, "Could not load tracks right now", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        binding?.recommendedPlayAllBtn?.setOnClickListener {
            val queue = currentRecommendedItems.mapNotNull { item ->
                item.id?.takeIf(String::isNotBlank)?.let {
                    QueueTrack(it, item.albumTitle(), item.albumSubTitle(), item.albumCover)
                }
            }
            if (queue.isNotEmpty()) {
                val firstId = MusicPlayerManager.setQueue(queue, 0) ?: return@setOnClickListener
                startActivity(Intent(this, MusicOverviewActivity::class.java).putExtra("id", firstId))
            }
        }

        binding?.trendingPlayAllBtn?.setOnClickListener {
            val queue = songs.mapNotNull { item ->
                item?.id?.takeIf { it.isNotBlank() && item.albumTitle() != "<shimmer>" }?.let {
                    QueueTrack(it, item.albumTitle(), item.albumSubTitle(), item.albumCover)
                }
            }
            if (queue.isNotEmpty()) {
                val firstId = MusicPlayerManager.setQueue(queue, 0) ?: return@setOnClickListener
                startActivity(Intent(this, MusicOverviewActivity::class.java).putExtra("id", firstId))
            }
        }
    }

    private fun setupLanguageFilterChips() {
        val prefManager = SharedPreferenceManager.getInstance(this)
        val savedLang = prefManager.homeLanguageFilter

        val chipId = when (savedLang.lowercase()) {
            "hindi" -> R.id.chip_lang_hindi
            "english" -> R.id.chip_lang_english
            "punjabi" -> R.id.chip_lang_punjabi
            "tamil" -> R.id.chip_lang_tamil
            "telugu" -> R.id.chip_lang_telugu
            "malayalam" -> R.id.chip_lang_malayalam
            "kannada" -> R.id.chip_lang_kannada
            "bhojpuri" -> R.id.chip_lang_bhojpuri
            "gujarati" -> R.id.chip_lang_gujarati
            "marathi" -> R.id.chip_lang_marathi
            "bengali" -> R.id.chip_lang_bengali
            else -> R.id.chip_lang_all
        }
        binding?.languageChipGroup?.check(chipId)

        binding?.languageChipGroup?.setOnCheckedStateChangeListener { _, checkedIds ->
            val selectedId = checkedIds.firstOrNull() ?: R.id.chip_lang_all
            val selectedLang = when (selectedId) {
                R.id.chip_lang_hindi -> "Hindi"
                R.id.chip_lang_english -> "English"
                R.id.chip_lang_punjabi -> "Punjabi"
                R.id.chip_lang_tamil -> "Tamil"
                R.id.chip_lang_telugu -> "Telugu"
                R.id.chip_lang_malayalam -> "Malayalam"
                R.id.chip_lang_kannada -> "Kannada"
                R.id.chip_lang_bhojpuri -> "Bhojpuri"
                R.id.chip_lang_gujarati -> "Gujarati"
                R.id.chip_lang_marathi -> "Marathi"
                R.id.chip_lang_bengali -> "Bengali"
                else -> "All"
            }
            if (selectedLang != prefManager.homeLanguageFilter) {
                prefManager.homeLanguageFilter = selectedLang
                showShimmerData()
                showData(forceRefresh = false)
            }
        }
    }

    private fun requestStoragePermission() {
        if (!checkIfStorageAccessAvailable()) {
            requestStoragePermission!!.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun checkIfStorageAccessAvailable(): Boolean {
        return Build.VERSION.SDK_INT > Build.VERSION_CODES.R || ((ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED)
                && (ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED))
    }

    private fun showSavedLibrariesData() {
        val savedLibraries =
            SharedPreferenceManager.getInstance(this).savedLibrariesData
        binding!!.savedLibrariesSection.visibility =
            if (savedLibraries != null && !(savedLibraries.lists?.isEmpty()
                    ?: true)
            ) View.VISIBLE else View.GONE
        if (savedLibraries != null) binding!!.savedRecyclerView.setAdapter(
            SavedLibrariesAdapter(
                savedLibraries.lists ?: mutableListOf()
            )
        )
    }

    private fun onDrawerItemsClicked() {
        slidingRootNavBuilder!!.layout.findViewById<View>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
            slidingRootNavBuilder!!.closeMenu()
        }

        slidingRootNavBuilder!!.layout.findViewById<View>(R.id.logo)
            .setOnClickListener { slidingRootNavBuilder!!.closeMenu() }

        slidingRootNavBuilder!!.layout.findViewById<View>(R.id.library).setOnClickListener {
            startActivity(Intent(this@MainActivity, SavedLibrariesActivity::class.java))
            slidingRootNavBuilder!!.closeMenu()
        }

        slidingRootNavBuilder!!.layout.findViewById<View>(R.id.import_youtube).setOnClickListener {
            startActivity(Intent(this@MainActivity, PlaylistImportActivity::class.java))
            slidingRootNavBuilder!!.closeMenu()
        }

        slidingRootNavBuilder!!.layout.findViewById<View>(R.id.about)
            .setOnClickListener {
                startActivity(Intent(this@MainActivity, AboutActivity::class.java))
                slidingRootNavBuilder!!.closeMenu()
            }

        slidingRootNavBuilder!!.layout.findViewById<View>(R.id.check_updates)
            .setOnClickListener {
                slidingRootNavBuilder!!.closeMenu()
                UpdateUtil.checkForUpdates(this@MainActivity, true)
            }

        slidingRootNavBuilder!!.layout.findViewById<View>(R.id.download_manager)
            .setOnClickListener {
                startActivity(Intent(this@MainActivity, DownloadManagerActivity::class.java))
                slidingRootNavBuilder!!.closeMenu()
            }
    }

    /**
     * Updates the version text in the navigation drawer with the app's current
     * version
     */
    private fun updateVersionTextInDrawer() {
        try {
            val versionName = packageManager.getPackageInfo(packageName, 0).versionName
            val drawerLayout: View? = slidingRootNavBuilder!!.layout
            if (drawerLayout != null) {
                val versionTextView = drawerLayout.findViewById<View?>(R.id.versionTxt)
                if (versionTextView is TextView) {
                    versionTextView.text = "version $versionName"
                }
            }
        } catch (e: PackageManager.NameNotFoundException) {
            Log.e(TAG, "Error getting app version: " + e.message)
        }
    }

    override fun onResume() {
        super.onResume()
        ErrorReports.onResume(this)
        NetworkChangeReceiver.registerReceiver(this, networkChangeReceiver)
        showSavedLibrariesData()
        showRecentlyPlayedData()
        loadSuperMix(forceRefresh = false)
        loadRecommendedData(forceRefresh = false)

        val prefManager = SharedPreferenceManager.getInstance(this)
        val selectedLang = prefManager.homeLanguageFilter
        if (DynamicPlaylistManager.isLanguageExpired(this, selectedLang)) {
            val allowExplicit = SettingsActivity.SettingsSharedPrefManager(this).explicit
            lifecycleScope.launch {
                loadDynamicPopularPlaylists(selectedLang, allowExplicit, forceRefresh = false)
                loadTrendingSongs(selectedLang, allowExplicit, forceRefresh = false)
            }
        }

        MiniPlayerHelper.onActivityResume(this)
        val config = ThemeManager.getThemeConfig(this)
        if (currentThemeConfig != null && currentThemeConfig != config) {
            currentThemeConfig = config
            recreate()
        }
    }

    override fun onPause() {
        ErrorReports.onPause(this)
        super.onPause()
        NetworkChangeReceiver.unregisterReceiver(this, networkChangeReceiver)
        MiniPlayerHelper.onActivityPause(this)
    }

    private fun registerBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (slidingRootNavBuilder!!.isMenuOpened) {
                    slidingRootNavBuilder!!.closeMenu()
                } else {
                    isEnabled = false
                    try {
                        onBackPressedDispatcher.onBackPressed()
                    } finally {
                        isEnabled = true
                    }
                }
            }
        })
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    private fun showData(forceRefresh: Boolean = false) {
        songs.clear()
        artists.clear()
        albums.clear()
        playlists.clear()
        showRecentlyPlayedData()

        loadSuperMix(forceRefresh)
        loadRecommendedData(forceRefresh)

        val selectedLang = SharedPreferenceManager.getInstance(this).homeLanguageFilter
        val allowExplicit = SettingsActivity.SettingsSharedPrefManager(this).explicit

        binding?.trendingSectionTitle?.text =
            if (selectedLang.equals("All", ignoreCase = true)) "Trending Now" else "Trending in $selectedLang"
        binding?.trendingSectionSubtitle?.text = "Top charts • Updated regularly"
        binding?.playlistsSectionTitle?.text =
            if (selectedLang.equals("All", ignoreCase = true)) "Popular Playlists" else "Popular $selectedLang Playlists"

        homeLoadJob?.cancel()
        homeLoadJob = lifecycleScope.launch {
            launch { loadTrendingSongs(selectedLang, allowExplicit, forceRefresh) }
            launch { loadDynamicPopularPlaylists(selectedLang, allowExplicit, forceRefresh) }
        }

        val artistSeeds = if (selectedLang.equals("All", ignoreCase = true)) listOf(" ") else listOf(selectedLang)
        val albumSeeds = if (selectedLang.equals("All", ignoreCase = true)) {
            listOf("2025", "2026", "Hits", "Latest", "New", "Romantic", "Pop", "Party", " ")
        } else {
            listOf("$selectedLang Hits", "$selectedLang 2026", "$selectedLang Latest", selectedLang)
        }
        val artistQuery = artistSeeds.random()
        val albumQuery = albumSeeds.random()

        val apiManager = ApiManager(this)

        apiManager.searchArtists(artistQuery, 0, 15, object : RequestNetwork.RequestListener {
            override fun onResponse(
                tag: String?,
                response: String?,
                responseHeaders: HashMap<String?, Any?>?
            ) {
                if (isFinishing || isDestroyed || binding == null) return
                val artistSearch = runCatching {
                    Gson().fromJson(response, ArtistsSearch::class.java)
                }.getOrNull()
                if (artistSearch?.success == true) {
                    artists.clear()
                    val resultsList = artistSearch.data?.results ?: emptyList()
                    for (results in resultsList) {
                        artists.add(results)
                    }
                    val adapter = ActivityMainArtistsItemAdapter(artists)
                    binding!!.popularArtistsRecyclerView.setAdapter(adapter)
                    adapter.notifyDataSetChanged()
                    BaseApplicationClass.sharedPreferenceManager?.homeArtistsRecommended = artistSearch
                } else {
                    loadOfflineArtistsOnly()
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                loadOfflineArtistsOnly()
            }
        })

        apiManager.searchAlbums(albumQuery, 0, 15, object : RequestNetwork.RequestListener {
            override fun onResponse(
                tag: String?,
                response: String?,
                responseHeaders: HashMap<String?, Any?>?
            ) {
                if (isFinishing || isDestroyed || binding == null) return
                val albumsSearch = runCatching {
                    Gson().fromJson(response, AlbumsSearch::class.java)
                }.getOrNull()
                if (albumsSearch?.success == true) {
                    albums.clear()
                    val resultsList = albumsSearch.data?.results ?: emptyList()
                    for (results in resultsList) {
                        if (results == null) continue
                        val imageList = results.image
                        val imageUrl =
                            if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                        albums.add(
                            AlbumItem(
                                results.name(), results.language + " " + results.year,
                                imageUrl, results.id
                            )
                        )
                    }
                    val adapter = ActivityMainAlbumItemAdapter(albums)
                    binding!!.popularAlbumsRecyclerView.setAdapter(adapter)
                    adapter.notifyDataSetChanged()
                    BaseApplicationClass.sharedPreferenceManager?.homeAlbumsRecommended = albumsSearch
                } else {
                    loadOfflineAlbumsOnly()
                }
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                loadOfflineAlbumsOnly()
            }
        })
    }

    private fun loadSuperMix(forceRefresh: Boolean) {
        if (!forceRefresh) {
            SuperMixManager.getCachedSuperMix(this)?.let { cached ->
                if (cached.tracks.isNotEmpty()) bindSuperMixResult(cached)
            }
        } else {
            binding?.superMixSubtitle?.text = "Refreshing your mix..."
        }
        superMixJob?.cancel()
        superMixJob = lifecycleScope.launch {
            val result = runCatching {
                SuperMixManager.getOrBuildSuperMix(this@MainActivity, forceRefresh)
            }.getOrNull()
            if (isFinishing || isDestroyed || binding == null) return@launch
            if (result != null) {
                bindSuperMixResult(result)
            } else if (currentSuperMix == null) {
                binding?.superMixSubtitle?.text = "Tap to explore personalized mixes"
            }
        }
    }

    private fun bindSuperMixResult(result: SuperMixResult) {
        val currentBinding = binding ?: return
        currentSuperMix = result
        currentBinding.superMixTitle?.text = result.title
        currentBinding.superMixSubtitle?.text = result.subtitle
        val artViews: List<ImageView> = listOfNotNull(
            currentBinding.superMixArt1,
            currentBinding.superMixArt2,
            currentBinding.superMixArt3,
            currentBinding.superMixArt4
        )
        val covers = result.coverUrls
        artViews.forEachIndexed { idx, imageView ->
            val url = if (covers.isNotEmpty()) covers[idx % covers.size] else ""
            if (url.isNotBlank()) {
                Glide.with(imageView)
                    .load(url)
                    .placeholder(R.drawable.baseline_album_24)
                    .error(R.drawable.baseline_album_24)
                    .into(imageView)
            } else {
                imageView.setImageResource(R.drawable.baseline_album_24)
            }
        }
    }

    private suspend fun loadTrendingSongs(
        selectedLang: String,
        allowExplicit: Boolean,
        forceRefresh: Boolean
    ) {
        val fetched = runCatching {
            RecommendationManager.fetchTrendingSongsForLanguage(
                context = this@MainActivity,
                language = selectedLang,
                allowExplicit = allowExplicit,
                forceRefresh = forceRefresh
            )
        }.getOrElse { emptyList() }
        if (isFinishing || isDestroyed || binding == null) return

        if (fetched.isNotEmpty()) {
            songs.clear()
            fetched.forEach { song -> songs.add(song.toHomeAlbumItem()) }
            val adapter = ActivityMainPopularSongs(songs)
            binding!!.popularSongsRecyclerView.setAdapter(adapter)
            adapter.notifyDataSetChanged()
        } else {
            loadOfflineSongsOnly()
        }
    }

    private suspend fun loadDynamicPopularPlaylists(
        selectedLang: String,
        allowExplicit: Boolean,
        forceRefresh: Boolean
    ) {
        val (results, updatedAt) = runCatching {
            DynamicPlaylistManager.getPopularPlaylistsForLanguage(
                context = this@MainActivity,
                language = selectedLang,
                allowExplicit = allowExplicit,
                forceRefresh = forceRefresh
            )
        }.getOrElse { emptyList<PlaylistsSearch.Data.Results>() to 0L }
        if (isFinishing || isDestroyed || binding == null) return

        if (results.isNotEmpty()) {
            playlists.clear()
            for (item in results) {
                val imageUrl = item.image?.lastOrNull()?.url.orEmpty()
                playlists.add(AlbumItem(item.name(), "", imageUrl, item.id))
            }
            val adapter = ActivityMainPlaylistAdapter(playlists)
            binding!!.playlistRecyclerView.setAdapter(adapter)
            adapter.notifyDataSetChanged()

            if (updatedAt > 0L) {
                val rel = DateUtils.getRelativeTimeSpanString(
                    updatedAt,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                )
                binding?.playlistsSectionSubtitle?.text = "Updated $rel • Refreshes every 6h"
            }
        } else {
            loadOfflinePlaylistsOnly()
        }
    }

    private fun showShimmerData() {
        val dataShimmer: MutableList<AlbumItem?> = ArrayList()
        val artistsShimmer: MutableList<ArtistsSearch.Data.Results?> =
            ArrayList()
        for (i in 0..10) {
            dataShimmer.add(AlbumItem("<shimmer>", "<shimmer>", "<shimmer>", "<shimmer>"))
            artistsShimmer.add(
                ArtistsSearch.Data.Results(
                    "<shimmer>",
                    "<shimmer>",
                    "<shimmer>",
                    "<shimmer>",
                    "<shimmer>",
                    null
                )
            )
        }
        binding!!.recommendedRecyclerView.setAdapter(ActivityMainAlbumItemAdapter(dataShimmer))
        binding!!.popularSongsRecyclerView.setAdapter(ActivityMainAlbumItemAdapter(dataShimmer))
        binding!!.popularAlbumsRecyclerView.setAdapter(ActivityMainAlbumItemAdapter(dataShimmer))
        binding!!.popularArtistsRecyclerView.setAdapter(
            ActivityMainArtistsItemAdapter(
                artistsShimmer
            )
        )
        binding!!.playlistRecyclerView.setAdapter(ActivityMainPlaylistAdapter(dataShimmer))
    }

    private fun showRecentlyPlayedData() {
        val prefs = SharedPreferenceManager.getInstance(this)
        val recentList = prefs.getRecentlyPlayed()
        if (recentList.isEmpty()) {
            binding?.recentlyPlayedSection?.visibility = View.GONE
        } else {
            binding?.recentlyPlayedSection?.visibility = View.VISIBLE
            val items = recentList.map { song ->
                AlbumItem(song.title ?: "", song.description ?: "", song.image ?: "", song.id)
            }
            binding?.recentlyPlayedRecyclerView?.adapter = ActivityMainPopularSongs(items.toMutableList())
        }
    }

    private fun loadRecommendedData(forceRefresh: Boolean) {
        recJob?.cancel()
        recJob = lifecycleScope.launch {
            val result = runCatching {
                RecommendationManager.getDynamicHomeRecommendations(this@MainActivity, forceRefresh)
            }.getOrNull()
            if (isFinishing || isDestroyed || binding == null) return@launch

            if (result != null && result.items.isNotEmpty()) {
                currentRecommendedItems = result.items
                binding?.recommendedForYouSection?.visibility = View.VISIBLE
                binding?.recommendedSectionTitle?.text = result.title
                binding?.recommendedSectionSubtitle?.text = result.subtitle
                binding?.recommendedRecyclerView?.adapter = ActivityMainPopularSongs(result.items.toMutableList())
            } else if (currentRecommendedItems.isEmpty()) {
                binding?.recommendedForYouSection?.visibility = View.GONE
            }
        }
    }

    private fun loadOfflineSongsOnly() {
        val prefManager = BaseApplicationClass.sharedPreferenceManager ?: return
        val dislikedIds = SharedPreferenceManager.getInstance(this).getDislikedSongIds()
        val songSearch: SongSearch? = prefManager.homeSongsRecommended
        if (songSearch != null) {
            songs.clear()
            val resultsList = songSearch.data?.results ?: emptyList()
            for (results in resultsList) {
                if (results == null || results.id in dislikedIds) continue
                songs.add(results.toHomeAlbumItem())
            }
            val adapter = ActivityMainPopularSongs(songs)
            binding?.popularSongsRecyclerView?.setAdapter(adapter)
            adapter.notifyDataSetChanged()
        }
    }

    private fun loadOfflineArtistsOnly() {
        val prefManager = BaseApplicationClass.sharedPreferenceManager ?: return
        val artistsSearch: ArtistsSearch? = prefManager.homeArtistsRecommended
        if (artistsSearch != null) {
            artists.clear()
            val resultsList = artistsSearch.data?.results ?: emptyList()
            for (results in resultsList) {
                artists.add(results)
            }
            val adapter = ActivityMainArtistsItemAdapter(artists)
            binding?.popularArtistsRecyclerView?.setAdapter(adapter)
            adapter.notifyDataSetChanged()
        }
    }

    private fun loadOfflineAlbumsOnly() {
        val prefManager = BaseApplicationClass.sharedPreferenceManager ?: return
        val albumsSearch: AlbumsSearch? = prefManager.homeAlbumsRecommended
        if (albumsSearch != null) {
            albums.clear()
            val resultsList = albumsSearch.data?.results ?: emptyList()
            for (results in resultsList) {
                if (results == null) continue
                val imageList = results.image
                val imageUrl =
                    if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                albums.add(
                    AlbumItem(
                        results.name(), results.language + " " + results.year,
                        imageUrl, results.id
                    )
                )
            }
            val adapter = ActivityMainAlbumItemAdapter(albums)
            binding?.popularAlbumsRecyclerView?.setAdapter(adapter)
            adapter.notifyDataSetChanged()
        }
    }

    private fun loadOfflinePlaylistsOnly() {
        val prefManager = BaseApplicationClass.sharedPreferenceManager ?: return
        val playlistsSearch: PlaylistsSearch? = prefManager.homePlaylistRecommended
        if (playlistsSearch != null) {
            playlists.clear()
            val resultsList = playlistsSearch.data?.results ?: emptyList()
            for (results in resultsList) {
                if (results == null) continue
                val imageList = results.image
                val imageUrl =
                    if (!imageList.isNullOrEmpty()) imageList[imageList.size - 1]?.url ?: "" else ""
                playlists.add(AlbumItem(results.name(), "", imageUrl, results.id))
            }
            val adapter = ActivityMainPlaylistAdapter(playlists)
            binding?.playlistRecyclerView?.setAdapter(adapter)
            adapter.notifyDataSetChanged()
        }
    }

    private fun showOfflineData() {
        SuperMixManager.getCachedSuperMix(this)?.let { cached ->
            if (cached.tracks.isNotEmpty()) bindSuperMixResult(cached)
        }
        loadOfflineSongsOnly()
        loadOfflineArtistsOnly()
        loadOfflineAlbumsOnly()
        loadOfflinePlaylistsOnly()
    }

    fun openSearch(view: View?) {
        startActivity(Intent(this, SearchActivity::class.java))
    }

    private val requestPermissionLauncher = registerForActivityResult(RequestPermission()) { _: Boolean? -> }

    private fun askNotificationPermission() {
        // This is only necessary for API level >= 33 (TIRAMISU)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                // Directly ask for the permission
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        fun calculateNoOfColumns(
            context: Context,
            columnWidthDp: Float
        ): Int { // For example columnWidthDp=180
            val displayMetrics = context.resources.displayMetrics
            val screenWidthDp = displayMetrics.widthPixels / displayMetrics.density
            return (screenWidthDp / columnWidthDp + 0.5).toInt() // +0.5 for correct rounding to int.
        }
    }
}
