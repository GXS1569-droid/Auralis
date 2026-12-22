package com.auralis.music.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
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
import com.auralis.music.audio.media3.AudioPipelineTimingCodec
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
    private var pendingTransportCommand: PendingTransportCommand? = null
    private val audioProcessingSync = AudioProcessingSyncStateMachine()
    private var isConnecting: Boolean = false
    private var isDisposed: Boolean = false
    private var isInForeground: Boolean = true
    private var autoReconnectAttempts: Int = 0
    private var autoReconnectRunnable: Runnable? = null
    private var lastDispatchedSignature: Long? = null
    private var lastDispatchedAtMs: Long = 0L

    private val _uiState = mutableStateOf(PlaybackUiState())
    val uiState: State<PlaybackUiState> = _uiState

    private val _audioProcessingState = mutableStateOf(AudioProcessingRuntimeSnapshot.DEFAULT)
    val audioProcessingState: State<AudioProcessingRuntimeSnapshot> = _audioProcessingState

    private val diagnosticsRecorder = PlaybackDiagnosticsRecorder()
    private val _diagnosticsState = mutableStateOf(diagnosticsRecorder.currentSnapshot)
    val diagnosticsState: State<PlaybackDiagnosticsSnapshot> = _diagnosticsState

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncFromPlayer(player)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val activeController = controller
            val item = activeController?.currentMediaItem
            val stateLabel = PlaybackDiagnosticFormatter.playbackStateLabel(playbackState)
            recordDiagnostic(
                event = "playbackStateChanged",
                trackId = item?.mediaId,
                mediaUri = item?.localConfiguration?.uri?.toString(),
                mimeType = item?.localConfiguration?.mimeType,
                controllerConnected = activeController != null,
                playbackState = stateLabel,
                playWhenReady = activeController?.playWhenReady,
                isPlaying = activeController?.isPlaying,
                suppressionReason = activeController?.let {
                    PlaybackDiagnosticFormatter.suppressionReasonLabel(it.playbackSuppressionReason)
                },
                successfulTransitionLabel = if (playbackState == Player.STATE_READY) {
                    "playbackState=$stateLabel"
                } else {
                    null
                }
            )
            recordCommandTrace(
                control = "Playback",
                stage = CommandTraceStage.STATE_CHANGED,
                detail = "playbackState=$stateLabel,playWhenReady=${activeController?.playWhenReady},isPlaying=${activeController?.isPlaying}"
            )
            if (playbackState == Player.STATE_READY && activeController != null) {
                requestServiceDiagnostics(activeController, "after_playback_ready")
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val activeController = controller
            val item = activeController?.currentMediaItem
            recordDiagnostic(
                event = "playWhenReadyChanged",
                trackId = item?.mediaId,
                mediaUri = item?.localConfiguration?.uri?.toString(),
                mimeType = item?.localConfiguration?.mimeType,
                controllerConnected = activeController != null,
                playbackState = activeController?.let {
                    PlaybackDiagnosticFormatter.playbackStateLabel(it.playbackState)
                },
                playWhenReady = playWhenReady,
                isPlaying = activeController?.isPlaying,
                suppressionReason = activeController?.let {
                    PlaybackDiagnosticFormatter.suppressionReasonLabel(it.playbackSuppressionReason)
                },
                note = "reason=$reason"
            )
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.STATE_CHANGED,
                detail = "playWhenReady=$playWhenReady (reason=$reason)"
            )
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val activeController = controller
            val item = activeController?.currentMediaItem
            val hasPlayerError = activeController?.playerError != null
            val stateLabel = activeController?.let {
                PlaybackDiagnosticFormatter.playbackStateLabel(it.playbackState)
            }
            recordDiagnostic(
                event = "isPlayingChanged",
                trackId = item?.mediaId,
                mediaUri = item?.localConfiguration?.uri?.toString(),
                mimeType = item?.localConfiguration?.mimeType,
                controllerConnected = activeController != null,
                playbackState = stateLabel,
                playWhenReady = activeController?.playWhenReady,
                isPlaying = isPlaying,
                suppressionReason = activeController?.let {
                    PlaybackDiagnosticFormatter.suppressionReasonLabel(it.playbackSuppressionReason)
                },
                clearError = PlaybackDiagnosticFormatter.shouldClearError(
                    playerHasError = hasPlayerError,
                    isPlaying = isPlaying,
                    isExplicitReset = false
                ),
                successfulTransitionLabel = if (isPlaying) {
                    "isPlaying=true (${stateLabel ?: "UNKNOWN"})"
                } else {
                    null
                }
            )
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.STATE_CHANGED,
                detail = "isPlaying=$isPlaying state=${stateLabel ?: "UNKNOWN"}",
                feedbackMessage = if (isPlaying) "Confirmed: playing" else "Confirmed: paused",
                feedbackIsWarningOrError = false
            )
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            recordCommandTrace(
                control = "Shuffle",
                stage = CommandTraceStage.STATE_CHANGED,
                detail = "shuffleModeEnabled=$shuffleModeEnabled",
                feedbackMessage = if (shuffleModeEnabled) "Confirmed: shuffle on" else "Confirmed: shuffle off",
                feedbackIsWarningOrError = false
            )
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val mode = repeatMode.toRepeatOption()
            recordCommandTrace(
                control = "Repeat",
                stage = CommandTraceStage.STATE_CHANGED,
                detail = "repeatMode=$mode",
                feedbackMessage = "Confirmed: repeat ${mode.name.lowercase()}",
                feedbackIsWarningOrError = false
            )
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                val control = if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
                    "Track switch"
                } else {
                    "Seek bar"
                }
                recordCommandTrace(
                    control = control,
                    stage = CommandTraceStage.STATE_CHANGED,
                    detail = "index=${oldPosition.mediaItemIndex}->${newPosition.mediaItemIndex},posMs=${newPosition.positionMs},reason=$reason",
                    feedbackMessage = "Confirmed: index ${newPosition.mediaItemIndex + 1} at ${newPosition.positionMs}ms",
                    feedbackIsWarningOrError = false
                )
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            val activeController = controller
            val item = activeController?.currentMediaItem
            recordDiagnostic(
                event = "suppressionReasonChanged",
                trackId = item?.mediaId,
                mediaUri = item?.localConfiguration?.uri?.toString(),
                mimeType = item?.localConfiguration?.mimeType,
                controllerConnected = activeController != null,
                playbackState = activeController?.let {
                    PlaybackDiagnosticFormatter.playbackStateLabel(it.playbackState)
                },
                playWhenReady = activeController?.playWhenReady,
                isPlaying = activeController?.isPlaying,
                suppressionReason = PlaybackDiagnosticFormatter.suppressionReasonLabel(
                    playbackSuppressionReason
                )
            )
        }

        override fun onPlayerError(error: PlaybackException) {
            val activeController = controller
            val item = activeController?.currentMediaItem
            val detail = PlaybackErrorDetail(
                errorCodeName = error.errorCodeName,
                message = error.message,
                cause = PlaybackDiagnosticFormatter.formatCause(error.cause)
            )
            recordDiagnostic(
                event = "onPlayerError",
                trackId = item?.mediaId,
                mediaUri = item?.localConfiguration?.uri?.toString(),
                mimeType = item?.localConfiguration?.mimeType,
                controllerConnected = activeController != null,
                playbackState = activeController?.let {
                    PlaybackDiagnosticFormatter.playbackStateLabel(it.playbackState)
                },
                playWhenReady = activeController?.playWhenReady,
                isPlaying = false,
                suppressionReason = activeController?.let {
                    PlaybackDiagnosticFormatter.suppressionReasonLabel(it.playbackSuppressionReason)
                },
                error = detail
            )
            recordCommandTrace(
                control = "Playback",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = detail.toDisplayString(),
                isError = true,
                feedbackMessage = "Playback failed: ${error.errorCodeName}",
                feedbackIsWarningOrError = true
            )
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
                recordDiagnostic(
                    event = "controllerDisconnected",
                    controllerConnected = false,
                    playWhenReady = false,
                    isPlaying = false,
                    playbackState = PlaybackDiagnosticFormatter.STATE_IDLE_LABEL,
                    note = "media_controller_disconnected"
                )
                _uiState.value = _uiState.value.copy(
                    isConnected = false,
                    isConnecting = false,
                    isPlaying = false,
                    playWhenReady = false,
                    status = PlaybackStatus.Idle,
                    hasPreviousMediaItem = null,
                    hasNextMediaItem = null
                )
                audioProcessingSync.onUnexpectedDisconnect()
                _audioProcessingState.value = audioProcessingSync.currentSnapshot
                recordCommandTrace(
                    control = "Service",
                    stage = CommandTraceStage.COMMAND_FAILED,
                    detail = "MediaController disconnected unexpectedly",
                    isError = true,
                    feedbackMessage = "Playback service disconnected",
                    feedbackIsWarningOrError = true
                )
                scheduleAutoReconnectIfEligible()
            }
        }

        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            if (this@AuralisPlaybackClient.controller === controller) {
                audioProcessingSync.onSessionExtras(extras.toAudioProcessingRuntimeSnapshot())
                _audioProcessingState.value = audioProcessingSync.currentSnapshot
            }
        }
    }

    fun connect() {
        isDisposed = false
        cancelScheduledReconnect()
        ensureScope()
        if (controller != null || isConnecting || controllerFuture != null) return

        isConnecting = true
        _uiState.value = _uiState.value.copy(isConnecting = true)
        recordDiagnostic(
            event = "connect",
            controllerConnected = false,
            note = "starting_media_controller_connection"
        )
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
                    autoReconnectAttempts = 0
                    controller = activeController
                    activeController.addListener(playerListener)
                    val initialItem = activeController.currentMediaItem
                    recordDiagnostic(
                        event = "controllerConnected",
                        trackId = initialItem?.mediaId,
                        mediaUri = initialItem?.localConfiguration?.uri?.toString(),
                        mimeType = initialItem?.localConfiguration?.mimeType,
                        controllerConnected = true,
                        playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(
                            activeController.playbackState
                        ),
                        playWhenReady = activeController.playWhenReady,
                        isPlaying = activeController.isPlaying,
                        suppressionReason = PlaybackDiagnosticFormatter.suppressionReasonLabel(
                            activeController.playbackSuppressionReason
                        )
                    )
                    syncFromPlayer(activeController)

                    audioProcessingSync.onSessionExtras(
                        activeController.sessionExtras.toAudioProcessingRuntimeSnapshot()
                    )
                    _audioProcessingState.value = audioProcessingSync.currentSnapshot

                    val queuedTracksRequest = pendingPlaybackRequest
                    pendingPlaybackRequest = null
                    if (queuedTracksRequest != null) {
                        pendingTransportCommand = null
                        applyPlayTracks(activeController, queuedTracksRequest.first, queuedTracksRequest.second)
                    } else {
                        val queuedTransport = pendingTransportCommand
                        pendingTransportCommand = null
                        if (queuedTransport != null) {
                            dispatchPendingTransportCommand(queuedTransport)
                        }
                    }

                    val pendingProcessing = audioProcessingSync.consumePendingUpdateForReconnect()
                    if (pendingProcessing != null) {
                        sendAudioProcessingUpdate(activeController, pendingProcessing)
                    } else {
                        requestAudioProcessingRefresh(activeController)
                    }
                } catch (exception: Exception) {
                    if (controllerFuture === future) {
                        controllerFuture = null
                    }
                    val hadPendingPlayback = pendingPlaybackRequest != null
                    val hadPendingCommand = pendingTransportCommand != null
                    pendingPlaybackRequest = null
                    pendingTransportCommand = null
                    val detail = PlaybackErrorDetail(
                        errorCodeName = exception.javaClass.simpleName,
                        message = exception.message,
                        cause = PlaybackDiagnosticFormatter.formatCause(exception.cause)
                    )
                    val droppedNote = when {
                        hadPendingPlayback -> "dropped_pending_playTracks"
                        hadPendingCommand -> "dropped_pending_transport_command"
                        else -> "no_pending_command"
                    }
                    recordDiagnostic(
                        event = "controllerConnectFailed",
                        controllerConnected = false,
                        playWhenReady = false,
                        isPlaying = false,
                        error = detail,
                        note = droppedNote
                    )
                    _uiState.value = _uiState.value.copy(
                        isConnected = false,
                        isConnecting = false,
                        isPlaying = false,
                        playWhenReady = false,
                        errorMessage = exception.localizedMessage?.takeIf { it.isNotBlank() }
                            ?: "Unable to connect to playback service."
                    )
                    recordCommandTrace(
                        control = "Service",
                        stage = CommandTraceStage.COMMAND_FAILED,
                        detail = "connect failed: ${detail.toDisplayString()} ($droppedNote)",
                        isError = true,
                        feedbackMessage = "Service connect failed: ${exception.javaClass.simpleName}",
                        feedbackIsWarningOrError = true
                    )
                }
            },
            mainExecutor
        )
    }

    fun reconnect() {
        recordUiControlTap("reconnect", "manual_reconnect_requested")
        autoReconnectAttempts = 0
        connect()
    }

    fun onForeground() {
        isInForeground = true
        autoReconnectAttempts = 0
        connect()
        controller?.let { activeController ->
            syncFromPlayer(activeController)
            audioProcessingSync.onSessionExtras(
                activeController.sessionExtras.toAudioProcessingRuntimeSnapshot()
            )
            _audioProcessingState.value = audioProcessingSync.currentSnapshot
            requestAudioProcessingRefresh(activeController)
            requestServiceDiagnostics(activeController, "on_foreground")
        }
    }

    fun onBackground() {
        isInForeground = false
        cancelScheduledReconnect()
        // Pause UI position polling while app is invisible; foreground service keeps playing.
        stopProgressPolling()
    }

    fun disconnect() {
        isDisposed = true
        isConnecting = false
        autoReconnectAttempts = 0
        cancelScheduledReconnect()
        stopProgressPolling()
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        pendingPlaybackRequest = null
        pendingTransportCommand = null
        audioProcessingSync.onExplicitDisconnect()
        _audioProcessingState.value = audioProcessingSync.currentSnapshot
        _uiState.value = _uiState.value.copy(
            isConnected = false,
            isConnecting = false,
            isPlaying = false,
            playWhenReady = false
        )
        scope?.cancel()
        scope = null
    }

    fun playTracks(tracks: List<AudioTrack>, selectedTrackId: Long) {
        val selectedTrack = tracks.firstOrNull { it.id == selectedTrackId }
        val signature = PlaybackQueueLogic.dispatchSignature(tracks, selectedTrackId)
        val now = SystemClock.elapsedRealtime()
        if (signature == lastDispatchedSignature && (now - lastDispatchedAtMs) < DUPLICATE_TAP_WINDOW_MS) {
            recordDiagnostic(
                event = "playTracks",
                trackId = selectedTrackId.toString(),
                mediaUri = selectedTrack?.contentUri?.toString(),
                mimeType = selectedTrack?.mimeType,
                controllerConnected = controller != null,
                note = "throttled_duplicate_tap"
            )
            return
        }
        lastDispatchedSignature = signature
        lastDispatchedAtMs = now

        val activeController = controller
        if (activeController == null) {
            recordDiagnostic(
                event = "playTracks",
                trackId = selectedTrackId.toString(),
                mediaUri = selectedTrack?.contentUri?.toString(),
                mimeType = selectedTrack?.mimeType,
                controllerConnected = false,
                note = "queued_pending_connect"
            )
            pendingPlaybackRequest = tracks to selectedTrackId
            connect()
            return
        }
        recordDiagnostic(
            event = "playTracks",
            trackId = selectedTrackId.toString(),
            mediaUri = selectedTrack?.contentUri?.toString(),
            mimeType = selectedTrack?.mimeType,
            controllerConnected = true,
            note = "dispatching_to_controller"
        )
        applyPlayTracks(activeController, tracks, selectedTrackId)
    }

    fun setBuildInfo(buildInfo: PlaybackBuildInfo) {
        _diagnosticsState.value = diagnosticsRecorder.setBuildInfo(buildInfo)
    }

    /**
     * Records Stage 1 (UI tap received) directly from PlayerScreen before invoking the client method.
     */
    fun recordUiTapReceived(control: String, detail: String = "onClick fired") {
        recordCommandTrace(
            control = control,
            stage = CommandTraceStage.UI_TAP_RECEIVED,
            detail = detail,
            feedbackMessage = "$control tapped — waiting for client check…",
            feedbackIsWarningOrError = false
        )
    }

    fun clearCommandTrace() {
        _diagnosticsState.value = diagnosticsRecorder.clearTrace()
    }

    private fun recordCommandTrace(
        control: String,
        stage: CommandTraceStage,
        detail: String,
        isError: Boolean = false,
        feedbackMessage: String? = null,
        feedbackIsWarningOrError: Boolean = isError
    ) {
        val entry = diagnosticsRecorder.recordTrace(
            timestampEpochMs = System.currentTimeMillis(),
            control = control,
            stage = stage,
            detail = detail,
            isError = isError,
            feedbackMessage = feedbackMessage,
            feedbackIsWarningOrError = feedbackIsWarningOrError
        )
        _diagnosticsState.value = diagnosticsRecorder.currentSnapshot
        val line = "trace ${entry.toLogLine()}"
        when {
            isError || stage == CommandTraceStage.COMMAND_REJECTED || stage == CommandTraceStage.COMMAND_FAILED ->
                Log.w(PlaybackDiagnosticFormatter.LOG_TAG, line)
            else -> Log.d(PlaybackDiagnosticFormatter.LOG_TAG, line)
        }
    }

    /**
     * Records a UI-boundary control interaction before command validation or IPC dispatch,
     * allowing diagnostics to distinguish missed taps from rejected or failed commands.
     */
    fun recordUiControlTap(control: String, note: String? = null) {
        val entry = diagnosticsRecorder.record(
            timestampEpochMs = System.currentTimeMillis(),
            source = "UI",
            event = "uiTap:$control",
            controllerConnected = controller != null,
            note = note
        )
        _diagnosticsState.value = diagnosticsRecorder.currentSnapshot
        Log.d(PlaybackDiagnosticFormatter.LOG_TAG, entry.toLogLine())
    }

    fun togglePlayPause() {
        recordUiControlTap("togglePlayPause")
        recordCommandTrace(
            control = "Play/Pause",
            stage = CommandTraceStage.CLIENT_ENTERED,
            detail = "connected=${controller != null},queue=${_uiState.value.queue.size},status=${_uiState.value.status}"
        )
        val activeController = controller ?: run {
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Service disconnected — queued for reconnect",
                isError = true,
                feedbackMessage = "Service disconnected — Play/Pause queued, reconnecting…",
                feedbackIsWarningOrError = true
            )
            queueTransportCommandAndReconnect(PendingTransportCommand.TogglePlayPause)
            return
        }
        val canPlayPause = activeController.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)
        val canPrepare = activeController.isCommandAvailable(Player.COMMAND_PREPARE)
        val isBuffering = activeController.playbackState == Player.STATE_BUFFERING
        val shouldPause = PlaybackQueueLogic.shouldPauseOnToggle(
            isPlaying = activeController.isPlaying,
            playWhenReady = activeController.playWhenReady,
            isBuffering = isBuffering
        )
        recordCommandTrace(
            control = "Play/Pause",
            stage = CommandTraceStage.COMMAND_CHECKED,
            detail = "CMD_PLAY_PAUSE=$canPlayPause,CMD_PREPARE=$canPrepare,shouldPause=$shouldPause,queueSize=${activeController.mediaItemCount}"
        )
        recordDiagnostic(
            event = "controlPlayPause",
            trackId = activeController.currentMediaItem?.mediaId,
            controllerConnected = true,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState),
            playWhenReady = activeController.playWhenReady,
            isPlaying = activeController.isPlaying,
            note = "commandPlayPause=$canPlayPause,commandPrepare=$canPrepare,shouldPause=$shouldPause,queueSize=${activeController.mediaItemCount}"
        )
        if (activeController.mediaItemCount == 0) {
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Queue empty (0 items)",
                isError = true,
                feedbackMessage = "Play/Pause unavailable: queue is empty",
                feedbackIsWarningOrError = true
            )
            return
        }
        if (!canPlayPause) {
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Player.COMMAND_PLAY_PAUSE unavailable",
                isError = true,
                feedbackMessage = "Play/Pause unavailable: COMMAND_PLAY_PAUSE disabled by session/player",
                feedbackIsWarningOrError = true
            )
            return
        }
        val actionLabel = if (shouldPause) "pause()" else "play()"
        if (!shouldPause &&
            (activeController.playbackState == Player.STATE_IDLE ||
                activeController.playbackState == Player.STATE_ENDED) &&
            !canPrepare
        ) {
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Player.COMMAND_PREPARE unavailable in ${PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState)}",
                isError = true,
                feedbackMessage = "Play unavailable: COMMAND_PREPARE disabled",
                feedbackIsWarningOrError = true
            )
            return
        }
        recordCommandTrace(
            control = "Play/Pause",
            stage = CommandTraceStage.COMMAND_ACCEPTED,
            detail = "action=$actionLabel"
        )
        try {
            if (shouldPause) {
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
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.COMMAND_DISPATCHED,
                detail = "$actionLabel sent to MediaController",
                feedbackMessage = "Play/Pause sent ($actionLabel) — awaiting confirmation…"
            )
            syncFromPlayer(activeController)
            requestServiceDiagnostics(activeController, "after_play_pause")
        } catch (exception: Exception) {
            recordCommandTrace(
                control = "Play/Pause",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = "${exception.javaClass.simpleName}: ${exception.message}",
                isError = true,
                feedbackMessage = "Play/Pause failed: ${exception.message ?: exception.javaClass.simpleName}",
                feedbackIsWarningOrError = true
            )
            recordDiagnostic(
                event = "controlPlayPauseFailed",
                controllerConnected = true,
                error = PlaybackErrorDetail(exception.javaClass.simpleName, exception.message, null)
            )
        }
    }

    fun skipToPrevious() {
        recordUiControlTap("skipToPrevious")
        recordCommandTrace(
            control = "Previous",
            stage = CommandTraceStage.CLIENT_ENTERED,
            detail = "connected=${controller != null},queue=${_uiState.value.queue.size}"
        )
        val activeController = controller ?: run {
            recordCommandTrace(
                control = "Previous",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Service disconnected — queued for reconnect",
                isError = true,
                feedbackMessage = "Service disconnected — Previous queued, reconnecting…",
                feedbackIsWarningOrError = true
            )
            queueTransportCommandAndReconnect(PendingTransportCommand.SkipPrevious)
            return
        }
        val canSeekCurrent = activeController.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        val canSkipPrevious = activeController.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        val posMs = activeController.currentPosition
        recordCommandTrace(
            control = "Previous",
            stage = CommandTraceStage.COMMAND_CHECKED,
            detail = "CMD_SEEK_CURR=$canSeekCurrent,CMD_PREV=$canSkipPrevious,posMs=$posMs,shuffle=${activeController.shuffleModeEnabled},queueSize=${activeController.mediaItemCount}"
        )
        recordDiagnostic(
            event = "controlPrevious",
            trackId = activeController.currentMediaItem?.mediaId,
            controllerConnected = true,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState),
            note = "commandSeekCurrent=$canSeekCurrent,commandPrevious=$canSkipPrevious," +
                "positionMs=$posMs,shuffle=${activeController.shuffleModeEnabled}"
        )
        if (activeController.mediaItemCount == 0) {
            recordCommandTrace(
                control = "Previous",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Queue empty (0 items)",
                isError = true,
                feedbackMessage = "Previous unavailable: queue is empty",
                feedbackIsWarningOrError = true
            )
            return
        }
        val restartCurrent = posMs > PREVIOUS_RESTART_THRESHOLD_MS && canSeekCurrent
        if (!restartCurrent && !canSkipPrevious) {
            recordCommandTrace(
                control = "Previous",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM unavailable (posMs=$posMs, canSeekCurrent=$canSeekCurrent)",
                isError = true,
                feedbackMessage = "Previous unavailable: no previous item / command disabled",
                feedbackIsWarningOrError = true
            )
            return
        }
        val actionLabel = if (restartCurrent) "seekTo(0L)" else "seekToPreviousMediaItem()"
        recordCommandTrace(
            control = "Previous",
            stage = CommandTraceStage.COMMAND_ACCEPTED,
            detail = "action=$actionLabel"
        )
        try {
            if (restartCurrent) {
                activeController.seekTo(0L)
            } else {
                activeController.seekToPreviousMediaItem()
            }
            if (activeController.playbackState == Player.STATE_IDLE ||
                activeController.playbackState == Player.STATE_ENDED
            ) activeController.prepare()
            recordCommandTrace(
                control = "Previous",
                stage = CommandTraceStage.COMMAND_DISPATCHED,
                detail = "$actionLabel sent to MediaController",
                feedbackMessage = "Previous sent ($actionLabel) — awaiting confirmation…"
            )
            syncFromPlayer(activeController)
            requestServiceDiagnostics(activeController, "after_previous")
        } catch (exception: Exception) {
            recordCommandTrace(
                control = "Previous",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = "${exception.javaClass.simpleName}: ${exception.message}",
                isError = true,
                feedbackMessage = "Previous failed: ${exception.message ?: exception.javaClass.simpleName}",
                feedbackIsWarningOrError = true
            )
            recordDiagnostic(event = "controlPreviousFailed", controllerConnected = true,
                error = PlaybackErrorDetail(exception.javaClass.simpleName, exception.message, null))
        }
    }

    fun skipToNext() {
        recordUiControlTap("skipToNext")
        recordCommandTrace(
            control = "Next",
            stage = CommandTraceStage.CLIENT_ENTERED,
            detail = "connected=${controller != null},queue=${_uiState.value.queue.size}"
        )
        val activeController = controller ?: run {
            recordCommandTrace(
                control = "Next",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Service disconnected — queued for reconnect",
                isError = true,
                feedbackMessage = "Service disconnected — Next queued, reconnecting…",
                feedbackIsWarningOrError = true
            )
            queueTransportCommandAndReconnect(PendingTransportCommand.SkipNext)
            return
        }
        val canSkipNext = activeController.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        recordCommandTrace(
            control = "Next",
            stage = CommandTraceStage.COMMAND_CHECKED,
            detail = "CMD_NEXT=$canSkipNext,shuffle=${activeController.shuffleModeEnabled},queueSize=${activeController.mediaItemCount}"
        )
        recordDiagnostic(
            event = "controlNext",
            trackId = activeController.currentMediaItem?.mediaId,
            controllerConnected = true,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState),
            note = "commandNext=$canSkipNext,shuffle=${activeController.shuffleModeEnabled}," +
                "queueSize=${activeController.mediaItemCount}"
        )
        if (activeController.mediaItemCount == 0) {
            recordCommandTrace(
                control = "Next",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Queue empty (0 items)",
                isError = true,
                feedbackMessage = "Next unavailable: queue is empty",
                feedbackIsWarningOrError = true
            )
            return
        }
        if (!canSkipNext) {
            recordCommandTrace(
                control = "Next",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM unavailable",
                isError = true,
                feedbackMessage = "Next unavailable: no next item / command disabled",
                feedbackIsWarningOrError = true
            )
            return
        }
        recordCommandTrace(
            control = "Next",
            stage = CommandTraceStage.COMMAND_ACCEPTED,
            detail = "action=seekToNextMediaItem()"
        )
        try {
            activeController.seekToNextMediaItem()
            if (activeController.playbackState == Player.STATE_IDLE ||
                activeController.playbackState == Player.STATE_ENDED
            ) activeController.prepare()
            recordCommandTrace(
                control = "Next",
                stage = CommandTraceStage.COMMAND_DISPATCHED,
                detail = "seekToNextMediaItem() sent to MediaController",
                feedbackMessage = "Next sent — awaiting confirmation…"
            )
            syncFromPlayer(activeController)
            requestServiceDiagnostics(activeController, "after_next")
        } catch (exception: Exception) {
            recordCommandTrace(
                control = "Next",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = "${exception.javaClass.simpleName}: ${exception.message}",
                isError = true,
                feedbackMessage = "Next failed: ${exception.message ?: exception.javaClass.simpleName}",
                feedbackIsWarningOrError = true
            )
            recordDiagnostic(event = "controlNextFailed", controllerConnected = true,
                error = PlaybackErrorDetail(exception.javaClass.simpleName, exception.message, null))
        }
    }

    fun skipToQueueIndex(index: Int) {
        recordUiControlTap("skipToQueueIndex", "index=$index")
        recordCommandTrace(
            control = "Queue item",
            stage = CommandTraceStage.CLIENT_ENTERED,
            detail = "index=$index,connected=${controller != null},queue=${_uiState.value.queue.size}"
        )
        val activeController = controller ?: run {
            recordCommandTrace(
                control = "Queue item",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Service disconnected — index=$index queued for reconnect",
                isError = true,
                feedbackMessage = "Service disconnected — Queue selection queued, reconnecting…",
                feedbackIsWarningOrError = true
            )
            queueTransportCommandAndReconnect(PendingTransportCommand.SkipToQueueIndex(index))
            return
        }
        val canSeekItem = activeController.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        val canPrepare = activeController.isCommandAvailable(Player.COMMAND_PREPARE)
        val canPlay = activeController.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)
        recordCommandTrace(
            control = "Queue item",
            stage = CommandTraceStage.COMMAND_CHECKED,
            detail = "index=$index,queueSize=${activeController.mediaItemCount},CMD_SEEK_ITEM=$canSeekItem,CMD_PREPARE=$canPrepare,CMD_PLAY_PAUSE=$canPlay"
        )
        recordDiagnostic(
            event = "controlQueueSelect",
            trackId = activeController.currentMediaItem?.mediaId,
            controllerConnected = true,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState),
            note = "index=$index,queueSize=${activeController.mediaItemCount},commandSeekItem=$canSeekItem,commandPrepare=$canPrepare,commandPlay=$canPlay"
        )
        if (index !in 0 until activeController.mediaItemCount) {
            recordCommandTrace(
                control = "Queue item",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Index $index out of range (0 until ${activeController.mediaItemCount})",
                isError = true,
                feedbackMessage = "Queue item unavailable: index $index out of range",
                feedbackIsWarningOrError = true
            )
            return
        }
        if (!canSeekItem) {
            recordCommandTrace(
                control = "Queue item",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Player.COMMAND_SEEK_TO_MEDIA_ITEM unavailable",
                isError = true,
                feedbackMessage = "Queue selection unavailable: COMMAND_SEEK_TO_MEDIA_ITEM disabled",
                feedbackIsWarningOrError = true
            )
            return
        }
        recordCommandTrace(
            control = "Queue item",
            stage = CommandTraceStage.COMMAND_ACCEPTED,
            detail = "action=seekTo(index=$index, 0L)"
        )
        try {
            activeController.seekTo(index, 0L)
            if ((activeController.playbackState == Player.STATE_IDLE ||
                    activeController.playbackState == Player.STATE_ENDED) && canPrepare
            ) {
                activeController.prepare()
            }
            if (canPlay) {
                activeController.play()
            }
            recordCommandTrace(
                control = "Queue item",
                stage = CommandTraceStage.COMMAND_DISPATCHED,
                detail = "seekTo(index=$index, 0L) sent to MediaController",
                feedbackMessage = "Track ${index + 1} requested — awaiting confirmation…"
            )
            syncFromPlayer(activeController)
            requestServiceDiagnostics(activeController, "after_queue_select")
        } catch (exception: Exception) {
            recordCommandTrace(
                control = "Queue item",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = "${exception.javaClass.simpleName}: ${exception.message}",
                isError = true,
                feedbackMessage = "Queue selection failed: ${exception.message ?: exception.javaClass.simpleName}",
                feedbackIsWarningOrError = true
            )
            recordDiagnostic(
                event = "controlQueueSelectFailed",
                controllerConnected = true,
                error = PlaybackErrorDetail(exception.javaClass.simpleName, exception.message, null)
            )
        }
    }

    fun seekTo(targetMs: Long) {
        recordUiControlTap("seekTo", "targetMs=$targetMs")
        recordCommandTrace(
            control = "Seek bar",
            stage = CommandTraceStage.CLIENT_ENTERED,
            detail = "targetMs=$targetMs,connected=${controller != null}"
        )
        val activeController = controller ?: run {
            recordCommandTrace(
                control = "Seek bar",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Service disconnected — seekTo(${targetMs}ms) queued for reconnect",
                isError = true,
                feedbackMessage = "Service disconnected — Seek queued, reconnecting…",
                feedbackIsWarningOrError = true
            )
            queueTransportCommandAndReconnect(PendingTransportCommand.SeekTo(targetMs))
            return
        }
        val canSeek = activeController.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        val rawDuration = activeController.duration
        recordCommandTrace(
            control = "Seek bar",
            stage = CommandTraceStage.COMMAND_CHECKED,
            detail = "CMD_SEEK_CURR=$canSeek,targetMs=$targetMs,durationMs=$rawDuration,queueSize=${activeController.mediaItemCount}"
        )
        recordDiagnostic(
            event = "controlSeek",
            trackId = activeController.currentMediaItem?.mediaId,
            controllerConnected = true,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState),
            note = "commandSeek=$canSeek,targetMs=$targetMs,durationMs=$rawDuration"
        )
        if (activeController.mediaItemCount == 0) {
            recordCommandTrace(
                control = "Seek bar",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Queue empty (0 items)",
                isError = true,
                feedbackMessage = "Seek unavailable: queue is empty",
                feedbackIsWarningOrError = true
            )
            return
        }
        if (!canSeek) {
            recordCommandTrace(
                control = "Seek bar",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM unavailable",
                isError = true,
                feedbackMessage = "Seek unavailable: COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM disabled",
                feedbackIsWarningOrError = true
            )
            return
        }
        val duration = rawDuration.takeIf { it > 0L } ?: _uiState.value.durationMs
        val clamped = PlaybackQueueLogic.clampSeekPosition(targetMs, duration)
        recordCommandTrace(
            control = "Seek bar",
            stage = CommandTraceStage.COMMAND_ACCEPTED,
            detail = "action=seekTo(${clamped}ms)"
        )
        try {
            activeController.seekTo(clamped)
            recordCommandTrace(
                control = "Seek bar",
                stage = CommandTraceStage.COMMAND_DISPATCHED,
                detail = "seekTo(${clamped}ms) sent to MediaController",
                feedbackMessage = "Seek to ${clamped}ms sent — awaiting confirmation…"
            )
            _uiState.value = _uiState.value.copy(positionMs = clamped)
            syncFromPlayer(activeController)
            requestServiceDiagnostics(activeController, "after_seek")
        } catch (exception: Exception) {
            recordCommandTrace(
                control = "Seek bar",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = "${exception.javaClass.simpleName}: ${exception.message}",
                isError = true,
                feedbackMessage = "Seek failed: ${exception.message ?: exception.javaClass.simpleName}",
                feedbackIsWarningOrError = true
            )
            recordDiagnostic(event = "controlSeekFailed", controllerConnected = true,
                error = PlaybackErrorDetail(exception.javaClass.simpleName, exception.message, null))
        }
    }

    fun toggleShuffle() {
        recordUiControlTap("toggleShuffle")
        recordCommandTrace(
            control = "Shuffle",
            stage = CommandTraceStage.CLIENT_ENTERED,
            detail = "connected=${controller != null}"
        )
        val activeController = controller ?: run {
            recordCommandTrace(
                control = "Shuffle",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Service disconnected — queued for reconnect",
                isError = true,
                feedbackMessage = "Service disconnected — Shuffle queued, reconnecting…",
                feedbackIsWarningOrError = true
            )
            queueTransportCommandAndReconnect(PendingTransportCommand.ToggleShuffle)
            return
        }
        val canSetShuffle = activeController.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)
        val nextShuffle = !activeController.shuffleModeEnabled
        recordCommandTrace(
            control = "Shuffle",
            stage = CommandTraceStage.COMMAND_CHECKED,
            detail = "CMD_SHUFFLE=$canSetShuffle,current=${activeController.shuffleModeEnabled},target=$nextShuffle"
        )
        recordDiagnostic(
            event = "controlShuffle",
            trackId = activeController.currentMediaItem?.mediaId,
            controllerConnected = true,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState),
            note = "commandSetShuffle=$canSetShuffle,current=${activeController.shuffleModeEnabled}"
        )
        if (!canSetShuffle) {
            recordCommandTrace(
                control = "Shuffle",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Player.COMMAND_SET_SHUFFLE_MODE unavailable",
                isError = true,
                feedbackMessage = "Shuffle unavailable: COMMAND_SET_SHUFFLE_MODE disabled",
                feedbackIsWarningOrError = true
            )
            return
        }
        recordCommandTrace(
            control = "Shuffle",
            stage = CommandTraceStage.COMMAND_ACCEPTED,
            detail = "action=setShuffleModeEnabled($nextShuffle)"
        )
        try {
            activeController.shuffleModeEnabled = nextShuffle
            recordCommandTrace(
                control = "Shuffle",
                stage = CommandTraceStage.COMMAND_DISPATCHED,
                detail = "setShuffleModeEnabled($nextShuffle) sent to MediaController",
                feedbackMessage = "Shuffle ${if (nextShuffle) "on" else "off"} sent — awaiting confirmation…"
            )
            syncFromPlayer(activeController)
            requestServiceDiagnostics(activeController, "after_shuffle")
        } catch (exception: Exception) {
            recordCommandTrace(
                control = "Shuffle",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = "${exception.javaClass.simpleName}: ${exception.message}",
                isError = true,
                feedbackMessage = "Shuffle failed: ${exception.message ?: exception.javaClass.simpleName}",
                feedbackIsWarningOrError = true
            )
            recordDiagnostic(event = "controlShuffleFailed", controllerConnected = true,
                error = PlaybackErrorDetail(exception.javaClass.simpleName, exception.message, null))
        }
    }

    fun cycleRepeatMode() {
        recordUiControlTap("cycleRepeatMode")
        recordCommandTrace(
            control = "Repeat",
            stage = CommandTraceStage.CLIENT_ENTERED,
            detail = "connected=${controller != null}"
        )
        val activeController = controller ?: run {
            recordCommandTrace(
                control = "Repeat",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Service disconnected — queued for reconnect",
                isError = true,
                feedbackMessage = "Service disconnected — Repeat queued, reconnecting…",
                feedbackIsWarningOrError = true
            )
            queueTransportCommandAndReconnect(PendingTransportCommand.CycleRepeat)
            return
        }
        val canSetRepeat = activeController.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)
        val currentRepeat = activeController.repeatMode.toRepeatOption()
        val next = PlaybackQueueLogic.nextRepeatMode(currentRepeat)
        recordCommandTrace(
            control = "Repeat",
            stage = CommandTraceStage.COMMAND_CHECKED,
            detail = "CMD_REPEAT=$canSetRepeat,from=$currentRepeat,to=$next"
        )
        recordDiagnostic(
            event = "controlRepeat",
            trackId = activeController.currentMediaItem?.mediaId,
            controllerConnected = true,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(activeController.playbackState),
            note = "commandSetRepeat=$canSetRepeat,from=$currentRepeat,to=$next"
        )
        if (!canSetRepeat) {
            recordCommandTrace(
                control = "Repeat",
                stage = CommandTraceStage.COMMAND_REJECTED,
                detail = "Player.COMMAND_SET_REPEAT_MODE unavailable",
                isError = true,
                feedbackMessage = "Repeat unavailable: COMMAND_SET_REPEAT_MODE disabled",
                feedbackIsWarningOrError = true
            )
            return
        }
        recordCommandTrace(
            control = "Repeat",
            stage = CommandTraceStage.COMMAND_ACCEPTED,
            detail = "action=setRepeatMode($next)"
        )
        try {
            activeController.repeatMode = next.toMedia3RepeatMode()
            recordCommandTrace(
                control = "Repeat",
                stage = CommandTraceStage.COMMAND_DISPATCHED,
                detail = "setRepeatMode($next) sent to MediaController",
                feedbackMessage = "Repeat ${next.name.lowercase()} sent — awaiting confirmation…"
            )
            syncFromPlayer(activeController)
            requestServiceDiagnostics(activeController, "after_repeat")
        } catch (exception: Exception) {
            recordCommandTrace(
                control = "Repeat",
                stage = CommandTraceStage.COMMAND_FAILED,
                detail = "${exception.javaClass.simpleName}: ${exception.message}",
                isError = true,
                feedbackMessage = "Repeat failed: ${exception.message ?: exception.javaClass.simpleName}",
                feedbackIsWarningOrError = true
            )
            recordDiagnostic(
                event = "controlRepeatFailed",
                controllerConnected = true,
                error = PlaybackErrorDetail(exception.javaClass.simpleName, exception.message, null)
            )
        }
    }

    private fun queueTransportCommandAndReconnect(command: PendingTransportCommand) {
        pendingTransportCommand = command
        recordDiagnostic(
            event = "transportCommandQueued",
            controllerConnected = false,
            note = "queued_pending_connect:${command.diagnosticName}"
        )
        connect()
    }

    private fun dispatchPendingTransportCommand(command: PendingTransportCommand) {
        when (command) {
            PendingTransportCommand.TogglePlayPause -> togglePlayPause()
            PendingTransportCommand.SkipPrevious -> skipToPrevious()
            PendingTransportCommand.SkipNext -> skipToNext()
            is PendingTransportCommand.SkipToQueueIndex -> skipToQueueIndex(command.index)
            is PendingTransportCommand.SeekTo -> seekTo(command.targetMs)
            PendingTransportCommand.ToggleShuffle -> toggleShuffle()
            PendingTransportCommand.CycleRepeat -> cycleRepeatMode()
        }
    }

    private fun scheduleAutoReconnectIfEligible() {
        if (isDisposed || !isInForeground || controller != null || isConnecting || controllerFuture != null) {
            return
        }
        if (autoReconnectAttempts >= MAX_AUTO_RECONNECT_ATTEMPTS) return
        autoReconnectAttempts++
        cancelScheduledReconnect()
        val delayMs = AUTO_RECONNECT_BASE_DELAY_MS * autoReconnectAttempts
        val runnable = Runnable {
            autoReconnectRunnable = null
            if (!isDisposed && isInForeground && controller == null && !isConnecting && controllerFuture == null) {
                recordDiagnostic(
                    event = "autoReconnect",
                    controllerConnected = false,
                    note = "attempt=$autoReconnectAttempts"
                )
                connect()
            }
        }
        autoReconnectRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelScheduledReconnect() {
        autoReconnectRunnable?.let(mainHandler::removeCallbacks)
        autoReconnectRunnable = null
    }

    fun clearError() {
        val event = diagnosticsRecorder.clearError(
            timestampEpochMs = System.currentTimeMillis(),
            source = "Client",
            reason = "user_dismiss"
        )
        _diagnosticsState.value = diagnosticsRecorder.currentSnapshot
        Log.d(PlaybackDiagnosticFormatter.LOG_TAG, event.toLogLine())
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
        mutateAudioProcessingState { state }
    }

    /**
     * Applies an immutable [transform] against the latest effective state (including any
     * optimistic, in-flight, or coalesced undispatched mutations) so rapid or same-frame
     * callbacks can never overwrite one another due to stale Compose state.
     */
    fun mutateAudioProcessingState(transform: (AudioProcessingState) -> AudioProcessingState) {
        val activeController = controller
        val action = audioProcessingSync.enqueueUserMutation(
            isConnected = activeController != null,
            transform = transform
        )
        _audioProcessingState.value = audioProcessingSync.currentSnapshot
        if (activeController == null) {
            if (audioProcessingSync.pendingUpdate != null) {
                connect()
            }
            return
        }
        handleSyncAction(activeController, action)
    }

    /**
     * Ensures any undispatched coalesced update is sent immediately when the client is
     * connected and no mutation IPC is currently in flight.
     */
    fun flushPendingAudioProcessingState() {
        val activeController = controller ?: return
        val action = audioProcessingSync.flushPendingUpdate(isConnected = true)
        handleSyncAction(activeController, action)
    }

    private fun handleSyncAction(activeController: MediaController, action: SyncAction) {
        when (action) {
            SyncAction.NONE -> Unit
            SyncAction.REQUEST_REFRESH -> {
                requestAudioProcessingRefresh(activeController, revertOnUnavailable = true)
            }
            is SyncAction.DISPATCH_UPDATE -> {
                sendAudioProcessingUpdate(activeController, action.state)
            }
        }
    }

    private fun requestAudioProcessingRefresh(
        activeController: MediaController,
        revertOnUnavailable: Boolean = false
    ) {
        val command = SessionCommand(AudioProcessingSessionContract.ACTION_GET_STATE, Bundle.EMPTY)
        if (!activeController.availableSessionCommands.contains(command)) {
            if (revertOnUnavailable) {
                audioProcessingSync.revertOptimisticStateIfIdle()
                _audioProcessingState.value = audioProcessingSync.currentSnapshot
            }
            return
        }
        val ticket = audioProcessingSync.beginRefresh()
        val future = activeController.sendCustomCommand(command, Bundle.EMPTY)
        future.addListener(
            {
                if (isDisposed || controller !== activeController) return@addListener
                try {
                    val result = future.get()
                    if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                        audioProcessingSync.onRefreshCompleted(
                            ticket = ticket,
                            serviceSnapshot = result.extras.toAudioProcessingRuntimeSnapshot()
                        )
                        _audioProcessingState.value = audioProcessingSync.currentSnapshot
                    } else if (revertOnUnavailable) {
                        audioProcessingSync.revertOptimisticStateIfIdle(ticket)
                        _audioProcessingState.value = audioProcessingSync.currentSnapshot
                    }
                } catch (_: Exception) {
                    if (revertOnUnavailable) {
                        audioProcessingSync.revertOptimisticStateIfIdle(ticket)
                        _audioProcessingState.value = audioProcessingSync.currentSnapshot
                    }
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
        if (!activeController.availableSessionCommands.contains(command)) {
            val action = audioProcessingSync.onMutationUnavailable()
            _audioProcessingState.value = audioProcessingSync.currentSnapshot
            handleSyncAction(activeController, action)
            return
        }
        val mutationSeq = audioProcessingSync.onMutationDispatched(normalized)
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
                val action = try {
                    val result = future.get()
                    val snapshot = if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                        result.extras.toAudioProcessingRuntimeSnapshot()
                    } else {
                        null
                    }
                    audioProcessingSync.onMutationCompleted(
                        seq = mutationSeq,
                        succeeded = result.resultCode == SessionResult.RESULT_SUCCESS && snapshot != null,
                        serviceSnapshot = snapshot,
                        isConnected = true
                    )
                } catch (_: Exception) {
                    audioProcessingSync.onMutationCompleted(
                        seq = mutationSeq,
                        succeeded = false,
                        serviceSnapshot = null,
                        isConnected = true
                    )
                }
                _audioProcessingState.value = audioProcessingSync.currentSnapshot
                handleSyncAction(activeController, action)
            },
            mainExecutor
        )
    }

    private fun applyPlayTracks(
        activeController: MediaController,
        tracks: List<AudioTrack>,
        selectedTrackId: Long
    ) {
        val selection = PlaybackQueueLogic.startQueueAt(tracks, selectedTrackId) ?: run {
            val detail = PlaybackErrorDetail(
                errorCodeName = "TRACK_NOT_IN_QUEUE",
                message = "Selected track $selectedTrackId was not found in the queue.",
                cause = null
            )
            recordDiagnostic(
                event = "applyPlayTracks",
                trackId = selectedTrackId.toString(),
                controllerConnected = true,
                error = detail,
                note = "startQueueAt_returned_null"
            )
            _uiState.value = _uiState.value.copy(errorMessage = detail.toDisplayString())
            return
        }
        val selectedTrack = selection.queue.getOrNull(selection.startIndex)
        recordDiagnostic(
            event = "applyPlayTracks",
            trackId = selectedTrack?.id?.toString() ?: selectedTrackId.toString(),
            mediaUri = selectedTrack?.contentUri?.toString(),
            mimeType = selectedTrack?.mimeType,
            controllerConnected = true,
            note = "queueSize=${selection.queue.size},startIndex=${selection.startIndex}"
        )
        val mediaItems = selection.queue.map(::toMediaItem)
        activeController.setMediaItems(mediaItems, selection.startIndex, 0L)
        activeController.prepare()
        activeController.play()
        // Keep any existing playback error visible until playback actually succeeds or is explicitly cleared.
        syncFromPlayer(activeController)
        requestServiceDiagnostics(activeController, "after_applyPlayTracks")
    }

    /**
     * Reads the authoritative player state from the MediaSessionService after a queue request.
     * Client-side state alone cannot reveal whether the service accepted or prepared the queue.
     */
    private fun requestServiceDiagnostics(
        activeController: MediaController,
        requestReason: String
    ) {
        val command = SessionCommand(PlaybackDiagnosticsSessionContract.ACTION_GET_STATE, Bundle.EMPTY)
        if (!activeController.availableSessionCommands.contains(command)) {
            recordDiagnostic(
                event = "serviceDiagnosticsUnavailable",
                controllerConnected = true,
                note = "request=$requestReason"
            )
            return
        }
        val future = activeController.sendCustomCommand(command, Bundle.EMPTY)
        future.addListener(
            {
                if (isDisposed || controller !== activeController) return@addListener
                try {
                    val result = future.get()
                    if (result.resultCode != SessionResult.RESULT_SUCCESS) {
                        recordDiagnostic(
                            event = "serviceDiagnosticsRequestFailed",
                            controllerConnected = true,
                            note = "resultCode=" + result.resultCode + ",request=" + requestReason
                        )
                        return@addListener
                    }
                    val extras = result.extras
                    val queueSize = extras.getInt(PlaybackDiagnosticsSessionContract.KEY_QUEUE_SIZE, 0)
                    val audioSessionId = extras.getString(
                        PlaybackDiagnosticsSessionContract.KEY_AUDIO_SESSION_ID
                    ) ?: PlaybackDiagnosticFormatter.AUDIO_SESSION_UNSET_LABEL
                    // The service owns the authoritative queue. Keep the diagnostics header in
                    // sync with that value instead of leaving it at the client-side default.
                    diagnosticsRecorder.syncState(
                        queueSize = queueSize,
                        availableCommandsSummary = summarizeAvailableCommands(activeController),
                        audioSessionId = audioSessionId
                    )
                    val errorText = extras.getString(PlaybackDiagnosticsSessionContract.KEY_ERROR)
                    val serviceTraceEntries = ServiceCommandTraceCodec.decode(
                        extras.getString(PlaybackDiagnosticsSessionContract.KEY_SERVICE_TRACE)
                    )
                    diagnosticsRecorder.mergeServiceTraceEntries(serviceTraceEntries)
                    val processorTiming = AudioPipelineTimingCodec.decodeSnapshot(
                        extras.getString(PlaybackDiagnosticsSessionContract.KEY_PROCESSOR_TIMING)
                    )
                    val screenTimingSnapshots = AudioPipelineTimingCodec.decodeEvents(
                        extras.getString(PlaybackDiagnosticsSessionContract.KEY_SCREEN_TIMING_SNAPSHOTS)
                    )
                    diagnosticsRecorder.updatePipelineTiming(
                        processorTiming = processorTiming,
                        screenTimingSnapshots = screenTimingSnapshots
                    )
                    val error = errorText?.takeIf { it.isNotBlank() }?.let {
                        PlaybackErrorDetail(
                            errorCodeName = "SERVICE_PLAYER_ERROR",
                            message = it,
                            cause = null
                        )
                    }
                    diagnosticsRecorder.record(
                        timestampEpochMs = System.currentTimeMillis(),
                        source = "Service",
                        event = "playerSnapshot",
                        trackId = extras.getString(PlaybackDiagnosticsSessionContract.KEY_TRACK_ID),
                        mediaUri = extras.getString(PlaybackDiagnosticsSessionContract.KEY_MEDIA_URI),
                        mimeType = extras.getString(PlaybackDiagnosticsSessionContract.KEY_MIME_TYPE),
                        controllerConnected = true,
                        playbackState = extras.getString(
                            PlaybackDiagnosticsSessionContract.KEY_PLAYBACK_STATE
                        ),
                        playWhenReady = extras.getBoolean(
                            PlaybackDiagnosticsSessionContract.KEY_PLAY_WHEN_READY,
                            false
                        ),
                        isPlaying = extras.getBoolean(
                            PlaybackDiagnosticsSessionContract.KEY_IS_PLAYING,
                            false
                        ),
                        suppressionReason = extras.getString(
                            PlaybackDiagnosticsSessionContract.KEY_SUPPRESSION
                        ),
                        error = error,
                        note = "queueSize=" + queueSize + ",request=" + requestReason
                    )
                    _diagnosticsState.value = diagnosticsRecorder.currentSnapshot
                } catch (exception: Exception) {
                    recordDiagnostic(
                        event = "serviceDiagnosticsRequestFailed",
                        controllerConnected = true,
                        note = "exception=" + exception.javaClass.simpleName + ":" + exception.message
                    )
                }
            },
            mainExecutor
        )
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
                        durationMs = meta.extras
                            ?.getLong(MEDIA_METADATA_DURATION_MS_KEY)
                            ?.takeIf { it > 0L }
                            ?.let { metadataDuration ->
                                if (i == currentIndex) player.duration.takeIf { it > 0L } ?: metadataDuration
                                else metadataDuration
                            }
                            ?: if (i == currentIndex) player.duration.takeIf { it > 0L } ?: 0L else 0L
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
        val metadataDurationMs = queue.getOrNull(currentIndex)?.durationMs ?: 0L
        val durationMs = player.duration.takeIf { it > 0L } ?: metadataDurationMs
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val playerError = player.playerError
        val hasPlayerError = playerError != null
        val shouldClear = PlaybackDiagnosticFormatter.shouldClearError(
            playerHasError = hasPlayerError,
            isPlaying = player.isPlaying,
            isExplicitReset = false
        )
        val existingError = when {
            hasPlayerError -> PlaybackQueueLogic.formatPlaybackError(playerError?.errorCodeName)
            shouldClear -> null
            else -> _uiState.value.errorMessage
        }

        val currentItem = player.currentMediaItem
        val stateLabel = PlaybackDiagnosticFormatter.playbackStateLabel(player.playbackState)
        val suppressionLabel = PlaybackDiagnosticFormatter.suppressionReasonLabel(
            player.playbackSuppressionReason
        )
        val currentDiag = _diagnosticsState.value
        val playerErrorDetail = playerError?.let {
            PlaybackErrorDetail(
                errorCodeName = it.errorCodeName,
                message = it.message,
                cause = PlaybackDiagnosticFormatter.formatCause(it.cause)
            )
        }
        if (playerErrorDetail != null && playerErrorDetail != currentDiag.lastError) {
            recordDiagnostic(
                event = "syncPlayerError",
                trackId = currentItem?.mediaId,
                mediaUri = currentItem?.localConfiguration?.uri?.toString(),
                mimeType = currentItem?.localConfiguration?.mimeType,
                controllerConnected = true,
                playbackState = stateLabel,
                playWhenReady = player.playWhenReady,
                isPlaying = player.isPlaying,
                suppressionReason = suppressionLabel,
                error = playerErrorDetail
            )
        } else if (shouldClear && currentDiag.lastError != null) {
            recordDiagnostic(
                event = "playbackActive",
                trackId = currentItem?.mediaId,
                mediaUri = currentItem?.localConfiguration?.uri?.toString(),
                mimeType = currentItem?.localConfiguration?.mimeType,
                controllerConnected = true,
                playbackState = stateLabel,
                playWhenReady = player.playWhenReady,
                isPlaying = player.isPlaying,
                suppressionReason = suppressionLabel,
                clearError = true,
                successfulTransitionLabel = "isPlaying=true ($stateLabel)"
            )
        } else {
            val updated = diagnosticsRecorder.syncState(
                serviceConnected = true,
                selectedTrackId = currentItem?.mediaId,
                mediaUri = currentItem?.localConfiguration?.uri?.toString(),
                mimeType = currentItem?.localConfiguration?.mimeType,
                playbackState = stateLabel,
                playWhenReady = player.playWhenReady,
                isPlaying = player.isPlaying,
                suppressionReason = suppressionLabel,
                lastError = playerErrorDetail,
                queueSize = count,
                availableCommandsSummary = summarizeAvailableCommands(player)
            )
            if (updated != currentDiag) {
                _diagnosticsState.value = updated
            }
        }

        _uiState.value = PlaybackUiState(
            isConnected = true,
            isConnecting = false,
            queue = queue,
            currentIndex = currentIndex,
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady,
            status = status,
            positionMs = positionMs,
            durationMs = durationMs,
            shuffleEnabled = player.shuffleModeEnabled,
            repeatMode = player.repeatMode.toRepeatOption(),
            hasPreviousMediaItem = player.hasPreviousMediaItem(),
            hasNextMediaItem = player.hasNextMediaItem(),
            errorMessage = existingError
        )

        if (player.isPlaying) {
            startProgressPolling()
        } else {
            stopProgressPolling()
        }
    }

    private fun summarizeAvailableCommands(player: Player): String = buildString {
        append("PP=").append(player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
        append(" Prev=").append(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        append(" Next=").append(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        append(" Seek=").append(player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        append(" SeekIdx=").append(player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
        append(" Shuf=").append(player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))
        append(" Rep=").append(player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
        append(" Prep=").append(player.isCommandAvailable(Player.COMMAND_PREPARE))
        append(" Timeline=").append(player.isCommandAvailable(Player.COMMAND_GET_TIMELINE))
        append(" CurrentItem=").append(player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
        append(" Metadata=").append(player.isCommandAvailable(Player.COMMAND_GET_METADATA))
    }

    private fun recordDiagnostic(
        event: String,
        trackId: String? = null,
        mediaUri: String? = null,
        mimeType: String? = null,
        controllerConnected: Boolean? = null,
        playbackState: String? = null,
        playWhenReady: Boolean? = null,
        isPlaying: Boolean? = null,
        suppressionReason: String? = null,
        error: PlaybackErrorDetail? = null,
        clearError: Boolean = false,
        successfulTransitionLabel: String? = null,
        note: String? = null
    ): PlaybackDiagnosticEvent {
        val entry = diagnosticsRecorder.record(
            timestampEpochMs = System.currentTimeMillis(),
            source = "Client",
            event = event,
            trackId = trackId,
            mediaUri = mediaUri,
            mimeType = mimeType,
            controllerConnected = controllerConnected,
            playbackState = playbackState,
            playWhenReady = playWhenReady,
            isPlaying = isPlaying,
            suppressionReason = suppressionReason,
            error = error,
            clearError = clearError,
            successfulTransitionLabel = successfulTransitionLabel,
            note = note
        )
        _diagnosticsState.value = diagnosticsRecorder.currentSnapshot
        val line = entry.toLogLine()
        when {
            error != null -> Log.e(PlaybackDiagnosticFormatter.LOG_TAG, line)
            controllerConnected == false ||
                (suppressionReason != null && suppressionReason != PlaybackDiagnosticFormatter.SUPPRESSION_NONE_LABEL) ->
                Log.w(PlaybackDiagnosticFormatter.LOG_TAG, line)
            else -> Log.d(PlaybackDiagnosticFormatter.LOG_TAG, line)
        }
        return entry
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
            .setExtras(Bundle().apply {
                putLong(MEDIA_METADATA_DURATION_MS_KEY, track.durationMs.coerceAtLeast(0L))
            })
            .build()

        return MediaItem.Builder()
            .setMediaId(track.id.toString())
            .setUri(track.contentUri)
            .setMimeType(track.mimeType)
            .setMediaMetadata(metadata)
            .build()
    }

    companion object {
        internal const val MEDIA_METADATA_DURATION_MS_KEY = "com.auralis.music.metadata.DURATION_MS"
        private const val PROGRESS_POLL_INTERVAL_MS = 500L
        private const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
        private const val DUPLICATE_TAP_WINDOW_MS = 350L
        private const val MAX_AUTO_RECONNECT_ATTEMPTS = 2
        private const val AUTO_RECONNECT_BASE_DELAY_MS = 400L
    }
}

internal sealed class SyncAction {
    object NONE : SyncAction()
    object REQUEST_REFRESH : SyncAction()
    data class DISPATCH_UPDATE(val state: AudioProcessingState) : SyncAction()
}

internal data class RefreshTicket(
    val refreshSeq: Long,
    val mutationSeqAtDispatch: Long
)

/**
 * Pure-Kotlin synchronization state machine governing optimistic audio-processing updates,
 * cumulative same-frame transforms, single-flight IPC coalescing, out-of-order MediaSession
 * responses, stale refresh suppression, offline queueing, disconnect/reconnect semantics, and
 * failure reconciliation.
 *
 * Invariants:
 * - Every mutation transforms [effectiveState] (including in-flight and coalesced pending
 *   updates), never a potentially stale Compose snapshot.
 * - At most one `ACTION_UPDATE_STATE` IPC is kept in flight; intermediate rapid slider
 *   events coalesce into a single latest undispatched state dispatched as soon as the queue
 *   becomes idle.
 * - An older service response must never silently overwrite a newer user setting; if the
 *   latest mutation fails with no newer pending update, the client reconciles back to the
 *   authoritative service state instead of staying indefinitely optimistic.
 */
internal class AudioProcessingSyncStateMachine(
    initialSnapshot: AudioProcessingRuntimeSnapshot = AudioProcessingRuntimeSnapshot.DEFAULT
) {
    private var snapshot: AudioProcessingRuntimeSnapshot = initialSnapshot
    private var lastConfirmedState: AudioProcessingState = initialSnapshot.state
    private var lastConfirmedMutationSeq: Long = 0L
    private var pendingCoalescedState: AudioProcessingState? = null
    private var lastDispatchedState: AudioProcessingState? = null
    private var mutationSeq: Long = 0L
    private var refreshSeq: Long = 0L
    private var activeMutationCount: Int = 0
    private var needsReconcileOnIdle: Boolean = false

    val currentSnapshot: AudioProcessingRuntimeSnapshot
        get() = snapshot

    val effectiveState: AudioProcessingState
        get() = pendingCoalescedState ?: lastDispatchedState ?: snapshot.state

    val pendingUpdate: AudioProcessingState?
        get() = pendingCoalescedState

    val hasInFlightOrPendingMutation: Boolean
        get() = activeMutationCount > 0 || pendingCoalescedState != null

    /**
     * Applies [transform] to [effectiveState], updates the optimistic snapshot immediately,
     * and either dispatches immediately (when connected and idle) or coalesces into
     * [pendingCoalescedState] (when disconnected or an update IPC is already in flight).
     */
    fun enqueueUserMutation(
        isConnected: Boolean,
        transform: (AudioProcessingState) -> AudioProcessingState
    ): SyncAction {
        val baseline = effectiveState
        val normalized = AudioProcessingOperations.normalize(transform(baseline))
        if (baseline.hasSameSettingsAs(normalized)) {
            return SyncAction.NONE
        }
        snapshot = snapshot.copy(state = normalized)
        needsReconcileOnIdle = false
        return if (isConnected && activeMutationCount == 0) {
            pendingCoalescedState = null
            lastDispatchedState = normalized
            SyncAction.DISPATCH_UPDATE(normalized)
        } else {
            pendingCoalescedState = normalized
            SyncAction.NONE
        }
    }

    fun enqueueUserUpdate(
        rawState: AudioProcessingState,
        isConnected: Boolean
    ): SyncAction = enqueueUserMutation(isConnected) { rawState }

    fun flushPendingUpdate(isConnected: Boolean): SyncAction {
        if (!isConnected || activeMutationCount > 0) return SyncAction.NONE
        val pending = pendingCoalescedState ?: return SyncAction.NONE
        pendingCoalescedState = null
        lastDispatchedState = pending
        needsReconcileOnIdle = false
        return SyncAction.DISPATCH_UPDATE(pending)
    }

    fun onMutationDispatched(normalized: AudioProcessingState): Long {
        val seq = ++mutationSeq
        activeMutationCount++
        lastDispatchedState = normalized
        if (pendingCoalescedState == null) {
            snapshot = snapshot.copy(state = normalized)
        }
        needsReconcileOnIdle = false
        return seq
    }

    fun onMutationUnavailable(): SyncAction {
        lastDispatchedState = null
        pendingCoalescedState = null
        needsReconcileOnIdle = false
        if (activeMutationCount == 0) {
            snapshot = snapshot.copy(state = lastConfirmedState)
        }
        return SyncAction.REQUEST_REFRESH
    }

    fun onMutationCompleted(
        seq: Long,
        succeeded: Boolean,
        serviceSnapshot: AudioProcessingRuntimeSnapshot?,
        isConnected: Boolean = true
    ): SyncAction {
        activeMutationCount = (activeMutationCount - 1).coerceAtLeast(0)
        val isLatestMutation = seq == mutationSeq

        if (succeeded && serviceSnapshot != null) {
            if (seq >= lastConfirmedMutationSeq) {
                lastConfirmedState = serviceSnapshot.state
                lastConfirmedMutationSeq = seq
            }
            if (isLatestMutation && pendingCoalescedState == null) {
                lastDispatchedState = null
                needsReconcileOnIdle = false
                snapshot = serviceSnapshot
                return SyncAction.NONE
            }
            snapshot = snapshot.copy(
                isProcessorActive = serviceSnapshot.isProcessorActive,
                sampleRateHz = serviceSnapshot.sampleRateHz,
                bypassedBandMask = serviceSnapshot.bypassedBandMask
            )
        } else if (isLatestMutation) {
            needsReconcileOnIdle = true
        }

        if (activeMutationCount == 0) {
            val nextPending = pendingCoalescedState
            if (nextPending != null) {
                if (!isConnected) return SyncAction.NONE
                pendingCoalescedState = null
                lastDispatchedState = nextPending
                needsReconcileOnIdle = false
                return SyncAction.DISPATCH_UPDATE(nextPending)
            }
            if (needsReconcileOnIdle) {
                lastDispatchedState = null
                needsReconcileOnIdle = false
                return SyncAction.REQUEST_REFRESH
            }
        }
        return SyncAction.NONE
    }

    fun beginRefresh(): RefreshTicket = RefreshTicket(
        refreshSeq = ++refreshSeq,
        mutationSeqAtDispatch = mutationSeq
    )

    fun onRefreshCompleted(
        ticket: RefreshTicket,
        serviceSnapshot: AudioProcessingRuntimeSnapshot?
    ) {
        if (ticket.refreshSeq < refreshSeq || serviceSnapshot == null) return
        if (ticket.mutationSeqAtDispatch >= lastConfirmedMutationSeq) {
            lastConfirmedState = serviceSnapshot.state
            lastConfirmedMutationSeq = ticket.mutationSeqAtDispatch
        }
        val hasNewerLocalChange =
            ticket.mutationSeqAtDispatch != mutationSeq ||
                activeMutationCount > 0 ||
                pendingCoalescedState != null
        snapshot = if (hasNewerLocalChange) {
            snapshot.copy(
                isProcessorActive = serviceSnapshot.isProcessorActive,
                sampleRateHz = serviceSnapshot.sampleRateHz,
                bypassedBandMask = serviceSnapshot.bypassedBandMask
            )
        } else {
            serviceSnapshot
        }
    }

    fun revertOptimisticStateIfIdle(ticket: RefreshTicket? = null) {
        if (ticket != null && (ticket.refreshSeq < refreshSeq || ticket.mutationSeqAtDispatch != mutationSeq)) {
            return
        }
        if (activeMutationCount == 0 && pendingCoalescedState == null) {
            lastDispatchedState = null
            needsReconcileOnIdle = false
            snapshot = snapshot.copy(state = lastConfirmedState)
        }
    }

    fun onSessionExtras(serviceSnapshot: AudioProcessingRuntimeSnapshot?) {
        if (serviceSnapshot == null) return
        lastConfirmedState = serviceSnapshot.state
        snapshot = if (hasInFlightOrPendingMutation) {
            snapshot.copy(
                isProcessorActive = serviceSnapshot.isProcessorActive,
                sampleRateHz = serviceSnapshot.sampleRateHz,
                bypassedBandMask = serviceSnapshot.bypassedBandMask
            )
        } else {
            serviceSnapshot
        }
    }

    fun consumePendingUpdateForReconnect(): AudioProcessingState? {
        val pending = pendingCoalescedState ?: return null
        pendingCoalescedState = null
        lastDispatchedState = pending
        return pending
    }

    fun onUnexpectedDisconnect() {
        activeMutationCount = 0
        lastDispatchedState = null
        needsReconcileOnIdle = false
        snapshot = snapshot.copy(
            isProcessorActive = false,
            sampleRateHz = 0,
            bypassedBandMask = AudioProcessingSessionContract.ALL_BANDS_MASK
        )
    }

    fun onExplicitDisconnect() {
        pendingCoalescedState = null
        lastDispatchedState = null
        activeMutationCount = 0
        needsReconcileOnIdle = false
        refreshSeq++
        mutationSeq++
        lastConfirmedMutationSeq = mutationSeq
        snapshot = snapshot.copy(
            isProcessorActive = false,
            sampleRateHz = 0,
            bypassedBandMask = AudioProcessingSessionContract.ALL_BANDS_MASK
        )
    }
}
