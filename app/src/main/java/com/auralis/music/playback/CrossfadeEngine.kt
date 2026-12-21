package com.auralis.music.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.media3.AuralisEqualizerAudioProcessor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Crossfade envelope shape controlling simultaneous outgoing and incoming track gain curves.
 */
enum class CrossfadeCurve {
    /**
     * Equal-power crossfade (default):
     * - Outgoing gain: `g_out(t) = cos(t * pi / 2)`
     * - Incoming gain: `g_in(t) = sin(t * pi / 2)`
     * - Constant-power invariant: `g_out(t)^2 + g_in(t)^2 == 1.0` for all `t in [0.0, 1.0]`.
     * Avoids the perceived `-3 dB` loudness dip at midpoint for uncorrelated music tracks.
     */
    EqualPower,

    /**
     * Linear amplitude crossfade:
     * - Outgoing gain: `g_out(t) = 1.0 - t`
     * - Incoming gain: `g_in(t) = t`
     * - Constant-amplitude invariant: `g_out(t) + g_in(t) == 1.0` for all `t in [0.0, 1.0]`.
     */
    Linear
}

/**
 * Immutable crossfade configuration consumed by [CrossfadeStateMachine] and
 * [CrossfadePlaybackCoordinator].
 */
data class CrossfadeConfig(
    val enabled: Boolean = CrossfadeSpec.DEFAULT_ENABLED,
    val durationMs: Long = CrossfadeSpec.DEFAULT_DURATION_MS,
    val curve: CrossfadeCurve = CrossfadeCurve.EqualPower
)

/**
 * Authoritative bounds and timing constants for genuine overlapping crossfade playback.
 */
object CrossfadeSpec {
    const val DEFAULT_ENABLED: Boolean = false

    const val MIN_DURATION_MS: Long = 1_000L
    const val MAX_DURATION_MS: Long = 12_000L
    const val DEFAULT_DURATION_MS: Long = 4_000L

    /** Tracks shorter than this are never crossfaded to preserve intro/outro integrity. */
    const val MIN_TRACK_DURATION_FOR_CROSSFADE_MS: Long = 3_000L

    /** Maximum fraction of either track's duration allowed to participate in one overlap. */
    const val MAX_TRACK_OVERLAP_FRACTION: Double = 0.45

    /** Below this effective duration, the transition falls back to a normal gapless handoff. */
    const val MIN_EFFECTIVE_DURATION_MS: Long = 500L

    /** Minimum remaining outgoing playback time required to initiate tail handoff. */
    const val MIN_TRIGGER_REMAINING_MS: Long = 250L

    /** Main-thread envelope update cadence (~40 Hz); never runs on real-time audio threads. */
    const val RAMP_TICK_INTERVAL_MS: Long = 25L

    /** Idle monitor cadence checking remaining playback time only while enabled and playing. */
    const val MONITOR_POLL_INTERVAL_MS: Long = 150L

    /** Safety ceiling waiting for the outgoing tail player to prepare before aborting cleanly. */
    const val HANDOFF_PREPARE_TIMEOUT_MS: Long = 1_500L

    /** Safety ceiling waiting for the incoming primary track to start outputting audio. */
    const val INCOMING_START_TIMEOUT_MS: Long = 3_000L

    fun normalizeDurationMs(rawMs: Long): Long =
        rawMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
}

/**
 * Pure-Kotlin crossfade timing and gain-envelope math, free of Android/Media3 dependencies.
 */
object CrossfadeMath {
    private const val HALF_PI = PI * 0.5

