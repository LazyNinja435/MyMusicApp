package com.harsh.shah.saavnmp3.utils

import androidx.test.core.app.ApplicationProvider
import com.harsh.shah.saavnmp3.records.sharedpref.SavedLibraries
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongReactionTest {

    private lateinit var prefs: SharedPreferenceManager

    @Before
    fun setUp() {
        SharedPreferenceManager.resetInstanceForTest()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        prefs = SharedPreferenceManager.getInstance(context)
    }

    @After
    fun tearDown() {
        SharedPreferenceManager.resetInstanceForTest()
    }

    @Test
    fun `liking and disliking are mutually exclusive and toggle cleanly`() {
        val song = SavedLibraries.Library.Songs("s_1", "Song One", "Artist One", "https://img/1.jpg")
        assertEquals(SongReaction.NONE, prefs.getSongReaction("s_1"))

        assertTrue(prefs.toggleLikedSong(song))
        assertEquals(SongReaction.LIKED, prefs.getSongReaction("s_1"))
        assertTrue(prefs.isSongLiked("s_1"))
        assertFalse(prefs.isSongDisliked("s_1"))
        assertEquals(1, prefs.getSavedLibraryDataById("user_liked_songs_library")?.songs?.size)

        // Disliking clears liked and removes from Liked Songs library
        assertTrue(prefs.toggleDislikedSong(song))
        assertEquals(SongReaction.DISLIKED, prefs.getSongReaction("s_1"))
        assertTrue(prefs.isSongDisliked("s_1"))
        assertFalse(prefs.isSongLiked("s_1"))
        assertTrue(prefs.getLikedSongs().isEmpty())
        assertTrue(prefs.getSavedLibraryDataById("user_liked_songs_library")?.songs.isNullOrEmpty())

        // Toggling dislike again clears it back to NONE
        assertFalse(prefs.toggleDislikedSong(song))
        assertEquals(SongReaction.NONE, prefs.getSongReaction("s_1"))
        assertFalse(prefs.isSongDisliked("s_1"))
        assertFalse(prefs.isSongLiked("s_1"))
    }

    @Test
    fun `setSongReaction sets explicit liked, disliked, and none states`() {
        val song = SavedLibraries.Library.Songs("s_2", "Song Two", "Artist Two", "https://img/2.jpg")

        assertEquals(SongReaction.LIKED, prefs.setSongReaction(song, SongReaction.LIKED))
        assertTrue(prefs.isSongLiked("s_2"))
        assertFalse(prefs.isSongDisliked("s_2"))

        assertEquals(SongReaction.DISLIKED, prefs.setSongReaction(song, SongReaction.DISLIKED))
        assertFalse(prefs.isSongLiked("s_2"))
        assertTrue(prefs.isSongDisliked("s_2"))

        assertEquals(SongReaction.NONE, prefs.setSongReaction(song, SongReaction.NONE))
        assertFalse(prefs.isSongLiked("s_2"))
        assertFalse(prefs.isSongDisliked("s_2"))
    }

    @Test
    fun `getAllLibrarySongs aggregates songs from user playlists, YouTube imports, and saved library IDs without duplicates`() {
        val likedSong = SavedLibraries.Library.Songs("s_liked", "Liked", "Artist L", "https://img/l.jpg")
        prefs.toggleLikedSong(likedSong)

        val s1 = SavedLibraries.Library.Songs("s1", "Track 1", "Artist A", "https://img/1.jpg")
        val s2 = SavedLibraries.Library.Songs("s2", "Track 2", "Artist B", "https://img/2.jpg")
        val userLib = SavedLibraries.Library("lib_1", true, false, "My Mix", "", "", arrayListOf(s1, s2))

        val ytLibPlaceholder = SavedLibraries.Library("yt_import_1", true, false, "YT List", "", "", ArrayList())
        val s2Dup = SavedLibraries.Library.Songs("s2", "Track 2", "Artist B", "https://img/2.jpg")
        val s3 = SavedLibraries.Library.Songs("s3", "Track 3", "Artist C", "https://img/3.jpg")
        val ytLibFull = SavedLibraries.Library("yt_import_1", true, false, "YT List", "", "", arrayListOf(s2Dup, s3))

        prefs.addLibraryToSavedLibraries(userLib)
        prefs.addLibraryToSavedLibraries(ytLibPlaceholder)
        prefs.setSavedLibraryDataById("yt_import_1", ytLibFull)

        val aggregated = prefs.getAllLibrarySongs()
        assertEquals(listOf("s1", "s2", "s3"), aggregated.map { it.id })
    }

    @Test
    fun `backup export and restore preserves disliked songs alongside liked songs and playlists`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val liked = SavedLibraries.Library.Songs("s_like", "Liked Song", "Artist L", "https://img/l.jpg")
        val disliked = SavedLibraries.Library.Songs("s_dislike", "Disliked Song", "Artist D", "https://img/d.jpg")
        val userLib = SavedLibraries.Library("lib_backup", true, false, "Favorites Backup", "", "", arrayListOf(liked))

        prefs.addLibraryToSavedLibraries(userLib)
        prefs.toggleLikedSong(liked)
        prefs.toggleDislikedSong(disliked)

        val backupFile = File(context.cacheDir, "reaction_backup.json")
        if (backupFile.exists()) backupFile.delete()
        assertTrue(prefs.exportLibraryBackupToFile(backupFile))

        // Wipe DB entries to simulate reinstall/reset
        prefs.putJson("saved_libraries", null)
        prefs.putJson("user_liked_songs", null)
        prefs.putJson("user_disliked_songs", null)

        assertTrue(prefs.restoreLibraryBackupFromFileIfEmpty(backupFile))
        assertTrue(prefs.isSongLiked("s_like"))
        assertTrue(prefs.isSongDisliked("s_dislike"))
        assertEquals(setOf("s_dislike"), prefs.getDislikedSongIds())
    }

    @Test
    fun `clearCache preserves user liked songs, disliked songs, home_language_filter, and saved libraries while clearing home_ caches`() {
        val liked = SavedLibraries.Library.Songs("s_l", "Liked", "Artist L", "https://img/l.jpg")
        val disliked = SavedLibraries.Library.Songs("s_d", "Disliked", "Artist D", "https://img/d.jpg")
        val userLib = SavedLibraries.Library("custom_pl_1", true, false, "Roadtrip", "", "", arrayListOf(liked))

        prefs.addLibraryToSavedLibraries(userLib)
        prefs.setSavedLibraryDataById("custom_pl_1", userLib)
        prefs.toggleLikedSong(liked)
        prefs.toggleDislikedSong(disliked)
        prefs.homeLanguageFilter = "Telugu"
        prefs.putJson("home_super_mix_cache", "{\"dummy\":true}")
        prefs.putJson("home_playlists_lang_telugu", "{\"dummy\":true}")

        prefs.clearCacheDatabaseOnly()

        assertTrue(prefs.isSongLiked("s_l"))
        assertTrue(prefs.isSongDisliked("s_d"))
        assertEquals("Telugu", prefs.homeLanguageFilter)
        assertEquals("Roadtrip", prefs.getSavedLibraryDataById("custom_pl_1")?.name)
        assertNull(prefs.getJson("home_super_mix_cache"))
        assertNull(prefs.getJson("home_playlists_lang_telugu"))
    }
}
