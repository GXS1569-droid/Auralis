package com.auralis.music.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.data.library.AudioTrack
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * UI-facing client connecting to the single AuralisPlaybackService MediaSession.
 * Prevents duplicate connections, duplicate playback requests, and leaked polling/listeners.
 */
class AuralisPlaybackClient(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> mainHandler.post(command) }

    private var scope: CoroutineScope? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var progressJob: Job? = null
    private var pendingPlaybackRequest: Pair<List<AudioTrack>, Long>? = null
    private var pendingAudioProcessingUpdate: AudioProcessingState? = null
    private var isConnecting: Boolean = false
    private var isDisposed: Boolean = false
    private var lastDispatchedSignature: Long? = null
    private var lastDispatchedAtMs: Long = 0L

    private val _uiState = mutableStateOf(PlaybackUiState())
    val uiState: State<PlaybackUiState> = _uiState

    private val _audioProcessingState = mutableStateOf(AudioProcessingRuntimeSnapshot.DEFAULT)
    val audioProcessingState: State<AudioProcessingRuntimeSnapshot> = _audioProcessingState

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncFromPlayer(player)
        }

        override fun onPlayerError(error: PlaybackException) {
            _uiState.value = _uiState.value.copy(
                isPlaying = false,
                errorMessage = PlaybackQueueLogic.formatPlaybackError(error.errorCodeName)
            )
            stopProgressPolling()
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(disconnectedController: MediaController) {
            if (controller === disconnectedController) {
                disconnectedController.removeListener(playerListener)
                controller = null
                controllerFuture = null
                isConnecting = false
                stopProgressPolling()
                _uiState.value = _uiState.value.copy(
                    isConnected = false,
                    isPlaying = false
                )
                _audioProcessingState.value = _audioProcessingState.value.copy(
                    isProcessorActive = false,
                    sampleRateHz = 0,
                    bypassedBandMask = AudioProcessingSessionContract.ALL_BANDS_MASK
                )
            }
        }

        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            if (this@AuralisPlaybackClient.controller === controller) {
                syncAudioProcessingFromExtras(extras)
            }
        }
    }

    fun connect() {
        isDisposed = false
        ensureScope()
        if (controller != null || isConnecting || controllerFuture != null) return

        isConnecting = true
        val sessionToken = SessionToken(
            appContext,
            ComponentName(appContext, AuralisPlaybackService::class.java)
        )
        val future = MediaController.Builder(appContext, sessionToken)
            .setListener(controllerListener)
            .buildAsync()
        controllerFuture = future
        future.addListener(
            {
                // Ignore stale callbacks from an earlier future released during disconnect/reconnect.
                if (isDisposed || controllerFuture !== future) {
                    return@addListener
                }
                isConnecting = false
                try {
                    val activeController = future.get()
                    controller = activeController
                    activeController.addListener(playerListener)
                    syncFromPlayer(activeController)
                    syncAudioProcessingFromExtras(activeController.sessionExtras)

                    pendingPlaybackRequest?.let { (tracks, trackId) ->
                        pendingPlaybackRequest = null
                        applyPlayTracks(activeController, tracks, trackId)
                    }

                    val pendingProcessing = pendingAudioProcessingUpdate
                    if (pendingProcessing != null) {
                        pendingAudioProcessingUpdate = null
                        sendAudioProcessingUpdate(activeController, pendingProcessing)
                    } else {
                        requestAudioProcessingRefresh(activeController)
                    }
                } catch (exception: Exception) {
                    if (controllerFuture === future) {
                        controllerFuture = null
                    }
                    _uiState.value = _uiState.value.copy(
                        isConnected = false,
                        errorMessage = exception.localizedMessage?.takeIf { it.isNotBlank() }
                            ?: "Unable to connect to playback service."
                    )
                }
            },
            mainExecutor
        )
    }

    fun onForeground() {
        connect()
        controller?.let { activeController ->
            syncFromPlayer(activeController)
            syncAudioProcessingFromExtras(activeController.sessionExtras)
            requestAudioProcessingRefresh(activeController)
        }
    }

    fun onBackground() {
        // Pause UI position polling while app is invisible; foreground service keeps playing.
        stopProgressPolling()
    }

    fun disconnect() {
        isDisposed = true
        isConnecting = false
        stopProgressPolling()
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        pendingPlaybackRequest = null
        pendingAudioProcessingUpdate = null
        _audioProcessingState.value = _audioProcessingState.value.copy(
            isProcessorActive = false,
            sampleRateHz = 0,
            bypassedBandMask = AudioProcessingSessionContract.ALL_BANDS_MASK
        )
        scope?.cancel()
        scope = null
    }

    fun playTracks(tracks: List<AudioTrack>, selectedTrackId: Long) {
        val signature = PlaybackQueueLogic.dispatchSignature(tracks, selectedTrackId)
        val now = SystemClock.elapsedRealtime()
        if (signature == lastDispatchedSignature && (now - lastDispatchedAtMs) < DUPLICATE_TAP_WINDOW_MS) {
            return
        }
        lastDispatchedSignature = signature
        lastDispatchedAtMs = now

        val activeController = controller
        if (activeController == null) {
            pendingPlaybackRequest = tracks to selectedTrackId
            connect()
            return
        }
        applyPlayTracks(activeController, tracks, selectedTrackId)
    }

    fun togglePlayPause() {
        val activeController = controller ?: run {
            connect()
            return
        }
        if (activeController.mediaItemCount == 0) return

        if (activeController.isPlaying) {
            activeController.pause()
        } else {
            if (activeController.playbackState == Player.STATE_IDLE ||
                activeController.playbackState == Player.STATE_ENDED
            ) {
                if (activeController.playbackState == Player.STATE_ENDED) {
                    activeController.seekTo(0, 0L)
                }
                activeController.prepare()
            }
            activeController.play()
        }
        syncFromPlayer(activeController)
    }

    fun skipToPrevious() {
        val activeController = controller ?: return
        if (activeController.mediaItemCount == 0) return
        val targetIndex = PlaybackQueueLogic.previousIndex(
            currentIndex = activeController.currentMediaItemIndex,
            positionMs = activeController.currentPosition,
            queueSize = activeController.mediaItemCount,
            repeatMode = activeController.repeatMode.toRepeatOption()
        ) ?: return

        if (targetIndex == activeController.currentMediaItemIndex) {
            activeController.seekTo(0L)
        } else {
            activeController.seekTo(targetIndex, 0L)
        }
        if (activeController.playbackState == Player.STATE_IDLE ||
            activeController.playbackState == Player.STATE_ENDED
        ) {
            activeController.prepare()
        }
        syncFromPlayer(activeController)
    }

    fun skipToNext() {
        val activeController = controller ?: return
        if (activeController.mediaItemCount == 0) return
        val targetIndex = PlaybackQueueLogic.nextIndex(
            currentIndex = activeController.currentMediaItemIndex,
            queueSize = activeController.mediaItemCount,
            repeatMode = activeController.repeatMode.toRepeatOption()
        ) ?: return

        activeController.seekTo(targetIndex, 0L)
        if (activeController.playbackState == Player.STATE_IDLE ||
            activeController.playbackState == Player.STATE_ENDED
        ) {
            activeController.prepare()
        }
        syncFromPlayer(activeController)
    }

    fun skipToQueueIndex(index: Int) {
        val activeController = controller ?: return
        if (index !in 0 until activeController.mediaItemCount) return
        activeController.seekTo(index, 0L)
        if (activeController.playbackState == Player.STATE_IDLE ||
            activeController.playbackState == Player.STATE_ENDED
        ) {
            activeController.prepare()
        }
        activeController.play()
        syncFromPlayer(activeController)
    }

    fun seekTo(targetMs: Long) {
        val activeController = controller ?: return
        if (activeController.mediaItemCount == 0) return
        val duration = activeController.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
        val clamped = PlaybackQueueLogic.clampSeekPosition(targetMs, duration)
        activeController.seekTo(clamped)
        _uiState.value = _uiState.value.copy(positionMs = clamped)
    }

    fun toggleShuffle() {
        val activeController = controller ?: return
        activeController.shuffleModeEnabled = !activeController.shuffleModeEnabled
        syncFromPlayer(activeController)
    }

    fun cycleRepeatMode() {
        val activeController = controller ?: return
        val next = PlaybackQueueLogic.nextRepeatMode(activeController.repeatMode.toRepeatOption())
        activeController.repeatMode = next.toMedia3RepeatMode()
        syncFromPlayer(activeController)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(errorMessage = null)
    }

    fun refreshAudioProcessingState() {
        val activeController = controller ?: run {
            connect()
            return
        }
        requestAudioProcessingRefresh(activeController)
    }

    fun updateAudioProcessingState(state: AudioProcessingState) {
        val normalized = AudioProcessingOperations.normalize(state)
        val activeController = controller
        if (activeController == null) {
            pendingAudioProcessingUpdate = normalized
            connect()
            return
        }
        sendAudioProcessingUpdate(activeController, normalized)
    }

    private fun requestAudioProcessingRefresh(activeController: MediaController) {
        val command = SessionCommand(AudioProcessingSessionContract.ACTION_GET_STATE, Bundle.EMPTY)
        if (!activeController.availableSessionCommands.contains(command)) return
        val future = activeController.sendCustomCommand(command, Bundle.EMPTY)
        future.addListener(
            {
                if (isDisposed || controller !== activeController) return@addListener
                try {
                    val result = future.get()
                    if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                        syncAudioProcessingFromExtras(result.extras)
                    }
                } catch (_: Exception) {
                    // Ignore transient disconnect/cancellation failures during refresh.
                }
            },
            mainExecutor
        )
    }

    private fun sendAudioProcessingUpdate(
        activeController: MediaController,
        normalized: AudioProcessingState
    ) {
        val command = SessionCommand(AudioProcessingSessionContract.ACTION_UPDATE_STATE, Bundle.EMPTY)
        if (!activeController.availableSessionCommands.contains(command)) return
        val args = Bundle().apply {
            putString(
                AudioProcessingSessionContract.KEY_ENCODED_STATE,
                AudioProcessingSessionContract.encodeStatePayload(normalized)
            )
        }
        val future = activeController.sendCustomCommand(command, args)
        future.addListener(
            {
                if (isDisposed || controller !== activeController) return@addListener
                try {
                    val result = future.get()
                    if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                        syncAudioProcessingFromExtras(result.extras)
                    }
                } catch (_: Exception) {
                    // Keep last confirmed service snapshot if update dispatch fails.
                }
            },
            mainExecutor
        )
    }

    private fun syncAudioProcessingFromExtras(extras: Bundle?) {
        val snapshot = extras.toAudioProcessingRuntimeSnapshot() ?: return
        _audioProcessingState.value = snapshot
    }

    private fun applyPlayTracks(
        activeController: MediaController,
        tracks: List<AudioTrack>,
        selectedTrackId: Long
    ) {
        val selection = PlaybackQueueLogic.startQueueAt(tracks, selectedTrackId) ?: return
        val mediaItems = selection.queue.map(::toMediaItem)
        activeController.setMediaItems(mediaItems, selection.startIndex, 0L)
        activeController.prepare()
        activeController.play()
        _uiState.value = _uiState.value.copy(errorMessage = null)
        syncFromPlayer(activeController)
    }

    private fun syncFromPlayer(player: Player) {
        val count = player.mediaItemCount
        val currentIndex = if (count > 0) player.currentMediaItemIndex.coerceIn(0, count - 1) else -1
        val queue = buildList(count) {
            for (i in 0 until count) {
                val item = player.getMediaItemAt(i)
                val meta = item.mediaMetadata
                add(
                    PlaybackTrackSummary(
                        id = item.mediaId,
                        title = meta.title?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown title",
                        artist = meta.artist?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown artist",
                        album = meta.albumTitle?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown album",
                        artworkUri = meta.artworkUri?.toString(),
                        durationMs = if (i == currentIndex && player.duration > 0L) {
                            player.duration
                        } else {
                            0L
                        }
                    )
                )
            }
        }
        val status = when (player.playbackState) {
            Player.STATE_BUFFERING -> PlaybackStatus.Buffering
            Player.STATE_READY -> PlaybackStatus.Ready
            Player.STATE_ENDED -> PlaybackStatus.Ended
            else -> PlaybackStatus.Idle
        }
        val durationMs = player.duration.takeIf { it > 0L } ?: 0L
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val existingError = if (player.playerError == null) {
            _uiState.value.errorMessage?.takeIf { status == PlaybackStatus.Idle }
        } else {
            PlaybackQueueLogic.formatPlaybackError(player.playerError?.errorCodeName)
        }

        _uiState.value = PlaybackUiState(
            isConnected = true,
            queue = queue,
            currentIndex = currentIndex,
            isPlaying = player.isPlaying,
            status = status,
            positionMs = positionMs,
            durationMs = durationMs,
            shuffleEnabled = player.shuffleModeEnabled,
            repeatMode = player.repeatMode.toRepeatOption(),
            errorMessage = existingError
        )

        if (player.isPlaying) {
            startProgressPolling()
        } else {
            stopProgressPolling()
        }
    }

    private fun ensureScope(): CoroutineScope {
        val current = scope
        if (current != null && current.coroutineContext[Job]?.isActive == true) {
            return current
        }
        return CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also {
            scope = it
        }
    }

    private fun startProgressPolling() {
        if (progressJob?.isActive == true) return
        val activeScope = ensureScope()
        progressJob = activeScope.launch {
            while (isActive) {
                val activeController = controller
                if (activeController != null && activeController.isPlaying) {
                    val durationMs = activeController.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
                    _uiState.value = _uiState.value.copy(
                        positionMs = activeController.currentPosition.coerceAtLeast(0L),
                        durationMs = durationMs
                    )
                }
                delay(PROGRESS_POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopProgressPolling() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun toMediaItem(track: AudioTrack): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .setArtworkUri(track.artworkUri?.let(Uri::parse))
            .build()

        return MediaItem.Builder()
            .setMediaId(track.id.toString())
            .setUri(track.contentUri)
            .setMimeType(track.mimeType)
            .setMediaMetadata(metadata)
            .build()
    }

    companion object {
        private const val PROGRESS_POLL_INTERVAL_MS = 500L
        private const val DUPLICATE_TAP_WINDOW_MS = 350L
    }
}
