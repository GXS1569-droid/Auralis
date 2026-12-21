package com.auralis.music.audio.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10

/**
 * Pure-Kotlin, zero-allocation, lock-free feed-forward Dynamic Compressor with stereo-linked
 * peak envelope detection and a C1-continuous quadratic soft knee in the decibel domain.
 *
 * **Detector topology & gain-reduction calculation:**
 * 1. **Stereo-linked peak detection (feed-forward):**
 *    - Stereo: `peak = max(|L|, |R|)` — identical gain reduction is applied to both channels so
 *      stereo imaging never shifts on panned transients.
 *    - Mono: `peak = |x|`.
 *    - Level in dBFS: `inputDb = 20 * log10(max(peak, MIN_AMPLITUDE_FLOOR))`.
 * 2. **Static gain-computer curve (dB domain, threshold `T`, ratio `R >= 1`, knee `W >= 0`):**
 *    Let `overshoot = inputDb - T` and `slope = (1 / R) - 1` (`<= 0`):
 *    - Below knee (`overshoot <= -W / 2`): `targetGrDb = 0.0`.
 *    - Above knee (`overshoot >= W / 2`): `targetGrDb = slope * overshoot`.
 *    - Inside soft knee (`-W / 2 < overshoot < W / 2`, `W > 0`):
 *      `x = overshoot + W / 2`, `targetGrDb = slope * (x^2) / (2 * W)`.
 *    Continuous in both value and first derivative across both knee boundaries; evaluates to
 *    exact `0.0 dB` everywhere when `R == 1.0` (unity).
 * 3. **Decoupled one-pole attack/release smoothing (dB domain):**
 *    - `attackAlpha = 1 - exp(-1 / (fs * attackSeconds))`
 *    - `releaseAlpha = 1 - exp(-1 / (fs * releaseSeconds))`
 *    - Attack (`targetGrDb < envelopeGrDb`, increasing reduction) uses `attackAlpha`.
 *    - Release (`targetGrDb >= envelopeGrDb`, recovering) uses `releaseAlpha`.
 * 4. **Gain application & wet/dry crossfade:**
 *    - `totalGainDb = envelopeGrDb + smoothedMakeupGainDb`
 *    - `gainLinear = dbToLinear(totalGainDb)`
 *    - Blended smoothly with `dry` using `smoothedMix` (`τ = 10 ms` default) for click-free
 *      bypass toggling.
 *
 * **Scope / limitations:**
 * - Peak-based feed-forward detector without lookahead delay (zero latency); ultra-fast
 *   inter-sample peaks are handled downstream by [SoftKneeLimiter].
 * - Single-band broadband compression (not multiband).
 * - Does not apply automatic makeup gain; makeup gain is explicitly user-controlled.
 *
 * Thread safety: owned and driven sequentially by the owning audio thread (matching
 * [EqualizerDspEngine]).
 */
