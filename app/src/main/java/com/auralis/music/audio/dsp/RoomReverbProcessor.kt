package com.auralis.music.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Pure-Kotlin, zero-allocation (during audio processing), lock-free stereo algorithmic
 * Room Reverb based on a Schroeder / Freeverb-derived parallel low-pass-damped feedback
 * comb bank feeding series unitary Schroeder all-pass diffusers.
 *
 * **Algorithm & Delay Structure:**
 * 1. **Input conditioning:**
 *    - Stereo (`2 ch`): feeds decorrelated sums into L/R tanks
 *      (`inL = (0.75 * L + 0.25 * R) * INPUT_GAIN`,
 *       `inR = (0.75 * R + 0.25 * L) * INPUT_GAIN`) so hard-panned transients retain
 *      natural room localization while still exciting both tanks smoothly.
 *    - Mono (`1 ch`): drives the L tank only (`in = x * INPUT_GAIN`), saving 50% CPU
 *      and avoiding unnecessary L/R fold-down comb coloration.
 * 2. **Parallel low-pass-damped feedback comb bank (`8` combs per channel):**
 *    - Mutually well-spaced reference delays at `44.1 kHz`:
 *      `[1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617]` samples (scaled proportionally
 *      to the active sample rate; R channel adds a `+23` reference-sample stereo spread).
 *    - Each comb includes a one-pole low-pass filter inside its feedback path:
 *      `lp = delayed * (1 - damp1) + lp * damp1`,
 *      `buf[w] = input + lp * feedback`, feeding `lp` into the comb sum so high
 *      frequencies are consistently attenuated from the first reflection onward and
 *      decay faster per recirculation.
 * 3. **Series unitary Schroeder all-pass diffusers (`4` per channel):**
 *    - Reference delays at `44.1 kHz`: `[556, 441, 341, 225]` samples (scaled to sample
 *      rate; R channel adds the `+23` reference-sample spread).
 *    - Exact all-pass form (`g = 0.5`):
 *      `v = x + delayed * g`, `y = delayed - v * g`, `buf[w] = v`.
 *      Magnitude response is strictly unity (`|H(e^jω)| == 1.0`) at every frequency,
 *      with pole radius `|g|^(1/D) < 1.0` — unconditionally BIBO stable with no coloration.
 * 4. **Wet DC blocker (~35 Hz one-pole high-pass):**
 *    - Eliminates DC accumulation and muddy sub-bass buildup across the parallel comb sum
 *      even on sustained DC test inputs.
 * 5. **Constant-sum stereo width matrix & wet/dry mixing:**
 *    - Stereo: `wet1 = wetLevel * (0.5 + 0.5 * width)`,
 *      `wet2 = wetLevel * (0.5 - 0.5 * width)` (`wet1 + wet2 == wetLevel` always).
 *      `outWetL = wet1 * tankL + wet2 * tankR`,
 *      `outWetR = wet1 * tankR + wet2 * tankL`.
 *      Width `0.0` yields an exact mono wet tail; width `1.0` yields full stereo decorrelation.
 *    - Effected signal: `eff = dry * dryLevel + outWet`.
 *    - Bypass crossfade: `out = dry * (1 - mix) + eff * mix`, where `mix` ramps smoothly
 *      between `0.0` (bypassed) and `1.0` (active) with `τ = 10 ms`.
 *
 * **Parameter Mappings:**
 * - `roomSize in [0.0, 1.0]` → `feedback = 0.62 + roomSize * 0.30` (`[0.62, 0.92]`, strictly
 *   `< 1.0`, approximate RT60 from `~0.44 s` to `~2.54 s`).
 * - `damping in [0.0, 1.0]` → `damp1 = 0.05 + damping * 0.70` (`[0.05, 0.75]`).
 * - `wetLevel in [0.0, 1.0]` → wet reverb output gain.
 * - `dryLevel in [0.0, 1.0]` → dry direct-signal output gain.
 * - `stereoWidth in [0.0, 1.0]` → wet constant-sum stereo decorrelation width.
 *
 * **Stability & Real-Time Guarantees:**
 * - Denormal/subnormal flushing (`|v| < 1e-20 -> 0.0`) inside every comb, all-pass, and DC filter.
 * - Non-finite input/state sanitization to `0.0` at every stage boundary.
 * - Delay buffers are allocated only during [configure] when capacity needs to grow and are
 *   reused across format changes of equal or smaller sample rate.
 * - Zero allocations and zero locks inside [processBlockInPlace].
 *
 * **Scope / limitations:**
 * - Algorithmic Schroeder/Freeverb-derived room ambience (not convolution / impulse-response).
 * - No pre-delay control, early-reflection tap editor, or modulation/chorus LFO in the tank.
 *
 * Thread safety: owned and driven sequentially by the owning audio thread (matching
 * [AudioEffectsDspEngine]).
 */