    /**
     * Computes the bounded overlap duration for an outgoing/incoming track pair, or `0L`
     * when either track is too short for a musically safe crossfade.
     * Passing `incomingDurationMs <= 0L` when the incoming duration is not yet known applies
     * the short-track guard against the outgoing track alone.
     */
    fun computeEffectiveDurationMs(
        configuredDurationMs: Long,
        outgoingDurationMs: Long,
        incomingDurationMs: Long = 0L
    ): Long {
        if (outgoingDurationMs < CrossfadeSpec.MIN_TRACK_DURATION_FOR_CROSSFADE_MS) {
            return 0L
        }
        var maxAllowedMs = outgoingDurationMs.toDouble() * CrossfadeSpec.MAX_TRACK_OVERLAP_FRACTION
        if (incomingDurationMs > 0L) {
            if (incomingDurationMs < CrossfadeSpec.MIN_TRACK_DURATION_FOR_CROSSFADE_MS) {
                return 0L
            }
            maxAllowedMs = min(
                maxAllowedMs,
                incomingDurationMs.toDouble() * CrossfadeSpec.MAX_TRACK_OVERLAP_FRACTION
            )
        }
        val normalized = CrossfadeSpec.normalizeDurationMs(configuredDurationMs)
        val effective = min(normalized, maxAllowedMs.toLong())
        return if (effective >= CrossfadeSpec.MIN_EFFECTIVE_DURATION_MS) effective else 0L
    }

    /**
     * Returns the positive effective overlap duration in ms when crossfade should begin now,
     * or `0L` if playback should continue normally.
     */
    fun shouldTriggerCrossfade(
        config: CrossfadeConfig,
        isPlaying: Boolean,
        hasNextTrack: Boolean,
        repeatOneEnabled: Boolean,
        outgoingPositionMs: Long,
        outgoingDurationMs: Long,
        incomingDurationMs: Long = 0L
    ): Long {
        if (!config.enabled || !isPlaying || !hasNextTrack || repeatOneEnabled) return 0L
        val effectiveMs = computeEffectiveDurationMs(
            configuredDurationMs = config.durationMs,
            outgoingDurationMs = outgoingDurationMs,
            incomingDurationMs = incomingDurationMs
        )
        if (effectiveMs <= 0L) return 0L
        val safePosition = outgoingPositionMs.coerceAtLeast(0L)
        val remainingMs = outgoingDurationMs - safePosition
        return if (remainingMs in CrossfadeSpec.MIN_TRIGGER_REMAINING_MS..effectiveMs) {
            effectiveMs
        } else {
            0L
        }
    }

    fun progressAt(elapsedMs: Long, durationMs: Long): Double {
        if (durationMs <= 0L) return 1.0
        val clamped = elapsedMs.coerceIn(0L, durationMs)
        return clamped.toDouble() / durationMs.toDouble()
    }

    /**
     * Outgoing track gain in `[0f, 1f]` at normalized transition progress `t in [0.0, 1.0]`.
     */
    fun outgoingGain(progress: Double, curve: CrossfadeCurve): Float {
        val t = if (progress.isFinite()) progress.coerceIn(0.0, 1.0) else 1.0
        val gain = when (curve) {
            CrossfadeCurve.EqualPower -> cos(t * HALF_PI)
            CrossfadeCurve.Linear -> 1.0 - t
        }
        return if (gain.isFinite()) gain.toFloat().coerceIn(0f, 1f) else 0f
    }

    /**
     * Incoming track gain in `[0f, 1f]` at normalized transition progress `t in [0.0, 1.0]`.
     */
    fun incomingGain(progress: Double, curve: CrossfadeCurve): Float {
        val t = if (progress.isFinite()) progress.coerceIn(0.0, 1.0) else 1.0
        val gain = when (curve) {
            CrossfadeCurve.EqualPower -> sin(t * HALF_PI)
            CrossfadeCurve.Linear -> t
        }
        return if (gain.isFinite()) gain.toFloat().coerceIn(0f, 1f) else 1f
    }
}

internal enum class CrossfadePhase {
    IDLE,
    PREPARING_OUTGOING,
    WAITING_INCOMING,
    CROSSFADING
}

internal data class CrossfadeRampSample(
    val progress: Double,
    val outgoingGain: Float,
    val incomingGain: Float,
    val isComplete: Boolean
)

