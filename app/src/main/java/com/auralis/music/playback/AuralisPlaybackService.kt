package com.auralis.music.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.auralis.music.MainActivity
import com.auralis.music.R

/**
 * Dedicated foreground MediaSessionService owning the single ExoPlayer instance.
 * Restores persisted queue/preferences without auto-playing, persists playback updates,
 * handles audio focus, becoming-noisy events, notifications, and lifecycle cleanup.
 */
@OptIn(UnstableApi::class)
class AuralisPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var playerListener: Player.Listener? = null
    private lateinit var stateStore: PlaybackStateStore
    private val persistHandler = Handler(Looper.getMainLooper())
    private var hasUserMutatedQueue = false

    private val periodicPersistRunnable = object : Runnable {
        override fun run() {
            val player = mediaSession?.player
            if (player != null && player.isPlaying) {
                persistCurrentState(player)
                persistHandler.postDelayed(this, PERIODIC_PERSIST_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(SharedPreferencesKeyValueStore(applicationContext))

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        restorePersistedPlayback(player)

        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY
                    )
                ) {
                    if (player.mediaItemCount > 0) {
                        hasUserMutatedQueue = true
                        persistCurrentState(player)
                    } else if (hasUserMutatedQueue) {
                        persistCurrentState(player)
                    } else {
                        stateStore.savePreferences(
                            shuffleEnabled = player.shuffleModeEnabled,
                            repeatMode = player.repeatMode.toRepeatOption()
                        )
                    }
                }
                if (player.isPlaying) {
                    startPeriodicPersist()
                } else {
                    stopPeriodicPersist()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                player.playWhenReady = false
                stopPeriodicPersist()
                persistCurrentState(player)
            }
        }
        playerListener = listener
        player.addListener(listener)

        val sessionActivityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            sessionActivityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivityPendingIntent)
            .build()

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(NOTIFICATION_ID)
            .setChannelId(CHANNEL_ID)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_playback_notification)
            }
        setMediaNotificationProvider(notificationProvider)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player != null) {
            persistCurrentState(player)
        }
        if (player == null ||
            !player.playWhenReady ||
            player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        stopPeriodicPersist()
        persistHandler.removeCallbacksAndMessages(null)
        mediaSession?.run {
            persistCurrentState(player)
            playerListener?.let(player::removeListener)
            playerListener = null
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private fun restorePersistedPlayback(player: ExoPlayer) {
        val persisted = stateStore.load() ?: return
        val accessibleUris = persisted.queue
            .mapNotNull { item -> item.uri.takeIf(::isUriAccessible) }
            .toSet()

        val restore = PlaybackRestoreLogic.resolveRestore(
            persisted = persisted,
            accessibleUris = accessibleUris
        )

        player.shuffleModeEnabled = restore.shuffleEnabled
        player.repeatMode = restore.repeatMode.toMedia3RepeatMode()

        if (restore.hasPlayableQueue) {
            val mediaItems = restore.queue.map(::toMediaItem)
            player.setMediaItems(mediaItems, restore.currentIndex, restore.positionMs)
            // Never auto-start playback on fresh launch / service restart.
            player.playWhenReady = restore.autoPlay
            player.prepare()
            hasUserMutatedQueue = true
        }
    }

    private fun isUriAccessible(uriString: String): Boolean {
        if (!PlaybackRestoreLogic.isValidMediaUri(uriString)) return false
        return try {
            val uri = Uri.parse(uriString)
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun persistCurrentState(player: Player) {
        if (!hasUserMutatedQueue && player.mediaItemCount == 0) {
            stateStore.savePreferences(
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = player.repeatMode.toRepeatOption()
            )
            return
        }

        val count = player.mediaItemCount
        val currentIndex = if (count > 0) player.currentMediaItemIndex.coerceIn(0, count - 1) else -1
        val queue = buildList(count) {
            for (i in 0 until count) {
                val item = player.getMediaItemAt(i)
                val meta = item.mediaMetadata
                val uri = item.localConfiguration?.uri?.toString().orEmpty()
                if (uri.isBlank()) continue
                add(
                    PersistedQueueItem(
                        id = item.mediaId,
                        uri = uri,
                        title = meta.title?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown title",
                        artist = meta.artist?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown artist",
                        album = meta.albumTitle?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown album",
                        artworkUri = meta.artworkUri?.toString(),
                        mimeType = item.localConfiguration?.mimeType,
                        durationMs = if (i == currentIndex && player.duration > 0L) player.duration else 0L
                    )
                )
            }
        }
        val activeItem = queue.getOrNull(currentIndex)
        stateStore.save(
            PersistedPlaybackState(
                lastTrackId = activeItem?.id,
                lastTrackUri = activeItem?.uri,
                queue = queue,
                currentIndex = if (activeItem != null) currentIndex else -1,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = player.repeatMode.toRepeatOption(),
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    private fun toMediaItem(item: PersistedQueueItem): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(item.title)
            .setArtist(item.artist)
            .setAlbumTitle(item.album)
            .setArtworkUri(item.artworkUri?.let(Uri::parse))
            .build()

        return MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(item.uri)
            .setMimeType(item.mimeType)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun startPeriodicPersist() {
        persistHandler.removeCallbacks(periodicPersistRunnable)
        persistHandler.postDelayed(periodicPersistRunnable, PERIODIC_PERSIST_INTERVAL_MS)
    }

    private fun stopPeriodicPersist() {
        persistHandler.removeCallbacks(periodicPersistRunnable)
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "auralis_media_playback"
        private const val PERIODIC_PERSIST_INTERVAL_MS = 5_000L
    }
}

internal fun Int.toRepeatOption(): RepeatModeOption = when (this) {
    Player.REPEAT_MODE_ALL -> RepeatModeOption.All
    Player.REPEAT_MODE_ONE -> RepeatModeOption.One
    else -> RepeatModeOption.Off
}

internal fun RepeatModeOption.toMedia3RepeatMode(): Int = when (this) {
    RepeatModeOption.Off -> Player.REPEAT_MODE_OFF
    RepeatModeOption.All -> Player.REPEAT_MODE_ALL
    RepeatModeOption.One -> Player.REPEAT_MODE_ONE
}