class RoomReverbProcessor(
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
    private var dcCoeff: Double = DEFAULT_DC_COEFF

    // Target parameters published from DspParameterSnapshot.
    private var targetMix: Double = 0.0
    private var targetRoomSize: Double = RoomReverbSpec.DEFAULT_ROOM_SIZE.toDouble()
    private var targetDamping: Double = RoomReverbSpec.DEFAULT_DAMPING.toDouble()
    private var targetWetLevel: Double = RoomReverbSpec.DEFAULT_WET_LEVEL.toDouble()
    private var targetDryLevel: Double = RoomReverbSpec.DEFAULT_DRY_LEVEL.toDouble()
    private var targetStereoWidth: Double = RoomReverbSpec.DEFAULT_STEREO_WIDTH.toDouble()

    // Smoothed parameters updated at block boundaries for click-free live edits.
    private var currentMix: Double = 0.0
    private var currentRoomSize: Double = RoomReverbSpec.DEFAULT_ROOM_SIZE.toDouble()
    private var currentDamping: Double = RoomReverbSpec.DEFAULT_DAMPING.toDouble()
    private var currentWetLevel: Double = RoomReverbSpec.DEFAULT_WET_LEVEL.toDouble()
    private var currentDryLevel: Double = RoomReverbSpec.DEFAULT_DRY_LEVEL.toDouble()
    private var currentStereoWidth: Double = RoomReverbSpec.DEFAULT_STEREO_WIDTH.toDouble()

    // Reusable delay-line storage: Left tank
    private val combBuffersL: Array<DoubleArray> = Array(COMB_COUNT) { EMPTY_DOUBLE_ARRAY }
    private val combLengthsL: IntArray = IntArray(COMB_COUNT)
    private val combWriteIdxL: IntArray = IntArray(COMB_COUNT)
    private val combFilterStateL: DoubleArray = DoubleArray(COMB_COUNT)

    private val allpassBuffersL: Array<DoubleArray> = Array(ALLPASS_COUNT) { EMPTY_DOUBLE_ARRAY }
    private val allpassLengthsL: IntArray = IntArray(ALLPASS_COUNT)
    private val allpassWriteIdxL: IntArray = IntArray(ALLPASS_COUNT)

    // Reusable delay-line storage: Right tank
    private val combBuffersR: Array<DoubleArray> = Array(COMB_COUNT) { EMPTY_DOUBLE_ARRAY }
    private val combLengthsR: IntArray = IntArray(COMB_COUNT)
    private val combWriteIdxR: IntArray = IntArray(COMB_COUNT)
    private val combFilterStateR: DoubleArray = DoubleArray(COMB_COUNT)

    private val allpassBuffersR: Array<DoubleArray> = Array(ALLPASS_COUNT) { EMPTY_DOUBLE_ARRAY }
    private val allpassLengthsR: IntArray = IntArray(ALLPASS_COUNT)
    private val allpassWriteIdxR: IntArray = IntArray(ALLPASS_COUNT)

    // Per-tank 1-pole high-pass DC blockers
    private var dcPrevInL: Double = 0.0
    private var dcPrevOutL: Double = 0.0
    private var dcPrevInR: Double = 0.0
    private var dcPrevOutR: Double = 0.0

    /** Currently configured sample rate in Hz, or `0` when unconfigured. */
    val activeSampleRateHz: Int
        get() = configuredSampleRateHz

    /** Currently configured channel count (`1` or `2`), or `0` when unconfigured. */
    val activeChannelCount: Int
        get() = configuredChannelCount

    /** Current smoothed wet/dry bypass crossfade mix in `[0.0, 1.0]`. */
    val smoothedMix: Double
        get() = currentMix

    /** Current smoothed room size in `[0.0, 1.0]`. */
    val smoothedRoomSize: Double
        get() = currentRoomSize

    /** Current smoothed damping in `[0.0, 1.0]`. */
    val smoothedDamping: Double
        get() = currentDamping

    /** Current smoothed wet level in `[0.0, 1.0]`. */
    val smoothedWetLevel: Double
        get() = currentWetLevel

    /** Current smoothed dry level in `[0.0, 1.0]`. */
    val smoothedDryLevel: Double
        get() = currentDryLevel

    /** Current smoothed wet stereo width in `[0.0, 1.0]`. */
    val smoothedStereoWidth: Double
        get() = currentStereoWidth

    /**
     * Configures delay lines for [sampleRateHz] and [channelCount] (`1` or `2`), reusing
     * existing delay arrays whenever they are already large enough. Clears delay state
     * and snaps smoothed parameters to current targets for click-free startup.
     */
    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount !in 1..2) {
            configuredSampleRateHz = 0
            configuredChannelCount = 0
            fullBlockAlpha = 1.0
            clearDelayLines()
            return
        }

        val cappedRate = sampleRateHz.coerceAtMost(MAX_SCALED_SAMPLE_RATE_HZ)
        val scale = cappedRate.toDouble() / REFERENCE_SAMPLE_RATE_HZ

        for (i in 0 until COMB_COUNT) {
            val lenL = scaleDelayLength(COMB_DELAYS_REF_44100[i], scale)
            val lenR = scaleDelayLength(COMB_DELAYS_REF_44100[i] + STEREO_SPREAD_REF_44100, scale)
            combLengthsL[i] = lenL
            combLengthsR[i] = lenR
            if (combBuffersL[i].size < lenL) combBuffersL[i] = DoubleArray(lenL)
            if (combBuffersR[i].size < lenR) combBuffersR[i] = DoubleArray(lenR)
        }
        for (i in 0 until ALLPASS_COUNT) {
            val lenL = scaleDelayLength(ALLPASS_DELAYS_REF_44100[i], scale)
            val lenR = scaleDelayLength(ALLPASS_DELAYS_REF_44100[i] + STEREO_SPREAD_REF_44100, scale)
            allpassLengthsL[i] = lenL
            allpassLengthsR[i] = lenR
            if (allpassBuffersL[i].size < lenL) allpassBuffersL[i] = DoubleArray(lenL)
            if (allpassBuffersR[i].size < lenR) allpassBuffersR[i] = DoubleArray(lenR)
        }

        configuredSampleRateHz = sampleRateHz
        configuredChannelCount = channelCount
        fullBlockAlpha = computeBlockAlpha(defaultBlockFrames, sampleRateHz)
        dcCoeff = computeDcBlockerCoeff(sampleRateHz.toDouble())
        clearDelayLines()
        snapToTargets()
    }

    /**
     * Updates target reverb parameters on the audio thread. Zero allocation.
     */
    fun setTargets(
        enabled: Boolean,
        roomSize: Double,
        damping: Double,
        wetLevel: Double,
        dryLevel: Double,
        stereoWidth: Double
    ) {
        targetMix = if (enabled) 1.0 else 0.0
        targetRoomSize = sanitizeUnit(roomSize, RoomReverbSpec.DEFAULT_ROOM_SIZE.toDouble())
        targetDamping = sanitizeUnit(damping, RoomReverbSpec.DEFAULT_DAMPING.toDouble())
        targetWetLevel = sanitizeUnit(wetLevel, RoomReverbSpec.DEFAULT_WET_LEVEL.toDouble())
        targetDryLevel = sanitizeUnit(dryLevel, RoomReverbSpec.DEFAULT_DRY_LEVEL.toDouble())
        targetStereoWidth = sanitizeUnit(stereoWidth, RoomReverbSpec.DEFAULT_STEREO_WIDTH.toDouble())
    }

    /**
     * Immediately settles all smoothed parameters to their latest targets.
     */
    fun snapToTargets() {
        currentMix = targetMix
        currentRoomSize = targetRoomSize
        currentDamping = targetDamping
        currentWetLevel = targetWetLevel
        currentDryLevel = targetDryLevel
        currentStereoWidth = targetStereoWidth
    }

    /**
     * Clears delay lines, filter states, and snaps smoothed parameters while keeping settings.
     */
    fun reset() {
        clearDelayLines()
        snapToTargets()
    }

    /**
     * Clears reverb tail state on seek/flush discontinuities while keeping settings.
     */
    fun flush() {
        clearDelayLines()
        snapToTargets()
    }

    /**
     * Returns true when disabled and fully settled at mix `0.0`, or unconfigured.
     */
    fun isFullyBypassed(): Boolean =
        configuredSampleRateHz <= 0 ||
            configuredChannelCount !in 1..2 ||
            (currentMix == 0.0 && targetMix == 0.0)

    /**
     * Processes one block of [blockFrames] interleaved Float PCM frames in place starting at
     * [sampleCursor]. Assumes `buffer` bounds have already been validated by the caller.
     *
     * Zero allocations and zero locks.
     */
    fun processBlockInPlace(buffer: FloatArray, sampleCursor: Int, blockFrames: Int) {
        if (blockFrames <= 0 || configuredSampleRateHz <= 0) return
        val channels = configuredChannelCount
        if (channels !in 1..2) return

        val mixStart = currentMix
        // Clear any stale tail and snap parameters when re-enabling from a fully settled bypass.
        if (mixStart == 0.0 && targetMix > 0.0) {
            clearDelayLines()
            currentRoomSize = targetRoomSize
            currentDamping = targetDamping
            currentWetLevel = targetWetLevel
            currentDryLevel = targetDryLevel
            currentStereoWidth = targetStereoWidth
        }

        if (hasPendingRamp()) {
            val alpha = if (blockFrames == defaultBlockFrames) {
                fullBlockAlpha
            } else {
                computeBlockAlpha(blockFrames, configuredSampleRateHz)
            }
            currentMix = smoothValue(currentMix, targetMix, alpha, MIX_SNAP_EPSILON)
            currentRoomSize = smoothValue(currentRoomSize, targetRoomSize, alpha, PARAM_SNAP_EPSILON)
            currentDamping = smoothValue(currentDamping, targetDamping, alpha, PARAM_SNAP_EPSILON)
            currentWetLevel = smoothValue(currentWetLevel, targetWetLevel, alpha, PARAM_SNAP_EPSILON)
            currentDryLevel = smoothValue(currentDryLevel, targetDryLevel, alpha, PARAM_SNAP_EPSILON)
            currentStereoWidth = smoothValue(currentStereoWidth, targetStereoWidth, alpha, PARAM_SNAP_EPSILON)
        }

        val mixEnd = currentMix
        if (mixStart == 0.0 && mixEnd == 0.0) {
            return
        }

        val feedback = feedbackForRoomSize(currentRoomSize)
        val damp1 = dampingCoeffForNormalized(currentDamping)
        val damp2 = 1.0 - damp1
        val wet = currentWetLevel
        val dry = currentDryLevel
        val width = currentStereoWidth
        val wet1 = wet * (0.5 + 0.5 * width)
        val wet2 = wet * (0.5 - 0.5 * width)
        val mixRamping = mixEnd != mixStart
        val mixStep = (mixEnd - mixStart) / blockFrames.toDouble()
        val dcC = dcCoeff

        var idx = sampleCursor
        if (channels == 2) {
            for (frame in 0 until blockFrames) {
                val mix = if (mixRamping) mixStart + mixStep * (frame + 1).toDouble() else mixEnd
                val rawL = buffer[idx]
                val rawR = buffer[idx + 1]
                val dryL = if (rawL.isFinite()) rawL.toDouble() else 0.0
                val dryR = if (rawR.isFinite()) rawR.toDouble() else 0.0

                val tankInL = (dryL * PRIMARY_CROSS_FEED + dryR * SECONDARY_CROSS_FEED) * INPUT_GAIN
                val tankInR = (dryR * PRIMARY_CROSS_FEED + dryL * SECONDARY_CROSS_FEED) * INPUT_GAIN

                val rawWetL = processTankL(tankInL, feedback, damp1, damp2, dcC)
                val rawWetR = processTankR(tankInR, feedback, damp1, damp2, dcC)

                val outWetL = rawWetL * wet1 + rawWetR * wet2
                val outWetR = rawWetR * wet1 + rawWetL * wet2

                val effL = dryL * dry + outWetL
                val effR = dryR * dry + outWetR

                val outL = if (mix == 1.0) effL else dryL * (1.0 - mix) + effL * mix
                val outR = if (mix == 1.0) effR else dryR * (1.0 - mix) + effR * mix

                buffer[idx] = if (outL.isFinite()) outL.toFloat() else 0.0f
                buffer[idx + 1] = if (outR.isFinite()) outR.toFloat() else 0.0f
                idx += 2
            }
        } else {
            for (frame in 0 until blockFrames) {
                val mix = if (mixRamping) mixStart + mixStep * (frame + 1).toDouble() else mixEnd
                val raw = buffer[idx]
                val drySample = if (raw.isFinite()) raw.toDouble() else 0.0

                val tankIn = drySample * INPUT_GAIN
                val rawWet = processTankL(tankIn, feedback, damp1, damp2, dcC)
                val eff = drySample * dry + rawWet * wet
                val out = if (mix == 1.0) eff else drySample * (1.0 - mix) + eff * mix

                buffer[idx] = if (out.isFinite()) out.toFloat() else 0.0f
                idx += 1
            }
        }

        if (mixStart > 0.0 && mixEnd == 0.0) {
            clearDelayLines()
        }
    }

    private fun processTankL(
        input: Double,
        feedback: Double,
        damp1: Double,
        damp2: Double,
        dcC: Double
    ): Double {
        var combSum = 0.0
        for (i in 0 until COMB_COUNT) {
            val buf = combBuffersL[i]
            val idx = combWriteIdxL[i]
            val len = combLengthsL[i]
            val rawDelayed = buf[idx]
            val delayed = if (rawDelayed.isFinite()) rawDelayed else 0.0
            val filtered = flushDenormal(delayed * damp2 + combFilterStateL[i] * damp1)
            combFilterStateL[i] = filtered
            val written = input + filtered * feedback
            buf[idx] = flushDenormal(if (written.isFinite()) written else 0.0)
            val nextIdx = idx + 1
            combWriteIdxL[i] = if (nextIdx >= len) 0 else nextIdx
            combSum += filtered
        }

        var signal = combSum
        for (i in 0 until ALLPASS_COUNT) {
            val buf = allpassBuffersL[i]
            val idx = allpassWriteIdxL[i]
            val len = allpassLengthsL[i]
            val rawDelayed = buf[idx]
            val delayed = if (rawDelayed.isFinite()) rawDelayed else 0.0
            val v = signal + delayed * ALLPASS_FEEDBACK
            val out = delayed - v * ALLPASS_FEEDBACK
            buf[idx] = flushDenormal(if (v.isFinite()) v else 0.0)
            val nextIdx = idx + 1
            allpassWriteIdxL[i] = if (nextIdx >= len) 0 else nextIdx
            signal = out
        }

        val safeSignal = if (signal.isFinite()) signal else 0.0
        val dcOut = safeSignal - dcPrevInL + dcC * dcPrevOutL
        dcPrevInL = flushDenormal(safeSignal)
        dcPrevOutL = flushDenormal(if (dcOut.isFinite()) dcOut else 0.0)
        return dcPrevOutL
    }

    private fun processTankR(
        input: Double,
        feedback: Double,
        damp1: Double,
        damp2: Double,
        dcC: Double
    ): Double {
        var combSum = 0.0
        for (i in 0 until COMB_COUNT) {
            val buf = combBuffersR[i]
            val idx = combWriteIdxR[i]
            val len = combLengthsR[i]
            val rawDelayed = buf[idx]
            val delayed = if (rawDelayed.isFinite()) rawDelayed else 0.0
            val filtered = flushDenormal(delayed * damp2 + combFilterStateR[i] * damp1)
            combFilterStateR[i] = filtered
            val written = input + filtered * feedback
            buf[idx] = flushDenormal(if (written.isFinite()) written else 0.0)
            val nextIdx = idx + 1
            combWriteIdxR[i] = if (nextIdx >= len) 0 else nextIdx
            combSum += filtered
        }

        var signal = combSum
        for (i in 0 until ALLPASS_COUNT) {
            val buf = allpassBuffersR[i]
            val idx = allpassWriteIdxR[i]
            val len = allpassLengthsR[i]
            val rawDelayed = buf[idx]
            val delayed = if (rawDelayed.isFinite()) rawDelayed else 0.0
            val v = signal + delayed * ALLPASS_FEEDBACK
            val out = delayed - v * ALLPASS_FEEDBACK
            buf[idx] = flushDenormal(if (v.isFinite()) v else 0.0)
            val nextIdx = idx + 1
            allpassWriteIdxR[i] = if (nextIdx >= len) 0 else nextIdx
            signal = out
        }

        val safeSignal = if (signal.isFinite()) signal else 0.0
        val dcOut = safeSignal - dcPrevInR + dcC * dcPrevOutR
        dcPrevInR = flushDenormal(safeSignal)
        dcPrevOutR = flushDenormal(if (dcOut.isFinite()) dcOut else 0.0)
        return dcPrevOutR
    }

    private fun clearDelayLines() {
        for (i in 0 until COMB_COUNT) {
            val bufL = combBuffersL[i]
            for (j in bufL.indices) bufL[j] = 0.0
            val bufR = combBuffersR[i]
            for (j in bufR.indices) bufR[j] = 0.0
            combWriteIdxL[i] = 0
            combWriteIdxR[i] = 0
            combFilterStateL[i] = 0.0
            combFilterStateR[i] = 0.0
        }
        for (i in 0 until ALLPASS_COUNT) {
            val bufL = allpassBuffersL[i]
            for (j in bufL.indices) bufL[j] = 0.0
            val bufR = allpassBuffersR[i]
            for (j in bufR.indices) bufR[j] = 0.0
            allpassWriteIdxL[i] = 0
            allpassWriteIdxR[i] = 0
        }
        dcPrevInL = 0.0
        dcPrevOutL = 0.0
        dcPrevInR = 0.0
        dcPrevOutR = 0.0
    }

    private fun hasPendingRamp(): Boolean =
        currentMix != targetMix ||
            currentRoomSize != targetRoomSize ||
            currentDamping != targetDamping ||
            currentWetLevel != targetWetLevel ||
            currentDryLevel != targetDryLevel ||
            currentStereoWidth != targetStereoWidth

    private fun scaleDelayLength(referenceSamples: Int, scale: Double): Int =
        (referenceSamples * scale).roundToInt().coerceAtLeast(1)

    private fun computeBlockAlpha(blockFrames: Int, sampleRateHz: Int): Double {
        if (blockFrames <= 0 || sampleRateHz <= 0) return 1.0
        val alpha = 1.0 - exp(-blockFrames.toDouble() / (sampleRateHz.toDouble() * smoothingTauSec))
        return if (alpha.isFinite()) alpha.coerceIn(0.0, 1.0) else 1.0
    }

    private fun computeDcBlockerCoeff(sampleRateHz: Double): Double {
        if (!sampleRateHz.isFinite() || sampleRateHz <= 0.0) return DEFAULT_DC_COEFF
        val coeff = exp(-2.0 * PI * DC_BLOCKER_CUTOFF_HZ / sampleRateHz)
        return if (coeff.isFinite()) coeff.coerceIn(0.5, 0.9999) else DEFAULT_DC_COEFF
    }

    private fun smoothValue(current: Double, target: Double, alpha: Double, epsilon: Double): Double {
        val diff = target - current
        if (abs(diff) <= epsilon) return target
        val next = current + diff * alpha
        return if (next.isFinite()) next else target
    }

    private fun sanitizeUnit(raw: Double, fallback: Double): Double =
        if (raw.isFinite()) raw.coerceIn(0.0, 1.0) else fallback

    private fun flushDenormal(value: Double): Double =
        if (abs(value) < DENORMAL_THRESHOLD) 0.0 else value

    companion object {
        private const val COMB_COUNT: Int = 8
        private const val ALLPASS_COUNT: Int = 4

        private const val REFERENCE_SAMPLE_RATE_HZ: Double = 44100.0
        private const val MAX_SCALED_SAMPLE_RATE_HZ: Int = 384000
        private const val STEREO_SPREAD_REF_44100: Int = 23

        // Well-spaced Schroeder/Freeverb-derived comb & all-pass delay lengths at 44.1 kHz.
        private val COMB_DELAYS_REF_44100: IntArray = intArrayOf(
            1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617
        )
        private val ALLPASS_DELAYS_REF_44100: IntArray = intArrayOf(
            556, 441, 341, 225
        )

        private const val ALLPASS_FEEDBACK: Double = 0.5
        private const val INPUT_GAIN: Double = 0.08
        private const val PRIMARY_CROSS_FEED: Double = 0.75
        private const val SECONDARY_CROSS_FEED: Double = 0.25

        private const val MIN_FEEDBACK: Double = 0.62
        private const val FEEDBACK_RANGE: Double = 0.30 // max = 0.92 (strictly < 1.0)

        private const val MIN_DAMPING: Double = 0.05
        private const val DAMPING_RANGE: Double = 0.70 // max = 0.75

        private const val DC_BLOCKER_CUTOFF_HZ: Double = 35.0
        private const val DEFAULT_DC_COEFF: Double = 0.995
        private const val DENORMAL_THRESHOLD: Double = 1e-20

        const val MIX_SNAP_EPSILON: Double = 0.0005
        const val PARAM_SNAP_EPSILON: Double = 0.0005

        private val EMPTY_DOUBLE_ARRAY: DoubleArray = DoubleArray(0)

        /**
         * Maps normalized `roomSize in [0.0, 1.0]` to comb loop feedback in `[0.62, 0.92]`.
         */
        fun feedbackForRoomSize(roomSize: Double): Double {
            val clean = if (roomSize.isFinite()) roomSize.coerceIn(0.0, 1.0) else RoomReverbSpec.DEFAULT_ROOM_SIZE.toDouble()
            return MIN_FEEDBACK + clean * FEEDBACK_RANGE
        }

        /**
         * Maps normalized `damping in [0.0, 1.0]` to the one-pole comb low-pass pole in `[0.05, 0.75]`.
         */
        fun dampingCoeffForNormalized(damping: Double): Double {
            val clean = if (damping.isFinite()) damping.coerceIn(0.0, 1.0) else RoomReverbSpec.DEFAULT_DAMPING.toDouble()
            return MIN_DAMPING + clean * DAMPING_RANGE
        }
    }
}
