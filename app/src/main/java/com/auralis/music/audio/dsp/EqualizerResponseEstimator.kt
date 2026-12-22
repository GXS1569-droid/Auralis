package com.auralis.music.audio.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Status of a static combined EQ frequency-response calculation.
 */
enum class EqualizerResponseStatus {
    /** Valid combined frequency-response peak computed from active filter coefficients. */
    VALID,

    /** Active playback sample rate is unavailable or non-positive. */
    UNAVAILABLE_SAMPLE_RATE,

    /** Filter configuration, preamp, or supplied coefficients are invalid or empty. */
    INVALID_CONFIGURATION,

    /** Intermediate or final frequency-response evaluation became non-finite or degenerate. */
    NUMERICAL_FAILURE
}

/**
 * Immutable result of evaluating the static linear frequency response of AURALIS's
 * cascaded RBJ peaking EQ filters plus preamp gain.
 *
 * This describes the theoretical linear EQ-plus-preamp transfer function only. It does
 * not measure source-track peaks, instantaneous output levels, inter-sample true peaks,
 * limiter gain reduction, perceived loudness, or downstream nonlinear stages.
 */
data class EqualizerResponseEstimate(
    val status: EqualizerResponseStatus,
    val peakGainDb: Double?,
    val peakFrequencyHz: Double?,
    val preampGainDb: Double,
    val sampleRateHz: Int?,
    val activeBandCount: Int,
    val bypassedBandMask: Int,
    val diagnosticDetail: String? = null
) {
    /** True only when the calculation succeeded with finite peak gain and frequency. */
    val isValid: Boolean
        get() = status == EqualizerResponseStatus.VALID &&
            peakGainDb != null &&
            peakGainDb.isFinite() &&
            peakFrequencyHz != null &&
            peakFrequencyHz.isFinite()

    /**
     * True when a valid static EQ-plus-preamp response estimate exceeds `0.0 dB` by more than
     * [EqualizerResponseCalculator.HEADROOM_WARNING_EPSILON_DB].
     */
    val hasHeadroomWarning: Boolean
        get() = isValid && peakGainDb!! > EqualizerResponseCalculator.HEADROOM_WARNING_EPSILON_DB
}

/**
 * Deterministic, pure-Kotlin static frequency-response evaluator for AURALIS's 12-band
 * RBJ peaking equalizer.
 *
 * Design notes:
 * - **Zero formula duplication:** Reuses [RbjPeakingBiquad.computeCoefficients],
 *   [RbjPeakingBiquad.isFrequencySupported], and [BiquadCoefficients.magnitudeDbAt] directly
 *   so the estimate cannot drift from the audio engine.
 * - **Non-real-time only:** Must never be called from `queueInput()` or audio callbacks.
 *   Designed to run when UI state or configuration changes (memoized in Compose).
 * - **Sweep & refinement:** Evaluates [COARSE_STEP_COUNT] + 1 logarithmically spaced points
 *   strictly below Nyquist (`[minFreq, 0.499 * fs]`) plus exact active band center frequencies,
 *   then runs [REFINEMENT_ITERATIONS] golden-section iterations over the log-frequency bracket
 *   around the highest candidate. At 48 kHz this resolves peak frequencies to better than
 *   `0.01%` relative error with bounded, deterministic cost.
 */
object EqualizerResponseCalculator {
    const val MIN_EVALUATION_FREQUENCY_HZ: Double = 10.0
    const val MAX_NYQUIST_EVAL_RATIO: Double = 0.499
    const val COARSE_STEP_COUNT: Int = 512
    const val REFINEMENT_ITERATIONS: Int = 24

    /**
     * Positive floating-point tolerance above `0.0 dB` required to trigger a static headroom
     * warning. Prevents IEEE-754 round-off (e.g., `~1e-14 dB` when a `+6.0 dB` peaking filter
     * is offset by `-6.0 dB` preamp) from producing a false warning on a net-zero peak.
     */
    const val HEADROOM_WARNING_EPSILON_DB: Double = 1e-6

