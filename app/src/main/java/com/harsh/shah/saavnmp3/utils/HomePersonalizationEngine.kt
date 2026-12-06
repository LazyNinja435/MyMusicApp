package com.harsh.shah.saavnmp3.utils

import com.harsh.shah.saavnmp3.records.SongResponse
import com.harsh.shah.saavnmp3.records.sharedpref.SavedLibraries

data class TasteProfile(
    val seeds: List<TasteSeed>,
    val topArtists: List<String>,
    val hasLikedSongs: Boolean,
    val hasLibrarySongs: Boolean,
    val hasRecentSongs: Boolean,
    val fingerprint: String
)

object HomePersonalizationEngine {
    const val HOME_RECS_TTL_MS = 2 * 60 * 60 * 1000L // 2 hours

    fun buildTasteProfile(
        liked: List<SavedLibraries.Library.Songs>,
        librarySongs: List<SavedLibraries.Library.Songs>,
        recent: List<SavedLibraries.Library.Songs>,
        dislikedIds: Set<String>,
        languageFilter: String,
        rotationSeed: Long = 0L
    ): TasteProfile {
        val validLiked = liked.filter { !it.id.isNullOrBlank() && it.id !in dislikedIds }
        val validLib = librarySongs.filter { !it.id.isNullOrBlank() && it.id !in dislikedIds }
        val validRecent = recent.filter { !it.id.isNullOrBlank() && it.id !in dislikedIds }

        val artistScores = LinkedHashMap<String, Double>()
        val scoredSongIds = HashSet<String>()
        fun addScores(list: List<SavedLibraries.Library.Songs>, weight: Double) {
            for (s in list) {
                val id = s.id?.takeIf(String::isNotBlank) ?: continue
                if (!scoredSongIds.add(id)) continue
                val artist = SuperMixEngine.extractPrimaryArtist(s.description)
                if (artist.isNotEmpty()) {
                    artistScores[artist] = (artistScores[artist] ?: 0.0) + weight
                }
            }
        }
        addScores(validLiked, SeedSource.LIKED.weight)
        addScores(validLib, SeedSource.LIBRARY.weight)
        addScores(validRecent, SeedSource.RECENT.weight)

        val topArtists = artistScores.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(5)

        val seeds = SuperMixEngine.selectDiverseSeeds(
            liked = validLiked,
            librarySongs = validLib,
            recent = validRecent,
            dislikedIds = dislikedIds,
            maxSeeds = 4,
            rotationSeed = rotationSeed
        )

        val fingerprint = SuperMixEngine.computeTasteFingerprint(
            likedIds = validLiked.mapNotNull { it.id },
            librarySongIds = validLib.mapNotNull { it.id },
            dislikedIds = dislikedIds,
            languageFilter = languageFilter
        )

        return TasteProfile(
            seeds = seeds,
            topArtists = topArtists,
            hasLikedSongs = validLiked.isNotEmpty(),
            hasLibrarySongs = validLib.isNotEmpty(),
            hasRecentSongs = validRecent.isNotEmpty(),
            fingerprint = fingerprint
        )
    }

    fun mergeAndRankRecommendations(
        candidateGroups: List<List<SongResponse.Song>>,
        excludedIds: Set<String>,
        knownSeedIds: Set<String>,
        allowExplicit: Boolean,
        limit: Int = 18
    ): List<SongResponse.Song> {
        if (limit <= 0 || candidateGroups.isEmpty()) return emptyList()

        val seenIds = (excludedIds + knownSeedIds).toMutableSet()
        val filteredGroups = candidateGroups.map { group ->
            group.filter { song ->
                val id = song.id?.takeIf(String::isNotBlank) ?: return@filter false
                if (id in seenIds) return@filter false
                if (!allowExplicit && song.explicitContent) return@filter false
                true
            }
        }.filter { it.isNotEmpty() }

        val seenTitles = HashSet<String>()
        val roundRobin = ArrayList<SongResponse.Song>()

        val maxLen = filteredGroups.maxOfOrNull { it.size } ?: 0
        for (rank in 0 until maxLen) {
            for (group in filteredGroups) {
                val song = group.getOrNull(rank) ?: continue
                val id = song.id?.takeIf(String::isNotBlank) ?: continue
                if (id in seenIds) continue
                val titleKey = recommendationTitleKey(song.name())
                if (titleKey.isNotEmpty() && titleKey in seenTitles) continue

                seenIds.add(id)
                if (titleKey.isNotEmpty()) seenTitles.add(titleKey)
                roundRobin.add(song)
            }
        }

        return spaceByPrimaryArtist(roundRobin).take(limit)
    }

    private fun primaryArtistName(song: SongResponse.Song): String {
        val raw = song.artists?.primary?.firstOrNull()?.name()
            ?: song.artists?.all?.firstOrNull()?.name()
        return raw?.trim().orEmpty().lowercase()
    }

