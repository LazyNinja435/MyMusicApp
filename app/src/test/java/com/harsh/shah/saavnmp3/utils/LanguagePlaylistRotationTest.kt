package com.harsh.shah.saavnmp3.utils

import android.app.Application
import com.harsh.shah.saavnmp3.records.PlaylistsSearch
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
class LanguagePlaylistRotationTest {

    private fun playlist(
        id: String,
        name: String,
        language: String?,
        songCount: Int = 35,
        explicit: Boolean = false
    ) = PlaylistsSearch.Data.Results(
        id = id,
        name = name,
        type = "playlist",
        url = "https://example.com/$id",
        image = null,
        songCount = songCount,
        language = language,
        explicitContent = explicit
    )

    @Test
    fun `selectQueriesForWindow returns distinct queries for all 12 supported languages and rotates across 6h windows`() {
        val languages = listOf(
            "All", "Hindi", "English", "Punjabi", "Tamil", "Telugu",
            "Malayalam", "Kannada", "Bhojpuri", "Gujarati", "Marathi", "Bengali"
        )
        val t0 = 1_700_000_000_000L
        val tNextWindow = t0 + LanguagePlaylistRotation.REFRESH_INTERVAL_MS

        for (lang in languages) {
            val q0 = LanguagePlaylistRotation.selectQueriesForWindow(lang, t0, 2026, forceRotateOffset = 0)
            assertEquals("Expected 3 queries for $lang", 3, q0.size)
            assertEquals(3, q0.distinct().size)
            assertTrue(q0.all { it.isNotBlank() })

            val q1 = LanguagePlaylistRotation.selectQueriesForWindow(lang, tNextWindow, 2026, forceRotateOffset = 0)
            val qManual = LanguagePlaylistRotation.selectQueriesForWindow(lang, t0, 2026, forceRotateOffset = 1)
            assertNotEquals("Window rotation failed for $lang", q0, q1)
            assertNotEquals("Manual rotation failed for $lang", q0, qManual)
        }
    }

    @Test
    fun `rankAndFilterPlaylists prioritizes matching language playlists, removes empty duplicate and explicit items, and boosts charts`() {
        val candidates = listOf(
            playlist("empty_id", "Empty Songs", "telugu", songCount = 0),
            playlist("explicit_id", "Telugu Explicit Party", "telugu", songCount = 25, explicit = true),
            playlist("other_lang", "Hindi Bollywood Hits", "hindi", songCount = 50),
            playlist("telugu_old", "Telugu Acoustics", "telugu", songCount = 18),
            playlist("telugu_chart", "Telugu: India Superhits Top 50", "telugu", songCount = 50),
            playlist("telugu_trend", "Trending Telugu Songs", "telugu", songCount = 41),
            playlist("telugu_dup_title", "Trending Telugu Songs", "telugu", songCount = 41),
            playlist("telugu_trend", "Duplicate ID Copy", "telugu", songCount = 41)
        )

        val ranked = LanguagePlaylistRotation.rankAndFilterPlaylists(
            candidates = candidates,
            selectedLanguage = "Telugu",
            allowExplicit = false,
            timeBucket = 10L,
            limit = 10
        )

        val ids = ranked.map { it.id }
        assertFalse("empty_id" in ids)
        assertFalse("explicit_id" in ids)
        assertFalse("telugu_dup_title" in ids)
        assertEquals(ids.size, ids.distinct().size)

        // Matching Telugu playlists (4 distinct ->Wait: 3 valid unique Telugu + 1 Hindi!)
        assertTrue(ids.indexOf("telugu_chart") < ids.indexOf("telugu_old"))
        assertTrue(ids.indexOf("telugu_trend") < ids.indexOf("other_lang"))
    }

    @Test
    fun `rankAndFilterPlaylists falls back safely when fewer than 4 language-matched playlists exist`() {
        val candidates = listOf(
            playlist("kn_1", "Kannada Trending", "kannada", songCount = 25),
            playlist("hi_1", "India Top 50", "hindi", songCount = 50),
            playlist("ta_1", "Tamil Viral Hits", "tamil", songCount = 30),
            playlist("te_1", "Telugu Party", "telugu", songCount = 40),
            playlist("en_1", "Global Top 50", "english", songCount = 50)
        )

        val ranked = LanguagePlaylistRotation.rankAndFilterPlaylists(
            candidates = candidates,
            selectedLanguage = "Kannada",
            allowExplicit = true,
            limit = 6
        )

        assertEquals(5, ranked.size)
        assertEquals("kn_1", ranked.first().id)
    }

    @Test
    fun `isCacheFresh returns true within 6-hour interval and false once expired`() {
        val updatedAt = 1_000_000_000L
        assertTrue(LanguagePlaylistRotation.isCacheFresh(updatedAt, updatedAt + 1_000L))
        assertTrue(
            LanguagePlaylistRotation.isCacheFresh(
                updatedAt,
                updatedAt + LanguagePlaylistRotation.REFRESH_INTERVAL_MS - 1
            )
        )
        assertFalse(
            LanguagePlaylistRotation.isCacheFresh(
                updatedAt,
                updatedAt + LanguagePlaylistRotation.REFRESH_INTERVAL_MS
            )
        )
        assertFalse(LanguagePlaylistRotation.isCacheFresh(updatedAt, updatedAt - 100L))
    }
}