    private const val ALL_BANDS_MASK: Int = (1 shl EqualizerSpec.BAND_COUNT) - 1
    private val INV_PHI: Double = (sqrt(5.0) - 1.0) * 0.5

    /**
     * Evaluates the static combined EQ response for runtime UI display, distinguishing
     * disabled EQ (exact `0.0 dB` bypass matching [EqualizerDspEngine]), unavailable
     * sample rate (when processor is inactive or `sampleRateHz <= 0`), and valid results.
     */
    fun estimateForRuntime(
        state: AudioProcessingState,
        isProcessorActive: Boolean,
        sampleRateHz: Int,
        bypassedBandMask: Int = 0
    ): EqualizerResponseEstimate {
        val rawPreamp = state.preampDb.toDouble()
        if (!rawPreamp.isFinite()) {
            return invalidResult(preampGainDb = 0.0, sampleRateHz = sampleRateHz.takeIf { it > 0 })
        }
        val normalizedPreamp = EqualizerSpec.normalizePreampDb(state.preampDb).toDouble()

        // Match EqualizerDspEngine bypass semantics: when EQ is disabled, both preamp
        // and all 12 EQ bands are bypassed (wetMix = 0.0), giving exact 0.0 dB response.
        if (!state.eqEnabled) {
            val validRate = sampleRateHz.takeIf { it > 0 }
            val startFreq = validRate?.let { startFrequencyFor(it.toDouble()) }
            return EqualizerResponseEstimate(
                status = EqualizerResponseStatus.VALID,
                peakGainDb = 0.0,
                peakFrequencyHz = startFreq,
                preampGainDb = 0.0,
                sampleRateHz = validRate,
                activeBandCount = 0,
                bypassedBandMask = ALL_BANDS_MASK
            )
        }

        if (!isProcessorActive || sampleRateHz <= 0) {
            return EqualizerResponseEstimate(
                status = EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE,
                peakGainDb = null,
                peakFrequencyHz = null,
                preampGainDb = normalizedPreamp,
                sampleRateHz = null,
                activeBandCount = 0,
                bypassedBandMask = ALL_BANDS_MASK
            )
        }

        return estimate(
            state = state,
            sampleRateHz = sampleRateHz,
            bypassedBandMask = bypassedBandMask
        )
    }

    /**
     * Evaluates the static combined EQ-plus-preamp response for [state] at an explicit
     * [sampleRateHz] and optional caller-supplied [bypassedBandMask].
     *
     * Bands exceeding [RbjPeakingBiquad.NYQUIST_RATIO_LIMIT] are always excluded even if
     * [bypassedBandMask] is `0`.
     */
    fun estimate(
        state: AudioProcessingState,
        sampleRateHz: Int,
        bypassedBandMask: Int = 0
    ): EqualizerResponseEstimate = estimateWithSpecs(
        bandSpecs = EqualizerSpec.BAND_SPECS,
        state = state,
        sampleRateHz = sampleRateHz,
        bypassedBandMask = bypassedBandMask
    )

