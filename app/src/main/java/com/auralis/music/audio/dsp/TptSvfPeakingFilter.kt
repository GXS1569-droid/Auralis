package com.auralis.music.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.tan

/**
 * Topology-Preserving Transform (TPT) State-Variable Filter (linear trapezoidal integrated
 * Cytomic/Simper bell filter) implementing AURALIS's peaking EQ response in double precision.
 *
 * Transfer function equivalence:
 * For prewarped frequency `g = tan(PI * fc / fs)`, linear amplitude ratio `A = 10^(gainDb / 40)`,
 * and damping `k = 1 / (Q * A)`:
 * - `a1 = 1 / (1 + g * (g + k))`
 * - `a2 = g * a1`
 * - `a3 = g * a2`
 * - `m1 = k * (A * A - 1)`
 * - `H(s) = (s^2 + (A / Q) * s + 1) / (s^2 + (1 / (A * Q)) * s + 1)`
 *
 * This matches the continuous-time prototype and bilinear-transformed RBJ Audio EQ Cookbook
 * peaking filter identically at all frequencies below Nyquist while providing:
 * - Unconditional passivity/stability under arbitrary frame-by-frame gain modulation (`g > 0, k > 0`).
 * - Orthogonal integrator states (`ic1eq`, `ic2eq`) eliminating Direct Form II Transposed
 *   low-frequency state-coupling modulation transients (`O(1 / omega0^2)`).
 * - Zero trigonometric (`sin`/`cos`) or `pow` calls during real-time gain smoothing: `g` and
 *   `1 / Q` are cached once at [configure].
 * - Continuous, exact unity pass-through at `gainDb == 0.0` (`A == 1.0 => m1 == 0.0 => y == x`).
 * - No ramp-restart state machine: smooth one-pole exponential tracking in dB updates directly
 *   toward the latest target without restarting or extending an unfinished transition.
 *
 * Zero-allocation and lock-free in all audio-path methods. Instances must be owned and driven
 * sequentially by a single audio thread.
 */
