package com.harsh.shah.saavnmp3.utils

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.harsh.shah.saavnmp3.network.ApiManager
import com.harsh.shah.saavnmp3.network.utility.RequestNetwork
import com.harsh.shah.saavnmp3.records.PlaylistsSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.coroutines.resume

data class CachedLanguagePlaylists(
    val language: String,
    val playlists: List<PlaylistsSearch.Data.Results>,
    val updatedAtMillis: Long,
    val rotationOffset: Int
)

object DynamicPlaylistManager {
    private const val TAG = "DynamicPlaylistManager"
    private val gson = Gson()

    private fun cacheKey(language: String): String =
        "home_playlists_lang_${language.trim().lowercase().ifEmpty { "all" }}"

    fun getCachedPlaylists(context: Context, language: String): CachedLanguagePlaylists? {
        val prefs = SharedPreferenceManager.getInstance(context)
        val raw = prefs.getJson(cacheKey(language)) ?: return null
        return runCatching { gson.fromJson(raw, CachedLanguagePlaylists::class.java) }.getOrNull()
    }

    fun isLanguageExpired(
        context: Context,
        language: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val cached = getCachedPlaylists(context, language) ?: return true
        if (cached.playlists.isEmpty()) return true
        return !LanguagePlaylistRotation.isCacheFresh(cached.updatedAtMillis, nowMillis)
    }

    suspend fun getPopularPlaylistsForLanguage(
        context: Context,
        language: String,
        allowExplicit: Boolean,
        forceRefresh: Boolean = false
    ): Pair<List<PlaylistsSearch.Data.Results>, Long> = withContext(Dispatchers.IO) {
        val prefs = SharedPreferenceManager.getInstance(context)
        val cached = getCachedPlaylists(context, language)
        val now = System.currentTimeMillis()

        if (!forceRefresh &&
            cached != null &&
            cached.playlists.isNotEmpty() &&
            LanguagePlaylistRotation.isCacheFresh(cached.updatedAtMillis, now)
        ) {
            val filteredCached = LanguagePlaylistRotation.rankAndFilterPlaylists(
                candidates = cached.playlists,
                selectedLanguage = language,
                allowExplicit = allowExplicit,
                timeBucket = LanguagePlaylistRotation.currentTimeBucket(cached.updatedAtMillis),
                limit = 12
            )
            return@withContext filteredCached to cached.updatedAtMillis
        }

        val nextOffset = if (forceRefresh) (cached?.rotationOffset ?: 0) + 1 else (cached?.rotationOffset ?: 0)
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val queries = LanguagePlaylistRotation.selectQueriesForWindow(
            language = language,
            nowMillis = now,
            year = year,
            forceRotateOffset = nextOffset
        )

        val candidates = coroutineScope {
            queries.map { query ->
                async { searchPlaylistsAsync(context, query) }
            }.awaitAll().flatten()
        }

        val ranked = LanguagePlaylistRotation.rankAndFilterPlaylists(
            candidates = candidates,
            selectedLanguage = language,
            allowExplicit = allowExplicit,
            timeBucket = LanguagePlaylistRotation.currentTimeBucket(now) + nextOffset,
            limit = 12
        )

        if (ranked.isNotEmpty()) {
            val entry = CachedLanguagePlaylists(
                language = language,
                playlists = ranked,
                updatedAtMillis = now,
                rotationOffset = nextOffset
            )
            prefs.putJson(cacheKey(language), gson.toJson(entry))
            prefs.homePlaylistRecommended = PlaylistsSearch(
                success = true,
                data = PlaylistsSearch.Data(ranked.size, 0, ranked.toMutableList())
            )
            Log.d(TAG, "Refreshed ${ranked.size} playlists for language=$language via $queries")
            return@withContext ranked to now
        }

        // Graceful fallback to stale cache or last offline cache
        if (cached != null && cached.playlists.isNotEmpty()) {
            return@withContext cached.playlists to cached.updatedAtMillis
        }
        val legacyOffline = prefs.homePlaylistRecommended?.data?.results?.filterNotNull().orEmpty()
        return@withContext legacyOffline to (cached?.updatedAtMillis ?: 0L)
    }

    private suspend fun searchPlaylistsAsync(
        context: Context,
        query: String
    ): List<PlaylistsSearch.Data.Results> = suspendCancellableCoroutine { cont ->
        ApiManager(context).searchPlaylists(query, 0, 10, object : RequestNetwork.RequestListener {
            override fun onResponse(tag: String?, response: String?, responseHeaders: HashMap<String?, Any?>?) {
                val parsed = runCatching { gson.fromJson(response, PlaylistsSearch::class.java) }.getOrNull()
                val items = parsed?.data?.results?.filterNotNull().orEmpty()
                if (cont.isActive) cont.resume(items)
            }

            override fun onErrorResponse(tag: String?, message: String?) {
                if (cont.isActive) cont.resume(emptyList())
            }
        })
    }
}
