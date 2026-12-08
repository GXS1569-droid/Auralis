package com.auralis.music

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Virtualizer
import android.media.audiofx.PresetReverb
import android.net.Uri
import android.util.Base64
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.exoplayer.ExoPlayer
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.Executors

@UnstableApi
class MusicPlaybackService : MediaLibraryService() {
    private var mediaLibrarySession: MediaLibrarySession? = null
    private val libraryExecutor = Executors.newSingleThreadExecutor()
    private val serviceHandler = Handler(Looper.getMainLooper())
    private var sleepTimerRunnable: Runnable? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null
    private var bassStrength = 0f
    private var virtualizerStrength = 0f
    private var reverbPreset = PresetReverb.PRESET_NONE.toInt()
    private var activeAudioSessionId: Int = 0
    private val parametricEq = ParametricEqAudioProcessor()
    private var eqGains = FloatArray(12)
    private var eqFrequencies = floatArrayOf(31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 6000f, 8000f, 12000f, 16000f)
    private var eqQs = FloatArray(12) { 1f }
    private var eqTypes = Array(12) { ParametricEqAudioProcessor.TYPE_PEAKING }
    private var eqEnabled = BooleanArray(12) { true }
    private var compressorStrength = 0f

    private val eqReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent ?: return
            message.getFloatArrayExtra(EXTRA_EQ_GAINS)?.let { eqGains = it.copyOf() }
            message.getFloatArrayExtra(EXTRA_EQ_QS)?.let { eqQs = it.copyOf() }
            message.getFloatArrayExtra(EXTRA_EQ_FREQUENCIES)?.let { eqFrequencies = it.copyOf() }
            message.getStringArrayExtra(EXTRA_EQ_TYPES)?.let { eqTypes = it }
            message.getBooleanArrayExtra(EXTRA_EQ_ENABLED)?.let { eqEnabled = it }
            if (message.hasExtra(EXTRA_COMPRESSOR_STRENGTH)) compressorStrength = message.getFloatExtra(EXTRA_COMPRESSOR_STRENGTH, compressorStrength)
            parametricEq.setParameters(eqGains, eqQs, eqTypes, eqEnabled, compressorStrength, eqFrequencies)
            if (message.hasExtra(EXTRA_BASS_STRENGTH)) bassStrength = message.getFloatExtra(EXTRA_BASS_STRENGTH, bassStrength)
            if (message.hasExtra(EXTRA_VIRTUALIZER_STRENGTH)) virtualizerStrength = message.getFloatExtra(EXTRA_VIRTUALIZER_STRENGTH, virtualizerStrength)
            if (message.hasExtra(EXTRA_REVERB_PRESET)) reverbPreset = message.getIntExtra(EXTRA_REVERB_PRESET, reverbPreset)
            applyEffects()
        }
    }

    private val sleepTimerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val minutes = intent?.getIntExtra(EXTRA_SLEEP_TIMER_MINUTES, 0)?.coerceIn(0, 180) ?: 0
            sleepTimerRunnable?.let(serviceHandler::removeCallbacks)
            sleepTimerRunnable = null
            val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
            if (minutes > 0) {
                val deadline = System.currentTimeMillis() + minutes * 60_000L
                preferences.edit().putLong("sleep_timer_deadline_ms", deadline).apply()
                scheduleSleepTimer(deadline)
            } else {
                sleepTimerRunnable?.let(serviceHandler::removeCallbacks)
                sleepTimerRunnable = null
                preferences.edit().remove("sleep_timer_deadline_ms").apply()
                sendBroadcast(Intent(ACTION_SLEEP_TIMER_FINISHED).setPackage(packageName))
            }
        }
    }

    private fun <T> submitLibraryTask(future: SettableFuture<T>, task: () -> Unit) {
        try {
            libraryExecutor.execute(task)
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            // A browser callback may race service teardown. Complete its future rather
            // than leaving the controller waiting forever after executor shutdown.
            future.setException(IllegalStateException("Media library service is shutting down.", error))
        }
    }

    private fun scheduleSleepTimer(deadlineMs: Long) {
        sleepTimerRunnable?.let(serviceHandler::removeCallbacks)
        val remainingMs = LibraryLogic.remainingSleepTimerMillis(deadlineMs, System.currentTimeMillis())
        val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
        if (remainingMs <= 0L) {
            mediaLibrarySession?.player?.pause()
            preferences.edit().remove("sleep_timer_deadline_ms").apply()
            sleepTimerRunnable = null
            sendBroadcast(Intent(ACTION_SLEEP_TIMER_FINISHED).setPackage(packageName))
            return
        }
        val task = Runnable {
            mediaLibrarySession?.player?.pause()
            preferences.edit().remove("sleep_timer_deadline_ms").apply()
            sleepTimerRunnable = null
            sendBroadcast(Intent(ACTION_SLEEP_TIMER_FINISHED).setPackage(packageName))
        }
        sleepTimerRunnable = task
        serviceHandler.postDelayed(task, remainingMs)
    }

    private fun restoreSleepTimer() {
        val deadline = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
            .getLong("sleep_timer_deadline_ms", 0L)
        if (deadline > 0L) scheduleSleepTimer(deadline)
    }

    private val visualizerBroadcastRunnable = object : Runnable {
        override fun run() {
            val player = mediaLibrarySession?.player
            if (player?.isPlaying == true) {
                sendBroadcast(
                    Intent(ACTION_VISUALIZER_UPDATE).setPackage(packageName)
                        .putExtra(EXTRA_VISUALIZER_LEVELS, parametricEq.visualizerLevels())
                )
            }
            serviceHandler.postDelayed(this, 100L)
        }
    }

    private val positionSaveRunnable = object : Runnable {
        override fun run() {
            persistPlaybackState()
            serviceHandler.postDelayed(this, 10_000L)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) { attachEffects(audioSessionId) }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            getSharedPreferences("auralis_preferences", MODE_PRIVATE).edit()
                .putBoolean("shuffle_enabled", shuffleModeEnabled).apply()
        }
        override fun onRepeatModeChanged(repeatMode: Int) {
            getSharedPreferences("auralis_preferences", MODE_PRIVATE).edit()
                .putInt("repeat_mode", repeatMode).apply()
        }
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            val safeSpeed = LibraryLogic.boundedPlaybackSpeed(playbackParameters.speed)
            getSharedPreferences("auralis_preferences", MODE_PRIVATE).edit()
                .putFloat("playback_speed", safeSpeed).apply()
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                // A completed queue should resume from the final track's beginning, not its ended position.
                persistPlaybackState(resetPosition = true)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            persistPlaybackState()
            getSharedPreferences("auralis_preferences", MODE_PRIVATE).edit().putBoolean("widget_is_playing", isPlaying).apply()
            refreshWidget()
            if (!isPlaying) {
                sendBroadcast(
                    Intent(ACTION_VISUALIZER_UPDATE).setPackage(packageName)
                        .putExtra(EXTRA_VISUALIZER_LEVELS, FloatArray(ParametricEqAudioProcessor.VISUALIZER_BANDS))
                )
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // Persist queue additions/removals immediately, not only on the periodic checkpoint.
            persistPlaybackState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            // A seek can otherwise be lost if Android stops the service before the next checkpoint.
            persistPlaybackState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val item = mediaItem
            if (item == null) {
                getSharedPreferences("auralis_preferences", MODE_PRIVATE).edit()
                    .remove("widget_track_title")
                    .apply()
                refreshWidget()
                return
            }
            val title = LibraryLogic.boundedWidgetTrackTitle(item.mediaMetadata.title?.toString())
            persistPlaybackState(resetPosition = true)
            val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
            val playCountKey = "track_play_count_${item.mediaId}"
            val storedRecentIds = preferences.getString("recent_track_ids", "").orEmpty()
            val recentIds = LibraryLogic.parseBoundedIdList(storedRecentIds, maximumItems = 500, maximumCharacters = 32_768)
            val updatedRecentIds = LibraryLogic.updatedRecentIds(item.mediaId, recentIds)
            preferences.edit()
                .putInt(playCountKey, (preferences.getInt(playCountKey, 0).toLong() + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                .putString("recent_track_ids", updatedRecentIds.joinToString(","))
                .putString("widget_track_title", title)
                .apply()
            refreshWidget()
        }
    }

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = MediaItem.Builder().setMediaId(ROOT_ID).setMediaMetadata(
                MediaMetadata.Builder().setTitle("AURALIS")
                    .setIsBrowsable(true).setIsPlayable(false).build()
            ).build()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val resultFuture = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            submitLibraryTask(resultFuture) {
                try {
                    if (!LibraryLogic.isSafeBrowserIdentifier(parentId)) {
                        resultFuture.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                        return@submitLibraryTask
                    }
                    // The root contains only fixed category entries; defer MediaStore scanning
                    // until a child branch actually needs track metadata.
                    val songs by lazy(LazyThreadSafetyMode.NONE) { queryLibraryItems() }
                    val children = when {
                        parentId == ROOT_ID -> listOf(
                            browsableItem(SONGS_ID, "Songs"),
                            browsableItem(ALBUMS_ID, "Albums"),
                            browsableItem(ARTISTS_ID, "Artists"),
                            browsableItem(GENRES_ID, "Genres"),
                            browsableItem(FOLDERS_ID, "Folders"),
                            browsableItem(PLAYLISTS_ID, "Playlists"),
                            browsableItem(FAVORITES_ID, "Favorites"),
                            browsableItem(RECENT_ID, "Recently played"),
                            browsableItem(MOST_PLAYED_ID, "Most played")
                        )
                        parentId == SONGS_ID -> songs
                        parentId == FAVORITES_ID -> {
                            val ids = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                                .getStringSet("favorite_track_ids", emptySet()) ?: emptySet()
                            val boundedIds = LibraryLogic.boundedPreferenceStrings(ids)
                            songs.filter { it.mediaId in boundedIds }
                        }
                        parentId == RECENT_ID -> {
                            val ids = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                                .getString("recent_track_ids", "").orEmpty()
                            val recentIds = LibraryLogic.parseBoundedIdList(ids)
                            val byId = songs.associateBy { it.mediaId }
                            LibraryLogic.orderedAvailableIds(recentIds, byId.keys).mapNotNull(byId::get)
                        }
                        parentId == MOST_PLAYED_ID -> {
                            val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                            val counts = songs.associate { item ->
                                item.mediaId to preferences.getInt("track_play_count_${item.mediaId}", 0)
                            }
                            val songsById = songs.associateBy { it.mediaId }
                            LibraryLogic.rankedMostPlayedIds(counts).mapNotNull(songsById::get)
                        }
                        parentId == PLAYLISTS_ID -> {
                            val names = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                                .getStringSet("playlist_names", emptySet()) ?: emptySet()
                            LibraryLogic.boundedPlaylistNames(names, maximumItems = 500)
                                .map { name -> browsableItem(playlistMediaId(name), name) }
                        }
                        parentId.startsWith(PLAYLIST_PREFIX) -> {
                            val requestedName = decodePlaylistMediaId(parentId)
                            val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                            val names = preferences.getStringSet("playlist_names", emptySet()) ?: emptySet()
                            val name = LibraryLogic.canonicalPlaylistName(requestedName, names)
                                ?: throw IllegalArgumentException("Playlist no longer exists.")
                            val ids = preferences.getStringSet("playlist_$name", emptySet()) ?: emptySet()
                            val boundedIds = LibraryLogic.boundedPreferenceStrings(ids)
                            songs.filter { it.mediaId in boundedIds }
                        }
                        parentId == FOLDERS_ID -> songs
                            .mapNotNull { item -> item.mediaMetadata.extras?.getString(EXTRA_FOLDER_PATH)?.takeIf(String::isNotBlank) }
                            .let { LibraryLogic.boundedFolderPaths(it) }
                            .filter(LibraryLogic::isSafeFolderPath)
                            .map { folder -> browsableItem(folderMediaId(folder), folder.trimEnd('/').substringAfterLast('/').ifBlank { "Music" }, folder) }
                        parentId.startsWith(FOLDER_PREFIX) -> {
                            val folder = decodeFolderMediaId(parentId)
                            songs.filter { it.mediaMetadata.extras?.getString(EXTRA_FOLDER_PATH) == folder }
                        }
                        parentId == ALBUMS_ID -> songs.groupBy { item ->
                            LibraryLogic.albumCollectionId(
                                item.mediaMetadata.extras?.getLong(EXTRA_ALBUM_ID) ?: 0L,
                                item.mediaMetadata.albumTitle?.toString(),
                                item.mediaMetadata.artist?.toString()
                            )
                        }.map { (albumId, tracks) ->
                            val first = tracks.first()
                            Triple(
                                albumId,
                                first.mediaMetadata.albumTitle?.toString().orEmpty().ifBlank { "Unknown album" },
                                first.mediaMetadata.artist?.toString()
                            )
                        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second }.thenBy { it.first })
                            .map { (albumId, album, artist) -> browsableItem(albumId, album, artist) }
                        parentId == ARTISTS_ID -> LibraryLogic.sortedCaseInsensitiveLabels(
                            songs.map { it.mediaMetadata.artist?.toString().orEmpty().ifBlank { "Unknown artist" } }
                        ).map { artist -> browsableItem("artist:$artist", artist) }
                        parentId == GENRES_ID -> LibraryLogic.sortedCaseInsensitiveLabels(
                            songs.map { it.mediaMetadata.genre?.toString().orEmpty().ifBlank { "Unknown genre" } }
                        ).map { genre -> browsableItem("genre:$genre", genre) }
                        parentId.startsWith("genre:") -> {
                            val genre = parentId.removePrefix("genre:")
                            songs.filter { it.mediaMetadata.genre?.toString().orEmpty().ifBlank { "Unknown genre" } == genre }
                        }
                        parentId.startsWith("album:") -> songs.filter { item ->
                            LibraryLogic.albumCollectionId(
                                item.mediaMetadata.extras?.getLong(EXTRA_ALBUM_ID) ?: 0L,
                                item.mediaMetadata.albumTitle?.toString(),
                                item.mediaMetadata.artist?.toString()
                            ) == parentId
                        }
                        parentId.startsWith("artist:") -> {
                            val artist = parentId.removePrefix("artist:")
                            songs.filter { it.mediaMetadata.artist?.toString().orEmpty().ifBlank { "Unknown artist" } == artist }
                        }
                        else -> emptyList()
                    }
                    val (start, end) = LibraryLogic.browserPageBounds(children.size, page, pageSize)
                    val pageItems = if (start < end) children.subList(start, end) else emptyList()
                    resultFuture.set(LibraryResult.ofItemList(ImmutableList.copyOf(pageItems), params))
                } catch (_: Exception) {
                    // Do not report a failed library query as a successful empty category:
                    // compatible browsers can distinguish a transient lookup failure.
                    resultFuture.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return resultFuture
        }

        @OptIn(UnstableApi::class)
        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val resultFuture = SettableFuture.create<LibraryResult<MediaItem>>()
            submitLibraryTask(resultFuture) {
                try {
                    val item = if (!LibraryLogic.isSafeBrowserIdentifier(mediaId)) null else when (mediaId) {
                        ROOT_ID -> browsableItem(ROOT_ID, "AURALIS")
                        SONGS_ID -> browsableItem(SONGS_ID, "Songs")
                        ALBUMS_ID -> browsableItem(ALBUMS_ID, "Albums")
                        ARTISTS_ID -> browsableItem(ARTISTS_ID, "Artists")
                        GENRES_ID -> browsableItem(GENRES_ID, "Genres")
                        FOLDERS_ID -> browsableItem(FOLDERS_ID, "Folders")
                        PLAYLISTS_ID -> browsableItem(PLAYLISTS_ID, "Playlists")
                        FAVORITES_ID -> browsableItem(FAVORITES_ID, "Favorites")
                        RECENT_ID -> browsableItem(RECENT_ID, "Recently played")
                        MOST_PLAYED_ID -> browsableItem(MOST_PLAYED_ID, "Most played")
                        else -> {
                            val songs = queryLibraryItems()
                            when {
                                mediaId.startsWith("album:") -> songs.firstOrNull { item ->
                                    LibraryLogic.albumCollectionId(
                                        item.mediaMetadata.extras?.getLong(EXTRA_ALBUM_ID) ?: 0L,
                                        item.mediaMetadata.albumTitle?.toString(),
                                        item.mediaMetadata.artist?.toString()
                                    ) == mediaId
                                }?.let { item ->
                                    browsableItem(
                                        mediaId,
                                        item.mediaMetadata.albumTitle?.toString().orEmpty().ifBlank { "Unknown album" },
                                        item.mediaMetadata.artist?.toString()
                                    )
                                }
                                mediaId.startsWith("artist:") -> {
                                    val artist = mediaId.removePrefix("artist:")
                                    artist.takeIf { candidate ->
                                        candidate.isNotBlank() && songs.any {
                                            it.mediaMetadata.artist?.toString().orEmpty().ifBlank { "Unknown artist" } == candidate
                                        }
                                    }?.let { browsableItem(mediaId, it) }
                                }
                                mediaId.startsWith("genre:") -> {
                                    val genre = mediaId.removePrefix("genre:")
                                    genre.takeIf { candidate ->
                                        candidate.isNotBlank() && songs.any {
                                            it.mediaMetadata.genre?.toString().orEmpty().ifBlank { "Unknown genre" } == candidate
                                        }
                                    }?.let { browsableItem(mediaId, it) }
                                }
                                mediaId.startsWith(FOLDER_PREFIX) -> {
                                    val folder = decodeFolderMediaId(mediaId)
                                    folder.takeIf { candidate ->
                                        songs.any { it.mediaMetadata.extras?.getString(EXTRA_FOLDER_PATH) == candidate }
                                    }?.let {
                                        browsableItem(mediaId, it.trimEnd('/').substringAfterLast('/').ifBlank { "Music" }, it)
                                    }
                                }
                                mediaId.startsWith(PLAYLIST_PREFIX) -> {
                                    val name = decodePlaylistMediaId(mediaId)
                                    val names = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                                        .getStringSet("playlist_names", emptySet()) ?: emptySet()
                                    LibraryLogic.canonicalPlaylistName(name, names)
                                        ?.let { browsableItem(mediaId, it) }
                                }
                                else -> songs.firstOrNull { it.mediaId == mediaId }
                            }
                        }
                    }
                    if (item != null) resultFuture.set(LibraryResult.ofItem(item, null))
                    else resultFuture.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                } catch (_: Exception) {
                    resultFuture.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return resultFuture
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val resultFuture = SettableFuture.create<LibraryResult<Void>>()
            submitLibraryTask(resultFuture) {
                // Always send a completion notification, including when the library query
                // fails. Media browsers otherwise may keep waiting for results indefinitely.
                val count = try {
                    queryLibraryItems().count { item ->
                        val metadata = item.mediaMetadata
                        LibraryLogic.matchesLibraryQuery(
                            query,
                            metadata.title?.toString(),
                            metadata.artist?.toString(),
                            metadata.albumTitle?.toString()
                        )
                    }
                } catch (_: Exception) {
                    0
                }
                try {
                    session.notifySearchResultChanged(browser, query, count, params)
                } catch (_: Exception) {
                    // The controller may have disconnected while the query was running.
                } finally {
                    resultFuture.set(LibraryResult.ofVoid())
                }
            }
            return resultFuture
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            val resultFuture = SettableFuture.create<List<MediaItem>>()
            submitLibraryTask(resultFuture) {
                try {
                    val libraryItems = queryLibraryItems()
                    val boundedRequests = mediaItems.take(LibraryLogic.safeBrowserRequestCount(mediaItems.size))
                    val resolvedItems = boundedRequests.mapNotNull { requested ->
                        val localConfiguration = requested.localConfiguration
                        if (localConfiguration != null) {
                            val uri = localConfiguration.uri
                            if (!LibraryLogic.isAllowedControllerMediaUri(
                                    uri.scheme,
                                    uri.authority,
                                    !uri.host.isNullOrBlank(),
                                    uri.path
                                )
                            ) {
                                null
                            } else if (uri.scheme.equals("content", ignoreCase = true)) {
                                // Rebuild MediaStore items from this app's library metadata;
                                // never trust controller-supplied title/artwork/extras for local tracks.
                                LibraryLogic.mediaStoreAudioItemId(uri.path)?.let { requestedId ->
                                    libraryItems.firstOrNull { it.mediaId == requestedId }
                                }
                            } else {
                                requested
                            }
                        } else {
                            libraryItems.firstOrNull { it.mediaId == requested.mediaId }
                        }
                    }
                    resultFuture.set(resolvedItems)
                } catch (error: Exception) {
                    // Do not turn a failed local-library lookup into a successful empty queue.
                    resultFuture.setException(error)
                }
            }
            return resultFuture
        }

        @OptIn(UnstableApi::class)
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val resultFuture = SettableFuture.create<MediaItemsWithStartPosition>()
            submitLibraryTask(resultFuture) {
                try {
                    val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
                    val libraryItems = queryLibraryItems()
                    val itemsById = libraryItems.associateBy { it.mediaId }
                    val savedQueueIds = LibraryLogic.parseBoundedIdList(
                        preferences.getString("last_queue_ids", "").orEmpty(),
                        maximumItems = 5_000,
                        maximumCharacters = 320_000
                    )
                    // Keep intentional repeated tracks, but discard stale IDs and cap corrupted/legacy queues.
                    val restoredQueue = LibraryLogic.availableQueueIds(savedQueueIds, itemsById.keys)
                        .mapNotNull { itemsById[it] }
                    val lastMediaId = preferences.getString("last_media_id", null)
                    val queue = if (restoredQueue.isNotEmpty() && restoredQueue.any { it.mediaId == lastMediaId }) {
                        restoredQueue
                    } else {
                        listOfNotNull(lastMediaId?.let { itemsById[it] })
                    }
                    // Prefer the saved index when it still identifies the active media ID;
                    // this preserves the exact occurrence when a queue intentionally repeats a track.
                    val startIndex = LibraryLogic.restoredQueueIndex(
                        queue.map { it.mediaId },
                        lastMediaId,
                        preferences.getInt("last_queue_index", 0)
                    )
                    if (queue.isEmpty()) {
                        resultFuture.setException(IllegalStateException("No previous track is available to resume."))
                    } else {
                        val safeStartIndex = startIndex.coerceIn(0, queue.lastIndex)
                        val lastPosition = if (isForPlayback) {
                            preferences.getLong("last_position_ms", 0L).coerceAtLeast(0L)
                        } else 0L
                        val resumeItems = if (isForPlayback) queue else listOf(queue[safeStartIndex])
                        val resumeIndex = if (isForPlayback) safeStartIndex else 0
                        val resume = MediaItemsWithStartPosition(resumeItems, resumeIndex, lastPosition)
                        // ExoPlayer is application-looper confined; this callback's library executor
                        // must not mutate player state directly.
                        val posted = serviceHandler.post {
                            try {
                                if (isForPlayback) {
                                    mediaSession.player.repeatMode = preferences.getInt(
                                        "repeat_mode", Player.REPEAT_MODE_OFF
                                    ).coerceIn(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL)
                                    mediaSession.player.shuffleModeEnabled =
                                        preferences.getBoolean("shuffle_enabled", false)
                                    mediaSession.player.playbackParameters = PlaybackParameters(
                                        LibraryLogic.boundedPlaybackSpeed(preferences.getFloat("playback_speed", 1f))
                                    )
                                }
                                resultFuture.set(resume)
                            } catch (error: Exception) {
                                resultFuture.setException(error)
                            }
                        }
                        if (!posted) {
                            resultFuture.setException(IllegalStateException("Playback service is shutting down."))
                        }
                    }
                } catch (error: Exception) {
                    resultFuture.setException(error)
                }
            }
            return resultFuture
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val resultFuture = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            submitLibraryTask(resultFuture) {
                try {
                    val matches = queryLibraryItems().filter { item ->
                        val metadata = item.mediaMetadata
                        LibraryLogic.matchesLibraryQuery(
                            query,
                            metadata.title?.toString(),
                            metadata.artist?.toString(),
                            metadata.albumTitle?.toString()
                        )
                    }
                    val (start, end) = LibraryLogic.browserPageBounds(matches.size, page, pageSize)
                    val pageItems = if (start < end) matches.subList(start, end) else emptyList()
                    resultFuture.set(LibraryResult.ofItemList(ImmutableList.copyOf(pageItems), params))
                } catch (_: Exception) {
                    // A failed MediaStore lookup is not a valid empty search result.
                    // Report the failure so browsers can distinguish it from no matches.
                    resultFuture.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return resultFuture
        }
    }

    private fun refreshWidget() {
        val manager = AppWidgetManager.getInstance(this)
        val component = ComponentName(this, AuralisWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)
        if (ids.isNotEmpty()) {
            sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .setComponent(component)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        }
    }

    private fun persistPlaybackState(resetPosition: Boolean = false) {
        val player = mediaLibrarySession?.player ?: return
        val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
        val currentId = player.currentMediaItem?.mediaId
        if (currentId.isNullOrBlank() || player.mediaItemCount == 0) {
            // Do not resurrect an old queue after the user explicitly clears playback.
            preferences.edit()
                .remove("last_media_id")
                .remove("last_queue_ids")
                .remove("last_queue_index")
                .remove("last_position_ms")
                .apply()
            return
        }
        val (savedQueueIds, savedQueueIndex) = LibraryLogic.boundedQueueSnapshot(
            queueSize = player.mediaItemCount,
            currentIndex = player.currentMediaItemIndex,
            maximum = 5_000,
            queueIdAt = { index -> player.getMediaItemAt(index).mediaId }
        )
        preferences.edit()
            .putString("last_media_id", currentId)
            .putString("last_queue_ids", savedQueueIds.joinToString(","))
            .putInt("last_queue_index", savedQueueIndex)
            .putLong(
                "last_position_ms",
                LibraryLogic.playbackResumePositionMs(
                    player.currentPosition,
                    resetPosition || player.playbackState == Player.STATE_ENDED
                )
            )
            .apply()
    }

    private fun browsableItem(mediaId: String, title: String, subtitle: String? = null): MediaItem =
        MediaItem.Builder().setMediaId(mediaId).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setArtist(subtitle)
                .setIsBrowsable(true).setIsPlayable(false).build()
        ).build()

    private fun folderMediaId(path: String): String =
        FOLDER_PREFIX + Base64.encodeToString(path.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun decodeFolderMediaId(mediaId: String): String {
        val payload = requireNotNull(LibraryLogic.boundedEncodedPayload(mediaId, FOLDER_PREFIX, 8_192)) {
            "Folder identifier is missing or too long."
        }
        val decoded = String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
        require(LibraryLogic.isSafeFolderPath(decoded)) { "Folder identifier contains an invalid path." }
        return decoded
    }

    private fun playlistMediaId(name: String): String =
        PLAYLIST_PREFIX + Base64.encodeToString(name.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun decodePlaylistMediaId(mediaId: String): String {
        val payload = requireNotNull(LibraryLogic.boundedEncodedPayload(mediaId, PLAYLIST_PREFIX, LibraryLogic.MAX_PLAYLIST_MEDIA_ID_PAYLOAD_LENGTH)) {
            "Playlist identifier is missing or too long."
        }
        return String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
            .takeIf { it.isNotBlank() && it.length <= 80 }
            ?: throw IllegalArgumentException("Playlist name is invalid.")
    }

    private fun queryLibraryItems(): List<MediaItem> {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return querySavedStreamItems()
        return try {
            val projection = arrayOf(
                android.provider.MediaStore.Audio.Media._ID,
                android.provider.MediaStore.Audio.Media.TITLE,
                android.provider.MediaStore.Audio.Media.ARTIST,
                android.provider.MediaStore.Audio.Media.ALBUM,
                android.provider.MediaStore.Audio.Media.ALBUM_ID,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) android.provider.MediaStore.Audio.Media.RELATIVE_PATH
                else android.provider.MediaStore.Audio.Media.DATA
            )
            val genresByAudioId = mutableMapOf<Long, String>()
            try {
                    contentResolver.query(
                        android.provider.MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                        arrayOf(android.provider.MediaStore.Audio.Genres._ID, android.provider.MediaStore.Audio.Genres.NAME),
                        null, null, android.provider.MediaStore.Audio.Genres.NAME
                    )?.use { genreCursor ->
                        val genreIdColumn = genreCursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Genres._ID)
                        val genreNameColumn = genreCursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Genres.NAME)
                        while (genreCursor.moveToNext()) {
                            val genreId = genreCursor.getLong(genreIdColumn)
                            val genreName = genreCursor.getString(genreNameColumn)?.takeIf(String::isNotBlank) ?: "Unknown genre"
                            val membersUri = android.provider.MediaStore.Audio.Genres.Members.getContentUri("external", genreId)
                            contentResolver.query(
                                membersUri,
                                arrayOf(android.provider.MediaStore.Audio.Genres.Members.AUDIO_ID),
                                null, null, null
                            )?.use { memberCursor ->
                                val audioIdColumn = memberCursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Genres.Members.AUDIO_ID)
                                while (memberCursor.moveToNext()) genresByAudioId[memberCursor.getLong(audioIdColumn)] = genreName
                            }
                        }
                    }
            } catch (_: Exception) {}
            val result = mutableListOf<MediaItem>()
            val preferences = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
            val audioCursor = requireNotNull(
                contentResolver.query(
                    android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    "${android.provider.MediaStore.Audio.Media.IS_MUSIC} != 0",
                    null,
                    "${android.provider.MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
                )
            ) { "MediaStore did not return an audio-library cursor." }
            audioCursor.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media._ID)
                val titleColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.TITLE)
                val artistColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.ARTIST)
                val albumColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.ALBUM)
                val albumIdColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.ALBUM_ID)
                val folderColumn = cursor.getColumnIndexOrThrow(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) android.provider.MediaStore.Audio.Media.RELATIVE_PATH
                    else android.provider.MediaStore.Audio.Media.DATA
                )
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val defaultTitle = cursor.getString(titleColumn)?.takeIf(String::isNotBlank) ?: "Unknown title"
                    val defaultArtist = cursor.getString(artistColumn)?.takeUnless { it.isNullOrBlank() || it == "<unknown>" } ?: "Unknown artist"
                    val defaultAlbum = cursor.getString(albumColumn)?.takeIf(String::isNotBlank) ?: "Unknown album"
                    val title = LibraryLogic.boundedTrackMetadata(preferences.getString("track_title_$id", defaultTitle), defaultTitle, 160)
                    val artist = LibraryLogic.boundedTrackMetadata(preferences.getString("track_artist_$id", defaultArtist), defaultArtist, 120)
                    val album = LibraryLogic.boundedTrackMetadata(preferences.getString("track_album_$id", defaultAlbum), defaultAlbum, 120)
                    val artwork = preferences.getString("track_artwork_$id", null)?.let(Uri::parse)
                    val albumId = cursor.getLong(albumIdColumn)
                    // MediaStore exposes the device's embedded album art through this
                    // content URI; use it when no per-track AURALIS artwork override exists.
                    val artworkUri = artwork ?: Uri.withAppendedPath(
                        Uri.parse("content://media/external/audio/albumart"),
                        albumId.toString()
                    ).takeIf { albumId > 0L }
                    val rawFolder = cursor.getString(folderColumn).orEmpty()
                    val folder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) rawFolder
                        else rawFolder.substringBeforeLast('/', "").takeIf(String::isNotBlank)?.plus("/")
                    val uri = Uri.withAppendedPath(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                    result += MediaItem.Builder().setMediaId(id.toString()).setUri(uri).setMediaMetadata(
                        MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
                            .setGenre(genresByAudioId[id] ?: "Unknown genre")
                            .setArtworkUri(artworkUri)
                            .setExtras(Bundle().apply {
                                putString(EXTRA_FOLDER_PATH, folder ?: "Unknown folder")
                                putLong(EXTRA_ALBUM_ID, albumId)
                            })
                            .setIsBrowsable(false).setIsPlayable(true).build()
                    ).build()
                }
            }
            result + querySavedStreamItems()
        } catch (error: Exception) {
            // Permission denial is handled above. Once permission is granted, a failed
            // MediaStore query must not masquerade as a successfully empty local library.
            throw IllegalStateException("Unable to read the local audio library.", error)
        }
    }

    private fun querySavedStreamItems(): List<MediaItem> {
        val stored = getSharedPreferences("auralis_preferences", MODE_PRIVATE)
            .getStringSet("online_streams", emptySet()) ?: emptySet()
        return LibraryLogic.boundedSavedStreams(stored).mapNotNull { encoded ->
            if (encoded.length > 4096) return@mapNotNull null
            try {
                val decoded = String(Base64.decode(encoded, Base64.NO_WRAP), Charsets.UTF_8)
                val parts = decoded.split("\n", limit = 2)
                if (parts.size != 2) return@mapNotNull null
                val title = parts[0].trim().take(80)
                val streamUrl = parts[1].trim()
                if (title.isBlank()) return@mapNotNull null
                val uri = Uri.parse(streamUrl)
                if (!LibraryLogic.isAllowedHttpsStream(uri.scheme, uri.host, streamUrl.length)) return@mapNotNull null
                val mediaId = LibraryLogic.streamMediaId(streamUrl)
                MediaItem.Builder().setMediaId(mediaId.toString()).setUri(uri).setMediaMetadata(
                    MediaMetadata.Builder().setTitle(title).setArtist("Online stream").setAlbumTitle("Stream").setGenre("Online stream")
                        .setIsBrowsable(false).setIsPlayable(true).build()
                ).build()
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this, AuralisRenderersFactory(this, parametricEq)).build()
        player.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            true
        )
        player.setHandleAudioBecomingNoisy(true)
        player.addListener(playerListener)
        serviceHandler.postDelayed(positionSaveRunnable, 10_000L)
        serviceHandler.post(visualizerBroadcastRunnable)

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaLibrarySession = MediaLibrarySession.Builder(this, player, libraryCallback)
            .setSessionActivity(sessionActivity).build()

        val filter = IntentFilter(ACTION_EQ_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(eqReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(eqReceiver, filter)
        }
        val sleepFilter = IntentFilter(ACTION_SLEEP_TIMER)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sleepTimerReceiver, sleepFilter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(sleepTimerReceiver, sleepFilter)
        }
        attachEffects(player.audioSessionId)
        restoreSleepTimer()
    }

    private fun attachEffects(audioSessionId: Int) {
        if (audioSessionId <= 0 || audioSessionId == activeAudioSessionId) return
        activeAudioSessionId = audioSessionId
        bassBoost?.release()
        virtualizer?.release()
        presetReverb?.release()
        bassBoost = null
        virtualizer = null
        presetReverb = null
        try { bassBoost = BassBoost(0, audioSessionId) } catch (_: Exception) {}
        try { virtualizer = Virtualizer(0, audioSessionId) } catch (_: Exception) {}
        try { presetReverb = PresetReverb(0, audioSessionId) } catch (_: Exception) {}
        applyEffects()
    }

    private fun applyEffects() {
        try { bassBoost?.let { it.setStrength((bassStrength * 1000f).toInt().coerceIn(0, 1000).toShort()); it.enabled = bassStrength > 0f } } catch (_: Exception) {}
        try { virtualizer?.let { it.setStrength((virtualizerStrength * 1000f).toInt().coerceIn(0, 1000).toShort()); it.enabled = virtualizerStrength > 0f } } catch (_: Exception) {}
        try { presetReverb?.let { it.preset = reverbPreset.toShort(); it.enabled = reverbPreset != PresetReverb.PRESET_NONE.toInt() } } catch (_: Exception) {}
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaLibrarySession

    override fun onDestroy() {
        try { unregisterReceiver(eqReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(sleepTimerReceiver) } catch (_: Exception) {}
        sleepTimerRunnable?.let(serviceHandler::removeCallbacks)
        sleepTimerRunnable = null
        // Keep the deadline so a restarted service can restore the remaining timer.
        serviceHandler.removeCallbacks(positionSaveRunnable)
        serviceHandler.removeCallbacks(visualizerBroadcastRunnable)
        persistPlaybackState()
        mediaLibrarySession?.run {
            player.removeListener(playerListener)
            bassBoost?.release()
            bassBoost = null
            virtualizer?.release()
            virtualizer = null
            presetReverb?.release()
            presetReverb = null
            player.release()
            release()
        }
        mediaLibrarySession = null
        // Drain already-accepted browser requests so their futures can finish; new submissions
        // are rejected by submitLibraryTask and completed exceptionally during teardown.
        libraryExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val ROOT_ID = "auralis_root"
        private const val SONGS_ID = "auralis_songs"
        private const val ALBUMS_ID = "auralis_albums"
        private const val ARTISTS_ID = "auralis_artists"
        private const val GENRES_ID = "auralis_genres"
        private const val FOLDERS_ID = "auralis_folders"
        private const val PLAYLISTS_ID = "auralis_playlists"
        private const val FAVORITES_ID = "auralis_favorites"
        private const val RECENT_ID = "auralis_recent"
        private const val MOST_PLAYED_ID = "auralis_most_played"
        private const val FOLDER_PREFIX = "folder:"
        private const val PLAYLIST_PREFIX = "playlist:"
        private const val EXTRA_FOLDER_PATH = "com.auralis.music.extra.FOLDER_PATH"
        private const val EXTRA_ALBUM_ID = "com.auralis.music.extra.ALBUM_ID"
        const val ACTION_EQ_CHANGED = "com.auralis.music.ACTION_EQ_CHANGED"
        const val ACTION_VISUALIZER_UPDATE = "com.auralis.music.ACTION_VISUALIZER_UPDATE"
        const val EXTRA_VISUALIZER_LEVELS = "extra_visualizer_levels"
        const val ACTION_SLEEP_TIMER = "com.auralis.music.ACTION_SLEEP_TIMER"
        const val ACTION_SLEEP_TIMER_FINISHED = "com.auralis.music.ACTION_SLEEP_TIMER_FINISHED"
        const val EXTRA_SLEEP_TIMER_MINUTES = "extra_sleep_timer_minutes"
        const val EXTRA_EQ_GAINS = "extra_eq_gains"
        const val EXTRA_EQ_QS = "extra_eq_qs"
        const val EXTRA_EQ_FREQUENCIES = "extra_eq_frequencies"
        const val EXTRA_EQ_TYPES = "extra_eq_types"
        const val EXTRA_EQ_ENABLED = "extra_eq_enabled"
        const val EXTRA_COMPRESSOR_STRENGTH = "extra_compressor_strength"
        const val EXTRA_BASS_STRENGTH = "extra_bass_strength"
        const val EXTRA_VIRTUALIZER_STRENGTH = "extra_virtualizer_strength"
        const val EXTRA_REVERB_PRESET = "extra_reverb_preset"
    }
}
