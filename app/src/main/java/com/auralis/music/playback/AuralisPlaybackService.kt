package com.auralis.music.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.auralis.music.MainActivity
import com.auralis.music.R
import com.auralis.music.audio.dsp.AudioProcessingCodec
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingSharedPreferencesStore
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.audio.media3.AuralisEqualizerAudioProcessor
import com.auralis.music.audio.media3.AudioPipelineTimingCodec
import com.auralis.music.audio.media3.AudioPipelineTimingRingBuffer
import com.auralis.music.audio.media3.AudioProcessorTimingSnapshot
import com.auralis.music.audio.visualization.AudioVisualizationHub
import com.auralis.music.audio.visualization.AudioVisualizationPipeline
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.roundToLong

/**
 * Dedicated foreground MediaSessionService owning the single ExoPlayer instance.
 * Restores persisted queue/preferences without auto-playing, persists playback updates,
 * handles audio focus, becoming-noisy events, notifications, and lifecycle cleanup.
 */
@OptIn(UnstableApi::class)
class AuralisPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var primaryExoPlayer: ExoPlayer? = null
    private var playerListener: Player.Listener? = null
    private var audioProcessingCoordinator: AudioProcessingCoordinator? = null
    private var crossfadeCoordinator: CrossfadePlaybackCoordinator? = null
    private var visualizationPipeline: AudioVisualizationPipeline? = null
    private val visLock = Any()
    private var visThread: HandlerThread? = null
    private var visHandler: Handler? = null
    private var visDestroyed = false
    @Volatile
    private var isPlaybackPlayingForVis = false
    private var lastPublishedAudioProcessingSnapshot: AudioProcessingRuntimeSnapshot? = null
    private lateinit var stateStore: PlaybackStateStore
    private val persistHandler = Handler(Looper.getMainLooper())
    private val commandTraceBuffer = ServiceCommandTraceBuffer()
    private val screenTimingBuffer = AudioPipelineTimingRingBuffer()
    private val pendingTimingSnapshotRunnables = mutableListOf<Runnable>()
    private val audioSessionIdTracker = AudioSessionIdTracker()
    private val audioProcessorEventSeq = AtomicLong(0L)
    private val screenReceiverGuard = LifecycleRegistrationGuard()
    private val audioDeviceCallbackGuard = LifecycleRegistrationGuard()
    private var screenStateReceiver: BroadcastReceiver? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var powerManager: PowerManager? = null
    private var audioManager: AudioManager? = null
    private var hasUserMutatedQueue = false

    private val visualizationTickRunnable = object : Runnable {
        override fun run() {
            val pipeline = visualizationPipeline ?: return
            val isPlaying = isPlaybackPlayingForVis
            val hasConsumer = AudioVisualizationHub.activeConsumerCount > 0
            val config = pipeline.currentConfig
            if (!hasConsumer || !config.enabled) {
                pipeline.processPendingAndPublish(SystemClock.elapsedRealtime(), isPlaying)
                return
            }
            pipeline.processPendingAndPublish(SystemClock.elapsedRealtime(), isPlaying)
            if (isPlaying || pipeline.needsDecayTick()) {
                synchronized(visLock) {
                    if (!visDestroyed) {
                        visHandler?.postDelayed(this, config.refreshRate.intervalMs)
                    }
                }
            }
        }
    }

    private val periodicPersistRunnable = object : Runnable {
        override fun run() {
            val player = mediaSession?.player
            if (player != null && player.isPlaying) {
                observeAudioSessionIdChange(primaryExoPlayer, "periodicCheck")
                persistCurrentState(player)
                publishAudioProcessingExtrasIfChanged()
                persistHandler.postDelayed(this, PERIODIC_PERSIST_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(SharedPreferencesKeyValueStore(applicationContext))

        // Load and publish persisted EQ/limiter state before creating or preparing ExoPlayer.
        val audioProcessingStore = AudioProcessingStore(
            AudioProcessingSharedPreferencesStore(applicationContext)
        )
        val visPipeline = AudioVisualizationPipeline()
        visualizationPipeline = visPipeline
        synchronized(visLock) {
            visDestroyed = false
        }
        val coordinator = AudioProcessingCoordinator(
            store = audioProcessingStore,
            processorFactory = {
                AuralisEqualizerAudioProcessor(
                    visualizationTap = visPipeline,
                    onLifecycleEvent = ::recordAudioProcessorLifecycleEvent
                )
            }
        )
        coordinator.initializeAndPublishInitialState()
        audioProcessingCoordinator = coordinator
        AudioVisualizationHub.attach(
            pipeline = visPipeline,
            onConsumerCountChanged = { _ -> scheduleVisualizationTick() }
        )

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        // Preserve DefaultRenderersFactory / DefaultAudioSink defaults while injecting the single
        // AuralisEqualizerAudioProcessor instance into the PCM audio pipeline.
        // - Gapless playback: Media3's single ExoPlayer playlist reuses renderers and DefaultAudioSink
        //   across consecutive compatible items with zero artificial silence when crossfade is disabled
        //   (or ineligible per PlaybackTransitionPolicy).
        // - Decoder resilience: enableDecoderFallback lets ExoPlayer try alternate decoders on codec
        //   init failure instead of halting queue playback prematurely.
        // - Offload default: AudioOffloadPreferences remains disabled by default in Media3 so PCM
        //   tracks stay routed through AuralisEqualizerAudioProcessor and the post-DSP visualization tap.
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParameters: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
                    .setAudioProcessors(coordinator.audioProcessors())
                    .build()
            }
        }.setEnableDecoderFallback(true)

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        primaryExoPlayer = player
        powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        restorePersistedPlayback(player)

        val crossfade = CrossfadePlaybackCoordinator(
            context = this,
            primaryPlayer = player,
            audioAttributes = audioAttributes,
            initialConfig = coordinator.currentAudioProcessingState().toCrossfadeConfig(),
            initialAudioProcessingState = coordinator.currentAudioProcessingState()
        )
        crossfadeCoordinator = crossfade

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
                if (events.containsAny(
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_TRACKS_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_POSITION_DISCONTINUITY
                    )
                ) {
                    observeAudioSessionIdChange(primaryExoPlayer, "playerEvents")
                    publishAudioProcessingExtrasIfChanged()
                }
                if (player.isPlaying) {
                    startPeriodicPersist()
                } else {
                    stopPeriodicPersist()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlaybackPlayingForVis = isPlaying
                scheduleVisualizationTick()
                crossfadeCoordinator?.onPrimaryIsPlayingChanged(isPlaying)
                recordPlaybackLifecycleTrace(
                    event = "isPlayingChanged",
                    player = player,
                    isPlayingOverride = isPlaying,
                    sessionReason = "isPlayingChanged"
                )
                logServiceEvent(
                    event = "isPlayingChanged",
                    player = player,
                    isPlayingOverride = isPlaying
                )
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                crossfadeCoordinator?.onPrimaryPlayWhenReadyChanged(playWhenReady)
                recordPlaybackLifecycleTrace(
                    event = "playWhenReadyChanged",
                    player = player,
                    playWhenReadyOverride = playWhenReady,
                    extra = "reason=$reason",
                    sessionReason = "playWhenReadyChanged"
                )
                logServiceEvent(
                    event = "playWhenReadyChanged",
                    player = player,
                    playWhenReadyOverride = playWhenReady,
                    note = "reason=$reason"
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    isPlaybackPlayingForVis = false
                    scheduleVisualizationTick()
                }
                crossfadeCoordinator?.onPrimaryPlaybackStateChanged(playbackState)
                recordPlaybackLifecycleTrace(
                    event = "playbackStateChanged",
                    player = player,
                    playbackStateOverride = playbackState,
                    sessionReason = "playbackStateChanged"
                )
                logServiceEvent(
                    event = "playbackStateChanged",
                    player = player,
                    playbackStateOverride = playbackState
                )
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                recordPlaybackLifecycleTrace(
                    event = "suppressionReasonChanged",
                    player = player,
                    suppressionOverride = playbackSuppressionReason,
                    sessionReason = "suppressionReasonChanged"
                )
                logServiceEvent(
                    event = "suppressionReasonChanged",
                    player = player,
                    suppressionOverride = playbackSuppressionReason
                )
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                crossfadeCoordinator?.onPrimaryPositionDiscontinuity(
                    reason = reason,
                    newWindowIndex = newPosition.mediaItemIndex,
                    newPositionMs = newPosition.positionMs
                )
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                crossfadeCoordinator?.onPrimaryMediaItemTransition(
                    newMediaId = mediaItem?.mediaId,
                    reason = reason
                )
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                crossfadeCoordinator?.onPrimaryTimelineChanged(reason)
            }

            override fun onPlayerError(error: PlaybackException) {
                val detail = PlaybackErrorDetail(
                    errorCodeName = error.errorCodeName,
                    message = error.message,
                    cause = PlaybackDiagnosticFormatter.formatCause(error.cause)
                )
                logServiceEvent(
                    event = "onPlayerError",
                    player = player,
                    isPlayingOverride = false,
                    error = detail
                )
                isPlaybackPlayingForVis = false
                scheduleVisualizationTick()
                crossfadeCoordinator?.cancelActiveTransition()
                player.playWhenReady = false
                stopPeriodicPersist()
                persistCurrentState(player)
                publishAudioProcessingExtrasIfChanged()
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

        val sessionCallback = object : MediaSession.Callback {
            override fun onAddMediaItems(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: List<MediaItem>
            ): ListenableFuture<List<MediaItem>> {
                val firstItem = mediaItems.firstOrNull()
                val playableCount = mediaItems.count { it.localConfiguration != null }
                logServiceEvent(
                    event = "onAddMediaItems",
                    player = session.player,
                    controllerConnected = true,
                    note = "pkg=${controller.packageName},requested=${mediaItems.size}," +
                        "playable=${playableCount},firstMediaId=${firstItem?.mediaId}," +
                        "firstUri=${firstItem?.localConfiguration?.uri}"
                )
                // The client already supplies URI-backed MediaItems. Return them explicitly so
                // MediaController playlist requests are accepted by this MediaSession.
                return Futures.immediateFuture(mediaItems)
            }

            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo
            ): MediaSession.ConnectionResult {
                val defaultResult = super.onConnect(session, controller)
                if (controller.packageName != packageName) {
                    logServiceEvent(
                        event = "onConnect",
                        player = session.player,
                        controllerConnected = defaultResult.isAccepted,
                        note = "external_pkg=${controller.packageName},accepted=${defaultResult.isAccepted}"
                    )
                    return defaultResult
                }
                val availableSessionCommands = defaultResult.availableSessionCommands.buildUpon()
                    .add(SessionCommand(AudioProcessingSessionContract.ACTION_GET_STATE, Bundle.EMPTY))
                    .add(SessionCommand(AudioProcessingSessionContract.ACTION_UPDATE_STATE, Bundle.EMPTY))
                    .add(SessionCommand(PlaybackDiagnosticsSessionContract.ACTION_GET_STATE, Bundle.EMPTY))
                    .build()
                val snapshot = coordinator.runtimeSnapshot()
                lastPublishedAudioProcessingSnapshot = snapshot
                logServiceEvent(
                    event = "onConnect",
                    player = session.player,
                    controllerConnected = true,
                    note = "pkg=${controller.packageName},accepted=true"
                )
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(availableSessionCommands)
                    .setAvailablePlayerCommands(
                        defaultResult.availablePlayerCommands.buildUpon()
                            // Expose the current item and full queue timeline to the app's
                            // MediaController. PlayerScreen derives enabled state and queue
                            // navigation from this timeline; without it the UI can look disabled
                            // even while the service is actively playing.
                            .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
                            .add(Player.COMMAND_GET_TIMELINE)
                            .add(Player.COMMAND_GET_METADATA)
                            // Playlist and transport commands used by AURALIS controls.
                            .add(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                            .add(Player.COMMAND_PREPARE)
                            .add(Player.COMMAND_PLAY_PAUSE)
                            .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                            .add(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
                            .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                            .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                            .add(Player.COMMAND_SET_SHUFFLE_MODE)
                            .add(Player.COMMAND_SET_REPEAT_MODE)
                            .build()
                    )
                    .setSessionExtras(snapshot.toSessionBundle())
                    .build()
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle
            ): ListenableFuture<SessionResult> {
                val action = customCommand.customAction
                val isPlaybackDiagnosticsRequest =
                    action == PlaybackDiagnosticsSessionContract.ACTION_GET_STATE
                if (!isPlaybackDiagnosticsRequest && !AudioProcessingSessionContract.isAllowedAction(action)) {
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                }
                if (controller.packageName != packageName) {
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
                }
                return when (action) {
                    PlaybackDiagnosticsSessionContract.ACTION_GET_STATE -> {
                        val player = session.player
                        val item = player.currentMediaItem
                        val error = player.playerError?.let {
                            PlaybackErrorDetail(
                                errorCodeName = it.errorCodeName,
                                message = it.message,
                                cause = PlaybackDiagnosticFormatter.formatCause(it.cause)
                            ).toDisplayString()
                        }
                        val diagnostics = Bundle().apply {
                            putInt(PlaybackDiagnosticsSessionContract.KEY_QUEUE_SIZE, player.mediaItemCount)
                            putString(PlaybackDiagnosticsSessionContract.KEY_TRACK_ID, item?.mediaId)
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_MEDIA_URI,
                                item?.localConfiguration?.uri?.toString()
                            )
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_MIME_TYPE,
                                item?.localConfiguration?.mimeType
                            )
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_PLAYBACK_STATE,
                                PlaybackDiagnosticFormatter.playbackStateLabel(player.playbackState)
                            )
                            putBoolean(
                                PlaybackDiagnosticsSessionContract.KEY_PLAY_WHEN_READY,
                                player.playWhenReady
                            )
                            putBoolean(PlaybackDiagnosticsSessionContract.KEY_IS_PLAYING, player.isPlaying)
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_SUPPRESSION,
                                PlaybackDiagnosticFormatter.suppressionReasonLabel(
                                    player.playbackSuppressionReason
                                )
                            )
                            val activeSessionId = observeAudioSessionIdChange(
                                primaryExoPlayer,
                                "diagnosticsRequest"
                            )
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_AUDIO_SESSION_ID,
                                PlaybackDiagnosticFormatter.audioSessionIdLabel(activeSessionId)
                            )
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_PROCESSOR_TIMING,
                                AudioPipelineTimingCodec.encodeSnapshot(coordinator.processorTimingSnapshot())
                            )
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_SCREEN_TIMING_SNAPSHOTS,
                                AudioPipelineTimingCodec.encodeEvents(screenTimingBuffer.snapshot())
                            )
                            putString(PlaybackDiagnosticsSessionContract.KEY_ERROR, error)
                            putString(
                                PlaybackDiagnosticsSessionContract.KEY_SERVICE_TRACE,
                                ServiceCommandTraceCodec.encode(commandTraceBuffer.snapshot())
                            )
                        }
                        Futures.immediateFuture(
                            SessionResult(SessionResult.RESULT_SUCCESS, diagnostics)
                        )
                    }

                    AudioProcessingSessionContract.ACTION_GET_STATE -> {
                        val snapshot = coordinator.runtimeSnapshot()
                        publishAudioProcessingExtrasIfChanged(force = false)
                        Futures.immediateFuture(
                            SessionResult(SessionResult.RESULT_SUCCESS, snapshot.toSessionBundle())
                        )
                    }

                    AudioProcessingSessionContract.ACTION_UPDATE_STATE -> {
                        val encoded = args.getString(AudioProcessingSessionContract.KEY_ENCODED_STATE)
                        val decoded = AudioProcessingSessionContract.decodeAndValidateStatePayload(encoded)
                            ?: return Futures.immediateFuture(
                                SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE)
                            )
                        if (!coordinator.updateState(decoded)) {
                            return Futures.immediateFuture(
                                SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
                            )
                        }
                        val updatedState = coordinator.currentAudioProcessingState()
                        crossfadeCoordinator?.mirrorAudioProcessingState(updatedState)
                        crossfadeCoordinator?.updateConfig(updatedState.toCrossfadeConfig())
                        val snapshot = coordinator.runtimeSnapshot()
                        publishAudioProcessingExtrasIfChanged(force = true)
                        Futures.immediateFuture(
                            SessionResult(SessionResult.RESULT_SUCCESS, snapshot.toSessionBundle())
                        )
                    }

                    else -> Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                }
            }
        }

        // Diagnostic-only ForwardingPlayer records Stage 6 command receipt inside the service
        // while delegating every call unchanged to the single ExoPlayer instance.
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun play() {
                recordServiceCommandReceipt("Play/Pause", "play() received")
                super.play()
            }

            override fun pause() {
                recordServiceCommandReceipt("Play/Pause", "pause() received")
                super.pause()
            }

            override fun prepare() {
                recordServiceCommandReceipt("Playback", "prepare() received")
                super.prepare()
            }

            override fun seekToPreviousMediaItem() {
                recordServiceCommandReceipt("Previous", "seekToPreviousMediaItem() received")
                super.seekToPreviousMediaItem()
            }

            override fun seekToNextMediaItem() {
                recordServiceCommandReceipt("Next", "seekToNextMediaItem() received")
                super.seekToNextMediaItem()
            }

            override fun seekTo(positionMs: Long) {
                recordServiceCommandReceipt("Seek bar", "seekTo(${positionMs}ms) received")
                super.seekTo(positionMs)
            }

            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                recordServiceCommandReceipt(
                    "Queue item",
                    "seekTo(index=$mediaItemIndex, ${positionMs}ms) received"
                )
                super.seekTo(mediaItemIndex, positionMs)
            }

            override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
                recordServiceCommandReceipt(
                    "Shuffle",
                    "setShuffleModeEnabled($shuffleModeEnabled) received"
                )
                super.setShuffleModeEnabled(shuffleModeEnabled)
            }

            override fun setRepeatMode(repeatMode: Int) {
                recordServiceCommandReceipt(
                    "Repeat",
                    "setRepeatMode(${repeatMode.toRepeatOption()}) received"
                )
                super.setRepeatMode(repeatMode)
            }
        }

        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionActivityPendingIntent)
            .setCallback(sessionCallback)
            .build()

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(NOTIFICATION_ID)
            .setChannelId(CHANNEL_ID)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_playback_notification)
            }
        setMediaNotificationProvider(notificationProvider)
        observeAudioSessionIdChange(player, "serviceCreated")
        registerLifecycleDiagnostics()
        logServiceEvent(
            event = "serviceCreated",
            player = player,
            note = "media_session_ready,queueSize=${player.mediaItemCount}," +
                "session=${PlaybackDiagnosticFormatter.audioSessionIdLabel(player.audioSessionId)}"
        )
    }

    /** Registers screen power-state and audio output-device diagnostic observers safely. */
    private fun registerLifecycleDiagnostics() {
        registerScreenStateReceiver()
        registerAudioDeviceCallback()
    }

    private fun unregisterLifecycleDiagnostics() {
        screenReceiverGuard.unregister(
            onFailure = { error ->
                Log.w(
                    PlaybackDiagnosticFormatter.LOG_TAG,
                    "Failed to unregister screen-state receiver: ${error.javaClass.simpleName}: ${error.message}"
                )
            }
        ) {
            val receiver = screenStateReceiver
            screenStateReceiver = null
            if (receiver != null) {
                unregisterReceiver(receiver)
            }
        }
        audioDeviceCallbackGuard.unregister(
            onFailure = { error ->
                Log.w(
                    PlaybackDiagnosticFormatter.LOG_TAG,
                    "Failed to unregister AudioDeviceCallback: ${error.javaClass.simpleName}: ${error.message}"
                )
            }
        ) {
            val callback = audioDeviceCallback
            audioDeviceCallback = null
            if (callback != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                audioManager?.unregisterAudioDeviceCallback(callback)
            }
        }
    }

    private fun registerScreenStateReceiver() {
        screenReceiverGuard.registerSafely(
            onFailure = { error ->
                Log.w(
                    PlaybackDiagnosticFormatter.LOG_TAG,
                    "Failed to register screen-state receiver: ${error.javaClass.simpleName}: ${error.message}"
                )
            }
        ) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val action = intent?.action ?: return
                    val eventLabel = when (action) {
                        Intent.ACTION_SCREEN_OFF -> PlaybackDiagnosticFormatter.SCREEN_OFF_LABEL
                        Intent.ACTION_SCREEN_ON -> PlaybackDiagnosticFormatter.SCREEN_ON_LABEL
                        else -> return
                    }
                    val player = primaryExoPlayer
                    val sessionId = observeAudioSessionIdChange(player, eventLabel)
                    val isInteractive = try {
                        powerManager?.isInteractive
                    } catch (_: RuntimeException) {
                        null
                    }
                    val playbackState = player?.let {
                        PlaybackDiagnosticFormatter.playbackStateLabel(it.playbackState)
                    } ?: "UNKNOWN"
                    val playWhenReady = player?.playWhenReady ?: false
                    val isPlaying = player?.isPlaying ?: false
                    val suppression = player?.let {
                        PlaybackDiagnosticFormatter.suppressionReasonLabel(it.playbackSuppressionReason)
                    } ?: PlaybackDiagnosticFormatter.SUPPRESSION_NONE_LABEL
                    val detail = PlaybackDiagnosticFormatter.formatScreenEventDetail(
                        action = eventLabel,
                        isInteractive = isInteractive,
                        playbackState = playbackState,
                        playWhenReady = playWhenReady,
                        isPlaying = isPlaying,
                        suppressionReason = suppression,
                        audioSessionId = sessionId
                    )
                    recordServiceCommandReceipt(
                        control = PlaybackDiagnosticFormatter.CONTROL_SCREEN,
                        detail = detail
                    )
                    logServiceEvent(
                        event = eventLabel,
                        player = player,
                        note = detail
                    )
                    captureScreenTimingSnapshot(trigger = eventLabel)
                    scheduleFollowUpScreenTimingSnapshots(baseTrigger = eventLabel)
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            screenStateReceiver = receiver
        }
    }

    private fun registerAudioDeviceCallback() {
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        audioDeviceCallbackGuard.registerSafely(
            onFailure = { error ->
                Log.w(
                    PlaybackDiagnosticFormatter.LOG_TAG,
                    "Failed to register AudioDeviceCallback: ${error.javaClass.simpleName}: ${error.message}"
                )
            }
        ) {
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    handleAudioDeviceChanges(addedDevices, isAdded = true)
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    handleAudioDeviceChanges(removedDevices, isAdded = false)
                }
            }
            manager.registerAudioDeviceCallback(callback, persistHandler)
            audioDeviceCallback = callback
        }
    }

    private fun handleAudioDeviceChanges(devices: Array<out AudioDeviceInfo>, isAdded: Boolean) {
        val outputDevices = devices.filter { it.isSink }
        if (outputDevices.isEmpty()) return
        val player = primaryExoPlayer
        val changeLabel = if (isAdded) "outputAdded" else "outputRemoved"
        val sessionId = observeAudioSessionIdChange(player, changeLabel)
        val playbackState = player?.let {
            PlaybackDiagnosticFormatter.playbackStateLabel(it.playbackState)
        } ?: "UNKNOWN"
        val playWhenReady = player?.playWhenReady ?: false
        val isPlaying = player?.isPlaying ?: false
        val suppression = player?.let {
            PlaybackDiagnosticFormatter.suppressionReasonLabel(it.playbackSuppressionReason)
        } ?: PlaybackDiagnosticFormatter.SUPPRESSION_NONE_LABEL
        for (device in outputDevices) {
            val typeLabel = PlaybackDiagnosticFormatter.audioDeviceTypeLabel(device.type)
            val productName = PlaybackDiagnosticFormatter.sanitizeDeviceProductName(device.productName)
            val detail = PlaybackDiagnosticFormatter.formatAudioDeviceEventDetail(
                change = changeLabel,
                deviceTypeLabel = typeLabel,
                productName = productName,
                playbackState = playbackState,
                playWhenReady = playWhenReady,
                isPlaying = isPlaying,
                suppressionReason = suppression,
                audioSessionId = sessionId
            )
            recordServiceCommandReceipt(
                control = PlaybackDiagnosticFormatter.CONTROL_AUDIO_DEVICE,
                detail = detail
            )
            logServiceEvent(
                event = changeLabel,
                player = player,
                note = detail
            )
        }
    }

    /**
     * Reads the active ExoPlayer audio session ID without attaching an extra listener and
     * records a bounded diagnostic entry only when the normalized ID changes.
     */
    private fun observeAudioSessionIdChange(player: ExoPlayer?, reason: String): Int? {
        if (player == null) return null
        val rawSessionId = player.audioSessionId
        val normalized = if (rawSessionId > 0) rawSessionId else 0
        val change = audioSessionIdTracker.observe(normalized)
        if (change != null) {
            val detail = PlaybackDiagnosticFormatter.formatAudioSessionChangeDetail(
                change = change,
                reason = reason,
                playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(player.playbackState),
                playWhenReady = player.playWhenReady,
                isPlaying = player.isPlaying
            )
            recordServiceCommandReceipt(
                control = PlaybackDiagnosticFormatter.CONTROL_AUDIO_SESSION,
                detail = detail
            )
            logServiceEvent(
                event = "audioSessionIdChanged",
                player = player,
                note = detail
            )
        }
        return normalized
    }

    private fun recordPlaybackLifecycleTrace(
        event: String,
        player: Player,
        playbackStateOverride: Int? = null,
        playWhenReadyOverride: Boolean? = null,
        isPlayingOverride: Boolean? = null,
        suppressionOverride: Int? = null,
        extra: String? = null,
        sessionReason: String
    ) {
        val sessionId = observeAudioSessionIdChange(primaryExoPlayer, sessionReason)
        val detail = PlaybackDiagnosticFormatter.formatPlaybackLifecycleDetail(
            event = event,
            playbackState = PlaybackDiagnosticFormatter.playbackStateLabel(
                playbackStateOverride ?: player.playbackState
            ),
            playWhenReady = playWhenReadyOverride ?: player.playWhenReady,
            isPlaying = isPlayingOverride ?: player.isPlaying,
            suppressionReason = PlaybackDiagnosticFormatter.suppressionReasonLabel(
                suppressionOverride ?: player.playbackSuppressionReason
            ),
            audioSessionId = sessionId,
            extra = extra
        )
        recordServiceCommandReceipt(
            control = PlaybackDiagnosticFormatter.CONTROL_PLAYBACK_LIFECYCLE,
            detail = detail
        )
    }

    /**
     * Captures a service-side processor timing snapshot correlated with screen state, session ID,
     * playback state, suppression reason, and active DSP enable flags (no sensitive data).
     */
    private fun captureScreenTimingSnapshot(trigger: String) {
        val player = primaryExoPlayer
        val coordinator = audioProcessingCoordinator ?: return
        val sessionId = observeAudioSessionIdChange(player, "timing:$trigger")
        val playbackState = player?.let {
            PlaybackDiagnosticFormatter.playbackStateLabel(it.playbackState)
        } ?: "UNKNOWN"
        val playWhenReady = player?.playWhenReady ?: false
        val isPlaying = player?.isPlaying ?: false
        val suppression = player?.let {
            PlaybackDiagnosticFormatter.suppressionReasonLabel(it.playbackSuppressionReason)
        } ?: PlaybackDiagnosticFormatter.SUPPRESSION_NONE_LABEL
        val dspConfig = describeActiveDspConfig(coordinator.currentAudioProcessingState())
        val snapshot = coordinator.processorTimingSnapshot()
        val entry = screenTimingBuffer.record(
            trigger = trigger,
            timestampEpochMs = System.currentTimeMillis(),
            monotonicNs = snapshot.capturedAtMonoNs.takeIf { it > 0L } ?: System.nanoTime(),
            audioSessionId = PlaybackDiagnosticFormatter.audioSessionIdLabel(sessionId),
            playbackState = playbackState,
            playWhenReady = playWhenReady,
            isPlaying = isPlaying,
            suppressionReason = suppression,
            dspConfigSummary = dspConfig,
            timing = snapshot
        )
        Log.d(
            PlaybackDiagnosticFormatter.LOG_TAG,
            "timingSnapshot ${entry.toLogLine()}"
        )
    }

    private fun scheduleFollowUpScreenTimingSnapshots(baseTrigger: String) {
        cancelPendingTimingSnapshots()
        for (delayMs in SCREEN_TIMING_FOLLOW_UP_DELAYS_MS) {
            lateinit var runnable: Runnable
            runnable = Runnable {
                pendingTimingSnapshotRunnables.remove(runnable)
                if (mediaSession != null) {
                    captureScreenTimingSnapshot(trigger = "${baseTrigger}+${delayMs}ms")
                }
            }
            pendingTimingSnapshotRunnables.add(runnable)
            persistHandler.postDelayed(runnable, delayMs)
        }
    }

    private fun cancelPendingTimingSnapshots() {
        for (runnable in pendingTimingSnapshotRunnables) {
            persistHandler.removeCallbacks(runnable)
        }
        pendingTimingSnapshotRunnables.clear()
    }

    /**
     * Audio-processor callbacks (configure/flush/reset — never queueInput) may arrive on Media3
     * threads; capture wall-clock timestamp, monotonic timestamp, and monotonic processor sequence
     * immediately, then marshal off the audio thread for bounded trace recording.
     */
    private fun recordAudioProcessorLifecycleEvent(event: String, detail: String) {
        val eventTimestampMs = System.currentTimeMillis()
        val eventMonoNs = System.nanoTime()
        val procSeq = audioProcessorEventSeq.incrementAndGet()
        persistHandler.post {
            if (mediaSession != null) {
                val sessionId = observeAudioSessionIdChange(primaryExoPlayer, "processor:$event")
                recordServiceCommandReceipt(
                    control = PlaybackDiagnosticFormatter.CONTROL_AUDIO_PIPELINE,
                    detail = PlaybackDiagnosticFormatter.formatAudioProcessorDetail(
                        processorSequence = procSeq,
                        event = event,
                        detail = detail,
                        audioSessionId = sessionId,
                        monotonicNs = eventMonoNs
                    ),
                    timestampEpochMs = eventTimestampMs
                )
            }
        }
    }

    private fun recordServiceCommandReceipt(
        control: String,
        detail: String,
        timestampEpochMs: Long = System.currentTimeMillis()
    ) {
        val entry = commandTraceBuffer.record(
            timestampEpochMs = timestampEpochMs,
            control = control,
            detail = detail
        )
        Log.d(
            PlaybackDiagnosticFormatter.LOG_TAG,
            "svcSeq=${entry.serviceSequence} ts=${entry.timestampEpochMs} source=Service " +
                "event=commandReceived control=$control detail=$detail"
        )
    }

    private fun logServiceEvent(
        event: String,
        player: Player?,
        controllerConnected: Boolean? = null,
        playbackStateOverride: Int? = null,
        playWhenReadyOverride: Boolean? = null,
        isPlayingOverride: Boolean? = null,
        suppressionOverride: Int? = null,
        error: PlaybackErrorDetail? = null,
        note: String? = null
    ) {
        val item = player?.currentMediaItem
        val suppressionLabel = (suppressionOverride ?: player?.playbackSuppressionReason)?.let {
            PlaybackDiagnosticFormatter.suppressionReasonLabel(it)
        }
        val entry = PlaybackDiagnosticFormatter.createLogEvent(
            timestampEpochMs = System.currentTimeMillis(),
            source = "Service",
            event = event,
            trackId = item?.mediaId,
            mediaUri = item?.localConfiguration?.uri?.toString(),
            mimeType = item?.localConfiguration?.mimeType,
            controllerConnected = controllerConnected,
            playbackState = (playbackStateOverride ?: player?.playbackState)?.let {
                PlaybackDiagnosticFormatter.playbackStateLabel(it)
            },
            playWhenReady = playWhenReadyOverride ?: player?.playWhenReady,
            isPlaying = isPlayingOverride ?: player?.isPlaying,
            suppressionReason = suppressionLabel,
            error = error,
            note = note
        )
        val line = entry.toLogLine()
        when {
            error != null -> Log.e(PlaybackDiagnosticFormatter.LOG_TAG, line)
            suppressionLabel != null && suppressionLabel != PlaybackDiagnosticFormatter.SUPPRESSION_NONE_LABEL ->
                Log.w(PlaybackDiagnosticFormatter.LOG_TAG, line)
            else -> Log.d(PlaybackDiagnosticFormatter.LOG_TAG, line)
        }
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
        unregisterLifecycleDiagnostics()
        cancelPendingTimingSnapshots()
        stopPeriodicPersist()
        persistHandler.removeCallbacksAndMessages(null)
        shutdownVisualizationWorker()
        crossfadeCoordinator?.release()
        crossfadeCoordinator = null
        mediaSession?.run {
            persistCurrentState(player)
            playerListener?.let(player::removeListener)
            playerListener = null
            player.release()
            audioProcessingCoordinator?.release()
            audioProcessingCoordinator = null
            lastPublishedAudioProcessingSnapshot = null
            release()
            mediaSession = null
        }
        primaryExoPlayer = null
        audioSessionIdTracker.reset()
        audioProcessingCoordinator?.release()
        audioProcessingCoordinator = null
        lastPublishedAudioProcessingSnapshot = null
        super.onDestroy()
    }

    private fun scheduleVisualizationTick() {
        val pipeline = visualizationPipeline ?: return
        val hasConsumer = AudioVisualizationHub.activeConsumerCount > 0
        if (!hasConsumer) {
            pipeline.setCaptureActive(false)
            synchronized(visLock) {
                visHandler?.removeCallbacks(visualizationTickRunnable)
            }
            return
        }
        pipeline.setCaptureActive(pipeline.currentConfig.enabled)
        synchronized(visLock) {
            if (visDestroyed) return
            val handler = visHandler ?: run {
                val thread = HandlerThread("auralis_visualization").apply { start() }
                visThread = thread
                Handler(thread.looper).also { visHandler = it }
            }
            handler.removeCallbacks(visualizationTickRunnable)
            if (pipeline.currentConfig.enabled || isPlaybackPlayingForVis || pipeline.needsDecayTick()) {
                handler.post(visualizationTickRunnable)
            }
        }
    }

    private fun shutdownVisualizationWorker() {
        isPlaybackPlayingForVis = false
        val threadToStop: HandlerThread?
        synchronized(visLock) {
            visDestroyed = true
            visHandler?.removeCallbacksAndMessages(null)
            visHandler = null
            threadToStop = visThread
            visThread = null
        }
        visualizationPipeline?.let { pipeline ->
            AudioVisualizationHub.detach(pipeline)
            pipeline.release()
        }
        visualizationPipeline = null
        threadToStop?.quitSafely()
    }

    private fun publishAudioProcessingExtrasIfChanged(force: Boolean = false) {
        val session = mediaSession ?: return
        val coordinator = audioProcessingCoordinator ?: return
        val snapshot = coordinator.runtimeSnapshot()
        if (!force && snapshot == lastPublishedAudioProcessingSnapshot) {
            return
        }
        lastPublishedAudioProcessingSnapshot = snapshot
        val bundle = snapshot.toSessionBundle()
        for (controller in session.connectedControllers) {
            if (controller.packageName == packageName) {
                session.setSessionExtras(controller, bundle)
            }
        }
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
                val metadataDurationMs = meta.extras
                    ?.getLong(AuralisPlaybackClient.MEDIA_METADATA_DURATION_MS_KEY)
                    ?.takeIf { it > 0L }
                    ?: 0L
                val resolvedDurationMs = if (i == currentIndex && player.duration > 0L) {
                    player.duration
                } else {
                    metadataDurationMs
                }
                add(
                    PersistedQueueItem(
                        id = item.mediaId,
                        uri = uri,
                        title = meta.title?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown title",
                        artist = meta.artist?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown artist",
                        album = meta.albumTitle?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown album",
                        artworkUri = meta.artworkUri?.toString(),
                        mimeType = item.localConfiguration?.mimeType,
                        durationMs = resolvedDurationMs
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
            .setExtras(Bundle().apply {
                if (item.durationMs > 0L) {
                    putLong(AuralisPlaybackClient.MEDIA_METADATA_DURATION_MS_KEY, item.durationMs)
                }
            })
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
        private val SCREEN_TIMING_FOLLOW_UP_DELAYS_MS: LongArray = longArrayOf(250L, 1_000L)
    }
}

internal fun describeActiveDspConfig(state: AudioProcessingState): String {
    fun flag(enabled: Boolean): String = if (enabled) "on" else "off"
    return "eq=${flag(state.eqEnabled)},lim=${flag(state.limiterEnabled)}," +
        "sp=${flag(state.spatialStereoEnabled)},comp=${flag(state.compressorEnabled)}," +
        "rev=${flag(state.reverbEnabled)},cf=${flag(state.crossfadeEnabled)}"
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

internal fun AudioProcessingState.toCrossfadeConfig(): CrossfadeConfig = CrossfadeConfig(
    enabled = crossfadeEnabled,
    durationMs = CrossfadeSpec.normalizeDurationMs((crossfadeDurationSec * 1000.0f).roundToLong()),
    curve = CrossfadeCurve.EqualPower
)

/**
 * Snapshot of the active audio-processing settings paired with runtime status from the
 * single [AuralisEqualizerAudioProcessor] attached to the service's ExoPlayer audio sink.
 */
data class AudioProcessingRuntimeSnapshot(
    val state: AudioProcessingState = AudioProcessingState.DEFAULT,
    val isProcessorActive: Boolean = false,
    val sampleRateHz: Int = 0,
    val bypassedBandMask: Int = AudioProcessingSessionContract.ALL_BANDS_MASK
) {
    val bypassedBandIndices: List<Int>
        get() = buildList {
            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                if ((bypassedBandMask and (1 shl band)) != 0) {
                    add(band)
                }
            }
        }

    fun isBandBypassed(bandIndex: Int): Boolean =
        if (EqualizerSpec.isValidBandIndex(bandIndex)) {
            (bypassedBandMask and (1 shl bandIndex)) != 0
        } else {
            true
        }

    companion object {
        val DEFAULT: AudioProcessingRuntimeSnapshot = AudioProcessingRuntimeSnapshot()
    }
}

/**
 * Shared MediaSession custom-command and extras contract for audio-processing communication.
 * Pure Kotlin validation helpers stay free of Android Bundle dependencies for JVM testing.
 */
object AudioProcessingSessionContract {
    const val ACTION_GET_STATE: String = "com.auralis.music.action.GET_AUDIO_PROCESSING_STATE"
    const val ACTION_UPDATE_STATE: String = "com.auralis.music.action.UPDATE_AUDIO_PROCESSING_STATE"

    const val KEY_ENCODED_STATE: String = "audio_processing_encoded_state"
    const val KEY_PROCESSOR_ACTIVE: String = "audio_processing_processor_active"
    const val KEY_SAMPLE_RATE_HZ: String = "audio_processing_sample_rate_hz"
    const val KEY_BYPASSED_BAND_MASK: String = "audio_processing_bypassed_band_mask"

    const val ALL_BANDS_MASK: Int = (1 shl EqualizerSpec.BAND_COUNT) - 1

    fun isAllowedAction(action: String?): Boolean =
        action == ACTION_GET_STATE || action == ACTION_UPDATE_STATE

    fun encodeStatePayload(state: AudioProcessingState): String =
        AudioProcessingCodec.encode(state)

    fun decodeAndValidateStatePayload(encoded: String?): AudioProcessingState? =
        AudioProcessingCodec.decode(encoded)

    fun sanitizeSampleRateHz(raw: Int): Int =
        if (raw > 0) raw else 0

    fun sanitizeBypassedBandMask(raw: Int): Int =
        raw and ALL_BANDS_MASK

    fun validateAndDecodeSnapshot(
        encodedState: String?,
        isProcessorActive: Boolean,
        sampleRateHz: Int,
        bypassedBandMask: Int
    ): AudioProcessingRuntimeSnapshot? {
        val state = decodeAndValidateStatePayload(encodedState) ?: return null
        val sanitizedSampleRate = if (isProcessorActive) sanitizeSampleRateHz(sampleRateHz) else 0
        val sanitizedActive = isProcessorActive && sanitizedSampleRate > 0
        val sanitizedMask = if (sanitizedActive) {
            sanitizeBypassedBandMask(bypassedBandMask)
        } else {
            ALL_BANDS_MASK
        }
        return AudioProcessingRuntimeSnapshot(
            state = state,
            isProcessorActive = sanitizedActive,
            sampleRateHz = sanitizedSampleRate,
            bypassedBandMask = sanitizedMask
        )
    }
}

/**
 * Coordinates the single [AuralisEqualizerAudioProcessor] instance, initial persisted state load,
 * thread-safe non-blocking updates, and lifecycle release for one playback engine.
 *
 * Persistence ([AudioProcessingStore]) is only touched on the service/main thread and is never
 * accessed from the audio processing thread.
 */
@OptIn(UnstableApi::class)
internal class AudioProcessingCoordinator(
    private val store: AudioProcessingStore,
    private val processorFactory: () -> AuralisEqualizerAudioProcessor = { AuralisEqualizerAudioProcessor() }
) {
    private val lock = Any()
    private var processorInstance: AuralisEqualizerAudioProcessor? = null
    private var cachedProcessors: Array<AudioProcessor>? = null
    private var initialized: Boolean = false
    private var released: Boolean = false
    private var currentState: AudioProcessingState = AudioProcessingState.DEFAULT

    fun initializeAndPublishInitialState(): AudioProcessingState = synchronized(lock) {
        check(!released) { "Cannot initialize a released AudioProcessingCoordinator." }
        if (initialized) {
            return currentState
        }
        val initial = AudioProcessingOperations.normalize(store.load())
        currentState = initial
        initialized = true
        getOrCreateProcessorLocked().updateProcessingState(initial)
        return initial
    }

    fun audioProcessors(): Array<AudioProcessor> = synchronized(lock) {
        check(!released) { "Cannot access audio processors after release." }
        val existing = cachedProcessors
        if (existing != null) {
            return existing.copyOf()
        }
        val processor = getOrCreateProcessorLocked()
        val created = arrayOf<AudioProcessor>(processor)
        cachedProcessors = created
        return created.copyOf()
    }

    fun currentProcessor(): AuralisEqualizerAudioProcessor = synchronized(lock) {
        check(!released) { "Cannot access processor after release." }
        return getOrCreateProcessorLocked()
    }

    fun updateState(candidate: AudioProcessingState): Boolean = synchronized(lock) {
        if (released) return false
        val normalized = AudioProcessingOperations.normalize(candidate)
        currentState = normalized
        initialized = true
        getOrCreateProcessorLocked().updateProcessingState(normalized)
        store.save(normalized)
        return true
    }

    fun currentAudioProcessingState(): AudioProcessingState = synchronized(lock) {
        return currentState
    }

    fun runtimeSnapshot(): AudioProcessingRuntimeSnapshot = synchronized(lock) {
        if (released) {
            return AudioProcessingRuntimeSnapshot(
                state = currentState,
                isProcessorActive = false,
                sampleRateHz = 0,
                bypassedBandMask = AudioProcessingSessionContract.ALL_BANDS_MASK
            )
        }
        val processor = processorInstance
        val rawActive = processor?.isFormatSupportedAndActive ?: false
        val rawSampleRate = processor?.currentSampleRateHz ?: 0
        val sampleRate = if (rawActive) {
            AudioProcessingSessionContract.sanitizeSampleRateHz(rawSampleRate)
        } else {
            0
        }
        val active = rawActive && sampleRate > 0
        val bypassedMask = if (active && processor != null) {
            AudioProcessingSessionContract.sanitizeBypassedBandMask(processor.currentBypassedBandMask)
        } else {
            AudioProcessingSessionContract.ALL_BANDS_MASK
        }
        return AudioProcessingRuntimeSnapshot(
            state = currentState,
            isProcessorActive = active,
            sampleRateHz = sampleRate,
            bypassedBandMask = bypassedMask
        )
    }

    fun processorTimingSnapshot(): AudioProcessorTimingSnapshot = synchronized(lock) {
        if (released) {
            return AudioProcessorTimingSnapshot(capturedAtMonoNs = System.nanoTime())
        }
        return processorInstance?.timingSnapshot()
            ?: AudioProcessorTimingSnapshot(capturedAtMonoNs = System.nanoTime())
    }

    /**
     * Releases the processor binding and clears delay lines.
     * Must be invoked only after the owning [ExoPlayer] has been released.
     */
    fun release() {
        synchronized(lock) {
            if (released) return@synchronized
            released = true
            processorInstance?.reset()
            processorInstance = null
            cachedProcessors = null
        }
    }

    private fun getOrCreateProcessorLocked(): AuralisEqualizerAudioProcessor {
        return processorInstance ?: processorFactory().also { created ->
            processorInstance = created
        }
    }
}

internal fun AudioProcessingRuntimeSnapshot.toSessionBundle(): Bundle = Bundle().apply {
    putString(
        AudioProcessingSessionContract.KEY_ENCODED_STATE,
        AudioProcessingSessionContract.encodeStatePayload(state)
    )
    putBoolean(AudioProcessingSessionContract.KEY_PROCESSOR_ACTIVE, isProcessorActive)
    putInt(AudioProcessingSessionContract.KEY_SAMPLE_RATE_HZ, sampleRateHz)
    putInt(AudioProcessingSessionContract.KEY_BYPASSED_BAND_MASK, bypassedBandMask)
}

internal fun Bundle?.toAudioProcessingRuntimeSnapshot(): AudioProcessingRuntimeSnapshot? {
    if (this == null) return null
    val encoded = getString(AudioProcessingSessionContract.KEY_ENCODED_STATE)
    val active = getBoolean(AudioProcessingSessionContract.KEY_PROCESSOR_ACTIVE, false)
    val sampleRateHz = getInt(AudioProcessingSessionContract.KEY_SAMPLE_RATE_HZ, 0)
    val bypassedMask = getInt(
        AudioProcessingSessionContract.KEY_BYPASSED_BAND_MASK,
        AudioProcessingSessionContract.ALL_BANDS_MASK
    )
    return AudioProcessingSessionContract.validateAndDecodeSnapshot(
        encodedState = encoded,
        isProcessorActive = active,
        sampleRateHz = sampleRateHz,
        bypassedBandMask = bypassedMask
    )
}
