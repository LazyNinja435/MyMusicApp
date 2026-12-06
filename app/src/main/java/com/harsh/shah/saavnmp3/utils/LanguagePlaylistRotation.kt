package com.harsh.shah.saavnmp3.utils

import com.harsh.shah.saavnmp3.records.PlaylistsSearch

object LanguagePlaylistRotation {
    const val REFRESH_INTERVAL_MS = 6 * 60 * 60 * 1000L // 6 hours

    private val chartKeywords = listOf(
        "top 50", "trending", "viral", "superhits", "latest", "new", "2026", "2025"
    )

    fun currentTimeBucket(nowMillis: Long): Long = nowMillis / REFRESH_INTERVAL_MS

    fun selectQueriesForWindow(
        language: String,
        nowMillis: Long,
        year: Int,
        forceRotateOffset: Int = 0
    ): List<String> {
        val bucket = ((nowMillis / REFRESH_INTERVAL_MS) + forceRotateOffset).let {
            if (it < 0L) 0L else it
        }
        val lang = language.trim().ifEmpty { "All" }

        val chartsPool: List<String>
        val freshPool: List<String>
        val editorialPool: List<String>

        when {
            lang.equals("All", ignoreCase = true) -> {
                chartsPool = listOf(
                    "India Superhits Top 50",
                    "Trending Songs India $year",
                    "Now Trending",
                    "Viral Hits India"
                )
                freshPool = listOf(
                    "Latest Hits $year",
                    "New Releases India",
                    "Trending Hits $year"
                )
                editorialPool = listOf(
                    "Bollywood Party Hits",
                    "Romantic Hits $year",
                    "Chill Vibes",
                    "Top English Pop Hits",
                    "Workout Hits",
                    "Lo-Fi Chill"
                )
            }
            lang.equals("English", ignoreCase = true) -> {
                chartsPool = listOf(
                    "International India Superhits Top 50",
                    "English Top 50",
                    "English Trending",
                    "Global Top 50"
                )
                freshPool = listOf(
                    "English Hits $year",
                    "Latest English Pop",
                    "New English Releases"
                )
                editorialPool = listOf(
                    "English Pop Hits",
                    "English Workout",
                    "English Chill",
                    "English Party",
                    "English Romance"
                )
            }
            else -> {
                chartsPool = listOf(
                    "Top 50 $lang",
                    "$lang Trending",
                    "$lang Viral Hits",
                    "$lang Superhits"
                )
                freshPool = listOf(
                    "Latest $lang $year",
                    "$lang Hits $year",
                    "New $lang Songs"
                )
                editorialPool = listOf(
                    "Best of $lang",
                    "$lang Romantic Hits",
                    "$lang Party Hits",
                    "$lang Chill",
                    "$lang Classic Hits"
                )
            }
        }

        val candidates = listOf(
            chartsPool[(bucket % chartsPool.size).toInt()],
            freshPool[(bucket % freshPool.size).toInt()],
            editorialPool[(bucket % editorialPool.size).toInt()]
        )
        return candidates.distinct()
    }

    fun rankAndFilterPlaylists(
        candidates: List<PlaylistsSearch.Data.Results?>,
        selectedLanguage: String,
        allowExplicit: Boolean,
        timeBucket: Long = 0L,
        limit: Int = 12
    ): List<PlaylistsSearch.Data.Results> {
        val nonNull = candidates.filterNotNull().filter { !it.id.isNullOrBlank() }
        if (nonNull.isEmpty()) return emptyList()

        val hasNonEmpty = nonNull.any { it.songCount > 0 }
        val filtered = nonNull.filter { playlist ->
            (allowExplicit || !playlist.explicitContent) &&
                (!hasNonEmpty || playlist.songCount > 0)
        }

        val seenIds = HashSet<String>()
        val seenTitles = HashSet<String>()
        val deduped = ArrayList<PlaylistsSearch.Data.Results>()
        for (p in filtered) {
            val id = p.id?.trim() ?: continue
            val titleKey = recommendationTitleKey(p.name())
            if (id in seenIds || (titleKey.isNotEmpty() && titleKey in seenTitles)) continue
            seenIds.add(id)
            if (titleKey.isNotEmpty()) seenTitles.add(titleKey)
            deduped.add(p)
        }

        val lang = selectedLanguage.trim().ifEmpty { "All" }

        fun score(playlist: PlaylistsSearch.Data.Results): Int {
            var s = 0
            val pLang = playlist.language.orEmpty()
            val pName = playlist.name()
            if (!lang.equals("All", ignoreCase = true)) {
                if (pLang.equals(lang, ignoreCase = true)) s += 100
                if (pName.contains(lang, ignoreCase = true)) s += 40
            }
            if (chartKeywords.any { kw -> pName.contains(kw, ignoreCase = true) }) {
                s += 30
            }
            if (playlist.songCount in 15..80) {
                s += 20
            } else if (playlist.songCount > 0) {
                s += 10
            }
            val idHash = playlist.id.hashCode()
            s += (idHash xor timeBucket.toInt()) and 0x0F
            return s
        }

        val scored = deduped.sortedByDescending { score(it) }
        if (lang.equals("All", ignoreCase = true)) {
            return scored.take(limit)
        }

        val matching = scored.filter { p ->
            p.language.equals(lang, ignoreCase = true) ||
                p.name().contains(lang, ignoreCase = true)
        }
        val others = scored.filterNot { it in matching }
        return (matching + others).take(limit)
    }

    fun isCacheFresh(
        updatedAtMillis: Long,
        nowMillis: Long,
        ttlMs: Long = REFRESH_INTERVAL_MS
    ): Boolean {
        val elapsed = nowMillis - updatedAtMillis
        return elapsed in 0 until ttlMs
    }
}
