package com.auralis.music.audio.dsp

import kotlin.math.abs
import kotlin.math.exp

/**
 * Pure-Kotlin, zero-allocation, block-smoothed Mid/Side Spatial Stereo processor.
 *
 * Algorithm (constant-peak Mid/Side width matrix, zero artificial delay):
 * - Decompose each stereo frame into mid and side components:
 *   `M = 0.5 * (L + R)`, `S = 0.5 * (L - R)`.
 * - Map normalized width `w in [0.0, 2.0]` (neutral `1.0`) to continuous gains:
 *   - For `0.0 <= w <= 1.0` (narrowing / neutral): `mGain = 1.0`, `sGain = w`.
 *   - For `1.0 < w <= 2.0` (widening): `mGain = 1.0 / w`, `sGain = 1.0`.
 * - Reconstruct: `L' = mGain * M + sGain * S`, `R' = mGain * M - sGain * S`.
 *
 * Key properties:
 * - **Exact neutral identity (`w = 1.0`)**: `mGain = 1.0`, `sGain = 1.0` -> `L' = L`, `R' = R`.
 * - **Mono-compatible**: `(L' + R') / 2 = mGain * M` — no delay, phase shift, or comb filtering;
 *   `w = 0.0` folds down cleanly to exact mono `(L + R) / 2`.
 * - **Clip-safe for normalized inputs**: since `max(mGain, sGain) == 1.0` for all `w in [0, 2]`,
 *   `max(|L'|, |R'|) <= max(|L|, |R|)` holds unconditionally for any stereo input, including
 *   hard-panned and pure anti-phase signals.
 * - **Mono streams (`channelCount == 1`)**: clean passthrough (sanitizing non-finite samples only).
 * - **Smooth transitions**: width and wet/dry mix use one-pole block smoothing (`τ = 10 ms` default)
 *   with linear intra-block interpolation to avoid audible clicks during live toggling or dragging.
 *
 * **Scope / limitations:** Mid/Side scaling alters stereo width only; it does not add HRTF
 * binauralization, Haas delays, or room ambience. Mono sources cannot be widened.
 *
 * Thread safety: owned and driven sequentially by the owning audio thread (matching
 * [AudioEffectsDspEngine]).
 */