    /**
     * Shared implementation parameterized by [bandSpecs] so production uses
     * [EqualizerSpec.BAND_SPECS] exclusively while unit tests can verify explicit rejection
     * of invalid frequencies, Q factors, incomplete band lists, and failed coefficients.
     */
    internal fun estimateWithSpecs(
        bandSpecs: List<EqualizerBandSpec>,
        state: AudioProcessingState,
        sampleRateHz: Int,
        bypassedBandMask: Int = 0
    ): EqualizerResponseEstimate {
        if (!state.preampDb.isFinite()) {
            return invalidResult(
                preampGainDb = 0.0,
                sampleRateHz = sampleRateHz.takeIf { it > 0 },
                diagnosticDetail = "Non-finite preamp gain"
            )
        }
        val preampDb = EqualizerSpec.normalizePreampDb(state.preampDb).toDouble()

        if (!state.eqEnabled) {
            val validRate = sampleRateHz.takeIf { it > 0 }
            val startFreq = validRate?.let { startFrequencyFor(it.toDouble()) }
            return EqualizerResponseEstimate(
                status = EqualizerResponseStatus.VALID,
                peakGainDb = 0.0,
                peakFrequencyHz = startFreq,
                preampGainDb = 0.0,
                sampleRateHz = validRate,
                activeBandCount = 0,
                bypassedBandMask = ALL_BANDS_MASK
            )
        }

        if (sampleRateHz <= 0) {
            return EqualizerResponseEstimate(
                status = EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE,
                peakGainDb = null,
                peakFrequencyHz = null,
                preampGainDb = preampDb,
                sampleRateHz = null,
                activeBandCount = 0,
                bypassedBandMask = ALL_BANDS_MASK,
                diagnosticDetail = "Sample rate unavailable ($sampleRateHz)"
            )
        }

        if (bandSpecs.isEmpty()) {
            return invalidResult(
                preampGainDb = preampDb,
                sampleRateHz = sampleRateHz,
                diagnosticDetail = "Empty band specification"
            )
        }

        val bandCount = bandSpecs.size
        if (state.bandsDb.size != bandCount) {
            return invalidResult(
                preampGainDb = preampDb,
                sampleRateHz = sampleRateHz,
                diagnosticDetail = "Incomplete EQ band configuration: expected $bandCount, got ${state.bandsDb.size}"
            )
        }

        val fs = sampleRateHz.toDouble()
        val maskLimit = if (bandCount >= 31) -1 else (1 shl bandCount) - 1
        val activeCoeffs = ArrayList<BiquadCoefficients>(bandCount)
        val activeCenterFreqs = DoubleArray(bandCount)
        var activeCenterCount = 0
        var effectiveBypassedMask = bypassedBandMask and maskLimit

        for (band in 0 until bandCount) {
            val spec = bandSpecs[band]
            val bit = if (band < 31) 1 shl band else 0
            val fc = spec.centerFrequencyHz.toDouble()
            val q = spec.qFactor

            if (!fc.isFinite() || fc <= 0.0) {
                return invalidResult(
                    preampGainDb = preampDb,
                    sampleRateHz = sampleRateHz,
                    bypassedBandMask = effectiveBypassedMask,
                    diagnosticDetail = "Invalid center frequency for band $band: ${spec.centerFrequencyHz}"
                )
            }
            if (!q.isFinite() || q <= 0.0) {
                return invalidResult(
                    preampGainDb = preampDb,
                    sampleRateHz = sampleRateHz,
                    bypassedBandMask = effectiveBypassedMask,
                    diagnosticDetail = "Invalid Q factor for band $band: $q"
                )
            }

            val rawGain = state.bandsDb[band]
            if (!rawGain.isFinite()) {
                return invalidResult(
                    preampGainDb = preampDb,
                    sampleRateHz = sampleRateHz,
                    bypassedBandMask = effectiveBypassedMask,
                    diagnosticDetail = "Non-finite gain for band $band: $rawGain"
                )
            }
            val gainDb = EqualizerSpec.normalizeBandGain(rawGain).toDouble()

            if (!RbjPeakingBiquad.isFrequencySupported(fc, fs) || (bit != 0 && (effectiveBypassedMask and bit) != 0)) {
                effectiveBypassedMask = effectiveBypassedMask or bit
                continue
            }
            if (abs(gainDb) < RbjPeakingBiquad.UNITY_GAIN_EPSILON_DB) {
                continue
            }

            val coeffs = RbjPeakingBiquad.computeCoefficients(
                sampleRateHz = fs,
                centerFrequencyHz = fc,
                qFactor = q,
                gainDb = gainDb
            )
            if (coeffs == null || !coeffs.isFiniteAndStable) {
                return invalidResult(
                    preampGainDb = preampDb,
                    sampleRateHz = sampleRateHz,
                    bypassedBandMask = effectiveBypassedMask,
                    diagnosticDetail = "Failed to compute stable coefficients for band $band (${spec.centerFrequencyHz} Hz)"
                )
            }
            if (!coeffs.isUnity) {
                activeCoeffs.add(coeffs)
                activeCenterFreqs[activeCenterCount++] = fc
            }
        }

        return evaluateCascade(
            activeCoeffs = activeCoeffs,
            activeCenterFreqs = activeCenterFreqs,
            activeCenterCount = activeCenterCount,
            sampleRateHz = sampleRateHz,
            preampDb = preampDb,
            bypassedBandMask = effectiveBypassedMask
        )
    }

