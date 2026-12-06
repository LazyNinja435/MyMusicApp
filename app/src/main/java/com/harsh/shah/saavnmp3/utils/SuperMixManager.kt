package com.harsh.shah.saavnmp3.utils

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.harsh.shah.saavnmp3.activities.SettingsActivity
import com.harsh.shah.saavnmp3.network.ApiManager
import com.harsh.shah.saavnmp3.network.utility.RequestNetwork
import com.harsh.shah.saavnmp3.records.PlaylistsSearch
import com.harsh.shah.saavnmp3.records.PlaylistSearch
import com.harsh.shah.saavnmp3.records.SongResponse
import com.harsh.shah.saavnmp3.records.SongSearch
import com.harsh.shah.saavnmp3.records.sharedpref.SavedLibraries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.coroutines.resume

fun SuperMixTrack.toQueueTrack(): QueueTrack = QueueTrack(id, title, artist, artworkUrl)

fun SuperMixTrack.toLibrarySong(): SavedLibraries.Library.Songs =
    SavedLibraries.Library.Songs(id, title, artist, artworkUrl)

object SuperMixManager {
    private const val TAG = "SuperMixManager"
    private const val KEY_SUPER_MIX_CACHE = "home_super_mix_cache"
    private val gson = Gson()

    internal var coldStartTrendingFetcher: (suspend (Context, String, Boolean) -> List<SongResponse.Song>)? = null

    fun getCachedSuperMix(context: Context): SuperMixResult? {
        val prefs = SharedPreferenceManager.getInstance(context)
        val raw = prefs.getJson(KEY_SUPER_MIX_CACHE) ?: return null
        return runCatching { gson.fromJson(raw, SuperMixResult::class.java) }.getOrNull()
    }

    fun removeTrackFromCachedSuperMix(context: Context, songId: String) {
        if (songId.isBlank()) return
        val cached = getCachedSuperMix(context) ?: return
        val filtered = cached.tracks.filterNot { it.id == songId }
        if (filtered.size == cached.tracks.size) return
        val prefs = SharedPreferenceManager.getInstance(context)
        val updated = cached.copy(
            tracks = filtered,
            subtitle = SuperMixEngine.buildSubtitle(filtered),
            coverUrls = filtered.mapNotNull { it.artworkUrl?.takeIf(String::isNotBlank) }.distinct().take(4),
            tasteFingerprint = computeCurrentFingerprint(prefs)
        )
        prefs.putJson(KEY_SUPER_MIX_CACHE, gson.toJson(updated))
    }

    private fun computeCurrentFingerprint(prefs: SharedPreferenceManager): String {
        val likedIds = prefs.getLikedSongs().mapNotNull { it.id }
        val libIds = prefs.getAllLibrarySongs().mapNotNull { it.id }
        val dislikedIds = prefs.getDislikedSongIds()
        return SuperMixEngine.computeTasteFingerprint(likedIds, libIds, dislikedIds, prefs.homeLanguageFilter)
    }