class SpatialStereoProcessor(
    controlBlockFrames: Int = AudioEffectsDspEngine.DEFAULT_CONTROL_BLOCK_FRAMES,
    smoothingTauSeconds: Double = AudioEffectsDspEngine.DEFAULT_SMOOTHING_TAU_SECONDS
) {
    private val defaultBlockFrames: Int = controlBlockFrames.coerceAtLeast(1)
    private val smoothingTauSec: Double =
        if (smoothingTauSeconds.isFinite() && smoothingTauSeconds > 0.0) {
            smoothingTauSeconds
        } else {
            AudioEffectsDspEngine.DEFAULT_SMOOTHING_TAU_SECONDS
        }

    private var configuredSampleRateHz: Int = 0
    private var configuredChannelCount: Int = 0
    private var fullBlockAlpha: Double = 1.0

    private var targetMix: Double = 0.0
    private var currentMix: Double = 0.0

    private var targetWidth: Double = SpatialStereoSpec.DEFAULT_WIDTH.toDouble()
    private var currentWidth: Double = SpatialStereoSpec.DEFAULT_WIDTH.toDouble()

    /** True when the processor is currently enabled and ramping/active for a stereo stream. */
    val isActiveOrRamping: Boolean
        get() = configuredChannelCount == 2 && (currentMix > 0.0 || targetMix > 0.0)

    /** Current smoothed stereo width value in `[0.0, 2.0]`. */
    val smoothedWidth: Double
        get() = currentWidth

    /** Current smoothed wet/dry enable mix in `[0.0, 1.0]`. */
    val smoothedMix: Double
        get() = currentMix

    /**
     * Configures the processor for [sampleRateHz] and [channelCount] and snaps smoothed
     * parameters to their latest targets for click-free startup.
     */
    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount !in 1..2) {
            configuredSampleRateHz = 0
            configuredChannelCount = 0
            fullBlockAlpha = 1.0
            return
        }
        configuredSampleRateHz = sampleRateHz
        configuredChannelCount = channelCount
        fullBlockAlpha = computeBlockAlpha(defaultBlockFrames, sampleRateHz)
        snapToTargets()
    }

    /**
     * Updates target enable state and width from a validated snapshot on the audio thread.
     * Zero allocation; smoothed transitions run across subsequent blocks.
     */
    fun setTargets(enabled: Boolean, width: Double) {
        targetMix = if (enabled) 1.0 else 0.0
        targetWidth = if (width.isFinite()) {
            width.coerceIn(
                SpatialStereoSpec.MIN_WIDTH.toDouble(),
                SpatialStereoSpec.MAX_WIDTH.toDouble()
            )
        } else {
            SpatialStereoSpec.DEFAULT_WIDTH.toDouble()
        }
    }

    /**
     * Settles smoothed mix and width immediately to their targets (used on reset/flush/seek).
     */
    fun snapToTargets() {
        currentMix = targetMix
        currentWidth = targetWidth
    }

    /**
     * Clears transient ramping state by snapping to the latest targets while retaining settings.
     */
    fun reset() {
        snapToTargets()
    }

    /**
     * Clears transient ramping state on seek/flush discontinuities while retaining settings.
     */
    fun flush() {
        snapToTargets()
    }

    /**
     * Returns true when a block starting at the current state will leave dry audio completely
     * unchanged (either mono stream or disabled and fully settled at mix `0.0`).
     */
    fun isFullyBypassed(): Boolean =
        configuredChannelCount != 2 || (currentMix == 0.0 && targetMix == 0.0)

    /**
     * Processes one block of [blockFrames] interleaved Float PCM frames in place starting at
     * [sampleCursor]. Assumes `buffer` bounds have already been validated by the caller.
     *
     * Zero allocations and zero locks.
     */
    fun processBlockInPlace(buffer: FloatArray, sampleCursor: Int, blockFrames: Int) {
        if (blockFrames <= 0 || configuredSampleRateHz <= 0) return

        val channels = configuredChannelCount
        if (channels != 2) {
            return
        }

        val mixStart = currentMix
        val widthStart = currentWidth

        // When re-enabling from a fully settled bypass state, snap width to the target first
        // so the fade-in ramps cleanly into the desired width rather than an old stale width.
        val effectiveWidthStart = if (mixStart == 0.0 && targetMix > 0.0) {
            currentWidth = targetWidth
            targetWidth
        } else {
            widthStart
        }

        if (currentMix != targetMix || currentWidth != targetWidth) {
            val alpha = if (blockFrames == defaultBlockFrames) {
                fullBlockAlpha
            } else {
                computeBlockAlpha(blockFrames, configuredSampleRateHz)
            }
            currentMix = smoothValue(currentMix, targetMix, alpha, MIX_SNAP_EPSILON)
            currentWidth = smoothValue(currentWidth, targetWidth, alpha, WIDTH_SNAP_EPSILON)
        }

        val mixEnd = currentMix
        val widthEnd = currentWidth

        if (mixStart == 0.0 && mixEnd == 0.0) {
            return
        }

        val invFrames = 1.0 / blockFrames.toDouble()
        val mixStep = (mixEnd - mixStart) * invFrames
        val widthStep = (widthEnd - effectiveWidthStart) * invFrames
        val mixRamping = mixEnd != mixStart
        val widthRamping = widthEnd != effectiveWidthStart

        // Fast path when both mix and width are steady across the block.
        if (!mixRamping && !widthRamping) {
            val mGain = midGainForWidth(widthEnd)
            val sGain = sideGainForWidth(widthEnd)
            if (mixEnd == 1.0 && mGain == 1.0 && sGain == 1.0) {
                var idx = sampleCursor
                val end = sampleCursor + blockFrames * 2
                while (idx < end) {
                    if (!buffer[idx].isFinite()) buffer[idx] = 0.0f
                    idx++
                }
                return
            }
            var idx = sampleCursor
            for (frame in 0 until blockFrames) {
                val rawL = buffer[idx]
                val rawR = buffer[idx + 1]
                val l = if (rawL.isFinite()) rawL.toDouble() else 0.0
                val r = if (rawR.isFinite()) rawR.toDouble() else 0.0

                val mid = 0.5 * (l + r)
                val side = 0.5 * (l - r)
                val wetL = mid * mGain + side * sGain
                val wetR = mid * mGain - side * sGain

                val outL = if (mixEnd == 1.0) wetL else l * (1.0 - mixEnd) + wetL * mixEnd
                val outR = if (mixEnd == 1.0) wetR else r * (1.0 - mixEnd) + wetR * mixEnd

                buffer[idx] = if (outL.isFinite()) outL.toFloat() else 0.0f
                buffer[idx + 1] = if (outR.isFinite()) outR.toFloat() else 0.0f
                idx += 2
            }
            return
        }

        var idx = sampleCursor
        for (frame in 0 until blockFrames) {
            val progress = (frame + 1).toDouble()
            val mix = if (mixRamping) mixStart + mixStep * progress else mixEnd
            val width = if (widthRamping) effectiveWidthStart + widthStep * progress else widthEnd

            val mGain = midGainForWidth(width)
            val sGain = sideGainForWidth(width)

            val rawL = buffer[idx]
            val rawR = buffer[idx + 1]
            val l = if (rawL.isFinite()) rawL.toDouble() else 0.0
            val r = if (rawR.isFinite()) rawR.toDouble() else 0.0

            val mid = 0.5 * (l + r)
            val side = 0.5 * (l - r)
            val wetL = mid * mGain + side * sGain
            val wetR = mid * mGain - side * sGain

            val outL = l * (1.0 - mix) + wetL * mix
            val outR = r * (1.0 - mix) + wetR * mix

            buffer[idx] = if (outL.isFinite()) outL.toFloat() else 0.0f
            buffer[idx + 1] = if (outR.isFinite()) outR.toFloat() else 0.0f
            idx += 2
        }
    }

    private fun computeBlockAlpha(blockFrames: Int, sampleRateHz: Int): Double {
        if (blockFrames <= 0 || sampleRateHz <= 0) return 1.0
        val alpha = 1.0 - exp(-blockFrames.toDouble() / (sampleRateHz.toDouble() * smoothingTauSec))
        return if (alpha.isFinite()) alpha.coerceIn(0.0, 1.0) else 1.0
    }

    private fun smoothValue(current: Double, target: Double, alpha: Double, epsilon: Double): Double {
        val diff = target - current
        if (abs(diff) <= epsilon) return target
        val next = current + diff * alpha
        return if (next.isFinite()) next else target
    }

    companion object {
        const val MIX_SNAP_EPSILON: Double = 0.0005
        const val WIDTH_SNAP_EPSILON: Double = 0.0005

        /**
         * Constant-peak mid-channel gain for normalized stereo width `w in [0.0, 2.0]`.
         * Keeps mid at unity for narrowing (`w <= 1.0`) and scales by `1 / w` for widening
         * (`w > 1.0`) so worst-case peaks never exceed the input peak.
         */
        fun midGainForWidth(width: Double): Double {
            if (!width.isFinite()) return 1.0
            val w = width.coerceIn(
                SpatialStereoSpec.MIN_WIDTH.toDouble(),
                SpatialStereoSpec.MAX_WIDTH.toDouble()
            )
            return if (w > 1.0) 1.0 / w else 1.0
        }

        /**
         * Constant-peak side-channel gain for normalized stereo width `w in [0.0, 2.0]`.
         * Scales linearly for narrowing (`w <= 1.0`) and caps at unity for widening (`w > 1.0`).
         */
        fun sideGainForWidth(width: Double): Double {
            if (!width.isFinite()) return 1.0
            val w = width.coerceIn(
                SpatialStereoSpec.MIN_WIDTH.toDouble(),
                SpatialStereoSpec.MAX_WIDTH.toDouble()
            )
            return if (w > 1.0) 1.0 else w
        }
    }
}