    /**
     * Evaluates the combined response of an explicit list of cascaded [BiquadCoefficients]
     * at [sampleRateHz] with optional [preampDb]. Empty or unstable filter lists return
     * [EqualizerResponseStatus.INVALID_CONFIGURATION].
     */
    fun estimateForCoefficients(
        coefficients: List<BiquadCoefficients>,
        sampleRateHz: Int,
        preampDb: Double = 0.0
    ): EqualizerResponseEstimate {
        if (sampleRateHz <= 0) {
            return EqualizerResponseEstimate(
                status = EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE,
                peakGainDb = null,
                peakFrequencyHz = null,
                preampGainDb = if (preampDb.isFinite()) preampDb else 0.0,
                sampleRateHz = null,
                activeBandCount = 0,
                bypassedBandMask = 0
            )
        }
        if (!preampDb.isFinite() || coefficients.isEmpty()) {
            return invalidResult(
                preampGainDb = if (preampDb.isFinite()) preampDb else 0.0,
                sampleRateHz = sampleRateHz,
                diagnosticDetail = if (coefficients.isEmpty()) "Empty coefficient list" else "Non-finite preamp gain"
            )
        }

        val activeCoeffs = ArrayList<BiquadCoefficients>(coefficients.size)
        for (index in coefficients.indices) {
            val coeff = coefficients[index]
            if (!coeff.isFiniteAndStable) {
                return invalidResult(
                    preampGainDb = preampDb,
                    sampleRateHz = sampleRateHz,
                    diagnosticDetail = "Invalid or unstable coefficients at index $index"
                )
            }
            if (!coeff.isUnity) {
                activeCoeffs.add(coeff)
            }
        }

        return evaluateCascade(
            activeCoeffs = activeCoeffs,
            activeCenterFreqs = EMPTY_DOUBLE_ARRAY,
            activeCenterCount = 0,
            sampleRateHz = sampleRateHz,
            preampDb = preampDb,
            bypassedBandMask = 0
        )
    }

    /**
     * Evaluates the exact combined EQ-plus-preamp response in dB at a single frequency [frequencyHz].
     * Returns `null` if [frequencyHz] is invalid (`<= 0` or `>= fs / 2`) or any active filter yields
     * a non-finite magnitude response.
     */
    internal fun evaluateResponseDb(
        activeCoeffs: List<BiquadCoefficients>,
        frequencyHz: Double,
        sampleRateHz: Double,
        preampDb: Double
    ): Double? {
        if (!frequencyHz.isFinite() || !sampleRateHz.isFinite() || !preampDb.isFinite()) return null
        if (sampleRateHz <= 0.0 || frequencyHz <= 0.0 || frequencyHz >= sampleRateHz * 0.5) return null

        var totalDb = preampDb
        for (i in activeCoeffs.indices) {
            val db = activeCoeffs[i].magnitudeDbAt(frequencyHz, sampleRateHz)
            if (!db.isFinite()) return null
            totalDb += db
            if (!totalDb.isFinite()) return null
        }
        return totalDb
    }