    suspend fun getOrBuildSuperMix(context: Context, forceRefresh: Boolean = false): SuperMixResult =
        withContext(Dispatchers.IO) {
            val prefs = SharedPreferenceManager.getInstance(context)
            val liked = prefs.getLikedSongs()
            val librarySongs = prefs.getAllLibrarySongs()
            val recent = prefs.getRecentlyPlayed()
            val dislikedIds = prefs.getDislikedSongIds()
            val language = prefs.homeLanguageFilter
            val allowExplicit = SettingsActivity.SettingsSharedPrefManager(context).explicit

            val now = System.currentTimeMillis()
            val fingerprint = SuperMixEngine.computeTasteFingerprint(
                likedIds = liked.mapNotNull { it.id },
                librarySongIds = librarySongs.mapNotNull { it.id },
                dislikedIds = dislikedIds,
                languageFilter = language
            )

            if (!forceRefresh) {
                val cached = getCachedSuperMix(context)
                if (SuperMixEngine.isCacheValid(cached, fingerprint, now)) {
                    return@withContext cached!!
                }
            }

            val rotationSeed = if (forceRefresh) now else now / SuperMixEngine.DEFAULT_TTL_MS
            val seeds = SuperMixEngine.selectDiverseSeeds(
                liked = liked,
                librarySongs = librarySongs,
                recent = recent,
                dislikedIds = dislikedIds,
                maxSeeds = 5,
                rotationSeed = rotationSeed
            )

            val onlineSeedIds = seeds.mapNotNull { it.song.id }
                .filterNot { it.startsWith("/") || it.startsWith("file:") || it.startsWith("http") }

            val suggestionTracks = coroutineScope {
                onlineSeedIds.map { seedId ->
                    async { fetchSuggestionsForSong(context, seedId, limit = 15) }
                }.awaitAll().flatten()
            }

            val fallbackTrending = if (onlineSeedIds.isEmpty() || suggestionTracks.size < 12) {
                val fetcher = coldStartTrendingFetcher ?: ::defaultFetchTrendingSongs
                val trending = fetcher(context, language, allowExplicit)
                val extraSeedId = trending.firstOrNull()?.id
                val extraSuggestions = if (!extraSeedId.isNullOrBlank() && extraSeedId !in onlineSeedIds) {
                    fetchSuggestionsForSong(context, extraSeedId, limit = 15)
                } else emptyList()
                trending + extraSuggestions
            } else {
                emptyList()
            }

            val familiarCandidates = buildFamiliarCandidates(liked, librarySongs, recent)
            val discoveryCandidates = (suggestionTracks + fallbackTrending).mapNotNull { it.toSuperMixTrack(isFamiliar = false) }

            val mixTracks = SuperMixEngine.buildSuperMix(
                familiarCandidates = familiarCandidates,
                discoveryCandidates = discoveryCandidates,
                dislikedIds = dislikedIds,
                allowExplicit = allowExplicit,
                targetSize = SuperMixEngine.DEFAULT_TARGET_SIZE,
                familiarRatio = 0.4f,
                rotationSeed = rotationSeed
            )

            val subtitle = SuperMixEngine.buildSubtitle(mixTracks)
            val coverUrls = mixTracks.mapNotNull { it.artworkUrl?.takeIf(String::isNotBlank) }.distinct().take(4)

            val result = SuperMixResult(
                id = SuperMixEngine.SUPER_MIX_ID,
                title = "My Super Mix",
                subtitle = subtitle,
                coverUrls = coverUrls,
                tracks = mixTracks,
                generatedAtMillis = now,
                tasteFingerprint = fingerprint
            )

            if (mixTracks.isNotEmpty()) {
                prefs.putJson(KEY_SUPER_MIX_CACHE, gson.toJson(result))
            }
            result
        }

    private fun buildFamiliarCandidates(
        liked: List<SavedLibraries.Library.Songs>,
        librarySongs: List<SavedLibraries.Library.Songs>,
        recent: List<SavedLibraries.Library.Songs>
    ): List<SuperMixTrack> {
        val all = liked + librarySongs + recent
        return all.mapNotNull { song ->
            val id = song.id?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            SuperMixTrack(
                id = id,
                title = song.title?.takeIf(String::isNotBlank) ?: "Unknown Track",
                artist = song.description?.takeIf(String::isNotBlank) ?: "Melotune",
                artworkUrl = song.image,
                isFamiliar = true
            )
        }
    }

    private fun SongResponse.Song.toSuperMixTrack(isFamiliar: Boolean): SuperMixTrack? {
        val songId = id?.takeIf(String::isNotBlank) ?: return null
        val artistName = artists?.primary?.mapNotNull { it?.name()?.takeIf(String::isNotBlank) }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
            ?: artists?.all?.mapNotNull { it?.name()?.takeIf(String::isNotBlank) }
                ?.takeIf { it.isNotEmpty() }
                ?.joinToString(", ")
            ?: "Melotune"
        return SuperMixTrack(
            id = songId,
            title = name(),
            artist = artistName,
            artworkUrl = image?.lastOrNull()?.url,
            isFamiliar = isFamiliar,
            language = language,
            explicit = explicitContent
        )
    }

    private suspend fun fetchSuggestionsForSong(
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

    private suspend fun defaultFetchTrendingSongs(
        context: Context,
        language: String,
        allowExplicit: Boolean
    ): List<SongResponse.Song> {
        return RecommendationManager.fetchTrendingSongsForLanguage(
            context = context,
            language = language,
            allowExplicit = allowExplicit,
            forceRefresh = false
        ).also {
            Log.d(TAG, "Fetched ${it.size} fallback trending songs for language=$language")
        }
    }
}