/**
 * Pure-Kotlin state machine governing single-flight crossfade transitions so overlapping
 * triggers, stale async callbacks, pauses, seeks, or errors cannot corrupt playback state.
 */
internal class CrossfadeStateMachine(initialConfig: CrossfadeConfig = CrossfadeConfig()) {
    var config: CrossfadeConfig = normalizeConfig(initialConfig)
        private set

    var phase: CrossfadePhase = CrossfadePhase.IDLE
        private set

    var activeTransitionId: Long = 0L
        private set

    var outgoingMediaId: String? = null
        private set

    var incomingWindowIndex: Int = -1
        private set

    var incomingMediaId: String? = null
        private set

    var effectiveDurationMs: Long = 0L
        private set

    private var transitionSeq: Long = 0L
    private var phaseStartedAtMs: Long = 0L

    val isTransitionActive: Boolean
        get() = phase != CrossfadePhase.IDLE

    fun updateConfig(newConfig: CrossfadeConfig) {
        config = normalizeConfig(newConfig)
    }

    /**
     * Reserves a new transition slot. Returns a positive monotonic transition ID, or `0L`
     * if crossfade is disabled or a transition is already active.
     */
    fun beginPrepare(
        outgoingMediaId: String?,
        incomingWindowIndex: Int,
        incomingMediaId: String?,
        effectiveDurationMs: Long,
        nowMs: Long
    ): Long {
        if (!config.enabled || isTransitionActive) return 0L
        if (incomingWindowIndex < 0 || effectiveDurationMs < CrossfadeSpec.MIN_EFFECTIVE_DURATION_MS) {
            return 0L
        }
        val id = ++transitionSeq
        activeTransitionId = id
        this.outgoingMediaId = outgoingMediaId
        this.incomingWindowIndex = incomingWindowIndex
        this.incomingMediaId = incomingMediaId
        this.effectiveDurationMs = effectiveDurationMs
        this.phaseStartedAtMs = nowMs
        this.phase = CrossfadePhase.PREPARING_OUTGOING
        return id
    }

    /**
     * Advances `PREPARING_OUTGOING -> WAITING_INCOMING`, clamping the ramp duration to the
     * actual remaining time on the outgoing track. Returns `0L` if stale or insufficient time remains.
     */
    fun onOutgoingReady(transitionId: Long, remainingMs: Long, nowMs: Long): Long {
        if (transitionId != activeTransitionId || phase != CrossfadePhase.PREPARING_OUTGOING) {
            return 0L
        }
        val clampedDuration = min(effectiveDurationMs, remainingMs)
        if (clampedDuration < CrossfadeSpec.MIN_EFFECTIVE_DURATION_MS) {
            cancel()
            return 0L
        }
        effectiveDurationMs = clampedDuration
        phaseStartedAtMs = nowMs
        phase = CrossfadePhase.WAITING_INCOMING
        return clampedDuration
    }

    /**
     * Advances `WAITING_INCOMING -> CROSSFADING` once the incoming track is actively playing.
     */
    fun onIncomingPlaying(transitionId: Long, nowMs: Long): Boolean {
        if (transitionId != activeTransitionId || phase != CrossfadePhase.WAITING_INCOMING) {
            return false
        }
        phaseStartedAtMs = nowMs
        phase = CrossfadePhase.CROSSFADING
        return true
    }

    /**
     * Evaluates the gain envelope for the active ramp and transitions back to [CrossfadePhase.IDLE]
     * when complete.
     */
    fun stepRamp(transitionId: Long, nowMs: Long): CrossfadeRampSample? {
        if (transitionId != activeTransitionId || phase != CrossfadePhase.CROSSFADING) {
            return null
        }
        val elapsed = (nowMs - phaseStartedAtMs).coerceAtLeast(0L)
        val progress = CrossfadeMath.progressAt(elapsed, effectiveDurationMs)
        val isComplete = progress >= 1.0
        val sample = CrossfadeRampSample(
            progress = progress,
            outgoingGain = CrossfadeMath.outgoingGain(progress, config.curve),
            incomingGain = CrossfadeMath.incomingGain(progress, config.curve),
            isComplete = isComplete
        )
        if (isComplete) {
            clearInternalState()
        }
        return sample
    }