    private fun evaluateCascade(
        activeCoeffs: List<BiquadCoefficients>,
        activeCenterFreqs: DoubleArray,
        activeCenterCount: Int,
        sampleRateHz: Int,
        preampDb: Double,
        bypassedBandMask: Int
    ): EqualizerResponseEstimate {
        val fs = sampleRateHz.toDouble()
        val maxFreq = fs * MAX_NYQUIST_EVAL_RATIO
        val startFreq = startFrequencyFor(fs)
        if (
            !fs.isFinite() ||
            !maxFreq.isFinite() ||
            !startFreq.isFinite() ||
            startFreq <= 0.0 ||
            maxFreq <= startFreq ||
            maxFreq >= fs * 0.5
        ) {
            return invalidResult(preampGainDb = preampDb, sampleRateHz = sampleRateHz)
        }

        val cleanPreamp = if (preampDb == 0.0) 0.0 else preampDb
        if (activeCoeffs.isEmpty()) {
            return EqualizerResponseEstimate(
                status = EqualizerResponseStatus.VALID,
                peakGainDb = cleanPreamp,
                peakFrequencyHz = startFreq,
                preampGainDb = cleanPreamp,
                sampleRateHz = sampleRateHz,
                activeBandCount = 0,
                bypassedBandMask = bypassedBandMask
            )
        }

        val logMin = ln(startFreq)
        val logMax = ln(maxFreq)
        val logSpan = logMax - logMin
        val logStep = logSpan / COARSE_STEP_COUNT.toDouble()
        if (!logMin.isFinite() || !logMax.isFinite() || !logSpan.isFinite() || logSpan <= 0.0) {
            return invalidResult(preampGainDb = cleanPreamp, sampleRateHz = sampleRateHz)
        }

        // 1. Coarse logarithmic frequency sweep strictly below Nyquist.
        var bestIndex = 0
        var bestLogFreq = logMin
        var bestDb = Double.NEGATIVE_INFINITY
        var bestFromCenter = false

        for (i in 0..COARSE_STEP_COUNT) {
            val logF = logMin + logSpan * (i.toDouble() / COARSE_STEP_COUNT.toDouble())
            val freq = exp(logF).coerceIn(startFreq, maxFreq)
            val db = evaluateResponseDb(activeCoeffs, freq, fs, cleanPreamp)
                ?: return numericalFailureResult(cleanPreamp, sampleRateHz, activeCoeffs.size, bypassedBandMask)
            if (db > bestDb) {
                bestDb = db
                bestLogFreq = logF
                bestIndex = i
            }
        }

        // 2. Also probe exact active band center frequencies so narrow peaks are never missed.
        for (i in 0 until activeCenterCount) {
            val fc = activeCenterFreqs[i]
            if (fc > startFreq && fc < maxFreq) {
                val db = evaluateResponseDb(activeCoeffs, fc, fs, cleanPreamp)
                    ?: return numericalFailureResult(cleanPreamp, sampleRateHz, activeCoeffs.size, bypassedBandMask)
                if (db > bestDb) {
                    bestDb = db
                    bestLogFreq = ln(fc)
                    bestFromCenter = true
                }
            }
        }

        // 3. Golden-section refinement over the log-frequency bracket around the best candidate.
        var left = if (bestFromCenter) {
            (bestLogFreq - logStep).coerceAtLeast(logMin)
        } else {
            val leftIdx = (bestIndex - 1).coerceAtLeast(0)
            logMin + logSpan * (leftIdx.toDouble() / COARSE_STEP_COUNT.toDouble())
        }
        var right = if (bestFromCenter) {
            (bestLogFreq + logStep).coerceAtMost(logMax)
        } else {
            val rightIdx = (bestIndex + 1).coerceAtMost(COARSE_STEP_COUNT)
            logMin + logSpan * (rightIdx.toDouble() / COARSE_STEP_COUNT.toDouble())
        }

        if (right > left) {
            var x1 = right - INV_PHI * (right - left)
            var x2 = left + INV_PHI * (right - left)
            var f1 = evaluateResponseDb(activeCoeffs, exp(x1).coerceIn(startFreq, maxFreq), fs, cleanPreamp)
                ?: return numericalFailureResult(cleanPreamp, sampleRateHz, activeCoeffs.size, bypassedBandMask)
            var f2 = evaluateResponseDb(activeCoeffs, exp(x2).coerceIn(startFreq, maxFreq), fs, cleanPreamp)
                ?: return numericalFailureResult(cleanPreamp, sampleRateHz, activeCoeffs.size, bypassedBandMask)

            repeat(REFINEMENT_ITERATIONS) {
                if (f1 < f2) {
                    left = x1
                    x1 = x2
                    f1 = f2
                    x2 = left + INV_PHI * (right - left)
                    f2 = evaluateResponseDb(activeCoeffs, exp(x2).coerceIn(startFreq, maxFreq), fs, cleanPreamp)
                        ?: return numericalFailureResult(cleanPreamp, sampleRateHz, activeCoeffs.size, bypassedBandMask)
                } else {
                    right = x2
                    x2 = x1
                    f2 = f1
                    x1 = right - INV_PHI * (right - left)
                    f1 = evaluateResponseDb(activeCoeffs, exp(x1).coerceIn(startFreq, maxFreq), fs, cleanPreamp)
                        ?: return numericalFailureResult(cleanPreamp, sampleRateHz, activeCoeffs.size, bypassedBandMask)
                }
            }

            if (f1 > bestDb) {
                bestDb = f1
                bestLogFreq = x1
            }
            if (f2 > bestDb) {
                bestDb = f2
                bestLogFreq = x2
            }
        }

        val bestFreq = exp(bestLogFreq).coerceIn(startFreq, maxFreq)
        if (!bestDb.isFinite() || !bestFreq.isFinite() || bestFreq <= 0.0 || bestFreq >= fs * 0.5) {
            return numericalFailureResult(cleanPreamp, sampleRateHz, activeCoeffs.size, bypassedBandMask)
        }

        return EqualizerResponseEstimate(
            status = EqualizerResponseStatus.VALID,
            peakGainDb = if (bestDb == 0.0) 0.0 else bestDb,
            peakFrequencyHz = bestFreq,
            preampGainDb = cleanPreamp,
            sampleRateHz = sampleRateHz,
            activeBandCount = activeCoeffs.size,
            bypassedBandMask = bypassedBandMask
        )
    }

