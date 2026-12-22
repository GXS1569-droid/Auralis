package com.auralis.music.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Immutable, normalized second-order IIR biquad coefficients in double precision.
 * Represents the transfer function:
 *
 * `H(z) = (b0 + b1*z^-1 + b2*z^-2) / (1 + a1*z^-1 + a2*z^-2)`
 */
data class BiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double
) {
    val isFiniteAndStable: Boolean
        get() = RbjPeakingBiquad.isFiniteAndStable(b0, b1, b2, a1, a2)

    val isUnity: Boolean
        get() = b0 == 1.0 && b1 == 0.0 && b2 == 0.0 && a1 == 0.0 && a2 == 0.0

    /**
     * Evaluates the filter's linear magnitude response `|H(e^(j*omega))|` at [frequencyHz]
     * for [sampleRateHz]. Returns `0.0` for invalid inputs or degenerate denominators.
     */
    fun magnitudeAt(frequencyHz: Double, sampleRateHz: Double): Double {
        if (
            !isFiniteAndStable ||
            !frequencyHz.isFinite() ||
            !sampleRateHz.isFinite() ||
            sampleRateHz <= 0.0 ||
            frequencyHz < 0.0 ||
            frequencyHz > sampleRateHz * 0.5
        ) {
            return 0.0
        }
        val omega = 2.0 * PI * frequencyHz / sampleRateHz
        val cos1 = cos(omega)
        val sin1 = sin(omega)
        val cos2 = cos(2.0 * omega)
        val sin2 = sin(2.0 * omega)

        val numRe = b0 + b1 * cos1 + b2 * cos2
        val numIm = -b1 * sin1 - b2 * sin2
        val denRe = 1.0 + a1 * cos1 + a2 * cos2
        val denIm = -a1 * sin1 - a2 * sin2

        val denMagSq = denRe * denRe + denIm * denIm
        if (!denMagSq.isFinite() || denMagSq <= RbjPeakingBiquad.MIN_DENOMINATOR_SQ) {
            return 0.0
        }
        val numMagSq = numRe * numRe + numIm * numIm
        val ratio = numMagSq / denMagSq
        return if (ratio.isFinite() && ratio >= 0.0) sqrt(ratio) else 0.0
    }

    /**
     * Evaluates the filter's magnitude response in decibels at [frequencyHz] for [sampleRateHz].
     */
    fun magnitudeDbAt(frequencyHz: Double, sampleRateHz: Double): Double {
        val magnitude = magnitudeAt(frequencyHz, sampleRateHz)
        return if (magnitude > 0.0 && magnitude.isFinite()) 20.0 * log10(magnitude) else Double.NEGATIVE_INFINITY
    }

    companion object {
        val IDENTITY: BiquadCoefficients = BiquadCoefficients(
            b0 = 1.0,
            b1 = 0.0,
            b2 = 0.0,
            a1 = 0.0,
            a2 = 0.0
        )
    }
}

/**
 * Double-precision Robert Bristow-Johnson (RBJ) Audio EQ Cookbook peaking filter
 * coefficient generator with strict Nyquist, gain-range, finiteness, and Jury stability checks.
 *
 * Reuses [EqualizerSpec] bounds as the single source of truth for allowed band gain ranges.
 */
object RbjPeakingBiquad {
    /**
     * Upper normalized frequency limit relative to sample rate (`fc < 0.45 * fs`).
     * Prevents bilinear-transform warping collapse and instability near Nyquist.
     */
    const val NYQUIST_RATIO_LIMIT: Double = 0.45

    /**
     * Gains strictly within `(-0.01, +0.01)` dB resolve to an exact unity pass-through filter.
     */
    const val UNITY_GAIN_EPSILON_DB: Double = 0.01

    /**
     * Minimum allowed magnitude of `a0` before coefficient normalization.
     */
    const val MIN_A0_MAGNITUDE: Double = 1e-12

    /**
     * Minimum allowed denominator squared magnitude in frequency-response evaluation.
     */
    const val MIN_DENOMINATOR_SQ: Double = 1e-24