    fun isPhaseTimedOut(nowMs: Long): Boolean {
        val elapsed = (nowMs - phaseStartedAtMs).coerceAtLeast(0L)
        return when (phase) {
            CrossfadePhase.PREPARING_OUTGOING -> elapsed >= CrossfadeSpec.HANDOFF_PREPARE_TIMEOUT_MS
            CrossfadePhase.WAITING_INCOMING -> elapsed >= CrossfadeSpec.INCOMING_START_TIMEOUT_MS
            else -> false
        }
    }

    /**
     * Cancels any in-flight transition and invalidates all outstanding transition IDs.
     */
    fun cancel(): Boolean {
        if (!isTransitionActive) return false
        clearInternalState()
        return true
    }

    private fun clearInternalState() {
        activeTransitionId = 0L
        outgoingMediaId = null
        incomingWindowIndex = -1
        incomingMediaId = null
        effectiveDurationMs = 0L
        phaseStartedAtMs = 0L
        phase = CrossfadePhase.IDLE
    }

    private fun normalizeConfig(raw: CrossfadeConfig): CrossfadeConfig = raw.copy(
        durationMs = CrossfadeSpec.normalizeDurationMs(raw.durationMs)
    )
}

/**
 * Dual-player crossfade coordinator owned by [AuralisPlaybackService].
 *
 * **Architecture (Primary `MediaSession` ExoPlayer + Lazy Outgoing Tail ExoPlayer):**
 * - `primaryPlayer` stays permanently attached to `MediaSession`, owns **audio focus**
 *   (`handleAudioFocus = true`), becoming-noisy handling, wake lock, queue order, shuffle,
 *   repeat, seeking, position reporting, and the single telemetry-tracked
 *   [AuralisEqualizerAudioProcessor] in [AudioProcessingCoordinator].
 * - `outgoingPlayer` is created lazily only when crossfade is enabled and runs strictly as a
 *   short-lived tail deck with `handleAudioFocus = false`, `handleAudioBecomingNoisy = false`,
 *   and `WAKE_MODE_NONE` so starting it never steals audio focus or interrupts `primaryPlayer`.
 * - To avoid a tonal jump when the outgoing track transfers to `outgoingPlayer` (and to avoid
 *   corrupting stateful DSP delay lines/envelopes across two concurrent `DefaultAudioSink`
 *   threads), `outgoingPlayer` attaches a secondary [AuralisEqualizerAudioProcessor] that
 *   mirrors the exact same immutable [AudioProcessingState] snapshot.
 * - **Known architectural trade-off:** the two `DefaultAudioSink` streams are mixed additively
 *   by Android AudioFlinger rather than summed prior to a single shared `SoftKneeLimiter`.
 *   All gain envelope updates run at ~40 Hz on the main looper — zero audio-thread allocations
 *   and zero blocking locks in real-time audio callbacks.
 */
