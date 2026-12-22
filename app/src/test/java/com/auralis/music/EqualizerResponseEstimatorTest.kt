package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.BiquadCoefficients
import com.auralis.music.audio.dsp.EqualizerBandSpec
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.EqualizerResponseCalculator
import com.auralis.music.audio.dsp.EqualizerResponseEstimate
import com.auralis.music.audio.dsp.EqualizerResponseStatus
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.audio.dsp.RbjPeakingBiquad
import com.auralis.music.ui.screens.EqualizerUiMath
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic pure-JVM unit tests for combined EQ frequency-response estimation
 * and headroom accuracy.
 */
class EqualizerResponseEstimatorTest {

    @Test
    fun a_flatResponseEvaluatesToZeroDbWithNoWarning() {
        val state = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            preampDb = 0.0f,
            bandsDb = EqualizerSpec.FLAT_BANDS_DB
        )
        val result = EqualizerResponseCalculator.estimate(state, sampleRateHz = 48_000)

        assertEquals(EqualizerResponseStatus.VALID, result.status)
        assertTrue(result.isValid)
        assertFalse(result.hasHeadroomWarning)
        assertEquals(0.0, result.peakGainDb!!, 1e-12)
        assertEquals(0.0, result.preampGainDb, 0.0)
        assertEquals(0, result.activeBandCount)
        assertEquals(48_000, result.sampleRateHz)
        assertNotNull(result.peakFrequencyHz)
        assertTrue(result.peakFrequencyHz!! > 0.0 && result.peakFrequencyHz!! < 24_000.0)
    }

    @Test
    fun b_individualBoostMatchesActualRbjFilterResponseAndPeakFrequency() {
        val sampleRate = 48_000
        val bandIndex = 5 // 1000 Hz, Q = 1.41
        val spec = EqualizerSpec.BAND_SPECS[bandIndex]
        val state = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true),
            bandIndex,
            6.0f
        )
        val expectedFilter = RbjPeakingBiquad.computeCoefficients(
            sampleRate.toDouble(),
            spec.centerFrequencyHz.toDouble(),
            spec.qFactor,
            6.0
        )!!
        val expectedPeakDb = expectedFilter.magnitudeDbAt(spec.centerFrequencyHz.toDouble(), sampleRate.toDouble())

        val result = EqualizerResponseCalculator.estimate(state, sampleRateHz = sampleRate)

        assertEquals(EqualizerResponseStatus.VALID, result.status)
        assertTrue(result.hasHeadroomWarning)
        assertEquals(1, result.activeBandCount)
        assertEquals(expectedPeakDb, result.peakGainDb!!, 1e-4)
        assertEquals(spec.centerFrequencyHz.toDouble(), result.peakFrequencyHz!!, 1.5)
    }

    @Test
    fun c_overlappingBassBoostsExceedSingleBandMaximumAndMatchDirectCascade() {
        val sampleRate = 48_000
        val bands = List(EqualizerSpec.BAND_COUNT) { idx ->
            when (idx) {
                0 -> 12.0f // 31 Hz
                1 -> 12.0f // 63 Hz
                2 -> 4.0f  // 125 Hz
                3 -> 2.0f  // 250 Hz
                else -> 0.0f
            }
        }
        val state = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            activePresetName = null,
            preampDb = 0.0f,
            bandsDb = bands
        )

        // Independent dense reference evaluation over the exact RBJ cascade.
        val ref = denseReferencePeak(state, sampleRate, preampDb = 0.0)
        val result = EqualizerResponseCalculator.estimate(state, sampleRateHz = sampleRate)

        assertEquals(EqualizerResponseStatus.VALID, result.status)
        assertTrue(result.hasHeadroomWarning)
        assertEquals(4, result.activeBandCount)
        assertTrue(
            "Combined peak (${result.peakGainDb} dB) must exceed strongest single band (+12 dB)",
            result.peakGainDb!! > 12.0
        )
        assertEquals(ref.peakDb, result.peakGainDb!!, 0.01)
        assertEquals(ref.peakFreqHz, result.peakFrequencyHz!!, 0.5)
        // Legacy sample-rate-less properties must not report the old maxOrNull() heuristic.
        assertNull(state.peakEstimatedGainDb)
        assertFalse(state.hasHeadroomWarning)
    }

    @Test
    fun d_preampShiftsCombinedResponseExactlyAndUpdatesWarningThreshold() {
        val sampleRate = 48_000
        val base = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, preampDb = 0.0f),
            bandIndex = 5,
            gainDb = 6.0f
        )
        val zeroResult = EqualizerResponseCalculator.estimate(base, sampleRate)
        val plusResult = EqualizerResponseCalculator.estimate(base.copy(preampDb = 3.5f), sampleRate)
        val minusResult = EqualizerResponseCalculator.estimate(base.copy(preampDb = -6.0f), sampleRate)
        val deepCutResult = EqualizerResponseCalculator.estimate(base.copy(preampDb = -10.0f), sampleRate)

        assertEquals(zeroResult.peakGainDb!! + 3.5, plusResult.peakGainDb!!, 1e-9)
        assertEquals(3.5, plusResult.preampGainDb, 0.0)
        assertTrue(plusResult.hasHeadroomWarning)

        assertEquals(zeroResult.peakGainDb!! - 6.0, minusResult.peakGainDb!!, 1e-9)
        assertEquals(-6.0, minusResult.preampGainDb, 0.0)
        assertFalse(minusResult.hasHeadroomWarning)

        assertEquals(zeroResult.peakGainDb!! - 10.0, deepCutResult.peakGainDb!!, 1e-9)
        assertFalse(deepCutResult.hasHeadroomWarning)
    }

    @Test
    fun e_negativeOnlyAndMixedCurvesEvaluateAccurately() {
        val sampleRate = 48_000
        val allCuts = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            activePresetName = null,
            preampDb = 0.0f,
            bandsDb = List(EqualizerSpec.BAND_COUNT) { -6.0f }
        )
        val cutResult = EqualizerResponseCalculator.estimate(allCuts, sampleRate)
        assertEquals(EqualizerResponseStatus.VALID, cutResult.status)
        assertFalse(cutResult.hasHeadroomWarning)
        // Far-skirt response approaches 0 dB (never exceeds 0 dB) instead of reporting -6 dB.
        assertTrue("Expected peak <= 0 dB, got ${cutResult.peakGainDb}", cutResult.peakGainDb!! <= 1e-6)
        assertTrue("Expected skirt near 0 dB, got ${cutResult.peakGainDb}", cutResult.peakGainDb!! > -1.0)

        // Adjacent negative cut reduces the peak of an overlapping boost.
        val soloBoost = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true),
            bandIndex = 5, // 1 kHz
            gainDb = 10.0f
        )
        val boostWithAdjacentCut = AudioProcessingOperations.setBandGain(
            soloBoost,
            bandIndex = 6, // 2 kHz
            gainDb = -10.0f
        )
        val soloResult = EqualizerResponseCalculator.estimate(soloBoost, sampleRate)
        val mixedResult = EqualizerResponseCalculator.estimate(boostWithAdjacentCut, sampleRate)
        assertTrue(mixedResult.peakGainDb!! < soloResult.peakGainDb!!)
        assertEquals(2, mixedResult.activeBandCount)
    }

    @Test
    fun f_disabledEqMatchesEngineBypassBehaviorEvenWithBoostsAndPositivePreamp() {
        val disabled = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT.copy(eqEnabled = false, preampDb = 6.0f),
            EqualizerPresets.BASS_BOOST_NAME
        ).copy(preampDb = 6.0f)

        val result = EqualizerResponseCalculator.estimateForRuntime(
            state = disabled,
            isProcessorActive = true,
            sampleRateHz = 48_000
        )
        assertEquals(EqualizerResponseStatus.VALID, result.status)
        assertEquals(0.0, result.peakGainDb!!, 0.0)
        assertEquals(0.0, result.preampGainDb, 0.0)
        assertEquals(0, result.activeBandCount)
        assertFalse(result.hasHeadroomWarning)
        assertEquals(0.0f, disabled.peakEstimatedGainDb!!, 0.0f)
    }

    @Test
    fun g_bypassedAndSubEpsilonZeroGainFiltersDoNotCreateFalsePeaks() {
        val sampleRate = 48_000
        val nearZeroBands = List(EqualizerSpec.BAND_COUNT) { 0.005f } // < UNITY_GAIN_EPSILON_DB (0.01)
        val flatLike = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            activePresetName = null,
            bandsDb = nearZeroBands
        )
        val flatResult = EqualizerResponseCalculator.estimate(flatLike, sampleRate)
        assertEquals(EqualizerResponseStatus.VALID, flatResult.status)
        assertEquals(0, flatResult.activeBandCount)
        assertEquals(0.0, flatResult.peakGainDb!!, 0.0)
        assertFalse(flatResult.hasHeadroomWarning)

        // Explicitly bypassed boosted band must not raise the estimate.
        val boostedBand11 = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true),
            bandIndex = 11, // 16 kHz
            gainDb = 12.0f
        )
        val bypassedResult = EqualizerResponseCalculator.estimate(
            state = boostedBand11,
            sampleRateHz = sampleRate,
            bypassedBandMask = 1 shl 11
        )
        assertEquals(0, bypassedResult.activeBandCount)
        assertEquals(0.0, bypassedResult.peakGainDb!!, 0.0)
        assertTrue((bypassedResult.bypassedBandMask and (1 shl 11)) != 0)
        assertFalse(bypassedResult.hasHeadroomWarning)
    }

    @Test
    fun h_sampleRateRespectsNyquistAndChangesResponseAppropriately() {
        val boostedHigh = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true),
            bandIndex = 11, // 16 kHz
            gainDb = 12.0f
        )

        // At 32 kHz, 16 kHz >= 0.45 * 32000 (14.4 kHz), so band 11 is Nyquist-bypassed.
        val at32k = EqualizerResponseCalculator.estimate(boostedHigh, sampleRateHz = 32_000)
        assertEquals(EqualizerResponseStatus.VALID, at32k.status)
        assertEquals(0, at32k.activeBandCount)
        assertEquals(0.0, at32k.peakGainDb!!, 0.0)
        assertTrue((at32k.bypassedBandMask and (1 shl 11)) != 0)
        assertTrue(at32k.peakFrequencyHz!! < 16_000.0)

        // At 44.1 kHz, 48 kHz, and 96 kHz, band 11 is active and peak stays strictly below Nyquist.
        for (sr in intArrayOf(44_100, 48_000, 96_000)) {
            val res = EqualizerResponseCalculator.estimate(boostedHigh, sampleRateHz = sr)
            assertEquals(EqualizerResponseStatus.VALID, res.status)
            assertEquals(1, res.activeBandCount)
            assertEquals(12.0, res.peakGainDb!!, 0.05)
            assertTrue("Evaluated frequency reached/exceeded Nyquist at $sr", res.peakFrequencyHz!! < sr * 0.5)
        }
    }

    @Test
    fun i_numericalStabilityAndInvalidInputsFailSafelyWithoutFakeZeroDb() {
        val activeState = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true),
            bandIndex = 5,
            gainDb = 6.0f
        )

        // Unavailable / invalid sample rates.
        val inactive = EqualizerResponseCalculator.estimateForRuntime(
            state = activeState,
            isProcessorActive = false,
            sampleRateHz = 48_000
        )
        assertEquals(EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE, inactive.status)
        assertNull(inactive.peakGainDb)
        assertFalse(inactive.isValid)
        assertFalse(inactive.hasHeadroomWarning)

        val zeroRate = EqualizerResponseCalculator.estimate(activeState, sampleRateHz = 0)
        assertEquals(EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE, zeroRate.status)
        assertNull(zeroRate.peakGainDb)

        val negRate = EqualizerResponseCalculator.estimate(activeState, sampleRateHz = -48_000)
        assertEquals(EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE, negRate.status)
        assertNull(negRate.peakGainDb)

        // Non-finite preamp / band gains.
        val nanPreamp = EqualizerResponseCalculator.estimate(activeState.copy(preampDb = Float.NaN), 48_000)
        assertEquals(EqualizerResponseStatus.INVALID_CONFIGURATION, nanPreamp.status)
        assertNull(nanPreamp.peakGainDb)

        val infBand = EqualizerResponseCalculator.estimate(
            activeState.copy(bandsDb = List(EqualizerSpec.BAND_COUNT) { Float.POSITIVE_INFINITY }),
            48_000
        )
        assertEquals(EqualizerResponseStatus.INVALID_CONFIGURATION, infBand.status)
        assertNull(infBand.peakGainDb)

        // Empty filter list.
        val empty = EqualizerResponseCalculator.estimateForCoefficients(emptyList(), sampleRateHz = 48_000)
        assertEquals(EqualizerResponseStatus.INVALID_CONFIGURATION, empty.status)
        assertNull(empty.peakGainDb)

        // Unstable or non-finite coefficients.
        val unstable = EqualizerResponseCalculator.estimateForCoefficients(
            listOf(BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 1.0)),
            sampleRateHz = 48_000
        )
        assertEquals(EqualizerResponseStatus.INVALID_CONFIGURATION, unstable.status)
        assertNull(unstable.peakGainDb)

        // Zero-magnitude filter yields -Infinity in magnitudeDbAt -> NUMERICAL_FAILURE (never 0.0 dB).
        val zeroMag = EqualizerResponseCalculator.estimateForCoefficients(
            listOf(BiquadCoefficients(0.0, 0.0, 0.0, 0.0, 0.0)),
            sampleRateHz = 48_000
        )
        assertEquals(EqualizerResponseStatus.NUMERICAL_FAILURE, zeroMag.status)
        assertNull(zeroMag.peakGainDb)

        // Very small finite gain remains valid and accurate.
        val tinyFinite = EqualizerResponseCalculator.estimateForCoefficients(
            listOf(BiquadCoefficients(1e-20, 0.0, 0.0, 0.0, 0.0)),
            sampleRateHz = 48_000
        )
        assertEquals(EqualizerResponseStatus.VALID, tinyFinite.status)
        assertEquals(-400.0, tinyFinite.peakGainDb!!, 1e-6)
        assertFalse(tinyFinite.hasHeadroomWarning)
    }

    @Test
    fun j_peakFrequencyRefinementLocatesBetweenBandMaximumWithinTightTolerance() {
        val sampleRate = 48_000
        val twoEqualMidBoosts = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            activePresetName = null,
            preampDb = 0.0f,
            bandsDb = List(EqualizerSpec.BAND_COUNT) { idx ->
                if (idx == 5 || idx == 6) 12.0f else 0.0f // 1 kHz & 2 kHz -> peak strictly between
            }
        )
        val ref = denseReferencePeak(twoEqualMidBoosts, sampleRate, preampDb = 0.0)
        val result = EqualizerResponseCalculator.estimate(twoEqualMidBoosts, sampleRate)

        assertEquals(EqualizerResponseStatus.VALID, result.status)
        assertTrue(
            "Peak must lie strictly between 1 kHz and 2 kHz (got ${result.peakFrequencyHz})",
            result.peakFrequencyHz!! > 1000.0 && result.peakFrequencyHz!! < 2000.0
        )
        val relFreqError = abs(result.peakFrequencyHz!! - ref.peakFreqHz) / ref.peakFreqHz
        assertTrue("Relative peak frequency error too large: $relFreqError", relFreqError < 0.01)
        assertEquals(ref.peakDb, result.peakGainDb!!, 0.01)

        // Also check UI formatting helper for Hz/kHz/invalid.
        assertEquals("62 Hz", EqualizerUiMath.formatResponseFrequencyLabel(61.98))
        assertEquals("1.4 kHz", EqualizerUiMath.formatResponseFrequencyLabel(1414.2))
        assertEquals("—", EqualizerUiMath.formatResponseFrequencyLabel(Double.NaN))
    }

    @Test
    fun k_headroomWarningThresholdBoundaryHandlesFloatingPointRoundOffAndRealBoosts() {
        val eps = EqualizerResponseCalculator.HEADROOM_WARNING_EPSILON_DB
        fun validEstimate(peakDb: Double?) = EqualizerResponseEstimate(
            status = EqualizerResponseStatus.VALID,
            peakGainDb = peakDb,
            peakFrequencyHz = if (peakDb != null) 1000.0 else null,
            preampGainDb = 0.0,
            sampleRateHz = 48_000,
            activeBandCount = 1,
            bypassedBandMask = 0
        )

        // Exact zero, negative, IEEE-754 noise (~1.24e-14 dB), and values <= epsilon must not warn.
        assertFalse(validEstimate(-1e-6).hasHeadroomWarning)
        assertFalse(validEstimate(0.0).hasHeadroomWarning)
        assertFalse(validEstimate(1.2434497875801753e-14).hasHeadroomWarning)
        assertFalse(validEstimate(eps * 0.5).hasHeadroomWarning)
        assertFalse(validEstimate(eps).hasHeadroomWarning)
        assertFalse(validEstimate(null).hasHeadroomWarning)

        // Values strictly above epsilon must trigger the warning.
        assertTrue(validEstimate(eps * 2.0).hasHeadroomWarning)
        assertTrue(validEstimate(0.01).hasHeadroomWarning)
        assertTrue(validEstimate(0.1).hasHeadroomWarning)

        // End-to-end check on the exact +6.0 dB / -6.0 dB case that failed CI.
        val balanced = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, preampDb = -6.0f),
            bandIndex = 5,
            gainDb = 6.0f
        )
        val balancedEstimate = EqualizerResponseCalculator.estimate(balanced, sampleRateHz = 48_000)
        assertEquals(EqualizerResponseStatus.VALID, balancedEstimate.status)
        assertEquals(0.0, balancedEstimate.peakGainDb!!, 1e-12)
        assertFalse(balancedEstimate.hasHeadroomWarning)
    }

    @Test
    fun l_invalidFrequencyInvalidQAndFailedCoefficientsReturnExplicitInvalidEstimate() {
        val singleBoost = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            activePresetName = null,
            preampDb = 0.0f,
            bandsDb = listOf(6.0f)
        )

        val invalidSpecs = listOf(
            EqualizerBandSpec(index = 0, centerFrequencyHz = 0, label = "0", qFactor = 1.41),
            EqualizerBandSpec(index = 0, centerFrequencyHz = -100, label = "-100", qFactor = 1.41),
            EqualizerBandSpec(index = 0, centerFrequencyHz = 1000, label = "1k", qFactor = 0.0),
            EqualizerBandSpec(index = 0, centerFrequencyHz = 1000, label = "1k", qFactor = -1.41),
            EqualizerBandSpec(index = 0, centerFrequencyHz = 1000, label = "1k", qFactor = Double.NaN),
            EqualizerBandSpec(index = 0, centerFrequencyHz = 1000, label = "1k", qFactor = Double.POSITIVE_INFINITY)
        )

        for (badSpec in invalidSpecs) {
            val res = EqualizerResponseCalculator.estimateWithSpecs(
                bandSpecs = listOf(badSpec),
                state = singleBoost,
                sampleRateHz = 48_000
            )
            assertEquals("Expected INVALID_CONFIGURATION for $badSpec", EqualizerResponseStatus.INVALID_CONFIGURATION, res.status)
            assertNull(res.peakGainDb)
            assertNull(res.peakFrequencyHz)
            assertFalse(res.isValid)
            assertFalse(res.hasHeadroomWarning)
            assertNotNull(res.diagnosticDetail)
        }

        // Empty band specification must also return INVALID_CONFIGURATION.
        val emptySpec = EqualizerResponseCalculator.estimateWithSpecs(
            bandSpecs = emptyList(),
            state = singleBoost,
            sampleRateHz = 48_000
        )
        assertEquals(EqualizerResponseStatus.INVALID_CONFIGURATION, emptySpec.status)
        assertNotNull(emptySpec.diagnosticDetail)

        // Non-finite coefficient entries must fail explicitly with diagnostic detail.
        val nanCoeff = EqualizerResponseCalculator.estimateForCoefficients(
            listOf(BiquadCoefficients(Double.NaN, 0.0, 0.0, 0.0, 0.0)),
            sampleRateHz = 48_000
        )
        assertEquals(EqualizerResponseStatus.INVALID_CONFIGURATION, nanCoeff.status)
        assertNull(nanCoeff.peakGainDb)
        assertNotNull(nanCoeff.diagnosticDetail)
    }

    @Test
    fun m_incompleteBandConfigurationReturnsInvalidInsteadOfPaddingDefaults() {
        val sampleRate = 48_000

        for (size in intArrayOf(0, 4, 11, 13)) {
            val incomplete = AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                activePresetName = null,
                bandsDb = List(size) { 3.0f }
            )
            val result = EqualizerResponseCalculator.estimate(incomplete, sampleRate)
            assertEquals(
                "Expected INVALID_CONFIGURATION for band count $size",
                EqualizerResponseStatus.INVALID_CONFIGURATION,
                result.status
            )
            assertNull(result.peakGainDb)
            assertFalse(result.isValid)
            assertFalse(result.hasHeadroomWarning)
            assertNotNull(result.diagnosticDetail)
        }

        // Legitimate default 12-band configuration remains valid.
        val defaultEnabled = AudioProcessingState.DEFAULT.copy(eqEnabled = true)
        val defaultRes = EqualizerResponseCalculator.estimate(defaultEnabled, sampleRate)
        assertEquals(EqualizerResponseStatus.VALID, defaultRes.status)
        assertEquals(0.0, defaultRes.peakGainDb!!, 1e-12)

        // Explicitly bypassed band inside a complete 12-band config remains valid.
        val validWithBypass = AudioProcessingOperations.setBandGain(defaultEnabled, 11, 12.0f)
        val bypassedRes = EqualizerResponseCalculator.estimate(validWithBypass, sampleRate, bypassedBandMask = 1 shl 11)
        assertEquals(EqualizerResponseStatus.VALID, bypassedRes.status)
        assertEquals(0, bypassedRes.activeBandCount)
        assertEquals(0.0, bypassedRes.peakGainDb!!, 0.0)

        // Disabled EQ matches DSP engine bypass even with truncated band list.
        val disabledIncomplete = AudioProcessingState.DEFAULT.copy(
            eqEnabled = false,
            activePresetName = null,
            bandsDb = listOf(12.0f)
        )
        val disabledRes = EqualizerResponseCalculator.estimate(disabledIncomplete, sampleRate)
        assertEquals(EqualizerResponseStatus.VALID, disabledRes.status)
        assertEquals(0.0, disabledRes.peakGainDb!!, 0.0)
        assertFalse(disabledRes.hasHeadroomWarning)
    }

    @Test
    fun n_uiHeadroomBannerStateDistinguishesAllStatusesAndLimiterEnabledWording() {
        val validBoost = EqualizerResponseEstimate(
            status = EqualizerResponseStatus.VALID,
            peakGainDb = 15.29,
            peakFrequencyHz = 62.04,
            preampGainDb = 0.0,
            sampleRateHz = 48_000,
            activeBandCount = 4,
            bypassedBandMask = 0
        )
        val validFlat = validBoost.copy(peakGainDb = 0.0, activeBandCount = 0)
        val unavailable = validBoost.copy(
            status = EqualizerResponseStatus.UNAVAILABLE_SAMPLE_RATE,
            peakGainDb = null,
            peakFrequencyHz = null,
            sampleRateHz = null
        )
        val invalid = validBoost.copy(
            status = EqualizerResponseStatus.INVALID_CONFIGURATION,
            peakGainDb = null,
            peakFrequencyHz = null
        )
        val numericalFailure = validBoost.copy(
            status = EqualizerResponseStatus.NUMERICAL_FAILURE,
            peakGainDb = null,
            peakFrequencyHz = null
        )

        // Disabled EQ or valid flat response hides banner.
        assertFalse(EqualizerUiMath.headroomBannerState(eqEnabled = false, limiterEnabled = true, validBoost).visible)
        assertFalse(EqualizerUiMath.headroomBannerState(eqEnabled = true, limiterEnabled = true, validFlat).visible)

        // Valid boost with limiter enabled distinguishes static estimate from measured gain reduction.
        val limiterOn = EqualizerUiMath.headroomBannerState(eqEnabled = true, limiterEnabled = true, validBoost)
        assertTrue(limiterOn.visible)
        assertFalse(limiterOn.isWarning)
        assertTrue(limiterOn.primaryText!!.contains("+15.3 dB"))
        assertTrue(limiterOn.primaryText!!.contains("62 Hz"))
        assertTrue(limiterOn.primaryText!!.contains("Output limiter enabled"))
        assertFalse(limiterOn.primaryText!!.contains("limiter active", ignoreCase = true))
        assertTrue(limiterOn.secondaryText!!.contains("not measured"))

        // Valid boost with limiter off flags warning.
        val limiterOff = EqualizerUiMath.headroomBannerState(eqEnabled = true, limiterEnabled = false, validBoost)
        assertTrue(limiterOff.visible)
        assertTrue(limiterOff.isWarning)
        assertTrue(limiterOff.primaryText!!.contains("Output limiter is off"))

        // Unavailable, invalid, and numerical failure states never show numeric peaks.
        val unavailableUi = EqualizerUiMath.headroomBannerState(eqEnabled = true, limiterEnabled = true, unavailable)
        assertTrue(unavailableUi.visible)
        assertFalse(unavailableUi.isWarning)
        assertTrue(unavailableUi.primaryText!!.contains("unavailable"))
        assertFalse(unavailableUi.primaryText!!.contains("dB"))

        val invalidUi = EqualizerUiMath.headroomBannerState(eqEnabled = true, limiterEnabled = true, invalid)
        assertTrue(invalidUi.visible)
        assertTrue(invalidUi.isWarning)
        assertTrue(invalidUi.primaryText!!.contains("invalid filter configuration"))

        val numericalUi = EqualizerUiMath.headroomBannerState(eqEnabled = true, limiterEnabled = true, numericalFailure)
        assertTrue(numericalUi.visible)
        assertTrue(numericalUi.isWarning)
        assertTrue(numericalUi.primaryText!!.contains("numerical evaluation failed"))
    }

    private data class ReferencePeak(val peakDb: Double, val peakFreqHz: Double)

    private fun denseReferencePeak(
        state: AudioProcessingState,
        sampleRateHz: Int,
        preampDb: Double
    ): ReferencePeak {
        val fs = sampleRateHz.toDouble()
        val coeffs = buildList {
            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                val spec = EqualizerSpec.BAND_SPECS[band]
                val g = state.bandsDb[band].toDouble()
                if (abs(g) < RbjPeakingBiquad.UNITY_GAIN_EPSILON_DB) continue
                val c = RbjPeakingBiquad.computeCoefficients(fs, spec.centerFrequencyHz.toDouble(), spec.qFactor, g)
                if (c != null && !c.isUnity) add(c)
            }
        }
        val minF = 10.0
        val maxF = fs * EqualizerResponseCalculator.MAX_NYQUIST_EVAL_RATIO
        val logMin = ln(minF)
        val logMax = ln(maxF)
        val steps = 20_000
        var bestDb = Double.NEGATIVE_INFINITY
        var bestFreq = minF
        for (i in 0..steps) {
            val f = exp(logMin + (logMax - logMin) * (i.toDouble() / steps.toDouble()))
            var db = preampDb
            for (c in coeffs) db += c.magnitudeDbAt(f, fs)
            if (db > bestDb) {
                bestDb = db
                bestFreq = f
            }
        }
        return ReferencePeak(bestDb, bestFreq)
    }
}
