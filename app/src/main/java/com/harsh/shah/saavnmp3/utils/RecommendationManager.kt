package com.harsh.shah.saavnmp3.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.harsh.shah.saavnmp3.activities.SettingsActivity
import com.harsh.shah.saavnmp3.model.AlbumItem
import com.harsh.shah.saavnmp3.network.ApiManager
import com.harsh.shah.saavnmp3.network.utility.RequestNetwork
import com.harsh.shah.saavnmp3.records.ArtistAllSongs
import com.harsh.shah.saavnmp3.records.PlaylistSearch
import com.harsh.shah.saavnmp3.records.PlaylistsSearch
import com.harsh.shah.saavnmp3.records.SongResponse
import com.harsh.shah.saavnmp3.records.SongSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.coroutines.resume

data class DynamicHomeRecommendationResult(
    val title: String,
    val subtitle: String,
    val items: List<AlbumItem>,
    val fingerprint: String,
    val generatedAtMillis: Long
)

object RecommendationManager {
    private const val TAG = "RecommendationManager"
    private const val KEY_HOME_PERSONALIZED_RECS = "home_personalized_recs"
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()

    /**
     * Retrieves intelligent song recommendations for a given song.
     * Strategy:
     * 1. Try API song suggestions (/songs/{id}/suggestions).
     * 2. Fallback to Primary Artist's top songs (/artists/{artistId}/songs).
     * 3. Fallback to Search Songs by artist name + language/genre.
     */
    fun getRecommendationsForSong(
        context: Context,
        song: SongResponse.Song,
        limit: Int = 15,
        queuedTracks: Map<String, String> = emptyMap(),
        excludedIds: Set<String> = SharedPreferenceManager.getInstance(context).getDislikedSongIds(),
        callback: (List<SongResponse.Song>) -> Unit
    ) {
        val songId = song.id ?: run {
            mainHandler.post { callback(emptyList()) }
            return
        }

        val apiManager = ApiManager(context)
        val pool = mutableListOf<SongResponse.Song?>()
        val collect = { candidates: List<SongResponse.Song?>?, lastSource: Boolean ->
            pool.addAll(candidates.orEmpty())
            val unique = uniqueSongRecommendations(pool, song, queuedTracks, limit, excludedIds)
            val finished = lastSource || unique.size == limit
            if (finished) mainHandler.post { callback(unique) }
            finished
        }

        // Step 1: Try song suggestions API
        apiManager.retrieveSongSuggestions(songId, limit + 5, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                try {
                    val songResponse = Gson().fromJson(response, SongResponse::class.java)
                    if (collect(songResponse?.data?.takeIf { songResponse.success }, false)) return
                } catch (e: Exception) {
                    Log.w(TAG, "Song suggestions parsing failed: ${e.message}")
                }
                fallbackToArtistTopSongs(apiManager, song, limit, collect)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                fallbackToArtistTopSongs(apiManager, song, limit, collect)
            }
        })
    }

    private fun fallbackToArtistTopSongs(
        apiManager: ApiManager,
        song: SongResponse.Song,
        limit: Int,
        collect: (List<SongResponse.Song?>?, Boolean) -> Boolean
    ) {
        val primaryArtist = song.artists?.primary?.firstOrNull()
        val artistId = primaryArtist?.id

        if (!artistId.isNullOrEmpty()) {
            apiManager.retrieveArtistSongs(artistId, 0, ApiManager.SortBy.popularity, ApiManager.SortOrder.desc, object : RequestNetwork.RequestListener {
                override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                    try {
                        val artistSongs = Gson().fromJson(response, ArtistAllSongs::class.java)
                        if (collect(artistSongs?.data?.songs?.takeIf { artistSongs.success }, false)) return
                    } catch (e: Exception) {
                        Log.w(TAG, "Artist top songs parsing failed: ${e.message}")
                    }
                    fallbackToSearch(apiManager, song, limit, collect)
                }

                override fun onErrorResponse(tag: String?, message: String?) {
                    fallbackToSearch(apiManager, song, limit, collect)
                }
            })
        } else {
            fallbackToSearch(apiManager, song, limit, collect)
        }
    }

    private fun fallbackToSearch(
        apiManager: ApiManager,
        song: SongResponse.Song,
        limit: Int,
        collect: (List<SongResponse.Song?>?, Boolean) -> Boolean
    ) {
        val query = song.artists?.primary?.firstOrNull()?.name()
            ?: song.language
            ?: song.name()

        apiManager.searchSongs(query, 0, limit + 5, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val candidates = try {
                    val searchResult = Gson().fromJson(response, SongSearch::class.java)
                    searchResult?.data?.results?.takeIf { searchResult.success }
                } catch (e: Exception) {
                    Log.w(TAG, "Search fallback failed: ${e.message}")
                    null
                }
                collect(candidates, true)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                collect(null, true)
            }
        })
    }

    suspend fun getDynamicHomeRecommendations(
        context: Context,
        forceRefresh: Boolean = false
    ): DynamicHomeRecommendationResult = withContext(Dispatchers.IO) {
        val prefs = SharedPreferenceManager.getInstance(context)
        val liked = prefs.getLikedSongs()
        val librarySongs = prefs.getAllLibrarySongs()
        val recent = prefs.getRecentlyPlayed()
        val dislikedIds = prefs.getDislikedSongIds()
        val language = prefs.homeLanguageFilter
        val allowExplicit = SettingsActivity.SettingsSharedPrefManager(context).explicit

        val now = System.currentTimeMillis()
        val rotationSeed = if (forceRefresh) now else now / HomePersonalizationEngine.HOME_RECS_TTL_MS
        val profile = HomePersonalizationEngine.buildTasteProfile(
            liked = liked,
            librarySongs = librarySongs,
            recent = recent,
            dislikedIds = dislikedIds,
            languageFilter = language,
            rotationSeed = rotationSeed
        )
        val (title, subtitle) = HomePersonalizationEngine.buildSectionHeader(profile, language)

        if (!forceRefresh) {
            val rawCached = prefs.getJson(KEY_HOME_PERSONALIZED_RECS)
            val cached = rawCached?.let {
                runCatching { gson.fromJson(it, DynamicHomeRecommendationResult::class.java) }.getOrNull()
            }
            if (cached != null &&
                cached.items.isNotEmpty() &&
                cached.fingerprint == profile.fingerprint &&
                (now - cached.generatedAtMillis) in 0 until HomePersonalizationEngine.HOME_RECS_TTL_MS
            ) {
                return@withContext cached
            }
        }

        val onlineSeedIds = profile.seeds.mapNotNull { it.song.id }
            .filterNot { it.startsWith("/") || it.startsWith("file:") || it.startsWith("http") }

        val candidateGroups = coroutineScope {
            onlineSeedIds.map { seedId ->
                async { fetchSuggestionsAsync(context, seedId, limit = 12) }
            }.awaitAll().toMutableList()
        }

        val totalSuggestions = candidateGroups.sumOf { it.size }
        if (totalSuggestions < 10) {
            val trending = fetchTrendingSongsForLanguage(context, language, allowExplicit, forceRefresh = false)
            if (trending.isNotEmpty()) {
                candidateGroups.add(trending)
            }
        }

        val knownSeedIds = onlineSeedIds.toSet()
        val ranked = HomePersonalizationEngine.mergeAndRankRecommendations(
            candidateGroups = candidateGroups,
            excludedIds = dislikedIds,
            knownSeedIds = knownSeedIds,
            allowExplicit = allowExplicit,
            limit = 18
        )

        val items = ranked.map { song -> song.toHomeAlbumItem() }
        val result = DynamicHomeRecommendationResult(
            title = title,
            subtitle = subtitle,
            items = items,
            fingerprint = profile.fingerprint,
            generatedAtMillis = now
        )

        if (items.isNotEmpty()) {
            prefs.putJson(KEY_HOME_PERSONALIZED_RECS, gson.toJson(result))
        }
        result
    }

    suspend fun fetchTrendingSongsForLanguage(
        context: Context,
        language: String,
        allowExplicit: Boolean,
        forceRefresh: Boolean = false
    ): List<SongResponse.Song> = withContext(Dispatchers.IO) {
        val prefs = SharedPreferenceManager.getInstance(context)
        val dislikedIds = prefs.getDislikedSongIds()
        val now = System.currentTimeMillis()
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val timeBucket = if (forceRefresh) (now / LanguagePlaylistRotation.REFRESH_INTERVAL_MS) + 1L
        else now / LanguagePlaylistRotation.REFRESH_INTERVAL_MS

        val (chartQueries, searchQueries) = HomePersonalizationEngine.trendingChartQueries(
            language = language,
            year = year,
            timeBucket = timeBucket
        )

        val (playlistResults, songSearchResults) = coroutineScope {
            val plDeferred = async {
                chartQueries.firstNotNullOfOrNull { q -> searchTopPlaylistIdAsync(context, q) }
            }
            val songDeferred = searchQueries.map { q ->
                async { searchSongsAsync(context, q, limit = 15) }
            }
            val playlistId = plDeferred.await()
            val chartTracks = if (!playlistId.isNullOrBlank()) {
                fetchPlaylistSongsAsync(context, playlistId, limit = 25)
            } else emptyList()
            chartTracks to songDeferred.awaitAll().flatten()
        }

        val ranked = HomePersonalizationEngine.rankTrendingSongs(
            chartSongs = playlistResults,
            searchSongs = songSearchResults,
            selectedLanguage = language,
            dislikedIds = dislikedIds,
            allowExplicit = allowExplicit,
            limit = 20
        )

        if (ranked.isNotEmpty()) {
            prefs.homeSongsRecommended = SongSearch(
                success = true,
                data = SongSearch.Data(ranked.size, 0, ranked.toMutableList())
            )
        }
        ranked
    }

    fun SongResponse.Song.toHomeAlbumItem(): AlbumItem {
        val primaryArtists = artists?.primary?.mapNotNull { it?.name()?.takeIf(String::isNotBlank) }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
        val subtitle = primaryArtists ?: listOfNotNull(
            language?.takeIf { it.isNotBlank() },
            year?.takeIf { it.isNotBlank() }
        ).joinToString(" • ")
        val imageUrl = image?.lastOrNull()?.url.orEmpty()
        return AlbumItem(name(), subtitle, imageUrl, id)
    }

    /**
     * Generates personalized home recommendations based on liked songs, saved library playlists, and recent activity.
     */
    fun getHomePersonalizedRecommendations(
        context: Context,
        callback: (title: String, subtitle: String, items: List<AlbumItem>) -> Unit
    ) {
        backgroundScope.launch {
            val result = runCatching { getDynamicHomeRecommendations(context, forceRefresh = false) }
                .getOrElse {
                    DynamicHomeRecommendationResult(
                        title = "Quick Picks",
                        subtitle = "Fresh picks for you",
                        items = emptyList(),
                        fingerprint = "",
                        generatedAtMillis = 0L
                    )
                }
            mainHandler.post {
                callback(result.title, result.subtitle, result.items)
            }
        }
    }

    private suspend fun fetchSuggestionsAsync(
        context: Context,
        songId: String,
        limit: Int
    ): List<SongResponse.Song> = suspendCancellableCoroutine { cont ->
        ApiManager(context).retrieveSongSuggestions(songId, limit, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val parsed = runCatching { gson.fromJson(response, SongResponse::class.java) }.getOrNull()
                val songs = parsed?.data?.takeIf { parsed.success }?.filterNotNull().orEmpty()
                if (cont.isActive) cont.resume(songs)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (cont.isActive) cont.resume(emptyList())
            }
        })
    }

    private suspend fun searchTopPlaylistIdAsync(
        context: Context,
        query: String
    ): String? = suspendCancellableCoroutine { cont ->
        ApiManager(context).searchPlaylists(query, 0, 5, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val parsed = runCatching { gson.fromJson(response, PlaylistsSearch::class.java) }.getOrNull()
                val best = parsed?.data?.results?.filterNotNull()?.firstOrNull { !it.id.isNullOrBlank() && it.songCount > 0 }?.id
                if (cont.isActive) cont.resume(best)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (cont.isActive) cont.resume(null)
            }
        })
    }

    private suspend fun fetchPlaylistSongsAsync(
        context: Context,
        playlistId: String,
        limit: Int
    ): List<SongResponse.Song> = suspendCancellableCoroutine { cont ->
        ApiManager(context).retrievePlaylistById(playlistId, 0, limit, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val parsed = runCatching { gson.fromJson(response, PlaylistSearch::class.java) }.getOrNull()
                val songs = parsed?.data?.songs?.filterNotNull().orEmpty()
                if (cont.isActive) cont.resume(songs)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (cont.isActive) cont.resume(emptyList())
            }
        })
    }

    private suspend fun searchSongsAsync(
        context: Context,
        query: String,
        limit: Int
    ): List<SongResponse.Song> = suspendCancellableCoroutine { cont ->
        ApiManager(context).searchSongs(query, 0, limit, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val parsed = runCatching { gson.fromJson(response, SongSearch::class.java) }.getOrNull()
                val songs = parsed?.data?.results?.filterNotNull().orEmpty()
                if (cont.isActive) cont.resume(songs)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (cont.isActive) cont.resume(emptyList())
            }
        })
    }
}