    private fun startFrequencyFor(sampleRateHz: Double): Double {
        val maxFreq = sampleRateHz * MAX_NYQUIST_EVAL_RATIO
        return minOf(MIN_EVALUATION_FREQUENCY_HZ, maxFreq * 0.1)
    }

    private fun invalidResult(
        preampGainDb: Double,
        sampleRateHz: Int?,
        bypassedBandMask: Int = ALL_BANDS_MASK,
        diagnosticDetail: String? = null
    ): EqualizerResponseEstimate =
        EqualizerResponseEstimate(
            status = EqualizerResponseStatus.INVALID_CONFIGURATION,
            peakGainDb = null,
            peakFrequencyHz = null,
            preampGainDb = preampGainDb,
            sampleRateHz = sampleRateHz,
            activeBandCount = 0,
            bypassedBandMask = bypassedBandMask,
            diagnosticDetail = diagnosticDetail
        )

    private fun numericalFailureResult(
        preampGainDb: Double,
        sampleRateHz: Int,
        activeBandCount: Int,
        bypassedBandMask: Int,
        diagnosticDetail: String = "Non-finite or degenerate frequency response evaluation"
    ): EqualizerResponseEstimate = EqualizerResponseEstimate(
        status = EqualizerResponseStatus.NUMERICAL_FAILURE,
        peakGainDb = null,
        peakFrequencyHz = null,
        preampGainDb = preampGainDb,
        sampleRateHz = sampleRateHz,
        activeBandCount = activeBandCount,
        bypassedBandMask = bypassedBandMask,
        diagnosticDetail = diagnosticDetail
    )

    private val EMPTY_DOUBLE_ARRAY: DoubleArray = DoubleArray(0)
}