    private fun spaceByPrimaryArtist(songs: List<SongResponse.Song>): List<SongResponse.Song> {
        if (songs.size <= 2) return songs
        val remaining = songs.toMutableList()
        val ordered = ArrayList<SongResponse.Song>(songs.size)
        var lastArtist = ""
        while (remaining.isNotEmpty()) {
            val idx = remaining.indexOfFirst {
                val a = primaryArtistName(it)
                a.isEmpty() || a != lastArtist
            }
            val chosen = if (idx >= 0) remaining.removeAt(idx) else remaining.removeAt(0)
            ordered.add(chosen)
            lastArtist = primaryArtistName(chosen)
        }
        return ordered
    }

    fun buildSectionHeader(profile: TasteProfile, languageFilter: String): Pair<String, String> {
        val artistsSummary = profile.topArtists.take(2).joinToString(", ")
        return when {
            profile.hasLikedSongs && profile.hasLibrarySongs -> {
                val sub = if (artistsSummary.isNotEmpty()) {
                    "Based on your likes & playlists • $artistsSummary"
                } else {
                    "Based on your likes & playlists"
                }
                "Quick Picks For You" to sub
            }
            profile.hasLikedSongs -> {
                val sub = if (artistsSummary.isNotEmpty()) {
                    "Because you liked $artistsSummary"
                } else {
                    "Based on your liked songs"
                }
                "From Your Favorites" to sub
            }
            profile.hasLibrarySongs -> {
                val sub = if (artistsSummary.isNotEmpty()) {
                    "Based on your saved playlists • $artistsSummary"
                } else {
                    "Based on your saved playlists"
                }
                "Inspired By Your Library" to sub
            }
            profile.hasRecentSongs -> {
                val sub = if (artistsSummary.isNotEmpty()) {
                    "Because you listened to $artistsSummary"
                } else {
                    "Based on your recent listening"
                }
                "Recommended For You" to sub
            }
            else -> {
                val sub = if (!languageFilter.equals("All", ignoreCase = true) && languageFilter.isNotBlank()) {
                    "Popular in $languageFilter"
                } else {
                    "Fresh picks for you"
                }
                "Quick Picks" to sub
            }
        }
    }

    fun trendingChartQueries(
        language: String,
        year: Int,
        timeBucket: Long = 0L
    ): Pair<List<String>, List<String>> {
        val lang = language.trim().ifEmpty { "All" }
        val offset = kotlin.math.abs(timeBucket).toInt()
        return when {
            lang.equals("All", ignoreCase = true) -> {
                val charts = listOf("India Superhits Top 50", "Trending Songs India $year", "Now Trending")
                val searches = listOf("Trending Today $year", "Bollywood Hits $year", "Latest Hits $year")
                listOf(charts[offset % charts.size], charts[(offset + 1) % charts.size]).distinct() to
                    listOf(searches[offset % searches.size], searches[(offset + 1) % searches.size]).distinct()
            }
            lang.equals("English", ignoreCase = true) -> {
                val charts = listOf("International India Superhits Top 50", "English Top 50", "English Trending")
                val searches = listOf("English Pop Hits $year", "English Trending $year")
                listOf(charts[offset % charts.size], charts[(offset + 1) % charts.size]).distinct() to searches
            }
            else -> {
                val charts = listOf("Top 50 $lang", "$lang Trending", "$lang Viral Hits")
                val searches = listOf("$lang Trending $year", "$lang Latest Hits")
                listOf(charts[offset % charts.size], charts[(offset + 1) % charts.size]).distinct() to searches
            }
        }
    }

    fun rankTrendingSongs(
        chartSongs: List<SongResponse.Song>,
        searchSongs: List<SongResponse.Song>,
        selectedLanguage: String,
        dislikedIds: Set<String>,
        allowExplicit: Boolean,
        limit: Int = 20
    ): List<SongResponse.Song> {
        if (limit <= 0) return emptyList()

        val seenIds = HashSet<String>(dislikedIds)
        val seenTitles = HashSet<String>()

        fun dedupeAndFilter(input: List<SongResponse.Song>): List<SongResponse.Song> {
            val out = ArrayList<SongResponse.Song>()
            for (s in input) {
                val id = s.id?.takeIf(String::isNotBlank) ?: continue
                if (id in seenIds) continue
                if (!allowExplicit && s.explicitContent) continue
                val titleKey = recommendationTitleKey(s.name())
                if (titleKey.isNotEmpty() && titleKey in seenTitles) continue
                seenIds.add(id)
                if (titleKey.isNotEmpty()) seenTitles.add(titleKey)
                out.add(s)
            }
            return out
        }

        val lang = selectedLanguage.trim().ifEmpty { "All" }
        val cleanCharts = dedupeAndFilter(chartSongs)
        val cleanSearch = dedupeAndFilter(searchSongs).sortedByDescending { it.playCount ?: 0 }

        val ordered = if (lang.equals("All", ignoreCase = true)) {
            cleanCharts + cleanSearch
        } else {
            val chartMatching = cleanCharts.filter { it.language.equals(lang, ignoreCase = true) }
            val chartOther = cleanCharts.filterNot { it.language.equals(lang, ignoreCase = true) }
            val searchMatching = cleanSearch.filter { it.language.equals(lang, ignoreCase = true) }
            val searchOther = cleanSearch.filterNot { it.language.equals(lang, ignoreCase = true) }
            chartMatching + searchMatching + chartOther + searchOther
        }

        return ordered.take(limit)
    }
}