    private val LN_10_OVER_20: Double = ln(10.0) / 20.0

    /**
     * Validates whether a peaking band center frequency is safely below the Nyquist guard
     * for [sampleRateHz].
     */
    fun isFrequencySupported(centerFrequencyHz: Double, sampleRateHz: Double): Boolean =
        sampleRateHz.isFinite() &&
            sampleRateHz > 0.0 &&
            centerFrequencyHz.isFinite() &&
            centerFrequencyHz > 0.0 &&
            centerFrequencyHz < sampleRateHz * NYQUIST_RATIO_LIMIT

    /**
     * Checks that all normalized coefficients are finite and satisfy the Jury stability
     * criterion for a second-order discrete-time IIR filter:
     * `|a2| < 1.0 && |a1| < 1.0 + a2`.
     */
    fun isFiniteAndStable(b0: Double, b1: Double, b2: Double, a1: Double, a2: Double): Boolean =
        b0.isFinite() &&
            b1.isFinite() &&
            b2.isFinite() &&
            a1.isFinite() &&
            a2.isFinite() &&
            abs(a2) < 1.0 &&
            abs(a1) < 1.0 + a2

    /**
     * Computes normalized double-precision RBJ peaking EQ coefficients.
     *
     * Rejects (returns `null`) any invalid configuration:
     * - Non-finite or non-positive [sampleRateHz].
     * - Non-finite, non-positive, or near-Nyquist (`>= 0.45 * sampleRateHz`) [centerFrequencyHz].
     * - Non-finite or non-positive [qFactor].
     * - Non-finite [gainDb] or gain outside `[EqualizerSpec.MIN_BAND_GAIN_DB, EqualizerSpec.MAX_BAND_GAIN_DB]`.
     * - Degenerate `a0` or coefficients failing the Jury stability test.
     */
    fun computeCoefficients(
        sampleRateHz: Double,
        centerFrequencyHz: Double,
        qFactor: Double,
        gainDb: Double
    ): BiquadCoefficients? {
        if (!validateParameters(sampleRateHz, centerFrequencyHz, qFactor, gainDb)) {
            return null
        }

        if (abs(gainDb) < UNITY_GAIN_EPSILON_DB) {
            return BiquadCoefficients.IDENTITY
        }

        val amplitude = 10.0.pow(gainDb / 40.0)
        if (!amplitude.isFinite() || amplitude <= 0.0) return null

        val omega0 = 2.0 * PI * centerFrequencyHz / sampleRateHz
        val sinW0 = sin(omega0)
        val cosW0 = cos(omega0)
        val alpha = sinW0 / (2.0 * qFactor)
        if (!alpha.isFinite() || alpha <= 0.0) return null

        val a0Raw = 1.0 + alpha / amplitude
        if (!a0Raw.isFinite() || abs(a0Raw) <= MIN_A0_MAGNITUDE) return null

        val invA0 = 1.0 / a0Raw
        val b0 = (1.0 + alpha * amplitude) * invA0
        val b1 = (-2.0 * cosW0) * invA0
        val b2 = (1.0 - alpha * amplitude) * invA0
        val a1 = (-2.0 * cosW0) * invA0
        val a2 = (1.0 - alpha / amplitude) * invA0

        if (!isFiniteAndStable(b0, b1, b2, a1, a2)) return null
        return BiquadCoefficients(b0 = b0, b1 = b1, b2 = b2, a1 = a1, a2 = a2)
    }

    /**
     * Converts a finite decibel gain to a linear amplitude ratio using double precision.
     * Returns `1.0` for non-finite inputs.
     */
    fun dbToLinear(db: Double): Double =
        if (db.isFinite()) kotlin.math.exp(db * LN_10_OVER_20) else 1.0

    internal fun validateParameters(
        sampleRateHz: Double,
        centerFrequencyHz: Double,
        qFactor: Double,
        gainDb: Double
    ): Boolean {
        if (!isFrequencySupported(centerFrequencyHz, sampleRateHz)) return false
        if (!qFactor.isFinite() || qFactor <= 0.0) return false
        if (!gainDb.isFinite()) return false
        if (gainDb < EqualizerSpec.MIN_BAND_GAIN_DB.toDouble() ||
            gainDb > EqualizerSpec.MAX_BAND_GAIN_DB.toDouble()
        ) {
            return false
        }
        return true
    }
}

