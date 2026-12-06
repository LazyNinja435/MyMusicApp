package com.harsh.shah.saavnmp3.services

import android.content.Intent
import androidx.media3.common.ThumbRating
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaLibraryService
import androidx.test.core.app.ApplicationProvider
import com.harsh.shah.saavnmp3.automotive.MediaLibraryBrowser
import com.harsh.shah.saavnmp3.automotive.MediaLibraryRepository
import com.harsh.shah.saavnmp3.importer.PlaylistImportRepository
import com.harsh.shah.saavnmp3.records.sharedpref.SavedLibraries
import com.harsh.shah.saavnmp3.utils.MusicPlayerManager
import com.harsh.shah.saavnmp3.utils.SharedPreferenceManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MelotuneMediaLibraryServiceTest {

    @Before
    fun setUp() {
        SharedPreferenceManager.resetInstanceForTest()
    }

    @After
    fun tearDown() {
        SharedPreferenceManager.resetInstanceForTest()
    }

    @Test
    fun `service binds as MediaLibraryService and exposes imported YouTube playlists`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        // Persist an imported YouTube playlist via PlaylistImportRepository
        val repo = PlaylistImportRepository(context)
        val saved = repo.saveImportedPlaylist(
            youtubePlaylistId = "PL_ROBO_12345",
            sourceUrl = "https://www.youtube.com/playlist?list=PL_ROBO_12345",
            playlistName = "Robolectric YT Playlist",
            coverImage = "https://example.com/cover.jpg",
            songs = listOf(
                SavedLibraries.Library.Songs("s101", "Song 101", "Artist 101", "https://example.com/101.jpg")
            )
        )
        assertTrue(SharedPreferenceManager.getInstance(context).isYouTubeImportedPlaylist(saved.id))

        // Verify MediaLibraryRepository + MediaLibraryBrowser expose it under Imported YouTube Playlists
        val autoRepo = MediaLibraryRepository(context)
        val browser = MediaLibraryBrowser(autoRepo)
        val ytPlaylists = browser.getChildren(MediaLibraryBrowser.NODE_YT_PLAYLISTS)
        assertTrue(ytPlaylists.any { it.mediaMetadata.title.toString() == "Robolectric YT Playlist" })

        val ytPlaylistNode = ytPlaylists.first { it.mediaMetadata.title.toString() == "Robolectric YT Playlist" }
        val tracks = browser.getChildren(ytPlaylistNode.mediaId)
        assertEquals(1, tracks.size)
        assertEquals("Song 101", tracks[0].mediaMetadata.title.toString())

        // Verify MelotuneMediaLibraryService creation, binding, and cleanup
        val controller = Robolectric.buildService(MelotuneMediaLibraryService::class.java)
        val service = controller.create().get()
        assertTrue(MelotuneMediaLibraryService.isRunning)
        assertNotNull(MusicPlayerManager.player)

        val binder = service.onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        assertNotNull(binder)

        controller.destroy()
        assertFalse(MelotuneMediaLibraryService.isRunning)
    }

    @Test
    fun `buildReactionCommandButtons reflects none, liked, and disliked icon states and secondary slots`() {
        val neutral = MelotuneMediaLibraryService.buildReactionCommandButtons(isLiked = false, isDisliked = false)
        assertEquals(2, neutral.size)
        assertEquals(CommandButton.ICON_THUMB_DOWN_UNFILLED, neutral[0].icon)
        assertEquals(MelotuneMediaLibraryService.COMMAND_DISLIKE, neutral[0].sessionCommand)
        assertTrue(neutral[0].slots.contains(CommandButton.SLOT_BACK_SECONDARY))
        assertEquals(CommandButton.ICON_THUMB_UP_UNFILLED, neutral[1].icon)
        assertEquals(MelotuneMediaLibraryService.COMMAND_LIKE, neutral[1].sessionCommand)
        assertTrue(neutral[1].slots.contains(CommandButton.SLOT_FORWARD_SECONDARY))

        val liked = MelotuneMediaLibraryService.buildReactionCommandButtons(isLiked = true, isDisliked = false)
        assertEquals(CommandButton.ICON_THUMB_DOWN_UNFILLED, liked[0].icon)
        assertEquals(CommandButton.ICON_THUMB_UP_FILLED, liked[1].icon)

        val disliked = MelotuneMediaLibraryService.buildReactionCommandButtons(isLiked = false, isDisliked = true)
        assertEquals(CommandButton.ICON_THUMB_DOWN_FILLED, disliked[0].icon)
        assertEquals(CommandButton.ICON_THUMB_UP_UNFILLED, disliked[1].icon)
    }

    @Test
    fun `custom like and dislike commands update SharedPreferenceManager and refresh session button preferences`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = SharedPreferenceManager.getInstance(context)
        MusicPlayerManager.setMusicDetails("https://example.com/art.jpg", "Auto Track", "Auto Artist", "track_aa_1")
        MusicPlayerManager.currentlyPlayingTrackId = "track_aa_1"

        val controller = Robolectric.buildService(MelotuneMediaLibraryService::class.java)
        val service = controller.create().get()

        try {
            assertTrue(service.handleCustomReactionAction(MelotuneMediaLibraryService.CUSTOM_ACTION_LIKE))
            assertTrue(prefs.isSongLiked("track_aa_1"))
            assertFalse(prefs.isSongDisliked("track_aa_1"))
            assertEquals(CommandButton.ICON_THUMB_UP_FILLED, service.currentMediaButtonPreferences[1].icon)
            assertEquals(CommandButton.ICON_THUMB_DOWN_UNFILLED, service.currentMediaButtonPreferences[0].icon)

            assertTrue(service.handleCustomReactionAction(MelotuneMediaLibraryService.CUSTOM_ACTION_DISLIKE))
            assertTrue(prefs.isSongDisliked("track_aa_1"))
            assertFalse(prefs.isSongLiked("track_aa_1"))
            assertEquals(CommandButton.ICON_THUMB_DOWN_FILLED, service.currentMediaButtonPreferences[0].icon)
            assertEquals(CommandButton.ICON_THUMB_UP_UNFILLED, service.currentMediaButtonPreferences[1].icon)

            assertTrue(service.handleRating(ThumbRating(true)))
            assertTrue(prefs.isSongLiked("track_aa_1"))
            assertFalse(prefs.isSongDisliked("track_aa_1"))
            assertEquals(CommandButton.ICON_THUMB_UP_FILLED, service.currentMediaButtonPreferences[1].icon)

            assertTrue(service.handleRating(ThumbRating()))
            assertFalse(prefs.isSongLiked("track_aa_1"))
            assertFalse(prefs.isSongDisliked("track_aa_1"))
        } finally {
            controller.destroy()
        }
    }
}
