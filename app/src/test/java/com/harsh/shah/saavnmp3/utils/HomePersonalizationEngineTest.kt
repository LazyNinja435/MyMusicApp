package com.harsh.shah.saavnmp3.utils

import android.app.Application
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.harsh.shah.saavnmp3.records.SongResponse
import com.harsh.shah.saavnmp3.records.sharedpref.SavedLibraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomePersonalizationEngineTest {

    private val gson = Gson()

    private fun libSong(id: String, title: String, artist: String) =
        SavedLibraries.Library.Songs(id, title, artist, "https://img/$id.jpg")

    private fun apiSong(
        id: String,
        title: String,
        artist: String,
        language: String = "hindi",
        playCount: Int = 100_000,
        explicit: Boolean = false
    ): SongResponse.Song {
        val artistObj = JsonObject().apply {
            addProperty("id", "art_${artist.lowercase()}")
            addProperty("name", artist)
        }
        val artistsObj = JsonObject().apply {
            add("primary", JsonArray().apply { add(artistObj) })
            add("all", JsonArray().apply { add(artistObj) })
        }
        val obj = JsonObject().apply {
            addProperty("id", id)
            addProperty("name", title)
            addProperty("language", language)
            addProperty("year", "2026")
            addProperty("playCount", playCount)
            addProperty("explicitContent", explicit)
            add("artists", artistsObj)
        }
        return gson.fromJson(obj, SongResponse.Song::class.java)
    }

    @Test
    fun `buildTasteProfile combines liked songs, library songs, and recent plays with weights and excludes disliked`() {
        val liked = listOf(
            libSong("l1", "Liked Track", "Arijit Singh"),
            libSong("bad_1", "Disliked Song", "Bad Artist")
        )
        val library = listOf(
            libSong("p1", "Playlist Track 1", "A.R. Rahman"),
            libSong("p2", "Playlist Track 2", "Pritam"),
            libSong("bad_1", "Disliked Copy", "Bad Artist")
        )
        val recent = listOf(
            libSong("r1", "Recent Track", "Anirudh"),
            libSong("p1", "Playlist Track 1", "A.R. Rahman")
        )

        val profile = HomePersonalizationEngine.buildTasteProfile(
            liked = liked,
            librarySongs = library,
            recent = recent,
            dislikedIds = setOf("bad_1"),
            languageFilter = "Hindi"
        )

        assertTrue(profile.hasLikedSongs)
        assertTrue(profile.hasLibrarySongs)
        assertTrue(profile.hasRecentSongs)
        assertFalse(profile.seeds.any { it.song.id == "bad_1" })
        assertFalse("Bad Artist" in profile.topArtists)
        assertEquals("Arijit Singh", profile.topArtists.first())
        assertTrue(profile.seeds.any { it.source == SeedSource.LIKED })
        assertTrue(profile.seeds.any { it.source == SeedSource.LIBRARY })
    }

    @Test
    fun `mergeAndRankRecommendations excludes disliked explicit seeds and duplicates while interleaving artists`() {
        val group1 = listOf(
            apiSong("seed_1", "Seed Song", "Artist A"),
            apiSong("disliked_1", "Skip Me", "Artist B"),
            apiSong("s1", "Rec 1", "Artist A"),
            apiSong("s2", "Rec 2", "Artist C"),
            apiSong("exp_1", "Explicit Hit", "Artist D", explicit = true)
        )
        val group2 = listOf(
            apiSong("s3", "Rec 3", "Artist B"),
            apiSong("s1_dup", "Rec 1 (From \"Movie\")", "Artist A"),
            apiSong("s4", "Rec 4", "Artist D"),
            apiSong("s5", "Rec 5", "Artist E")
        )

        val ranked = HomePersonalizationEngine.mergeAndRankRecommendations(
            candidateGroups = listOf(group1, group2),
            excludedIds = setOf("disliked_1"),
            knownSeedIds = setOf("seed_1"),
            allowExplicit = false,
            limit = 10
        )

        val ids = ranked.map { it.id }
        assertEquals(listOf("s1", "s3", "s2", "s4", "s5").toSet(), ids.toSet())
        assertFalse("seed_1" in ids)
        assertFalse("disliked_1" in ids)
        assertFalse("exp_1" in ids)
        assertFalse("s1_dup" in ids)
        for (i in 0 until ranked.lastIndex) {
            assertNotEquals(
                ranked[i].artists?.primary?.firstOrNull()?.name(),
                ranked[i + 1].artists?.primary?.firstOrNull()?.name()
            )
        }
    }

    @Test
    fun `buildSectionHeader explains recommendations dynamically across taste signals`() {
        val likedAndLib = TasteProfile(
            seeds = emptyList(),
            topArtists = listOf("Arijit Singh", "A.R. Rahman"),
            hasLikedSongs = true,
            hasLibrarySongs = true,
            hasRecentSongs = false,
            fingerprint = "fp1"
        )
        val (t1, s1) = HomePersonalizationEngine.buildSectionHeader(likedAndLib, "All")
        assertEquals("Quick Picks For You", t1)
        assertTrue(s1.contains("likes & playlists", ignoreCase = true))
        assertTrue(s1.contains("Arijit Singh"))

        val coldStart = TasteProfile(
            seeds = emptyList(),
            topArtists = emptyList(),
            hasLikedSongs = false,
            hasLibrarySongs = false,
            hasRecentSongs = false,
            fingerprint = "fp0"
        )
        val (t2, s2) = HomePersonalizationEngine.buildSectionHeader(coldStart, "Telugu")
        assertEquals("Quick Picks", t2)
        assertTrue(s2.contains("Telugu"))
    }

    @Test
    fun `trendingChartQueries returns chart and search queries per language`() {
        val (chartsAll, searchAll) = HomePersonalizationEngine.trendingChartQueries("All", 2026, 0L)
        assertTrue(chartsAll.isNotEmpty() && searchAll.isNotEmpty())
        assertTrue(chartsAll.any { it.contains("Top 50", ignoreCase = true) || it.contains("Trending", ignoreCase = true) })

        val (chartsTe, searchTe) = HomePersonalizationEngine.trendingChartQueries("Telugu", 2026, 0L)
        assertTrue(chartsTe.any { it.contains("Telugu", ignoreCase = true) })
        assertTrue(searchTe.any { it.contains("Telugu", ignoreCase = true) })
    }

    @Test
    fun `rankTrendingSongs prioritizes chart tracks matching language and filters dislikes explicit and duplicates`() {
        val chartSongs = listOf(
            apiSong("c1", "Telugu Chart 1", "Anirudh", language = "telugu"),
            apiSong("c_disliked", "Bad Chart Track", "Artist X", language = "telugu"),
            apiSong("c_exp", "Explicit Chart Track", "Artist Y", language = "telugu", explicit = true),
            apiSong("c_other_lang", "Hindi Chart Track", "Pritam", language = "hindi")
        )
        val searchSongs = listOf(
            apiSong("c1_dup", "Telugu Chart 1 (From \"OST\")", "Anirudh", language = "telugu", playCount = 9_000_000),
            apiSong("s_high", "Viral Telugu Song", "Devi Sri Prasad", language = "telugu", playCount = 5_000_000),
            apiSong("s_low", "Small Track", "Indie", language = "telugu", playCount = 2_000)
        )

        val ranked = HomePersonalizationEngine.rankTrendingSongs(
            chartSongs = chartSongs,
            searchSongs = searchSongs,
            selectedLanguage = "Telugu",
            dislikedIds = setOf("c_disliked"),
            allowExplicit = false,
            limit = 10
        )

        val ids = ranked.map { it.id }
        assertFalse("c_disliked" in ids)
        assertFalse("c_exp" in ids)
        assertFalse("c1_dup" in ids)
        assertEquals("c1", ids.first())
        assertTrue(ids.indexOf("s_high") < ids.indexOf("s_low"))
    }
}