/**
 * Reusable Direct Form II Transposed biquad filter with double-precision arithmetic
 * and isolated per-channel delay states.
 *
 * Zero-allocation inside [processSample], [setPeaking], [setUnity], and [reset].
 * Thread safety: instances are intended to be owned and driven by a single audio thread.
 */
class BiquadFilter(
    maxChannels: Int = DEFAULT_MAX_CHANNELS
) {
    private val capacity: Int = maxChannels.coerceAtLeast(1)
    private val z1: DoubleArray = DoubleArray(capacity)
    private val z2: DoubleArray = DoubleArray(capacity)

    private var b0: Double = 1.0
    private var b1: Double = 0.0
    private var b2: Double = 0.0
    private var a1: Double = 0.0
    private var a2: Double = 0.0
    private var startB0: Double = 1.0
    private var startB1: Double = 0.0
    private var startB2: Double = 0.0
    private var startA1: Double = 0.0
    private var startA2: Double = 0.0
    private var targetB0: Double = 1.0
    private var targetB1: Double = 0.0
    private var targetB2: Double = 0.0
    private var targetA1: Double = 0.0
    private var targetA2: Double = 0.0
    private var coefficientRampTotal: Int = 0
    private var coefficientRampStep: Int = 0
    private var coefficientRampRemaining: Int = 0
    private var unity: Boolean = true

    /**
     * True when the filter is currently configured as an exact unity pass-through.
     */
    val isUnity: Boolean
        get() = unity

    /**
     * True when a coefficient transition ramp is actively in progress.
     */
    val isRamping: Boolean
        get() = coefficientRampRemaining > 0

    /**
     * Returns an immutable copy of the currently active coefficients.
     */
    fun currentCoefficients(): BiquadCoefficients = BiquadCoefficients(
        b0 = b0,
        b1 = b1,
        b2 = b2,
        a1 = a1,
        a2 = a2
    )

    /**
     * Applies precomputed coefficients if and only if they are finite and Jury-stable.
     * Returns `true` when applied, or `false` (leaving existing coefficients intact) if rejected.
     */
    fun setCoefficients(coefficients: BiquadCoefficients): Boolean {
        if (!coefficients.isFiniteAndStable) return false
        setCoefficientsImmediately(coefficients.b0, coefficients.b1, coefficients.b2, coefficients.a1, coefficients.a2)
        return true
    }

    /**
     * Zero-allocation update of peaking EQ coefficients directly on this filter instance.
     *
     * If the parameters are invalid, exceed the Nyquist guard, or fail Jury stability,
     * the update is rejected (`false`) and existing coefficients remain unchanged so
     * unstable filters are never activated.
     *
     * Note: gains with `|gainDb| < [RbjPeakingBiquad.UNITY_GAIN_EPSILON_DB]` (with valid
     * frequency, sample rate, and Q) configure exact unity and return `true`.
     */
    fun setPeaking(
        sampleRateHz: Double,
        centerFrequencyHz: Double,
        qFactor: Double,
        gainDb: Double,
        smoothingFrames: Int = 0
    ): Boolean {
        if (!RbjPeakingBiquad.validateParameters(sampleRateHz, centerFrequencyHz, qFactor, gainDb)) {
            return false
        }

        if (abs(gainDb) < RbjPeakingBiquad.UNITY_GAIN_EPSILON_DB) {
            setUnity(smoothingFrames)
            return true
        }

        val amplitude = 10.0.pow(gainDb / 40.0)
        if (!amplitude.isFinite() || amplitude <= 0.0) return false

        val omega0 = 2.0 * PI * centerFrequencyHz / sampleRateHz
        val sinW0 = sin(omega0)
        val cosW0 = cos(omega0)
        val alpha = sinW0 / (2.0 * qFactor)
        if (!alpha.isFinite() || alpha <= 0.0) return false

        val a0Raw = 1.0 + alpha / amplitude
        if (!a0Raw.isFinite() || abs(a0Raw) <= RbjPeakingBiquad.MIN_A0_MAGNITUDE) return false

        val invA0 = 1.0 / a0Raw
        val nextB0 = (1.0 + alpha * amplitude) * invA0
        val nextB1 = (-2.0 * cosW0) * invA0
        val nextB2 = (1.0 - alpha * amplitude) * invA0
        val nextA1 = (-2.0 * cosW0) * invA0
        val nextA2 = (1.0 - alpha / amplitude) * invA0

        if (!RbjPeakingBiquad.isFiniteAndStable(nextB0, nextB1, nextB2, nextA1, nextA2)) {
            return false
        }

        setTargetCoefficients(nextB0, nextB1, nextB2, nextA1, nextA2, smoothingFrames)
        return true
    }

    /**
     * Configures the filter as an exact unity pass-through (`H(z) = 1`).
     */
    fun setUnity(smoothingFrames: Int = 0) {
        setTargetCoefficients(1.0, 0.0, 0.0, 0.0, 0.0, smoothingFrames)
    }

    private fun setCoefficientsImmediately(nextB0: Double, nextB1: Double, nextB2: Double, nextA1: Double, nextA2: Double) {
        b0 = nextB0
        b1 = nextB1
        b2 = nextB2
        a1 = nextA1
        a2 = nextA2
        startB0 = nextB0
        startB1 = nextB1
        startB2 = nextB2
        startA1 = nextA1
        startA2 = nextA2
        targetB0 = nextB0
        targetB1 = nextB1
        targetB2 = nextB2
        targetA1 = nextA1
        targetA2 = nextA2
        coefficientRampTotal = 0
        coefficientRampStep = 0
        coefficientRampRemaining = 0
        unity = nextB0 == 1.0 && nextB1 == 0.0 && nextB2 == 0.0 && nextA1 == 0.0 && nextA2 == 0.0
        if (unity) {
            clearDelayLines()
        }
    }

    private fun setTargetCoefficients(nextB0: Double, nextB1: Double, nextB2: Double, nextA1: Double, nextA2: Double, smoothingFrames: Int) {
        if (!RbjPeakingBiquad.isFiniteAndStable(nextB0, nextB1, nextB2, nextA1, nextA2)) return
        val frames = smoothingFrames.coerceAtLeast(0)
        if (frames == 0) {
            setCoefficientsImmediately(nextB0, nextB1, nextB2, nextA1, nextA2)
            return
        }
        // Avoid restarting an active transition when given the exact same target.
        if (coefficientRampRemaining > 0 &&
            nextB0 == targetB0 &&
            nextB1 == targetB1 &&
            nextB2 == targetB2 &&
            nextA1 == targetA1 &&
            nextA2 == targetA2
        ) {
            return
        }
        if (coefficientRampRemaining == 0 &&
            b0 == nextB0 &&
            b1 == nextB1 &&
            b2 == nextB2 &&
            a1 == nextA1 &&
            a2 == nextA2
        ) {
            unity = nextB0 == 1.0 && nextB1 == 0.0 && nextB2 == 0.0 && nextA1 == 0.0 && nextA2 == 0.0
            return
        }
        startB0 = b0
        startB1 = b1
        startB2 = b2
        startA1 = a1
        startA2 = a2
        targetB0 = nextB0
        targetB1 = nextB1
        targetB2 = nextB2
        targetA1 = nextA1
        targetA2 = nextA2
        coefficientRampTotal = frames
        coefficientRampStep = 0
        coefficientRampRemaining = frames
        unity = false
    }

    /**
     * Advances any active coefficient transition by exactly one audio frame.
     *
     * Call once per frame before processing channels with [processSampleAtCurrentCoefficients]
     * so all stereo channels use identical coefficients and unity state on every frame.
     */
    fun advanceFrame() {
        if (coefficientRampRemaining <= 0) return
        coefficientRampStep++
        if (coefficientRampStep >= coefficientRampTotal) {
            coefficientRampTotal = 0
            coefficientRampStep = 0
            coefficientRampRemaining = 0
            if (RbjPeakingBiquad.isFiniteAndStable(targetB0, targetB1, targetB2, targetA1, targetA2)) {
                b0 = targetB0
                b1 = targetB1
                b2 = targetB2
                a1 = targetA1
                a2 = targetA2
                startB0 = targetB0
                startB1 = targetB1
                startB2 = targetB2
                startA1 = targetA1
                startA2 = targetA2
                unity = b0 == 1.0 && b1 == 0.0 && b2 == 0.0 && a1 == 0.0 && a2 == 0.0
                if (unity) {
                    clearDelayLines()
                }
            }
            return
        }

        coefficientRampRemaining = coefficientRampTotal - coefficientRampStep
        val progress = coefficientRampStep.toDouble() / coefficientRampTotal.toDouble()
        val nextB0 = startB0 + (targetB0 - startB0) * progress
        val nextB1 = startB1 + (targetB1 - startB1) * progress
        val nextB2 = startB2 + (targetB2 - startB2) * progress
        val nextA1 = startA1 + (targetA1 - startA1) * progress
        val nextA2 = startA2 + (targetA2 - startA2) * progress
        if (RbjPeakingBiquad.isFiniteAndStable(nextB0, nextB1, nextB2, nextA1, nextA2)) {
            b0 = nextB0
            b1 = nextB1
            b2 = nextB2
            a1 = nextA1
            a2 = nextA2
        }
    }

    /**
     * Processes one sample for [channel] using the current frozen frame coefficients
     * without advancing the coefficient ramp.
     */
    fun processSampleAtCurrentCoefficients(channel: Int, sample: Double): Double {
        if (channel < 0 || channel >= capacity) {
            return if (sample.isFinite()) sample else 0.0
        }
        val x = if (sample.isFinite()) sample else 0.0
        if (unity) return x

        val s1 = z1[channel]
        val s2 = z2[channel]
        val y = b0 * x + s1
        var nextZ1 = b1 * x - a1 * y + s2
        var nextZ2 = b2 * x - a2 * y

        if (!y.isFinite() || !nextZ1.isFinite() || !nextZ2.isFinite()) {
            z1[channel] = 0.0
            z2[channel] = 0.0
            return 0.0
        }

        if (abs(nextZ1) < DENORMAL_THRESHOLD) nextZ1 = 0.0
        if (abs(nextZ2) < DENORMAL_THRESHOLD) nextZ2 = 0.0

        z1[channel] = nextZ1
        z2[channel] = nextZ2
        return y
    }

    /**
     * Processes one sample for [channel] using Direct Form II Transposed.
     *
     * Advances the coefficient ramp when invoked for channel `0` to preserve
     * single-call usage; multi-channel engines should call [advanceFrame] once
     * per frame followed by [processSampleAtCurrentCoefficients] for each channel.
     *
     * Protects against non-finite inputs, outputs, and delay states (clearing the affected
     * channel's state and returning `0.0` if instability is ever encountered), and flushes
     * subnormal feedback residuals below [DENORMAL_THRESHOLD] to zero.
     */
    fun processSample(channel: Int, sample: Double): Double {
        if (channel < 0 || channel >= capacity) {
            return if (sample.isFinite()) sample else 0.0
        }
        if (channel == 0) advanceFrame()
        return processSampleAtCurrentCoefficients(channel, sample)
    }

    private fun clearDelayLines() {
        for (channel in 0 until capacity) {
            z1[channel] = 0.0
            z2[channel] = 0.0
        }
    }

    /**
     * Clears delay lines for all channels without modifying coefficients.
     */
    fun reset() {
        clearDelayLines()
    }

    /**
     * Clears delay lines for a single channel without modifying coefficients.
     */
    fun resetChannel(channel: Int) {
        if (channel in 0 until capacity) {
            z1[channel] = 0.0
            z2[channel] = 0.0
        }
    }

    companion object {
        const val DEFAULT_MAX_CHANNELS: Int = 2
        const val DENORMAL_THRESHOLD: Double = 1e-24
    }
}
