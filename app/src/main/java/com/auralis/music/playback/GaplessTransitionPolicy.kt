package com.auralis.music.playback

/**
 * Authoritative transition mode selected between consecutive tracks in the primary ExoPlayer queue.
 *
 * - [Gapless]: Native Media3 single-ExoPlayer playlist transition with zero intentional silence,
 *   zero volume ramp, and zero player/AudioSink recreation.
 * - [Crossfade]: Overlapping dual-player transition managed by [CrossfadePlaybackCoordinator].
 * - [None]: No automatic transition applies (paused or at end of queue with Repeat Off).
 */
enum class TrackTransitionMode {
    None,
    Gapless,
    Crossfade
}

/**
 * Explicit outcome of [PlaybackTransitionPolicy.resolveAutoTransition] so gapless playback and
 * overlapping crossfade never compete to initiate conflicting transitions.
 */
data class TransitionDecision(
    val mode: TrackTransitionMode,
    val effectiveCrossfadeDurationMs: Long = 0L,
    val reason: String
)

/**
 * Pure-Kotlin precedence policy coordinating native Media3 gapless playback and optional
 * dual-player overlapping crossfade.
 *
 * **Precedence invariant:**
 * 1. If not playing or no next track exists -> [TrackTransitionMode.None].
 * 2. If `Repeat One` is active -> [TrackTransitionMode.Gapless] (seamless single-track loop;
 *    never crossfades).
 * 3. If crossfade is enabled, track durations pass short-track guards, and remaining playback
 *    time is inside `[MIN_TRIGGER_REMAINING_MS, effectiveMs]` -> [TrackTransitionMode.Crossfade].
 * 4. Otherwise (crossfade disabled, short track fallback, or outside trigger window) ->
 *    [TrackTransitionMode.Gapless].
 */
object PlaybackTransitionPolicy {

    fun resolveAutoTransition(
        crossfadeConfig: CrossfadeConfig,
        isPlaying: Boolean,
        hasNextTrack: Boolean,
        repeatOneEnabled: Boolean,
        outgoingPositionMs: Long,
        outgoingDurationMs: Long,
        incomingDurationMs: Long = 0L
    ): TransitionDecision {
        if (!isPlaying) {
            return TransitionDecision(TrackTransitionMode.None, 0L, "Playback paused")
        }
        if (!hasNextTrack) {
            return TransitionDecision(TrackTransitionMode.None, 0L, "No next track in timeline")
        }
        if (repeatOneEnabled) {
            return TransitionDecision(TrackTransitionMode.Gapless, 0L, "Repeat One uses seamless native loop")
        }
        if (!crossfadeConfig.enabled) {
            return TransitionDecision(TrackTransitionMode.Gapless, 0L, "Crossfade disabled")
        }

        val effectiveMs = CrossfadeMath.computeEffectiveDurationMs(
            configuredDurationMs = crossfadeConfig.durationMs,
            outgoingDurationMs = outgoingDurationMs,
            incomingDurationMs = incomingDurationMs
        )
        if (effectiveMs <= 0L) {
            return TransitionDecision(
                mode = TrackTransitionMode.Gapless,
                effectiveCrossfadeDurationMs = 0L,
                reason = "Short track fallback to gapless"
            )
        }

        val safePosition = outgoingPositionMs.coerceAtLeast(0L)
        val remainingMs = outgoingDurationMs - safePosition
        return if (remainingMs in CrossfadeSpec.MIN_TRIGGER_REMAINING_MS..effectiveMs) {
            TransitionDecision(
                mode = TrackTransitionMode.Crossfade,
                effectiveCrossfadeDurationMs = effectiveMs,
                reason = "Within overlapping crossfade window"
            )
        } else {
            TransitionDecision(
                mode = TrackTransitionMode.Gapless,
                effectiveCrossfadeDurationMs = 0L,
                reason = "Outside crossfade trigger window"
            )
        }
    }

    /**
     * Returns true when consecutive tracks share identical sample rate and channel layout,
     * allowing the DSP engine and visualization tap to preserve delay lines, compressor
     * envelopes, reverb tails, and rolling analysis buffers without resetting.
     */
    fun shouldPreserveDspState(
        isAlreadyConfigured: Boolean,
        previousSampleRateHz: Int,
        previousChannelCount: Int,
        nextSampleRateHz: Int,
        nextChannelCount: Int
    ): Boolean =
        isAlreadyConfigured &&
            previousSampleRateHz > 0 &&
            previousChannelCount in 1..2 &&
            previousSampleRateHz == nextSampleRateHz &&
            previousChannelCount == nextChannelCount
}