class DynamicCompressorProcessor(
    controlBlockFrames: Int = EqualizerDspEngine.DEFAULT_CONTROL_BLOCK_FRAMES,
    smoothingTauSeconds: Double = EqualizerDspEngine.DEFAULT_SMOOTHING_TAU_SECONDS
) {
    private val defaultBlockFrames: Int = controlBlockFrames.coerceAtLeast(1)
    private val smoothingTauSec: Double =
        if (smoothingTauSeconds.isFinite() && smoothingTauSeconds > 0.0) {
            smoothingTauSeconds
        } else {
            EqualizerDspEngine.DEFAULT_SMOOTHING_TAU_SECONDS
        }

    private var configuredSampleRateHz: Int = 0
    private var configuredChannelCount: Int = 0
    private var fullBlockAlpha: Double = 1.0

    // Target parameters published from DspParameterSnapshot.
    private var targetMix: Double = 0.0
    private var targetThresholdDb: Double = DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS.toDouble()
    private var targetRatio: Double = DynamicCompressorSpec.DEFAULT_RATIO.toDouble()
    private var targetAttackMs: Double = DynamicCompressorSpec.DEFAULT_ATTACK_MS.toDouble()
    private var targetReleaseMs: Double = DynamicCompressorSpec.DEFAULT_RELEASE_MS.toDouble()
    private var targetKneeDb: Double = DynamicCompressorSpec.DEFAULT_KNEE_DB.toDouble()
    private var targetMakeupGainDb: Double = DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB.toDouble()

    // Smoothed parameters updated at block boundaries for click-free live edits.
    private var currentMix: Double = 0.0
    private var currentThresholdDb: Double = DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS.toDouble()
    private var currentRatio: Double = DynamicCompressorSpec.DEFAULT_RATIO.toDouble()
    private var currentAttackMs: Double = DynamicCompressorSpec.DEFAULT_ATTACK_MS.toDouble()
    private var currentReleaseMs: Double = DynamicCompressorSpec.DEFAULT_RELEASE_MS.toDouble()
    private var currentKneeDb: Double = DynamicCompressorSpec.DEFAULT_KNEE_DB.toDouble()
    private var currentMakeupGainDb: Double = DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB.toDouble()

    // Cached one-pole detector coefficients recomputed only when sample rate or times change.
    private var cachedAttackMs: Double = Double.NaN
    private var cachedReleaseMs: Double = Double.NaN
    private var attackAlpha: Double = 1.0
    private var releaseAlpha: Double = 1.0

    // Stereo-linked gain-reduction envelope in dB (always <= 0.0).
    private var envelopeGrDb: Double = 0.0

    /** Current smoothed wet/dry enable mix in `[0.0, 1.0]`. */
    val smoothedMix: Double
        get() = currentMix

    /** Current smoothed threshold in dBFS. */
    val smoothedThresholdDb: Double
        get() = currentThresholdDb

    /** Current smoothed compression ratio. */
    val smoothedRatio: Double
        get() = currentRatio

    /** Current smoothed makeup gain in dB. */
    val smoothedMakeupGainDb: Double
        get() = currentMakeupGainDb

    /** Most recent stereo-linked gain-reduction envelope value in dB (`<= 0.0`). */
    val currentGainReductionDb: Double
        get() = envelopeGrDb

    /**
     * Configures sample rate and channel count, clears envelope state, and snaps smoothed
     * parameters to current targets for click-free startup.
     */
    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount !in 1..2) {
            configuredSampleRateHz = 0
            configuredChannelCount = 0
            fullBlockAlpha = 1.0
            envelopeGrDb = 0.0
            return
        }
        configuredSampleRateHz = sampleRateHz
        configuredChannelCount = channelCount
        fullBlockAlpha = computeBlockAlpha(defaultBlockFrames, sampleRateHz)
        cachedAttackMs = Double.NaN
        cachedReleaseMs = Double.NaN
        envelopeGrDb = 0.0
        snapToTargets()
        recomputeTimeCoefficientsIfChanged()
    }

    /**
     * Updates target compressor parameters on the audio thread. Zero allocation.
     */
    fun setTargets(
        enabled: Boolean,
        thresholdDb: Double,
        ratio: Double,
        attackMs: Double,
        releaseMs: Double,
        kneeDb: Double,
        makeupGainDb: Double
    ) {
        targetMix = if (enabled) 1.0 else 0.0
        targetThresholdDb = sanitizeRange(
            thresholdDb,
            DynamicCompressorSpec.MIN_THRESHOLD_DBFS.toDouble(),
            DynamicCompressorSpec.MAX_THRESHOLD_DBFS.toDouble(),
            DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS.toDouble()
        )
        targetRatio = sanitizeRange(
            ratio,
            DynamicCompressorSpec.MIN_RATIO.toDouble(),
            DynamicCompressorSpec.MAX_RATIO.toDouble(),
            DynamicCompressorSpec.DEFAULT_RATIO.toDouble()
        )
        targetAttackMs = sanitizeRange(
            attackMs,
            DynamicCompressorSpec.MIN_ATTACK_MS.toDouble(),
            DynamicCompressorSpec.MAX_ATTACK_MS.toDouble(),
            DynamicCompressorSpec.DEFAULT_ATTACK_MS.toDouble()
        )
        targetReleaseMs = sanitizeRange(
            releaseMs,
            DynamicCompressorSpec.MIN_RELEASE_MS.toDouble(),
            DynamicCompressorSpec.MAX_RELEASE_MS.toDouble(),
            DynamicCompressorSpec.DEFAULT_RELEASE_MS.toDouble()
        )
        targetKneeDb = sanitizeRange(
            kneeDb,
            DynamicCompressorSpec.MIN_KNEE_DB.toDouble(),
            DynamicCompressorSpec.MAX_KNEE_DB.toDouble(),
            DynamicCompressorSpec.DEFAULT_KNEE_DB.toDouble()
        )
        targetMakeupGainDb = sanitizeRange(
            makeupGainDb,
            DynamicCompressorSpec.MIN_MAKEUP_GAIN_DB.toDouble(),
            DynamicCompressorSpec.MAX_MAKEUP_GAIN_DB.toDouble(),
            DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB.toDouble()
        )
    }

    /**
     * Immediately settles all smoothed parameters to their targets and refreshes detector coeffs.
     */
    fun snapToTargets() {
        currentMix = targetMix
        currentThresholdDb = targetThresholdDb
        currentRatio = targetRatio
        currentAttackMs = targetAttackMs
        currentReleaseMs = targetReleaseMs
        currentKneeDb = targetKneeDb
        currentMakeupGainDb = targetMakeupGainDb
        recomputeTimeCoefficientsIfChanged()
    }

    /**
     * Clears transient gain-reduction envelope and settles smoothed parameters while keeping settings.
     */
    fun reset() {
        envelopeGrDb = 0.0
        snapToTargets()
    }

    /**
     * Clears transient gain-reduction envelope on seek/flush discontinuities while keeping settings.
     */
    fun flush() {
        envelopeGrDb = 0.0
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
        // Snap parameters & clear stale envelope when re-enabling from a fully settled bypass.
        if (mixStart == 0.0 && targetMix > 0.0) {
            envelopeGrDb = 0.0
            currentThresholdDb = targetThresholdDb
            currentRatio = targetRatio
            currentAttackMs = targetAttackMs
            currentReleaseMs = targetReleaseMs
            currentKneeDb = targetKneeDb
            currentMakeupGainDb = targetMakeupGainDb
            recomputeTimeCoefficientsIfChanged()
        }

        if (hasPendingRamp()) {
            val alpha = if (blockFrames == defaultBlockFrames) {
                fullBlockAlpha
            } else {
                computeBlockAlpha(blockFrames, configuredSampleRateHz)
            }
            currentMix = smoothValue(currentMix, targetMix, alpha, MIX_SNAP_EPSILON)
            currentThresholdDb = smoothValue(currentThresholdDb, targetThresholdDb, alpha, DB_SNAP_EPSILON)
            currentRatio = smoothValue(currentRatio, targetRatio, alpha, RATIO_SNAP_EPSILON)
            currentAttackMs = smoothValue(currentAttackMs, targetAttackMs, alpha, TIME_SNAP_EPSILON_MS)
            currentReleaseMs = smoothValue(currentReleaseMs, targetReleaseMs, alpha, TIME_SNAP_EPSILON_MS)
            currentKneeDb = smoothValue(currentKneeDb, targetKneeDb, alpha, DB_SNAP_EPSILON)
            currentMakeupGainDb = smoothValue(currentMakeupGainDb, targetMakeupGainDb, alpha, DB_SNAP_EPSILON)
            recomputeTimeCoefficientsIfChanged()
        }

        val mixEnd = currentMix
        if (mixStart == 0.0 && mixEnd == 0.0) {
            envelopeGrDb = 0.0
            return
        }

        val thresholdDb = currentThresholdDb
        val ratio = currentRatio
        val kneeDb = currentKneeDb
        val makeupDb = currentMakeupGainDb
        val atkAlpha = attackAlpha
        val relAlpha = releaseAlpha
        val mixRamping = mixEnd != mixStart
        val mixStep = (mixEnd - mixStart) / blockFrames.toDouble()
        var grDb = envelopeGrDb

        var idx = sampleCursor
        for (frame in 0 until blockFrames) {
            val mix = if (mixRamping) mixStart + mixStep * (frame + 1).toDouble() else mixEnd

            val peak = if (channels == 2) {
                val rawL = buffer[idx]
                val rawR = buffer[idx + 1]
                val absL = if (rawL.isFinite()) abs(rawL.toDouble()) else 0.0
                val absR = if (rawR.isFinite()) abs(rawR.toDouble()) else 0.0
                if (absL >= absR) absL else absR
            } else {
                val raw = buffer[idx]
                if (raw.isFinite()) abs(raw.toDouble()) else 0.0
            }

            val inputDb = if (peak > MIN_AMPLITUDE_FLOOR) 20.0 * log10(peak) else FLOOR_DBFS
            val targetGrDb = computeGainReductionDb(
                inputDb = inputDb,
                thresholdDb = thresholdDb,
                ratio = ratio,
                kneeDb = kneeDb
            )

            // Decoupled one-pole attack (more reduction) / release (less reduction) in dB domain.
            val envAlpha = if (targetGrDb < grDb) atkAlpha else relAlpha
            grDb += (targetGrDb - grDb) * envAlpha
            if (!grDb.isFinite() || grDb > 0.0) {
                grDb = 0.0
            } else if (targetGrDb == 0.0 && abs(grDb) < GR_SNAP_EPSILON_DB) {
                grDb = 0.0
            }

            val totalGainDb = grDb + makeupDb
            val gainLinear = if (totalGainDb == 0.0) 1.0 else RbjPeakingBiquad.dbToLinear(totalGainDb)

            if (channels == 2) {
                val rawL = buffer[idx]
                val rawR = buffer[idx + 1]
                val dryL = if (rawL.isFinite()) rawL.toDouble() else 0.0
                val dryR = if (rawR.isFinite()) rawR.toDouble() else 0.0
                val wetL = dryL * gainLinear
                val wetR = dryR * gainLinear
                val outL = if (mix == 1.0) wetL else dryL * (1.0 - mix) + wetL * mix
                val outR = if (mix == 1.0) wetR else dryR * (1.0 - mix) + wetR * mix
                buffer[idx] = if (outL.isFinite()) outL.toFloat() else 0.0f
                buffer[idx + 1] = if (outR.isFinite()) outR.toFloat() else 0.0f
                idx += 2
            } else {
                val raw = buffer[idx]
                val dry = if (raw.isFinite()) raw.toDouble() else 0.0
                val wet = dry * gainLinear
                val out = if (mix == 1.0) wet else dry * (1.0 - mix) + wet * mix
                buffer[idx] = if (out.isFinite()) out.toFloat() else 0.0f
                idx += 1
            }
        }

        envelopeGrDb = grDb
        if (mixStart > 0.0 && mixEnd == 0.0) {
            envelopeGrDb = 0.0
        }
    }

    private fun hasPendingRamp(): Boolean =
        currentMix != targetMix ||
            currentThresholdDb != targetThresholdDb ||
            currentRatio != targetRatio ||
            currentAttackMs != targetAttackMs ||
            currentReleaseMs != targetReleaseMs ||
            currentKneeDb != targetKneeDb ||
            currentMakeupGainDb != targetMakeupGainDb

    private fun recomputeTimeCoefficientsIfChanged() {
        val sr = configuredSampleRateHz.toDouble()
        if (sr <= 0.0) {
            attackAlpha = 1.0
            releaseAlpha = 1.0
            return
        }
        if (currentAttackMs != cachedAttackMs) {
            cachedAttackMs = currentAttackMs
            attackAlpha = computeSampleAlpha(currentAttackMs, sr)
        }
        if (currentReleaseMs != cachedReleaseMs) {
            cachedReleaseMs = currentReleaseMs
            releaseAlpha = computeSampleAlpha(currentReleaseMs, sr)
        }
    }

    private fun computeSampleAlpha(timeMs: Double, sampleRateHz: Double): Double {
        val timeSeconds = timeMs * 0.001
        if (!timeSeconds.isFinite() || timeSeconds <= 0.0) return 1.0
        val alpha = 1.0 - exp(-1.0 / (sampleRateHz * timeSeconds))
        return if (alpha.isFinite()) alpha.coerceIn(0.0, 1.0) else 1.0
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

    private fun sanitizeRange(raw: Double, min: Double, max: Double, fallback: Double): Double {
        if (!raw.isFinite()) return fallback
        return raw.coerceIn(min, max)
    }

    companion object {
        const val MIN_AMPLITUDE_FLOOR: Double = 1e-6
        const val FLOOR_DBFS: Double = -120.0
        const val MIX_SNAP_EPSILON: Double = 0.0005
        const val DB_SNAP_EPSILON: Double = 0.005
        const val RATIO_SNAP_EPSILON: Double = 0.005
        const val TIME_SNAP_EPSILON_MS: Double = 0.05
        const val GR_SNAP_EPSILON_DB: Double = 0.001

        /**
         * Pure static gain-reduction computer in decibels (`<= 0.0`).
         * Implements C1-continuous quadratic soft-knee interpolation across `[T - W/2, T + W/2]`.
         */
        fun computeGainReductionDb(
            inputDb: Double,
            thresholdDb: Double,
            ratio: Double,
            kneeDb: Double
        ): Double {
            if (!inputDb.isFinite() || !thresholdDb.isFinite() || !ratio.isFinite() || !kneeDb.isFinite()) {
                return 0.0
            }
            val safeRatio = ratio.coerceIn(
                DynamicCompressorSpec.MIN_RATIO.toDouble(),
                DynamicCompressorSpec.MAX_RATIO.toDouble()
            )
            if (safeRatio <= 1.0) return 0.0

            val safeKnee = kneeDb.coerceIn(
                DynamicCompressorSpec.MIN_KNEE_DB.toDouble(),
                DynamicCompressorSpec.MAX_KNEE_DB.toDouble()
            )
            val slope = (1.0 / safeRatio) - 1.0
            val overshoot = inputDb - thresholdDb
            val halfKnee = safeKnee * 0.5

            val gr = when {
                safeKnee <= 0.0 -> if (overshoot > 0.0) slope * overshoot else 0.0
                overshoot <= -halfKnee -> 0.0
                overshoot >= halfKnee -> slope * overshoot
                else -> {
                    val x = overshoot + halfKnee
                    slope * (x * x) / (2.0 * safeKnee)
                }
            }
            return if (gr.isFinite() && gr < 0.0) gr else 0.0
        }
    }
}