@OptIn(UnstableApi::class)
internal class CrossfadePlaybackCoordinator(
    private val context: Context,
    private val primaryPlayer: ExoPlayer,
    private val audioAttributes: AudioAttributes,
    initialConfig: CrossfadeConfig = CrossfadeConfig(),
    initialAudioProcessingState: AudioProcessingState = AudioProcessingState.DEFAULT
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateMachine = CrossfadeStateMachine(initialConfig)

    private var outgoingPlayer: ExoPlayer? = null
    private var outgoingProcessor: AuralisEqualizerAudioProcessor? = null
    private var outgoingListener: Player.Listener? = null
    private var latestProcessingState: AudioProcessingState = initialAudioProcessingState
    private var internalSeekTransitionId: Long = 0L
    private var released: Boolean = false

    val currentConfig: CrossfadeConfig
        get() = stateMachine.config

    val isTransitionActive: Boolean
        get() = stateMachine.isTransitionActive

    private val monitorRunnable = object : Runnable {
        override fun run() {
            if (released || !stateMachine.config.enabled || !primaryPlayer.isPlaying) return
            if (!stateMachine.isTransitionActive) {
                evaluateAutoCrossfadeTrigger()
            } else if (stateMachine.isPhaseTimedOut(SystemClock.elapsedRealtime())) {
                cancelActiveTransition()
            }
            mainHandler.postDelayed(this, CrossfadeSpec.MONITOR_POLL_INTERVAL_MS)
        }
    }

    private val rampRunnable = object : Runnable {
        override fun run() {
            if (released) return
            val id = stateMachine.activeTransitionId
            val sample = stateMachine.stepRamp(id, SystemClock.elapsedRealtime()) ?: return
            outgoingPlayer?.volume = sample.outgoingGain
            primaryPlayer.volume = sample.incomingGain
            if (sample.isComplete) {
                finishOutgoingDeck()
                primaryPlayer.volume = 1.0f
                internalSeekTransitionId = 0L
            } else {
                mainHandler.postDelayed(this, CrossfadeSpec.RAMP_TICK_INTERVAL_MS)
            }
        }
    }

    fun updateConfig(config: CrossfadeConfig) {
        if (released) return
        stateMachine.updateConfig(config)
        if (!stateMachine.config.enabled) {
            cancelActiveTransition()
            stopMonitoring()
            releaseOutgoingDeck()
        } else if (primaryPlayer.isPlaying) {
            startMonitoring()
        }
    }

    fun mirrorAudioProcessingState(state: AudioProcessingState) {
        latestProcessingState = state
        outgoingProcessor?.updateProcessingState(state)
    }

    fun onPrimaryIsPlayingChanged(isPlaying: Boolean) {
        if (released) return
        if (isPlaying) {
            if (stateMachine.phase == CrossfadePhase.WAITING_INCOMING) {
                val id = stateMachine.activeTransitionId
                if (stateMachine.onIncomingPlaying(id, SystemClock.elapsedRealtime())) {
                    mainHandler.removeCallbacks(rampRunnable)
                    mainHandler.post(rampRunnable)
                }
            }
            if (stateMachine.config.enabled) {
                startMonitoring()
            }
        } else {
            stopMonitoring()
            // Cancel only if playback paused externally rather than during our own incoming handoff buffer.
            if (stateMachine.phase != CrossfadePhase.WAITING_INCOMING || !primaryPlayer.playWhenReady) {
                cancelActiveTransition()
            }
        }
    }

    fun onPrimaryPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (released) return
        if (!playWhenReady) {
            stopMonitoring()
            cancelActiveTransition()
        }
    }

    fun onPrimaryPlaybackStateChanged(playbackState: Int) {
        if (released) return
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            stopMonitoring()
            cancelActiveTransition()
        } else if (
            playbackState == Player.STATE_READY &&
            primaryPlayer.isPlaying &&
            stateMachine.phase == CrossfadePhase.WAITING_INCOMING
        ) {
            val id = stateMachine.activeTransitionId
            if (stateMachine.onIncomingPlaying(id, SystemClock.elapsedRealtime())) {
                mainHandler.removeCallbacks(rampRunnable)
                mainHandler.post(rampRunnable)
            }
        }
    }

    fun onPrimaryPositionDiscontinuity(reason: Int, newWindowIndex: Int, newPositionMs: Long) {
        if (released || !stateMachine.isTransitionActive) return
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            val isInternalHandoffSeek =
                internalSeekTransitionId == stateMachine.activeTransitionId &&
                    stateMachine.phase == CrossfadePhase.WAITING_INCOMING &&
                    newWindowIndex == stateMachine.incomingWindowIndex &&
                    newPositionMs < 1_000L
            if (isInternalHandoffSeek) {
                internalSeekTransitionId = 0L
                return
            }
            cancelActiveTransition()
        }
    }

    fun onPrimaryMediaItemTransition(newMediaId: String?, reason: Int) {
        if (released || !stateMachine.isTransitionActive) return
        val phase = stateMachine.phase
        if (phase == CrossfadePhase.PREPARING_OUTGOING && newMediaId != stateMachine.outgoingMediaId) {
            cancelActiveTransition()
            return
        }
        if (
            (phase == CrossfadePhase.WAITING_INCOMING || phase == CrossfadePhase.CROSSFADING) &&
            newMediaId != stateMachine.incomingMediaId
        ) {
            cancelActiveTransition()
            return
        }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && internalSeekTransitionId == 0L && phase == CrossfadePhase.CROSSFADING) {
            cancelActiveTransition()
        }
    }

    fun onPrimaryTimelineChanged(reason: Int) {
        if (released || !stateMachine.isTransitionActive) return
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
            cancelActiveTransition()
        }
    }

    fun cancelActiveTransition() {
        mainHandler.removeCallbacks(rampRunnable)
        internalSeekTransitionId = 0L
        val wasActive = stateMachine.cancel()
        if (wasActive || primaryPlayer.volume != 1.0f) {
            primaryPlayer.volume = 1.0f
        }
        finishOutgoingDeck()
    }

    fun release() {
        if (released) return
        released = true
        stopMonitoring()
        mainHandler.removeCallbacksAndMessages(null)
        stateMachine.cancel()
        internalSeekTransitionId = 0L
        primaryPlayer.volume = 1.0f
        releaseOutgoingDeck()
    }

    private fun evaluateAutoCrossfadeTrigger() {
        val timeline = primaryPlayer.currentTimeline
        if (timeline.isEmpty || primaryPlayer.mediaItemCount == 0) return
        val currentIndex = primaryPlayer.currentMediaItemIndex
        val durationMs = primaryPlayer.duration
        if (durationMs <= 0L) return

        val nextIndex = timeline.getNextWindowIndex(
            currentIndex,
            primaryPlayer.repeatMode,
            primaryPlayer.shuffleModeEnabled
        )
        val hasNext = nextIndex != C.INDEX_UNSET && nextIndex in 0 until primaryPlayer.mediaItemCount
        val repeatOne = primaryPlayer.repeatMode == Player.REPEAT_MODE_ONE

        val decision = PlaybackTransitionPolicy.resolveAutoTransition(
            crossfadeConfig = stateMachine.config,
            isPlaying = primaryPlayer.isPlaying,
            hasNextTrack = hasNext,
            repeatOneEnabled = repeatOne,
            outgoingPositionMs = primaryPlayer.currentPosition,
            outgoingDurationMs = durationMs,
            incomingDurationMs = 0L
        )
        if (decision.mode != TrackTransitionMode.Crossfade || decision.effectiveCrossfadeDurationMs <= 0L) {
            return
        }
        val effectiveMs = decision.effectiveCrossfadeDurationMs

        val outgoingItem = primaryPlayer.currentMediaItem ?: return
        val incomingItem = primaryPlayer.getMediaItemAt(nextIndex)
        val outgoingStartPositionMs = primaryPlayer.currentPosition.coerceAtLeast(0L)

        val transitionId = stateMachine.beginPrepare(
            outgoingMediaId = outgoingItem.mediaId,
            incomingWindowIndex = nextIndex,
            incomingMediaId = incomingItem.mediaId,
            effectiveDurationMs = effectiveMs,
            nowMs = SystemClock.elapsedRealtime()
        )
        if (transitionId == 0L) return

        prepareOutgoingDeck(transitionId, outgoingItem, outgoingStartPositionMs)
    }

    private fun prepareOutgoingDeck(
        transitionId: Long,
        outgoingItem: MediaItem,
        startPositionMs: Long
    ) {
        val deck = ensureOutgoingDeck()
        outgoingListener?.let(deck::removeListener)
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (released || transitionId != stateMachine.activeTransitionId) return
                when (playbackState) {
                    Player.STATE_READY -> handleOutgoingDeckReady(transitionId, deck)
                    Player.STATE_ENDED -> {
                        if (stateMachine.phase == CrossfadePhase.PREPARING_OUTGOING) {
                            cancelActiveTransition()
                        } else {
                            finishOutgoingDeck()
                        }
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (released || transitionId != stateMachine.activeTransitionId) return
                cancelActiveTransition()
            }
        }
        outgoingListener = listener
        deck.addListener(listener)
        deck.volume = 0.0f
        deck.playWhenReady = false
        deck.setMediaItems(listOf(outgoingItem), 0, startPositionMs)
        deck.prepare()
    }

    private fun handleOutgoingDeckReady(transitionId: Long, deck: ExoPlayer) {
        if (stateMachine.phase != CrossfadePhase.PREPARING_OUTGOING) return
        if (
            !primaryPlayer.isPlaying ||
            primaryPlayer.currentMediaItem?.mediaId != stateMachine.outgoingMediaId
        ) {
            cancelActiveTransition()
            return
        }
        val durationMs = primaryPlayer.duration
        if (durationMs <= 0L) {
            cancelActiveTransition()
            return
        }
        val remainingMs = durationMs - primaryPlayer.currentPosition.coerceAtLeast(0L)
        val rampDurationMs = stateMachine.onOutgoingReady(
            transitionId = transitionId,
            remainingMs = remainingMs,
            nowMs = SystemClock.elapsedRealtime()
        )
        if (rampDurationMs <= 0L) {
            cancelActiveTransition()
            return
        }

        val targetIndex = stateMachine.incomingWindowIndex
        if (targetIndex !in 0 until primaryPlayer.mediaItemCount) {
            cancelActiveTransition()
            return
        }

        // Start outgoing tail at full gain before muting & switching primary to incoming track.
        deck.volume = CrossfadeMath.outgoingGain(0.0, stateMachine.config.curve)
        deck.play()

        internalSeekTransitionId = transitionId
        primaryPlayer.volume = CrossfadeMath.incomingGain(0.0, stateMachine.config.curve)
        primaryPlayer.seekTo(targetIndex, 0L)
        primaryPlayer.play()

        // If the incoming track is already playing immediately, begin the overlapping ramp now.
        if (primaryPlayer.playbackState == Player.STATE_READY && primaryPlayer.isPlaying) {
            if (stateMachine.onIncomingPlaying(transitionId, SystemClock.elapsedRealtime())) {
                mainHandler.removeCallbacks(rampRunnable)
                mainHandler.post(rampRunnable)
            }
        }
    }

    private fun ensureOutgoingDeck(): ExoPlayer {
        outgoingPlayer?.let { return it }

        val processor = AuralisEqualizerAudioProcessor().apply {
            updateProcessingState(latestProcessingState)
        }
        outgoingProcessor = processor

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParameters: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
                    .setAudioProcessors(arrayOf(processor))
                    .build()
            }
        }

        return ExoPlayer.Builder(context, renderersFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_NONE)
            .build()
            .also { created ->
                outgoingPlayer = created
            }
    }

    private fun finishOutgoingDeck() {
        val deck = outgoingPlayer ?: return
        outgoingListener?.let(deck::removeListener)
        outgoingListener = null
        deck.volume = 0.0f
        deck.playWhenReady = false
        deck.stop()
        deck.clearMediaItems()
    }

    private fun releaseOutgoingDeck() {
        finishOutgoingDeck()
        outgoingPlayer?.release()
        outgoingPlayer = null
        outgoingProcessor?.reset()
        outgoingProcessor = null
    }

    private fun startMonitoring() {
        mainHandler.removeCallbacks(monitorRunnable)
        mainHandler.postDelayed(monitorRunnable, CrossfadeSpec.MONITOR_POLL_INTERVAL_MS)
    }

    private fun stopMonitoring() {
        mainHandler.removeCallbacks(monitorRunnable)
    }
}