class TptSvfPeakingFilter(
    maxChannels: Int = DEFAULT_MAX_CHANNELS
) {
    private val capacity: Int = maxChannels.coerceAtLeast(1)
    private val ic1eq: DoubleArray = DoubleArray(capacity)
    private val ic2eq: DoubleArray = DoubleArray(capacity)

    private var configured: Boolean = false
    private var bypassed: Boolean = true
    private var configuredSampleRateHz: Double = 0.0
    private var configuredCenterFrequencyHz: Double = 0.0
    private var configuredQFactor: Double = 0.0

    // Cached stream-constant terms computed once in configure().
    private var g: Double = 0.0
    private var invQ: Double = 0.0

    // Active TPT SVF coefficients derived strictly from currentGainDb.
    private var a1: Double = 1.0
    private var a2: Double = 0.0
    private var a3: Double = 0.0
    private var m1: Double = 0.0

    private var gainDbCurrent: Double = 0.0
    private var gainDbTarget: Double = 0.0

    /** True when configured with valid sample rate, frequency below Nyquist guard, and Q. */
    val isConfigured: Boolean
        get() = configured

    /** True when bypassed due to Nyquist guard or invalid configuration. */
    val isBypassed: Boolean
        get() = bypassed

    /** Current smoothed gain in decibels. */
    val currentGainDb: Double
        get() = gainDbCurrent

    /** Latest target gain in decibels. */
    val targetGainDb: Double
        get() = gainDbTarget

    /**
     * True when processing is an exact pass-through (bypassed, unconfigured, or settled at 0 dB).
     */
    val isUnity: Boolean
        get() = !configured || bypassed || (gainDbCurrent == 0.0 && gainDbTarget == 0.0)

    /**
     * True when the current smoothed gain has not yet converged to [targetGainDb].
     */
    val isSmoothing: Boolean
        get() = configured && !bypassed && gainDbCurrent != gainDbTarget

    /** Active TPT coefficient `a1 = 1 / (1 + g * (g + k))` (for diagnostics and tests). */
    internal val coeffA1: Double
        get() = a1

    /** Active TPT coefficient `a2 = g * a1` (for diagnostics and tests). */
    internal val coeffA2: Double
        get() = a2

    /** Active TPT coefficient `a3 = g * a2` (for diagnostics and tests). */
    internal val coeffA3: Double
        get() = a3

    /** Active TPT bell mix coefficient `m1 = k * (A * A - 1)` (for diagnostics and tests). */
    internal val coeffM1: Double
        get() = m1

    /** Cached prewarped integrator gain `g = tan(PI * fc / fs)` (for diagnostics and tests). */
    internal val prewarpedG: Double
        get() = g

    /**
     * True when all active TPT SVF coefficients are finite and satisfy unconditional passivity
     * (`g > 0`, `0 < a1 < 1`, `a2 > 0`, `a3 > 0`, finite `m1`) or exact pass-through.
     */
    internal val isPassivityStable: Boolean
        get() {
            if (!configured || bypassed) return true
            return g.isFinite() && g > 0.0 &&
                invQ.isFinite() && invQ > 0.0 &&
                a1.isFinite() && a1 > 0.0 && a1 < 1.0 &&
                a2.isFinite() && a2 > 0.0 &&
                a3.isFinite() && a3 > 0.0 &&
                m1.isFinite()
        }

    /**
     * Configures the filter for [sampleRateHz], [centerFrequencyHz], and [qFactor].
     * Precomputes `g = tan(PI * fc / fs)` and `1 / Q` once.
     *
     * Returns `false` and marks the filter bypassed if parameters fail validation or exceed
     * [RbjPeakingBiquad.NYQUIST_RATIO_LIMIT].
     */
    fun configure(
        sampleRateHz: Double,
        centerFrequencyHz: Double,
        qFactor: Double
    ): Boolean {
        val valid = RbjPeakingBiquad.isFrequencySupported(centerFrequencyHz, sampleRateHz) &&
            qFactor.isFinite() && qFactor > 0.0
        if (!valid) {
            configured = false
            bypassed = true
            configuredSampleRateHz = 0.0
            configuredCenterFrequencyHz = 0.0
            configuredQFactor = 0.0
            g = 0.0
            invQ = 0.0
            setFlatCoefficients()
            clearStates()
            return false
        }

        val nextG = tan(PI * centerFrequencyHz / sampleRateHz)
        val nextInvQ = 1.0 / qFactor
        if (!nextG.isFinite() || nextG <= 0.0 || !nextInvQ.isFinite() || nextInvQ <= 0.0) {
            configured = false
            bypassed = true
            configuredSampleRateHz = 0.0
            configuredCenterFrequencyHz = 0.0
            configuredQFactor = 0.0
            g = 0.0
            invQ = 0.0
            setFlatCoefficients()
            clearStates()
            return false
        }

        configured = true
        bypassed = false
        configuredSampleRateHz = sampleRateHz
        configuredCenterFrequencyHz = centerFrequencyHz
        configuredQFactor = qFactor
        g = nextG
        invQ = nextInvQ
        recomputeCoefficientsForCurrentGain()
        return true
    }

    /**
     * Sets whether this band is bypassed (e.g., Nyquist guard). Bypassed filters pass samples
     * untouched and hold zero state.
     */
    fun setBypassed(isBypassed: Boolean) {
        if (bypassed == isBypassed) return
        bypassed = isBypassed
        if (isBypassed) {
            gainDbCurrent = 0.0
            setFlatCoefficients()
            clearStates()
        } else if (configured) {
            recomputeCoefficientsForCurrentGain()
        }
    }

    /**
     * Updates the target gain in decibels without altering [currentGainDb] or integrator state,
     * and without restarting any active smoothing trajectory.
     *
     * Non-finite inputs normalize safely to `0.0`; out-of-range values clamp to
     * `[EqualizerSpec.MIN_BAND_GAIN_DB, EqualizerSpec.MAX_BAND_GAIN_DB]`.
     */
    fun setTargetGainDb(targetDb: Double) {
        val normalized = normalizeGainDb(targetDb)
        if (normalized == gainDbTarget) return
        gainDbTarget = normalized
    }

    /**
     * Immediately snaps [currentGainDb] to [targetGainDb] and updates TPT coefficients
     * without clearing integrator state (call [reset] separately if clearing state is desired).
     */
    fun snapToTargetGain() {
        gainDbCurrent = if (bypassed || !configured) 0.0 else gainDbTarget
        recomputeCoefficientsForCurrentGain()
        if (gainDbCurrent == 0.0) {
            clearStates()
        }
    }

    /**
     * Immediately snaps both [targetGainDb] and [currentGainDb] to [gainDb] and updates coefficients.
     */
    fun setGainImmediateDb(gainDb: Double) {
        gainDbTarget = normalizeGainDb(gainDb)
        snapToTargetGain()
    }

    /**
     * Advances the smooth one-pole gain tracker by one audio frame using [frameAlpha]
     * (`1 - exp(-1 / (fs * tau))`).
     *
     * Call once per frame before processing channels with [processSampleAtCurrentCoefficients]
     * so all stereo channels share bit-exact identical filter parameters on every frame.
     *
     * Returns `true` if [currentGainDb] changed on this frame.
     */
    fun advanceFrame(frameAlpha: Double, snapEpsilonDb: Double = DEFAULT_GAIN_SNAP_EPSILON_DB): Boolean {
        if (!configured || bypassed) return false
        val diff = gainDbTarget - gainDbCurrent
        if (diff == 0.0) return false

        val epsilon = if (snapEpsilonDb.isFinite() && snapEpsilonDb >= 0.0) {
            snapEpsilonDb
        } else {
            DEFAULT_GAIN_SNAP_EPSILON_DB
        }
        val next = if (abs(diff) <= epsilon) {
            gainDbTarget
        } else {
            val alpha = if (frameAlpha.isFinite()) frameAlpha.coerceIn(0.0, 1.0) else 1.0
            val stepped = gainDbCurrent + diff * alpha
            if (stepped.isFinite()) stepped else gainDbTarget
        }

        if (next == gainDbCurrent) return false
        gainDbCurrent = if (next == 0.0) 0.0 else next
        recomputeCoefficientsForCurrentGain()
        if (gainDbCurrent == 0.0 && gainDbTarget == 0.0) {
            clearStates()
        }
        return true
    }

    /**
     * Processes one sample for [channel] using the current frozen frame coefficients without
     * advancing the gain smoother.
     */
    fun processSampleAtCurrentCoefficients(channel: Int, sample: Double): Double {
        if (channel < 0 || channel >= capacity) {
            return if (sample.isFinite()) sample else 0.0
        }
        val x = if (sample.isFinite()) sample else 0.0
        if (!configured || bypassed || (gainDbCurrent == 0.0 && gainDbTarget == 0.0)) {
            return x
        }

        val s1 = ic1eq[channel]
        val s2 = ic2eq[channel]
        val v3 = x - s2
        val v1 = a1 * s1 + a2 * v3
        val v2 = s2 + a2 * s1 + a3 * v3

        var nextIc1 = 2.0 * v1 - s1
        var nextIc2 = 2.0 * v2 - s2
        val y = x + m1 * v1

        if (!y.isFinite() || !nextIc1.isFinite() || !nextIc2.isFinite()) {
            ic1eq[channel] = 0.0
            ic2eq[channel] = 0.0
            return 0.0
        }

        if (abs(nextIc1) < DENORMAL_THRESHOLD) nextIc1 = 0.0
        if (abs(nextIc2) < DENORMAL_THRESHOLD) nextIc2 = 0.0

        ic1eq[channel] = nextIc1
        ic2eq[channel] = nextIc2
        return y
    }

    /**
     * Clears integrator states for all channels without modifying configuration or gains.
     */
    fun reset() {
        clearStates()
    }

    /**
     * Clears integrator states for a single channel without modifying configuration or gains.
     */
    fun resetChannel(channel: Int) {
        if (channel in 0 until capacity) {
            ic1eq[channel] = 0.0
            ic2eq[channel] = 0.0
        }
    }

    /**
     * Computes the equivalent normalized RBJ peaking [BiquadCoefficients] for the filter's
     * current smoothed gain. Intended for diagnostics and unit tests only (never call from
     * the real-time audio loop).
     */
    fun equivalentBiquadCoefficients(): BiquadCoefficients {
        if (!configured || bypassed || gainDbCurrent == 0.0) {
            return BiquadCoefficients.IDENTITY
        }
        return RbjPeakingBiquad.computeCoefficients(
            sampleRateHz = configuredSampleRateHz,
            centerFrequencyHz = configuredCenterFrequencyHz,
            qFactor = configuredQFactor,
            gainDb = gainDbCurrent
        ) ?: BiquadCoefficients.IDENTITY
    }

    private fun recomputeCoefficientsForCurrentGain() {
        if (!configured || bypassed) {
            setFlatCoefficients()
            return
        }
        if (gainDbCurrent == 0.0) {
            val denom = 1.0 + g * (g + invQ)
            val nextA1 = 1.0 / denom
            val nextA2 = g * nextA1
            val nextA3 = g * nextA2
            if (nextA1.isFinite() && nextA2.isFinite() && nextA3.isFinite()) {
                a1 = nextA1
                a2 = nextA2
                a3 = nextA3
                m1 = 0.0
            } else {
                setFlatCoefficients()
            }
            return
        }

        val amplitude = exp(gainDbCurrent * LN_10_OVER_40)
        if (!amplitude.isFinite() || amplitude <= 0.0) return

        val k = invQ / amplitude
        val denom = 1.0 + g * (g + k)
        if (!denom.isFinite() || denom <= 0.0) return

        val nextA1 = 1.0 / denom
        val nextA2 = g * nextA1
        val nextA3 = g * nextA2
        val nextM1 = k * (amplitude * amplitude - 1.0)
        if (
            nextA1.isFinite() && nextA1 > 0.0 && nextA1 < 1.0 &&
            nextA2.isFinite() && nextA2 > 0.0 &&
            nextA3.isFinite() && nextA3 > 0.0 &&
            nextM1.isFinite()
        ) {
            a1 = nextA1
            a2 = nextA2
            a3 = nextA3
            m1 = nextM1
        }
    }

    private fun setFlatCoefficients() {
        a1 = 1.0
        a2 = 0.0
        a3 = 0.0
        m1 = 0.0
    }

    private fun clearStates() {
        for (channel in 0 until capacity) {
            ic1eq[channel] = 0.0
            ic2eq[channel] = 0.0
        }
    }

    private fun normalizeGainDb(rawDb: Double): Double {
        if (!rawDb.isFinite()) return 0.0
        val clamped = rawDb.coerceIn(
            EqualizerSpec.MIN_BAND_GAIN_DB.toDouble(),
            EqualizerSpec.MAX_BAND_GAIN_DB.toDouble()
        )
        return if (clamped == 0.0) 0.0 else clamped
    }

    companion object {
        const val DEFAULT_MAX_CHANNELS: Int = 2
        const val DEFAULT_GAIN_SNAP_EPSILON_DB: Double = 0.005
        const val DENORMAL_THRESHOLD: Double = 1e-24

        /** `ln(10) / 40` so `exp(gainDb * LN_10_OVER_40) == 10^(gainDb / 40)`. */
        private val LN_10_OVER_40: Double = ln(10.0) / 40.0
    }
}
