package com.harsh.shah.saavnmp3.services

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Rating
import androidx.media3.common.ThumbRating
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.harsh.shah.saavnmp3.R
import com.harsh.shah.saavnmp3.activities.MainActivity
import com.harsh.shah.saavnmp3.automotive.AutoTrackItem
import com.harsh.shah.saavnmp3.automotive.MediaLibraryBrowser
import com.harsh.shah.saavnmp3.automotive.MediaLibraryRepository
import com.harsh.shah.saavnmp3.utils.MusicPlayerManager
import com.harsh.shah.saavnmp3.utils.QueueTrack
import com.harsh.shah.saavnmp3.utils.SharedPreferenceManager
import com.harsh.shah.saavnmp3.utils.SongReaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class MelotuneMediaLibraryService : MediaLibraryService() {

    companion object {
        private const val TAG = "MelotuneMediaService"

        const val CUSTOM_ACTION_LIKE = "com.harsh.shah.saavnmp3.ACTION_LIKE"
        const val CUSTOM_ACTION_DISLIKE = "com.harsh.shah.saavnmp3.ACTION_DISLIKE"
        val COMMAND_LIKE = SessionCommand(CUSTOM_ACTION_LIKE, Bundle.EMPTY)
        val COMMAND_DISLIKE = SessionCommand(CUSTOM_ACTION_DISLIKE, Bundle.EMPTY)

        @Volatile
        var isRunning: Boolean = false
            private set

        internal fun buildReactionCommandButtons(
            isLiked: Boolean,
            isDisliked: Boolean
        ): ImmutableList<CommandButton> {
            val dislikeButton = CommandButton.Builder(
                if (isDisliked) CommandButton.ICON_THUMB_DOWN_FILLED else CommandButton.ICON_THUMB_DOWN_UNFILLED
            )
                .setDisplayName(if (isDisliked) "Remove Dislike" else "Dislike")
                .setSessionCommand(COMMAND_DISLIKE)
                .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .setEnabled(true)
                .build()

            val likeButton = CommandButton.Builder(
                if (isLiked) CommandButton.ICON_THUMB_UP_FILLED else CommandButton.ICON_THUMB_UP_UNFILLED
            )
                .setDisplayName(if (isLiked) "Unlike" else "Like")
                .setSessionCommand(COMMAND_LIKE)
                .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .setEnabled(true)
                .build()

            return ImmutableList.of(dislikeButton, likeButton)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaLibrarySession: MediaLibrarySession? = null
    private lateinit var repository: MediaLibraryRepository
    private lateinit var browser: MediaLibraryBrowser
    private var lastSyncedReactionKey: String? = null
    internal var currentMediaButtonPreferences: ImmutableList<CommandButton> =
        buildReactionCommandButtons(isLiked = false, isDisliked = false)
        private set

    private val playbackListener = object : MusicPlayerManager.PlaybackListener {
        override fun onPlaybackStateUpdated() {
            serviceScope.launch {
                syncReactionButtons()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        MusicPlayerManager.init(applicationContext)

        repository = MediaLibraryRepository(applicationContext)
        browser = MediaLibraryBrowser(repository)

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(MusicPlayerManager.CHANNEL_ID_1)
            .setChannelName(R.string.app_name)
            .build().apply {
                setSmallIcon(R.drawable.headphone)
            }
        setMediaNotificationProvider(notificationProvider)

        val basePlayer = MusicPlayerManager.player
            ?: throw IllegalStateException("ExoPlayer failed to initialize")

        val forwardingPlayer = MelotuneForwardingPlayer(basePlayer)

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        syncReactionButtons(force = true)

        mediaLibrarySession = MediaLibrarySession.Builder(
            this,
            forwardingPlayer,
            MelotuneLibrarySessionCallback()
        )
            .setSessionActivity(sessionActivityIntent)
            .setMediaButtonPreferences(currentMediaButtonPreferences)
            .build()
            .also(::addSession)

        MusicPlayerManager.addPlaybackListener(playbackListener)
    }

    internal fun syncReactionButtons(force: Boolean = false) {
        val trackId = (MusicPlayerManager.currentlyPlayingTrackId ?: MusicPlayerManager.MUSIC_ID)
            ?.takeIf { it.isNotBlank() }
        val reaction = if (trackId != null) {
            SharedPreferenceManager.getInstance(applicationContext).getSongReaction(trackId)
        } else {
            SongReaction.NONE
        }
        val stateKey = "$trackId:$reaction"
        if (!force && stateKey == lastSyncedReactionKey) return
        lastSyncedReactionKey = stateKey
        currentMediaButtonPreferences = buildReactionCommandButtons(
            isLiked = reaction == SongReaction.LIKED,
            isDisliked = reaction == SongReaction.DISLIKED
        )
        mediaLibrarySession?.setMediaButtonPreferences(currentMediaButtonPreferences)
    }

    internal fun handleCustomReactionAction(action: String): Boolean {
        return when (action) {
            CUSTOM_ACTION_LIKE -> {
                MusicPlayerManager.toggleLikeCurrentSong(applicationContext)
                syncReactionButtons(force = true)
                true
            }
            CUSTOM_ACTION_DISLIKE -> {
                MusicPlayerManager.toggleDislikeCurrentSong(applicationContext, skipOnDislike = true)
                syncReactionButtons(force = true)
                true
            }
            else -> false
        }
    }

    internal fun handleRating(rating: Rating): Boolean {
        val targetReaction = when (rating) {
            is ThumbRating -> when {
                !rating.isRated -> SongReaction.NONE
                rating.isThumbsUp -> SongReaction.LIKED
                else -> SongReaction.DISLIKED
            }
            is HeartRating -> if (rating.isHeart) SongReaction.LIKED else SongReaction.NONE
            else -> return false
        }
        MusicPlayerManager.setCurrentSongReaction(targetReaction, applicationContext, skipOnDislike = true)
        syncReactionButtons(force = true)
        return true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        val playInBackground = prefs.getBoolean("play_in_background", true)
        val player = MusicPlayerManager.player
        if (!playInBackground || player == null || !player.playWhenReady) {
            Log.d(TAG, "onTaskRemoved: stopping playback (playInBackground=$playInBackground)")
            try {
                MusicPlayerManager.stopPlayback()
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping player on task removed", e)
            }
            stopSelf()
        }
    }

    override fun onDestroy() {
        isRunning = false
        MusicPlayerManager.removePlaybackListener(playbackListener)
        mediaLibrarySession?.let {
            removeSession(it)
            it.release()
        }
        mediaLibrarySession = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private inner class MelotuneForwardingPlayer(player: Player) : ForwardingPlayer(player) {

        override fun getAvailableCommands(): Player.Commands {
            return super.getAvailableCommands().buildUpon()
                .add(COMMAND_PLAY_PAUSE)
                .add(COMMAND_SEEK_TO_NEXT)
                .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(COMMAND_SEEK_TO_PREVIOUS)
                .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .add(COMMAND_SET_SHUFFLE_MODE)
                .add(COMMAND_SET_REPEAT_MODE)
                .add(COMMAND_STOP)
                .build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            return when (command) {
                COMMAND_PLAY_PAUSE,
                COMMAND_SEEK_TO_NEXT,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                COMMAND_SET_SHUFFLE_MODE,
                COMMAND_SET_REPEAT_MODE,
                COMMAND_STOP -> true
                else -> super.isCommandAvailable(command)
            }
        }

        override fun hasNextMediaItem(): Boolean {
            if (MusicPlayerManager.hasNextQueuedTrack) return true
            if (repeatMode == REPEAT_MODE_ALL || repeatMode == REPEAT_MODE_ONE) return true
            return super.hasNextMediaItem()
        }

        override fun hasPreviousMediaItem(): Boolean {
            if (MusicPlayerManager.queueEntries.isNotEmpty() || currentPosition > 3000L) return true
            return super.hasPreviousMediaItem()
        }

        override fun seekToNext() {
            MusicPlayerManager.nextTrack()
        }

        override fun seekToNextMediaItem() {
            MusicPlayerManager.nextTrack()
        }

        override fun seekToPrevious() {
            MusicPlayerManager.prevTrack()
        }

        override fun seekToPreviousMediaItem() {
            MusicPlayerManager.prevTrack()
        }

        override fun play() {
            if (playbackState == STATE_IDLE) {
                if (!MusicPlayerManager.SONG_URL.isNullOrEmpty()) {
                    MusicPlayerManager.prepareMediaPlayer()
                    return
                } else if (!MusicPlayerManager.MUSIC_ID.isNullOrEmpty()) {
                    MusicPlayerManager.playTrack()
                    return
                }
            }
            super.play()
        }
    }

    private inner class MelotuneLibrarySessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(COMMAND_LIKE)
                .add(COMMAND_DISLIKE)
                .add(SessionCommand(SessionCommand.COMMAND_CODE_SESSION_SET_RATING))
                .build()
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(Player.COMMAND_SET_SHUFFLE_MODE)
                .add(Player.COMMAND_SET_REPEAT_MODE)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(playerCommands)
                .setMediaButtonPreferences(currentMediaButtonPreferences)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            return if (handleCustomReactionAction(customCommand.customAction)) {
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            } else {
                super.onCustomCommand(session, controller, customCommand, args)
            }
        }

        override fun onSetRating(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            rating: Rating
        ): ListenableFuture<SessionResult> {
            return if (handleRating(rating)) {
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            } else {
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            }
        }

        override fun onSetRating(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaId: String,
            rating: Rating
        ): ListenableFuture<SessionResult> {
            return if (handleRating(rating)) {
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            } else {
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
            }
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browserController: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            return Futures.immediateFuture(LibraryResult.ofItem(browser.getRootItem(), params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browserController: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                try {
                    val children = browser.getChildren(parentId, page, pageSize)
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(children), params))
                } catch (e: Exception) {
                    Log.e(TAG, "onGetChildren failed for $parentId", e)
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browserController: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val future = SettableFuture.create<LibraryResult<MediaItem>>()
            serviceScope.launch {
                try {
                    val item = browser.getItem(mediaId)
                    if (item != null) {
                        future.set(LibraryResult.ofItem(item, null))
                    } else {
                        future.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                    }
                } catch (e: Exception) {
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browserController: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val future = SettableFuture.create<LibraryResult<Void>>()
            serviceScope.launch {
                try {
                    val results = browser.search(query, 0, 25)
                    session.notifySearchResultChanged(browserController, query, results.size, params)
                    future.set(LibraryResult.ofVoid(params))
                } catch (e: Exception) {
                    Log.e(TAG, "onSearch failed for query=$query", e)
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browserController: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                try {
                    val results = browser.search(query, page, pageSize)
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(results), params))
                } catch (e: Exception) {
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = resolvePlayback {
            val requested = mediaItems.getOrNull(startIndex.coerceAtLeast(0))
                ?: throw IllegalArgumentException("No track selected")
            val query = requested.requestMetadata.searchQuery
            val (tracks, index) = if (!query.isNullOrBlank()) {
                repository.searchTracks(query) to 0
            } else {
                browser.resolveQueueForMediaItem(requested)
            }
            resolveQueue(tracks, index, startPositionMs)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = resolvePlayback {
            resolveQueue(repository.getRecentlyPlayed(), 0, C.TIME_UNSET)
        }

        private suspend fun resolveQueue(
            tracks: List<AutoTrackItem>,
            index: Int,
            startPositionMs: Long
        ): MediaSession.MediaItemsWithStartPosition {
            val selected = tracks.getOrNull(index)
                ?: throw IllegalArgumentException("No tracks available")
            val queueTracks = tracks.map { QueueTrack(it.localFilePath ?: it.id, it.title, it.artist, it.artworkUrl) }
            val item = MusicPlayerManager.resolveMediaItem(
                queueTracks[index].id, queueTracks, index, selected.takeIf { it.localFilePath != null }
            ) ?: throw IllegalArgumentException("No playable source for ${selected.id}")
            return MediaSession.MediaItemsWithStartPosition(listOf(item), 0, startPositionMs)
        }

        private fun resolvePlayback(
            block: suspend () -> MediaSession.MediaItemsWithStartPosition
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            val job = serviceScope.launch {
                try {
                    future.set(block())
                } catch (e: CancellationException) {
                    future.cancel(false)
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not resolve playback request", e)
                    future.setException(e)
                }
            }
            future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
            return future
        }
    }
}
