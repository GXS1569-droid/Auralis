package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.BiquadCoefficients
import com.auralis.music.audio.dsp.BiquadFilter
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.audio.dsp.RbjPeakingBiquad
import com.auralis.music.audio.dsp.SoftKneeLimiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class EqualizerDspEngineTest {

    // --- Biquad filter tests ---

    @Test
    fun biquad_unityCoefficientsPassSamplesUnchanged() {
        val filter = BiquadFilter(maxChannels = 2)
        assertTrue(filter.isUnity)
        assertEquals(BiquadCoefficients.IDENTITY, filter.currentCoefficients())
        assertEquals(1.0, BiquadCoefficients.IDENTITY.magnitudeAt(1000.0, 48_000.0), 1e-12)
        assertEquals(0.0, BiquadCoefficients.IDENTITY.magnitudeDbAt(1000.0, 48_000.0), 1e-12)

        val samples = doubleArrayOf(-0.9, -0.25, 0.0, 0.33, 0.87)
        for (sample in samples) {
            assertEquals(sample, filter.processSample(0, sample), 0.0)
            assertEquals(sample, filter.processSample(1, sample), 0.0)
        }
        assertEquals(0.0, filter.processSample(0, Double.NaN), 0.0)
        assertEquals(0.0, filter.processSample(0, Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, filter.processSample(0, Double.NEGATIVE_INFINITY), 0.0)
    }

    @Test
    fun biquad_smoothlyInterpolatesStableCoefficientsToPeakingAndUnity() {
        val filter = BiquadFilter(maxChannels = 1)
        val target = RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, 9.0)!!
        assertTrue(filter.setPeaking(48_000.0, 1000.0, 1.41, 9.0, smoothingFrames = 128))
        assertEquals(BiquadCoefficients.IDENTITY, filter.currentCoefficients())

        repeat(64) {
            filter.processSample(0, 0.1)
            assertTrue("Interpolated coefficients must remain stable", filter.currentCoefficients().isFiniteAndStable)
        }
        val halfway = filter.currentCoefficients()
        assertTrue("Coefficient ramp must make gradual progress", halfway != BiquadCoefficients.IDENTITY)
        assertTrue("Coefficient ramp must not jump straight to its target", halfway != target)

        repeat(64) {
            filter.processSample(0, 0.1)
            assertTrue(filter.currentCoefficients().isFiniteAndStable)
        }
        assertEquals(target, filter.currentCoefficients())

        filter.setUnity(smoothingFrames = 128)
        repeat(128) {
            val output = filter.processSample(0, 0.1)
            assertTrue(output.isFinite())
            assertTrue("Unity transition must remain stable", filter.currentCoefficients().isFiniteAndStable)
        }
        assertTrue(filter.isUnity)
        assertEquals(BiquadCoefficients.IDENTITY, filter.currentCoefficients())
    }

    @Test
    fun biquad_computesValidPeakingCoefficientsAndRejectsInvalidConfigurations() {
        val valid = RbjPeakingBiquad.computeCoefficients(
            sampleRateHz = 48_000.0,
            centerFrequencyHz = 1000.0,
            qFactor = 1.41,
            gainDb = 6.0
        )
        assertNotNull(valid)
        assertTrue(valid!!.isFiniteAndStable)

        // Sub-epsilon gains collapse to exact unity
        val nearZero = RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, 0.005)
        assertEquals(BiquadCoefficients.IDENTITY, nearZero)

        // Invalid sample rates
        assertNull(RbjPeakingBiquad.computeCoefficients(0.0, 1000.0, 1.41, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(-48_000.0, 1000.0, 1.41, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(Double.NaN, 1000.0, 1.41, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(Double.POSITIVE_INFINITY, 1000.0, 1.41, 6.0))

        // Invalid center frequencies / Nyquist guard (>= 0.45 * fs)
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 0.0, 1.41, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, -100.0, 1.41, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(32_000.0, 16_000.0, 2.87, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 21_600.0, 2.87, 6.0))

        // Invalid Q factors
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 0.0, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, -1.41, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, Double.NaN, 6.0))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, Double.POSITIVE_INFINITY, 6.0))

        // Invalid or out-of-spec gains
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, 12.1))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, -12.1))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, Double.NaN))
        assertNull(RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, Double.NEGATIVE_INFINITY))

        // Rejected updates must preserve existing valid filter coefficients
        val filter = BiquadFilter(maxChannels = 2)
        assertTrue(filter.setPeaking(48_000.0, 1000.0, 1.41, 6.0))
        val active = filter.currentCoefficients()
        assertFalse(filter.setPeaking(48_000.0, 1000.0, 0.0, 6.0))
        assertFalse(filter.setPeaking(48_000.0, 23_000.0, 2.87, 6.0))
        assertFalse(filter.setPeaking(48_000.0, 1000.0, 1.41, 20.0))
        assertEquals(active, filter.currentCoefficients())
        assertFalse(filter.setCoefficients(BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 1.0)))
        assertEquals(active, filter.currentCoefficients())
    }

    @Test
    fun biquad_matchesExpectedGainAtRepresentativeCenterFrequencies() {
        val sampleRate = 48_000.0
        val sampleBands = listOf(0, 3, 5, 7, 11) // 31, 250, 1k, 4k, 16k Hz
        val testGains = listOf(-12.0, -6.0, 6.0, 12.0)

        for (bandIndex in sampleBands) {
            val spec = EqualizerSpec.BAND_SPECS[bandIndex]
            for (gainDb in testGains) {
                val coeffs = RbjPeakingBiquad.computeCoefficients(
                    sampleRateHz = sampleRate,
                    centerFrequencyHz = spec.centerFrequencyHz.toDouble(),
                    qFactor = spec.qFactor,
                    gainDb = gainDb
                )
                assertNotNull("Expected valid coefficients for ${spec.label} Hz at $gainDb dB", coeffs)
                val centerGainDb = coeffs!!.magnitudeDbAt(spec.centerFrequencyHz.toDouble(), sampleRate)
                assertEquals(
                    "Gain mismatch for ${spec.label} Hz",
                    gainDb,
                    centerGainDb,
                    0.01
                )
            }
        }

        // Far-off frequency for a 1 kHz +6 dB peak stays near unity
        val oneK = RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, 6.0)!!
        assertEquals(0.0, oneK.magnitudeDbAt(50.0, sampleRate), 0.1)
        assertEquals(0.0, oneK.magnitudeDbAt(16_000.0, sampleRate), 0.1)
    }

    @Test
    fun biquad_remainsStableAcrossAllTwelveBandsAndSupportedSampleRates() {
        val sampleRates = listOf(8_000.0, 16_000.0, 22_050.0, 32_000.0, 44_100.0, 48_000.0, 88_200.0, 96_000.0)
        val gains = listOf(-12.0, -6.0, 6.0, 12.0)

        for (sampleRate in sampleRates) {
            for (spec in EqualizerSpec.BAND_SPECS) {
                val supported = RbjPeakingBiquad.isFrequencySupported(spec.centerFrequencyHz.toDouble(), sampleRate)
                for (gainDb in gains) {
                    val coeffs = RbjPeakingBiquad.computeCoefficients(
                        sampleRateHz = sampleRate,
                        centerFrequencyHz = spec.centerFrequencyHz.toDouble(),
                        qFactor = spec.qFactor,
                        gainDb = gainDb
                    )
                    if (supported) {
                        assertNotNull("Expected valid filter at $sampleRate Hz, ${spec.label} Hz, $gainDb dB", coeffs)
                        assertTrue(coeffs!!.isFiniteAndStable)
                    } else {
                        assertNull("Expected Nyquist rejection at $sampleRate Hz, ${spec.label} Hz", coeffs)
                    }
                }
            }
        }
    }

    // --- Equalizer engine tests ---

    @Test
    fun engine_flatEqPreservesValidInputWithinNumericalTolerance() {
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRateHz = 48_000, channelCount = 2))
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false
            )
        )
        engine.reset()

        val frames = 1024
        val input = generateStereoSine(frames, 48_000.0, 1000.0, 0.4f)
        val output = input.copyOf()

        assertTrue(engine.processInterleavedFloat(output, frames))

        for (i in input.indices) {
            assertEquals("Sample $i mismatch on flat EQ", input[i], output[i], 1e-6f)
        }
    }

    @Test
    fun engine_eqBypassPreservesSavedSettingsAndPassesDryAudioWhenLimiterDisabled() {
        val vocalState = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT,
            EqualizerPresets.VOCAL_NAME,
            nowEpochMs = 100L
        ).copy(eqEnabled = false, limiterEnabled = false)

        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(48_000, 2))
        engine.updateState(vocalState)
        engine.reset()

        val frames = 512
        val input = generateStereoSine(frames, 48_000.0, 2000.0, 0.5f)
        val output = input.copyOf()
        assertTrue(engine.processInterleavedFloat(output, frames))

        for (i in input.indices) {
            assertEquals(input[i], output[i], 0.0f)
        }

        // Saved preset, preamp, and band curve remain intact while bypassed
        val snapshot = engine.currentSnapshot()
        assertFalse(snapshot.eqEnabled)
        assertFalse(snapshot.limiterEnabled)
        assertEquals(EqualizerPresets.VOCAL.preampDb.toDouble(), snapshot.preampDb, 0.0)
        assertEquals(EqualizerPresets.VOCAL.bandsDb, snapshot.bandsDbCopy())
    }

    @Test
    fun engine_eachBandAffectsItsExpectedFrequencyRegion() {
        val sampleRate = 48_000
        val boostDb = 6.0f
        val inputAmp = 0.2f

        for (spec in EqualizerSpec.BAND_SPECS) {
            val engine = EqualizerDspEngine()
            assertTrue(engine.configure(sampleRate, 1))
            val state = AudioProcessingOperations.setBandGain(
                AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
                bandIndex = spec.index,
                gainDb = boostDb
            )
            engine.updateState(state)
            engine.reset()

            val freq = spec.centerFrequencyHz.toDouble()
            val warmupFrames = max(sampleRate / 2, (20.0 * sampleRate / freq).roundToInt())
            val cycles = max(16, (0.2 * freq).roundToInt())
            val measureFrames = (cycles * sampleRate / freq).roundToInt()

            val totalFrames = warmupFrames + measureFrames
            val dry = generateMonoSine(totalFrames, sampleRate.toDouble(), freq, inputAmp)
            val wet = dry.copyOf()
            assertTrue(engine.processInterleavedFloat(wet, totalFrames))

            val dryRms = rms(dry, warmupFrames, measureFrames)
            val wetRms = rms(wet, warmupFrames, measureFrames)
            val measuredGainDb = 20.0 * log10(wetRms / dryRms)

            assertEquals(
                "Band ${spec.label} Hz (${spec.centerFrequencyHz} Hz) did not boost near +6 dB",
                boostDb.toDouble(),
                measuredGainDb,
                0.5
            )
        }
    }

    @Test
    fun engine_monoAndStereoProcessingKeepChannelStatesIndependent() {
        val sampleRate = 48_000
        val state = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
            bandIndex = 5, // 1 kHz
            gainDb = 12.0f
        )

        val monoEngine = EqualizerDspEngine()
        assertTrue(monoEngine.configure(sampleRate, 1))
        monoEngine.updateState(state)
        monoEngine.reset()

        val stereoEngine = EqualizerDspEngine()
        assertTrue(stereoEngine.configure(sampleRate, 2))
        stereoEngine.updateState(state)
        stereoEngine.reset()

        val frames = 512
        val monoBuf = generateMonoSine(frames, sampleRate.toDouble(), 1000.0, 0.2f)
        val stereoBuf = FloatArray(frames * 2)
        for (i in 0 until frames) {
            stereoBuf[i * 2] = monoBuf[i] // L: active sine
            stereoBuf[i * 2 + 1] = 0.0f   // R: silence
        }

        assertTrue(monoEngine.processInterleavedFloat(monoBuf, frames))
        assertTrue(stereoEngine.processInterleavedFloat(stereoBuf, frames))

        for (i in 0 until frames) {
            assertEquals("Stereo L must match mono output at frame $i", monoBuf[i], stereoBuf[i * 2], 1e-6f)
            assertEquals("Stereo R must stay silent with zero bleed at frame $i", 0.0f, stereoBuf[i * 2 + 1], 0.0f)
        }
    }

    @Test
    fun engine_preampScalesSignalAndRampsSmoothlyOnMidStreamChange() {
        val sampleRate = 48_000
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 1))
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                preampDb = -6.0f
            )
        )
        engine.reset()

        val frames = 512
        val input = generateMonoSine(frames, sampleRate.toDouble(), 1000.0, 0.4f)
        val output = input.copyOf()
        assertTrue(engine.processInterleavedFloat(output, frames))

        val expectedGain = RbjPeakingBiquad.dbToLinear(-6.0)
        for (i in input.indices) {
            assertEquals((input[i] * expectedGain).toFloat(), output[i], 1e-5f)
        }

        // Mid-stream jump from -6 dB to +6 dB ramps smoothly (first block must not jump immediately to +6 dB)
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                preampDb = 6.0f
            )
        )
        val firstBlock = FloatArray(32) { 0.25f }
        assertTrue(engine.processInterleavedFloat(firstBlock, firstBlock.size))
        val targetLevel = (0.25 * RbjPeakingBiquad.dbToLinear(6.0)).toFloat()
        assertTrue("First block should ramp up smoothly", firstBlock[0] < targetLevel)
        assertTrue("Ramp should progress across the block", firstBlock.last() > firstBlock.first())

        // After ~100 ms (10 * tau), gain should settle to +6 dB
        val settleFrames = 4800
        val settleBuf = FloatArray(settleFrames) { 0.25f }
        assertTrue(engine.processInterleavedFloat(settleBuf, settleFrames))
        assertEquals(targetLevel, settleBuf.last(), 1e-3f)
    }

    @Test
    fun engine_nyquistBypassMasksUnsupportedBandsAndLeavesAudioUnchanged() {
        val engine = EqualizerDspEngine()

        // At 32 kHz, 0.45 * 32000 = 14400 Hz -> band 11 (16 kHz) bypassed (bit 11 = 2048)
        assertTrue(engine.configure(32_000, 1))
        assertEquals(1 shl 11, engine.bypassedBandMask)
        assertTrue(engine.isBandNyquistBypassed(11))
        assertFalse(engine.isBandNyquistBypassed(10))

        // Boosting only the bypassed 16 kHz band at 32 kHz leaves signal unchanged
        val state = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
            bandIndex = 11,
            gainDb = 12.0f
        )
        engine.updateState(state)
        engine.reset()

        val input = generateMonoSine(512, 32_000.0, 12_000.0, 0.4f)
        val output = input.copyOf()
        assertTrue(engine.processInterleavedFloat(output, 512))
        for (i in input.indices) {
            assertEquals(input[i], output[i], 1e-6f)
        }

        // At 16 kHz, 0.45 * 16000 = 7200 Hz -> bands 9 (8k), 10 (12k), 11 (16k) bypassed
        assertTrue(engine.configure(16_000, 1))
        assertTrue(engine.isBandNyquistBypassed(9))
        assertTrue(engine.isBandNyquistBypassed(10))
        assertTrue(engine.isBandNyquistBypassed(11))
        assertFalse(engine.isBandNyquistBypassed(8))

        // At 8 kHz, 0.45 * 8000 = 3600 Hz -> bands 7..11 (4k..16k) bypassed
        assertTrue(engine.configure(8_000, 1))
        for (i in 7..11) assertTrue(engine.isBandNyquistBypassed(i))
        assertFalse(engine.isBandNyquistBypassed(6))
    }

    @Test
    fun engine_resetFlushAndReconfigureClearResidualFilterState() {
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(48_000, 1))
        engine.updateState(
            AudioProcessingOperations.setBandGain(
                AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
                bandIndex = 5,
                gainDb = 12.0f
            )
        )
        engine.reset()

        val impulse = FloatArray(64)
        impulse[0] = 0.5f
        assertTrue(engine.processInterleavedFloat(impulse, impulse.size))
        assertTrue("Active peaking filter should produce ringing tail", impulse.drop(1).any { abs(it) > 1e-4f })

        engine.reset()
        val afterReset = FloatArray(64)
        assertTrue(engine.processInterleavedFloat(afterReset, afterReset.size))
        assertTrue("reset() must clear delay lines", afterReset.all { it == 0.0f })

        // Repeat with flush()
        val impulse2 = FloatArray(64)
        impulse2[0] = 0.5f
        assertTrue(engine.processInterleavedFloat(impulse2, impulse2.size))
        engine.flush()
        val afterFlush = FloatArray(64)
        assertTrue(engine.processInterleavedFloat(afterFlush, afterFlush.size))
        assertTrue("flush() must clear delay lines", afterFlush.all { it == 0.0f })

        // Repeat with configure() format change (mono -> stereo)
        val impulse3 = FloatArray(64)
        impulse3[0] = 0.5f
        assertTrue(engine.processInterleavedFloat(impulse3, impulse3.size))
        assertTrue(engine.configure(44_100, 2))
        val afterReconfigure = FloatArray(128)
        assertTrue(engine.processInterleavedFloat(afterReconfigure, 64))
        assertTrue("configure() must clear delay lines", afterReconfigure.all { it == 0.0f })
    }

    @Test
    fun engine_rejectsInvalidFormatsOffsetsAndFrameCountsSafely() {
        val engine = EqualizerDspEngine()
        val buf = FloatArray(16) { 0.25f }

        // Unconfigured engine rejects processing
        assertFalse(engine.isConfigured)
        assertFalse(engine.processInterleavedFloat(buf, 8))

        // Invalid formats fail safely
        assertFalse(engine.configure(0, 2))
        assertFalse(engine.configure(-48_000, 2))
        assertFalse(engine.configure(48_000, 0))
        assertFalse(engine.configure(48_000, 3))
        assertFalse(engine.isConfigured)

        assertTrue(engine.configure(48_000, 2))
        assertTrue(engine.processInterleavedFloat(buf, 0))
        assertFalse(engine.processInterleavedFloat(buf, -1))
        assertFalse(engine.processInterleavedFloat(buf, 4, offset = -1))
        assertFalse(engine.processInterleavedFloat(buf, 9, offset = 0)) // 18 samples > 16
        assertFalse(engine.processInterleavedFloat(buf, 5, offset = 8)) // 8 + 10 = 18 > 16
        assertTrue(buf.all { it == 0.25f })
    }

    @Test
    fun engine_recoversFromNonFiniteInputsAndRemainsStableAcrossRepeatedBlocks() {
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(48_000, 2))
        var state = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = true)
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            state = AudioProcessingOperations.setBandGain(state, band, 12.0f)
        }
        state = AudioProcessingOperations.setPreampDb(state, 6.0f)
        engine.updateState(state)
        engine.reset()

        val poison = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, -0.5f, 0.0f)
        assertTrue(engine.processInterleavedFloat(poison, 3))
        for (sample in poison) {
            assertTrue(sample.isFinite())
            assertTrue(abs(sample.toDouble()) <= SoftKneeLimiter.CEILING_LINEAR)
        }

        // Repeatedly process 200 stereo blocks of 512 frames under heavy boost
        val blockFrames = 512
        val block = FloatArray(blockFrames * 2)
        for (iter in 0 until 200) {
            for (f in 0 until blockFrames) {
                val t = (iter * blockFrames + f) / 48_000.0
                val s = (0.8 * sin(2.0 * PI * 100.0 * t) + 0.6 * sin(2.0 * PI * 4000.0 * t)).toFloat()
                block[f * 2] = s
                block[f * 2 + 1] = -s
            }
            assertTrue(engine.processInterleavedFloat(block, blockFrames))
            for (sample in block) {
                assertTrue(sample.isFinite())
                assertTrue(abs(sample.toDouble()) <= SoftKneeLimiter.CEILING_LINEAR)
            }
        }
    }

    // --- Soft-knee limiter tests ---

    @Test
    fun limiter_preservesSignalsBelowMinusThreeDbfsUnchanged() {
        val values = floatArrayOf(-0.707f, -0.5f, -0.1f, -0.0001f, 0.0f, 0.0001f, 0.1f, 0.5f, 0.707f)
        for (v in values) {
            assertTrue(abs(v.toDouble()) <= SoftKneeLimiter.KNEE_THRESHOLD_LINEAR)
            assertEquals(v, SoftKneeLimiter.processSample(v), 0.0f)
        }
    }

    @Test
    fun limiter_softKneeValueAndSlopeAreContinuousAtBothBoundaries() {
        val t = SoftKneeLimiter.KNEE_THRESHOLD_LINEAR
        val c = SoftKneeLimiter.CEILING_LINEAR
        val u = SoftKneeLimiter.UPPER_KNEE_LINEAR
        val eps = 1e-6

        // Value continuity at T (-3.0 dBFS) and U (~+1.439 dBFS)
        assertEquals(t, SoftKneeLimiter.processSample(t), 1e-12)
        assertEquals(SoftKneeLimiter.processSample(t - eps), SoftKneeLimiter.processSample(t + eps), 2.5e-6)
        assertEquals(c, SoftKneeLimiter.processSample(u), 1e-12)
        assertEquals(SoftKneeLimiter.processSample(u - eps), SoftKneeLimiter.processSample(u + eps), 1e-10)

        // Slope continuity at T (slope = 1.0) and U (slope = 0.0)
        assertEquals(1.0, SoftKneeLimiter.slopeAtMagnitude(t - eps), 1e-12)
        assertEquals(1.0, SoftKneeLimiter.slopeAtMagnitude(t + eps), 1e-5)
        val fdSlopeTPlus = (SoftKneeLimiter.processSample(t + eps) - SoftKneeLimiter.processSample(t)) / eps
        assertEquals(1.0, fdSlopeTPlus, 1e-5)

        assertEquals(0.0, SoftKneeLimiter.slopeAtMagnitude(u + eps), 1e-12)
        val fdSlopeUMinus = (SoftKneeLimiter.processSample(u) - SoftKneeLimiter.processSample(u - eps)) / eps
        assertEquals(0.0, fdSlopeUMinus, 1e-5)

        // Strictly compressing between T and U, and strictly below ceiling at a = C (-0.5 dBFS)
        val atCeilingInput = SoftKneeLimiter.processSample(c)
        assertTrue(atCeilingInput > t)
        assertTrue(atCeilingInput < c)
    }

    @Test
    fun limiter_isSymmetricAndNeverExceedsCeiling() {
        val ceiling = SoftKneeLimiter.CEILING_LINEAR
        val testMagnitudes = doubleArrayOf(0.0, 0.25, 0.7079, 0.8, 0.944, 1.0, 1.18, 1.5, 5.0, 100.0, 1e9)
        for (mag in testMagnitudes) {
            val pos = SoftKneeLimiter.processSample(mag)
            val neg = SoftKneeLimiter.processSample(-mag)
            assertEquals("Odd symmetry violated at $mag", -pos, neg, 0.0)
            assertTrue("Ceiling exceeded at +$mag", pos <= ceiling)
            assertTrue("Ceiling exceeded at -$mag", neg >= -ceiling)

            val posF = SoftKneeLimiter.processSample(mag.toFloat())
            val negF = SoftKneeLimiter.processSample((-mag).toFloat())
            assertEquals(-posF, negF, 0.0f)
            assertTrue(abs(posF.toDouble()) <= ceiling)
        }

        assertEquals(ceiling, SoftKneeLimiter.processSample(Double.MAX_VALUE), 0.0)
        assertEquals(-ceiling, SoftKneeLimiter.processSample(-Double.MAX_VALUE), 0.0)
        assertEquals(0.0, SoftKneeLimiter.processSample(Double.NaN), 0.0)
        assertEquals(0.0, SoftKneeLimiter.processSample(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, SoftKneeLimiter.processSample(Double.NEGATIVE_INFINITY), 0.0)
    }

    @Test
    fun limiter_operatesIndependentlyOfEqBypassAndPreservesEqParameters() {
        val preset = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT,
            EqualizerPresets.BASS_BOOST_NAME,
            nowEpochMs = 42L
        ).copy(eqEnabled = false, limiterEnabled = true)

        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(48_000, 1))
        engine.updateState(preset)
        engine.reset()

        // EQ bypassed + limiter ON: compresses hot peaks, leaves quiet signals untouched
        val bypassLimiterOn = floatArrayOf(0.4f, -0.4f, 1.5f, -1.5f)
        assertTrue(engine.processInterleavedFloat(bypassLimiterOn, bypassLimiterOn.size))
        assertEquals(0.4f, bypassLimiterOn[0], 0.0f)
        assertEquals(-0.4f, bypassLimiterOn[1], 0.0f)
        assertEquals(SoftKneeLimiter.CEILING_LINEAR.toFloat(), bypassLimiterOn[2], 1e-7f)
        assertEquals(-SoftKneeLimiter.CEILING_LINEAR.toFloat(), bypassLimiterOn[3], 1e-7f)

        // EQ settings remain completely unmodified
        val snapAfter = engine.currentSnapshot()
        assertEquals(EqualizerPresets.BASS_BOOST.preampDb.toDouble(), snapAfter.preampDb, 0.0)
        assertEquals(EqualizerPresets.BASS_BOOST.bandsDb, snapAfter.bandsDbCopy())

        // EQ bypassed + limiter OFF: hot peaks pass through untouched
        engine.updateState(preset.copy(limiterEnabled = false))
        engine.reset()
        val bypassLimiterOff = floatArrayOf(0.4f, -1.5f)
        assertTrue(engine.processInterleavedFloat(bypassLimiterOff, bypassLimiterOff.size))
        assertEquals(0.4f, bypassLimiterOff[0], 0.0f)
        assertEquals(-1.5f, bypassLimiterOff[1], 0.0f)

        // EQ enabled (+6 dB preamp) + limiter ON keeps output <= ceiling
        val hotEq = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            limiterEnabled = true,
            preampDb = 6.0f
        )
        engine.updateState(hotEq)
        engine.reset()
        val limitedEq = floatArrayOf(0.9f, -0.9f)
        assertTrue(engine.processInterleavedFloat(limitedEq, limitedEq.size))
        assertTrue(abs(limitedEq[0].toDouble()) <= SoftKneeLimiter.CEILING_LINEAR)
        assertTrue(abs(limitedEq[1].toDouble()) <= SoftKneeLimiter.CEILING_LINEAR)

        // Disabling limiter restores unlimited EQ output (> 1.0)
        engine.updateState(hotEq.copy(limiterEnabled = false))
        engine.reset()
        val unlimitedEq = floatArrayOf(0.9f, -0.9f)
        assertTrue(engine.processInterleavedFloat(unlimitedEq, unlimitedEq.size))
        val expectedUnlimited = (0.9 * RbjPeakingBiquad.dbToLinear(6.0)).toFloat()
        assertEquals(expectedUnlimited, unlimitedEq[0], 1e-5f)
        assertEquals(-expectedUnlimited, unlimitedEq[1], 1e-5f)
        assertTrue(unlimitedEq[0] > 1.0f)
    }

    // --- Stage 1, Task 1: EQ coefficient transition stability tests ---

    @Test
    fun biquad_identicalTargetDuringActiveRampDoesNotRestartTransition() {
        val filter = BiquadFilter(maxChannels = 2)
        val target = RbjPeakingBiquad.computeCoefficients(48_000.0, 1000.0, 1.41, 9.0)!!
        assertTrue(filter.setPeaking(48_000.0, 1000.0, 1.41, 9.0, smoothingFrames = 64))
        assertTrue(filter.isRamping)

        repeat(32) {
            filter.advanceFrame()
            assertTrue(filter.currentCoefficients().isFiniteAndStable)
        }
        val midBeforeRepeat = filter.currentCoefficients()
        assertTrue(midBeforeRepeat != BiquadCoefficients.IDENTITY)
        assertTrue(midBeforeRepeat != target)

        // Re-submitting the identical target mid-ramp must NOT reset elapsed progress or extend the ramp.
        assertTrue(filter.setPeaking(48_000.0, 1000.0, 1.41, 9.0, smoothingFrames = 64))
        assertEquals(midBeforeRepeat, filter.currentCoefficients())
        assertTrue(filter.isRamping)

        repeat(32) {
            filter.advanceFrame()
            assertTrue(filter.currentCoefficients().isFiniteAndStable)
        }
        assertFalse(filter.isRamping)
        assertEquals(target, filter.currentCoefficients())
    }

    @Test
    fun biquad_stereoChannelsUseIdenticalCoefficientsRegardlessOfChannelOrder() {
        val filterOrdered = BiquadFilter(maxChannels = 2)
        val filterReversed = BiquadFilter(maxChannels = 2)
        assertTrue(filterOrdered.setPeaking(48_000.0, 1000.0, 1.41, 12.0, smoothingFrames = 16))
        assertTrue(filterReversed.setPeaking(48_000.0, 1000.0, 1.41, 12.0, smoothingFrames = 16))

        // Sweep active -> unity to also verify the final frame transitioning to unity stays symmetric.
        for (phase in 0..1) {
            if (phase == 1) {
                filterOrdered.setUnity(smoothingFrames = 16)
                filterReversed.setUnity(smoothingFrames = 16)
            }
            for (frame in 0 until 20) {
                val sample = 0.35 * sin(2.0 * PI * 1000.0 * frame / 48_000.0)
                filterOrdered.advanceFrame()
                filterReversed.advanceFrame()

                val ordL = filterOrdered.processSampleAtCurrentCoefficients(0, sample)
                val ordR = filterOrdered.processSampleAtCurrentCoefficients(1, sample)
                val revR = filterReversed.processSampleAtCurrentCoefficients(1, sample)
                val revL = filterReversed.processSampleAtCurrentCoefficients(0, sample)

                assertEquals("Ordered L and R must match exactly at phase=$phase frame=$frame", ordL, ordR, 0.0)
                assertEquals("Reversed L and R must match exactly at phase=$phase frame=$frame", revL, revR, 0.0)
                assertEquals("Channel order must not alter frame output at phase=$phase frame=$frame", ordL, revL, 0.0)
                assertTrue(filterOrdered.currentCoefficients().isFiniteAndStable)
            }
        }
        assertTrue(filterOrdered.isUnity)
        assertFalse(filterOrdered.isRamping)
        assertEquals(BiquadCoefficients.IDENTITY, filterOrdered.currentCoefficients())
    }

    @Test
    fun biquad_intermediateCoefficientsStayStableAcrossBandsSampleRatesAndReversals() {
        val sampleRates = listOf(8_000.0, 16_000.0, 32_000.0, 44_100.0, 48_000.0, 96_000.0, 192_000.0)
        for (sr in sampleRates) {
            for (spec in EqualizerSpec.BAND_SPECS) {
                val fc = spec.centerFrequencyHz.toDouble()
                if (!RbjPeakingBiquad.isFrequencySupported(fc, sr)) continue

                val filter = BiquadFilter(maxChannels = 2)
                assertTrue(filter.setPeaking(sr, fc, spec.qFactor, 12.0, smoothingFrames = 32))
                repeat(32) {
                    filter.advanceFrame()
                    assertTrue(
                        "Unstable unity->+12dB step at sr=$sr fc=$fc",
                        filter.currentCoefficients().isFiniteAndStable
                    )
                }
                assertTrue(filter.setPeaking(sr, fc, spec.qFactor, -12.0, smoothingFrames = 32))
                repeat(32) {
                    filter.advanceFrame()
                    assertTrue(
                        "Unstable +12dB->-12dB step at sr=$sr fc=$fc",
                        filter.currentCoefficients().isFiniteAndStable
                    )
                }
                filter.setUnity(smoothingFrames = 32)
                repeat(32) {
                    filter.advanceFrame()
                    assertTrue(
                        "Unstable -12dB->unity step at sr=$sr fc=$fc",
                        filter.currentCoefficients().isFiniteAndStable
                    )
                }
                assertTrue(filter.isUnity)
                assertEquals(BiquadCoefficients.IDENTITY, filter.currentCoefficients())
            }
        }
    }

    @Test
    fun engine_smoothlyTransitionsUnityToActiveAndBackWithoutRestartingBlockRamps() {
        val sampleRate = 48_000
        val bandIndex = 5 // 1 kHz
        val spec = EqualizerSpec.BAND_SPECS[bandIndex]
        val expectedActive = RbjPeakingBiquad.computeCoefficients(
            sampleRate.toDouble(),
            spec.centerFrequencyHz.toDouble(),
            spec.qFactor,
            12.0
        )!!

        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        engine.updateState(AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false))
        engine.reset()
        assertEquals(BiquadCoefficients.IDENTITY, engine.bandCoefficients(bandIndex))
        assertFalse(engine.isBandRamping(bandIndex))

        // Transition from unity -> +12 dB.
        engine.updateState(
            AudioProcessingOperations.setBandGain(
                AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
                bandIndex = bandIndex,
                gainDb = 12.0f
            )
        )

        var lastDb = 0.0
        val block = FloatArray(32 * 2)
        // Process 150 control blocks (100 ms at 48 kHz = 10 * tau).
        for (blockIdx in 0 until 150) {
            for (f in 0 until 32) {
                val sample = (0.3 * sin(2.0 * PI * 1000.0 * (blockIdx * 32 + f) / sampleRate)).toFloat()
                block[f * 2] = sample
                block[f * 2 + 1] = sample
            }
            assertTrue(engine.processInterleavedFloat(block, 32))

            // Every block's coefficient ramp must complete cleanly on the block boundary.
            assertFalse("Block $blockIdx must not leave a truncated ramp active", engine.isBandRamping(bandIndex))
            val coeffs = engine.bandCoefficients(bandIndex)
            assertTrue("Coefficients unstable at block $blockIdx", coeffs.isFiniteAndStable)

            val db = engine.currentBandGainDb(bandIndex)
            assertTrue("Band gain must progress monotonically upward (block $blockIdx)", db >= lastDb - 1e-12)
            lastDb = db

            // Both stereo channels must receive bit-exact identical output for identical input.
            for (f in 0 until 32) {
                assertTrue(block[f * 2].isFinite())
                assertEquals("Stereo mismatch at block=$blockIdx frame=$f", block[f * 2], block[f * 2 + 1], 0.0f)
            }
        }
        assertEquals(12.0, engine.currentBandGainDb(bandIndex), 0.0)
        assertEquals(expectedActive, engine.bandCoefficients(bandIndex))

        // Transition from +12 dB -> back to unity (0 dB).
        engine.updateState(AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false))
        for (blockIdx in 0 until 150) {
            for (f in 0 until 32) {
                val sample = (0.3 * sin(2.0 * PI * 1000.0 * (blockIdx * 32 + f) / sampleRate)).toFloat()
                block[f * 2] = sample
                block[f * 2 + 1] = sample
            }
            assertTrue(engine.processInterleavedFloat(block, 32))
            assertFalse("Return-to-unity block $blockIdx must complete its ramp cleanly", engine.isBandRamping(bandIndex))
            val coeffs = engine.bandCoefficients(bandIndex)
            assertTrue("Coefficients unstable returning to unity at block $blockIdx", coeffs.isFiniteAndStable)
            val db = engine.currentBandGainDb(bandIndex)
            assertTrue("Band gain must progress monotonically downward (block $blockIdx)", db <= lastDb + 1e-12)
            lastDb = db
            for (f in 0 until 32) {
                assertEquals(block[f * 2], block[f * 2 + 1], 0.0f)
            }
        }
        assertEquals(0.0, engine.currentBandGainDb(bandIndex), 0.0)
        assertEquals(BiquadCoefficients.IDENTITY, engine.bandCoefficients(bandIndex))
    }

    @Test
    fun engine_repeatedLiveEditsAndRapidAlternatingGainsConvergeStablyToLatestTarget() {
        val sampleRate = 48_000
        val bandIndex = 7 // 4 kHz (Q = 1.80)
        val spec = EqualizerSpec.BAND_SPECS[bandIndex]
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false)

        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        engine.updateState(base)
        engine.reset()

        val block = FloatArray(32 * 2)
        // Rapid alternating +12 dB / -12 dB every 2 blocks before earlier transitions complete.
        val alternatingTargets = listOf(12.0f, -12.0f, 12.0f, -12.0f, 9.5f, -8.5f, 6.0f)
        for ((stepIdx, gainDb) in alternatingTargets.withIndex()) {
            engine.updateState(AudioProcessingOperations.setBandGain(base, bandIndex, gainDb))
            repeat(2) { subBlock ->
                val frameBase = (stepIdx * 2 + subBlock) * 32
                for (f in 0 until 32) {
                    val s = (0.35 * sin(2.0 * PI * 4000.0 * (frameBase + f) / sampleRate)).toFloat()
                    block[f * 2] = s
                    block[f * 2 + 1] = s
                }
                assertTrue(engine.processInterleavedFloat(block, 32))
                assertFalse(engine.isBandRamping(bandIndex))
                assertTrue(engine.bandCoefficients(bandIndex).isFiniteAndStable)
                for (f in 0 until 32) {
                    assertTrue("Non-finite output under rapid reversal", block[f * 2].isFinite())
                    assertEquals(block[f * 2], block[f * 2 + 1], 0.0f)
                }
            }
        }

        // Allow final requested target (+6.0 dB) to settle completely.
        val settleFrames = 4800
        val settleBuf = generateStereoSine(settleFrames, sampleRate.toDouble(), 4000.0, 0.25f)
        assertTrue(engine.processInterleavedFloat(settleBuf, settleFrames))

        val expectedFinal = RbjPeakingBiquad.computeCoefficients(
            sampleRate.toDouble(),
            spec.centerFrequencyHz.toDouble(),
            spec.qFactor,
            6.0
        )!!
        assertEquals(6.0, engine.currentBandGainDb(bandIndex), 0.0)
        assertEquals(expectedFinal, engine.bandCoefficients(bandIndex))
        assertFalse(engine.isBandRamping(bandIndex))
    }

    @Test
    fun engine_configureResetAndFlushApplyUpdatedCoefficientsImmediately() {
        val sampleRate = 48_000
        val bandIndex = 5 // 1 kHz
        val spec = EqualizerSpec.BAND_SPECS[bandIndex]
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false)
        val expectedReset = RbjPeakingBiquad.computeCoefficients(
            sampleRate.toDouble(), spec.centerFrequencyHz.toDouble(), spec.qFactor, 10.0
        )!!
        val expectedFlush = RbjPeakingBiquad.computeCoefficients(
            sampleRate.toDouble(), spec.centerFrequencyHz.toDouble(), spec.qFactor, -10.0
        )!!

        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))

        // Mid-ramp update followed by reset() must apply the new target immediately.
        engine.updateState(AudioProcessingOperations.setBandGain(base, bandIndex, 10.0f))
        engine.reset()
        assertEquals(10.0, engine.currentBandGainDb(bandIndex), 0.0)
        assertEquals(expectedReset, engine.bandCoefficients(bandIndex))
        assertFalse(engine.isBandRamping(bandIndex))

        // Another live change followed by flush() must also snap immediately.
        engine.updateState(AudioProcessingOperations.setBandGain(base, bandIndex, -10.0f))
        engine.flush()
        assertEquals(-10.0, engine.currentBandGainDb(bandIndex), 0.0)
        assertEquals(expectedFlush, engine.bandCoefficients(bandIndex))
        assertFalse(engine.isBandRamping(bandIndex))
    }

    @Test
    fun biquad_immediateUnityClearsDelayLinesBeforeSubsequentRampedActivation() {
        val sampleRate = 48_000.0
        val filter = BiquadFilter(maxChannels = 2)

        // Variant 1: setUnity(0)
        assertTrue(filter.setPeaking(sampleRate, 1000.0, 1.41, 12.0, smoothingFrames = 0))
        filter.processSampleAtCurrentCoefficients(0, 1.0)
        filter.processSampleAtCurrentCoefficients(1, -0.8)
        repeat(8) {
            filter.processSampleAtCurrentCoefficients(0, 0.25)
            filter.processSampleAtCurrentCoefficients(1, -0.25)
        }
        filter.setUnity(smoothingFrames = 0)
        assertTrue(filter.isUnity)
        assertEquals(BiquadCoefficients.IDENTITY, filter.currentCoefficients())
        assertEquals(0.0, filter.processSampleAtCurrentCoefficients(0, 0.0), 0.0)
        assertEquals(0.0, filter.processSampleAtCurrentCoefficients(1, 0.0), 0.0)

        assertTrue(filter.setPeaking(sampleRate, 1000.0, 1.41, 12.0, smoothingFrames = 32))
        repeat(32) {
            filter.advanceFrame()
            assertEquals("Stale L delay leaked after setUnity(0)", 0.0, filter.processSampleAtCurrentCoefficients(0, 0.0), 0.0)
            assertEquals("Stale R delay leaked after setUnity(0)", 0.0, filter.processSampleAtCurrentCoefficients(1, 0.0), 0.0)
        }

        // Variant 2: setCoefficients(BiquadCoefficients.IDENTITY)
        assertTrue(filter.setPeaking(sampleRate, 1000.0, 1.41, 12.0, smoothingFrames = 0))
        filter.processSampleAtCurrentCoefficients(0, 0.9)
        filter.processSampleAtCurrentCoefficients(1, -0.9)
        assertTrue(filter.setCoefficients(BiquadCoefficients.IDENTITY))
        assertTrue(filter.isUnity)
        assertTrue(filter.setPeaking(sampleRate, 1000.0, 1.41, -12.0, smoothingFrames = 32))
        repeat(32) {
            filter.advanceFrame()
            assertEquals("Stale L delay leaked after IDENTITY", 0.0, filter.processSampleAtCurrentCoefficients(0, 0.0), 0.0)
            assertEquals("Stale R delay leaked after IDENTITY", 0.0, filter.processSampleAtCurrentCoefficients(1, 0.0), 0.0)
        }
    }

    @Test
    fun biquad_extremeValidPoleAndRapidReversalsRemainStableAndFinite() {
        data class Case(val sampleRate: Double, val freqHz: Double, val q: Double)
        val cases = listOf(
            Case(192_000.0, 31.0, EqualizerSpec.BAND_SPECS[0].qFactor),
            Case(192_000.0, 16_000.0, EqualizerSpec.BAND_SPECS[11].qFactor),
            Case(8_000.0, 2_000.0, EqualizerSpec.BAND_SPECS[6].qFactor)
        )
        val targets = doubleArrayOf(12.0, -12.0, 12.0, -12.0, 11.5, -11.5, 0.0)

        for (case in cases) {
            val filter = BiquadFilter(maxChannels = 2)
            var frameCounter = 0
            for (targetDb in targets) {
                if (targetDb == 0.0) {
                    filter.setUnity(smoothingFrames = 32)
                } else {
                    assertTrue(
                        "Failed to set peaking for sr=${case.sampleRate}, fc=${case.freqHz}, g=$targetDb",
                        filter.setPeaking(case.sampleRate, case.freqHz, case.q, targetDb, smoothingFrames = 32)
                    )
                }
                repeat(16) {
                    filter.advanceFrame()
                    val c = filter.currentCoefficients()
                    assertTrue("Unstable coefficients sr=${case.sampleRate}, fc=${case.freqHz}: $c", c.isFiniteAndStable)
                    val s = 0.25 * sin(2.0 * PI * case.freqHz * frameCounter / case.sampleRate)
                    val outL = filter.processSampleAtCurrentCoefficients(0, s)
                    val outR = filter.processSampleAtCurrentCoefficients(1, s)
                    assertTrue("Non-finite output sr=${case.sampleRate}, fc=${case.freqHz}", outL.isFinite() && outR.isFinite())
                    assertTrue("Excessive magnitude $outL at sr=${case.sampleRate}, fc=${case.freqHz}", abs(outL) < 10.0)
                    assertEquals(outL, outR, 0.0)
                    frameCounter++
                }
            }
        }
    }

    @Test
    fun engine_bypassedEditsDoNotArmStaleRampsAndReenableSmoothlyWithoutClicks() {
        val sampleRate = 48_000
        val bypassedBase = AudioProcessingState.DEFAULT.copy(eqEnabled = false, limiterEnabled = false)
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        engine.updateState(bypassedBase)
        engine.reset()

        val editedState = AudioProcessingOperations.applyPreset(bypassedBase, EqualizerPresets.BASS_BOOST_NAME)
        engine.updateState(editedState)

        val block = FloatArray(32 * 2)
        val dryReference = FloatArray(32 * 2)
        // Multiple bypassed blocks including additional live edits must pass audio untouched and leave no ramping bands.
        for (blockIdx in 0 until 6) {
            if (blockIdx == 3) {
                engine.updateState(AudioProcessingOperations.setBandGain(editedState, 0, 12.0f))
            }
            for (f in 0 until 32) {
                val frame = blockIdx * 32 + f
                val s = (0.25 * sin(2.0 * PI * 62.0 * frame / sampleRate)).toFloat()
                block[f * 2] = s
                block[f * 2 + 1] = s
                dryReference[f * 2] = s
                dryReference[f * 2 + 1] = s
            }
            assertTrue(engine.processInterleavedFloat(block, 32))
            for (i in block.indices) {
                assertEquals("Bypassed sample modified at index $i", dryReference[i], block[i], 0.0f)
            }
            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                assertFalse("Band $band should not remain ramping while bypassed", engine.isBandRamping(band))
            }
        }

        // Re-enabling EQ snaps filter targets immediately while fading wetMix smoothly from 0.0.
        val reenabledState = AudioProcessingOperations.setBandGain(editedState, 0, 12.0f).copy(eqEnabled = true)
        engine.updateState(reenabledState)

        val firstEnabledBlock = generateStereoSine(32, sampleRate.toDouble(), 62.0, 0.25f)
        val firstDry = firstEnabledBlock.copyOf()
        assertTrue(engine.processInterleavedFloat(firstEnabledBlock, 32))
        // On frame 0, wetMix is only 1/32 of the first block alpha, so output stays close to dry.
        assertTrue(
            "Re-enable jumped immediately instead of fading wetMix in",
            abs(firstEnabledBlock[0] - firstDry[0]) < 0.02f
        )
        for (f in 0 until 32) {
            assertTrue(firstEnabledBlock[f * 2].isFinite())
            assertEquals(firstEnabledBlock[f * 2], firstEnabledBlock[f * 2 + 1], 0.0f)
        }

        val settleBuf = generateStereoSine(4800, sampleRate.toDouble(), 62.0, 0.25f)
        assertTrue(engine.processInterleavedFloat(settleBuf, 4800))
        assertEquals(12.0, engine.currentBandGainDb(0), 0.0)
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            assertFalse(engine.isBandRamping(band))
        }
    }

    @Test
    fun engine_eqDisableFadeOutAndRapidTogglePreserveContinuityAndSettings() {
        val sampleRate = 48_000
        val activeBass = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
            EqualizerPresets.BASS_BOOST_NAME
        )
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        engine.updateState(activeBass)
        engine.reset()

        val warmup = generateStereoSine(4800, sampleRate.toDouble(), 62.0, 0.2f)
        assertTrue(engine.processInterleavedFloat(warmup, 4800))
        val activeRms = rms(warmup, warmup.size - 1024, 1024)
        val dryRms = 0.2 / sqrt(2.0)
        assertTrue("Expected active Bass Boost to exceed dry RMS ($activeRms vs $dryRms)", activeRms > dryRms * 1.15)

        // Disable EQ and verify smooth transition back to exact dry output without losing settings.
        val disabledState = activeBass.copy(eqEnabled = false)
        engine.updateState(disabledState)
        val fadeBuf = FloatArray(32 * 2)
        val maxNaturalStep = 0.2 * (2.0 * PI * 62.0 / sampleRate) * 2.5
        var prevSample = 0.0f
        var havePrev = false
        for (blockIdx in 0 until 200) {
            for (f in 0 until 32) {
                val frame = 4800 + blockIdx * 32 + f
                val s = (0.2 * sin(2.0 * PI * 62.0 * frame / sampleRate)).toFloat()
                fadeBuf[f * 2] = s
                fadeBuf[f * 2 + 1] = s
            }
            assertTrue(engine.processInterleavedFloat(fadeBuf, 32))
            for (f in 0 until 32) {
                val l = fadeBuf[f * 2]
                val r = fadeBuf[f * 2 + 1]
                assertTrue(l.isFinite())
                assertEquals(l, r, 0.0f)
                if (havePrev && blockIdx > 0) {
                    val step = abs(l - prevSample).toDouble()
                    assertTrue("Disable fade click at block $blockIdx frame $f: step=$step", step < maxNaturalStep * 15.0)
                }
                prevSample = l
                havePrev = true
            }
        }
        val settledDry = generateStereoSine(64, sampleRate.toDouble(), 62.0, 0.2f)
        val settledCopy = settledDry.copyOf()
        assertTrue(engine.processInterleavedFloat(settledCopy, 64))
        for (i in settledDry.indices) {
            assertEquals("Expected exact dry output after disable settled", settledDry[i], settledCopy[i], 0.0f)
        }
        assertEquals(activeBass.bandsDb, engine.currentSnapshot().let { snap ->
            List(EqualizerSpec.BAND_COUNT) { snap.bandGainDb(it).toFloat() }
        })

        // Rapid off/on/off/on toggling across 64-frame intervals must remain finite and stereo-locked.
        val toggleBuf = FloatArray(64 * 2)
        for (step in 0 until 8) {
            val enabled = step % 2 == 1
            engine.updateState(activeBass.copy(eqEnabled = enabled))
            for (f in 0 until 64) {
                val frame = step * 64 + f
                val s = (0.2 * sin(2.0 * PI * 62.0 * frame / sampleRate)).toFloat()
                toggleBuf[f * 2] = s
                toggleBuf[f * 2 + 1] = s
            }
            assertTrue(engine.processInterleavedFloat(toggleBuf, 64))
            for (f in 0 until 64) {
                assertTrue(toggleBuf[f * 2].isFinite())
                assertTrue(abs(toggleBuf[f * 2]) < 2.0f)
                assertEquals(toggleBuf[f * 2], toggleBuf[f * 2 + 1], 0.0f)
            }
            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                assertFalse(engine.isBandRamping(band))
            }
        }
    }

    @Test
    fun engine_preampOnlyFlatCurveScalesLinearlyWithZeroFilterColoration() {
        val sampleRate = 48_000
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))

        val preampLevels = floatArrayOf(-6.0f, 3.0f)
        for (preampDb in preampLevels) {
            val state = AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                preampDb = preampDb
            )
            engine.updateState(state)
            engine.reset()

            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                assertEquals(BiquadCoefficients.IDENTITY, engine.bandCoefficients(band))
            }

            val frames = 256
            val input = FloatArray(frames * 2)
            for (f in 0 until frames) {
                val l = (0.05 * sin(2.0 * PI * 100.0 * f / sampleRate) +
                    0.05 * sin(2.0 * PI * 1000.0 * f / sampleRate) +
                    0.05 * sin(2.0 * PI * 8000.0 * f / sampleRate)).toFloat()
                val r = (0.05 * sin(2.0 * PI * 125.0 * f / sampleRate) +
                    0.05 * sin(2.0 * PI * 2500.0 * f / sampleRate)).toFloat()
                input[f * 2] = l
                input[f * 2 + 1] = r
            }
            val expectedScale = RbjPeakingBiquad.dbToLinear(preampDb.toDouble())
            val output = input.copyOf()
            assertTrue(engine.processInterleavedFloat(output, frames))
            for (i in input.indices) {
                val expected = (input[i].toDouble() * expectedScale).toFloat()
                assertEquals("Preamp $preampDb dB mismatch at sample $i", expected, output[i], 1e-6f)
            }
        }
    }

    @Test
    fun engine_invalidConfigureResetsActiveSubProcessors() {
        val sampleRate = 48_000
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        val fxState = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                compressorEnabled = true,
                reverbEnabled = true,
                reverbRoomSize = 0.85f,
                reverbWetLevel = 0.7f,
                reverbDryLevel = 1.0f
            ),
            EqualizerPresets.BASS_BOOST_NAME
        )
        engine.updateState(fxState)
        engine.reset()

        // Excite reverb tail with an impulse followed by silence.
        val excitation = FloatArray(128 * 2)
        excitation[0] = 0.9f
        excitation[1] = 0.9f
        assertTrue(engine.processInterleavedFloat(excitation, 128))
        val tailCheck = FloatArray(512 * 2)
        assertTrue(engine.processInterleavedFloat(tailCheck, 512))
        assertTrue("Expected active reverb tail before invalid configure", rms(tailCheck, 0, tailCheck.size) > 1e-5)

        // Invalid format must return false and reset sub-processors so stale tail cannot survive.
        assertFalse(engine.configure(0, 0))
        assertTrue(engine.configure(sampleRate, 2))

        val silentAfterInvalid = FloatArray(512 * 2)
        assertTrue(engine.processInterleavedFloat(silentAfterInvalid, 512))
        for (i in silentAfterInvalid.indices) {
            assertEquals("Stale sub-processor tail leaked after invalid configure at $i", 0.0f, silentAfterInvalid[i], 0.0f)
        }
    }

    @Test
    fun engine_unityBoundaryCrossingAvoidsClickOnDecayAndReboost() {
        val sampleRate = 48_000
        val bandIndex = 5 // 1 kHz
        val amplitude = 0.2
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false)
        val boosted = AudioProcessingOperations.setBandGain(base, bandIndex, 12.0f)

        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        engine.updateState(boosted)
        engine.reset()

        val warmup = generateStereoSine(4800, sampleRate.toDouble(), 1000.0, amplitude.toFloat())
        assertTrue(engine.processInterleavedFloat(warmup, 4800))

        // Measure max sample-to-sample slope of the settled boosted sine.
        var steadyMaxSlope = 0.0
        for (f in 1 until 1024) {
            val baseIdx = warmup.size - 1024 * 2
            val diff = abs(warmup[baseIdx + f * 2].toDouble() - warmup[baseIdx + (f - 1) * 2].toDouble())
            if (diff > steadyMaxSlope) steadyMaxSlope = diff
        }

        // Decay +12 dB -> 0 dB across UNITY_GAIN_EPSILON_DB (0.01 dB).
        engine.updateState(base)
        val block = FloatArray(32 * 2)
        var frameIdx = 4800
        var prevSample = warmup[warmup.size - 2].toDouble()
        var maxTransitionSlope = 0.0
        repeat(250) {
            for (f in 0 until 32) {
                val s = (amplitude * sin(2.0 * PI * 1000.0 * frameIdx / sampleRate)).toFloat()
                block[f * 2] = s
                block[f * 2 + 1] = s
                frameIdx++
            }
            assertTrue(engine.processInterleavedFloat(block, 32))
            assertTrue(engine.bandCoefficients(bandIndex).isFiniteAndStable)
            for (f in 0 until 32) {
                val l = block[f * 2].toDouble()
                val diff = abs(l - prevSample)
                if (diff > maxTransitionSlope) maxTransitionSlope = diff
                prevSample = l
                assertEquals(block[f * 2], block[f * 2 + 1], 0.0f)
            }
        }
        assertEquals(0.0, engine.currentBandGainDb(bandIndex), 0.0)
        assertEquals(BiquadCoefficients.IDENTITY, engine.bandCoefficients(bandIndex))
        assertTrue(
            "Decay crossing unity clicked: maxTransitionSlope=$maxTransitionSlope vs steadyMaxSlope=$steadyMaxSlope",
            maxTransitionSlope <= steadyMaxSlope * 1.5
        )

        // Re-boost 0 dB -> +12 dB must also cross cleanly without clicks.
        engine.updateState(boosted)
        var maxReboostSlope = 0.0
        repeat(250) {
            for (f in 0 until 32) {
                val s = (amplitude * sin(2.0 * PI * 1000.0 * frameIdx / sampleRate)).toFloat()
                block[f * 2] = s
                block[f * 2 + 1] = s
                frameIdx++
            }
            assertTrue(engine.processInterleavedFloat(block, 32))
            assertTrue(engine.bandCoefficients(bandIndex).isFiniteAndStable)
            for (f in 0 until 32) {
                val l = block[f * 2].toDouble()
                val diff = abs(l - prevSample)
                if (diff > maxReboostSlope) maxReboostSlope = diff
                prevSample = l
                assertEquals(block[f * 2], block[f * 2 + 1], 0.0f)
            }
        }
        assertEquals(12.0, engine.currentBandGainDb(bandIndex), 0.0)
        assertTrue(
            "Re-boost from unity clicked: maxReboostSlope=$maxReboostSlope vs steadyMaxSlope=$steadyMaxSlope",
            maxReboostSlope <= steadyMaxSlope * 1.5
        )
    }

    @Test
    fun engine_nonFiniteInputWithLimiterDisabledStillOutputsFiniteSamples() {
        val sampleRate = 48_000
        val states = listOf(
            AudioProcessingState.DEFAULT.copy(eqEnabled = false, limiterEnabled = false),
            AudioProcessingOperations.applyPreset(
                AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
                EqualizerPresets.BASS_BOOST_NAME
            )
        )

        for (state in states) {
            val engine = EqualizerDspEngine()
            assertTrue(engine.configure(sampleRate, 2))
            engine.updateState(state)
            engine.reset()

            val buf = floatArrayOf(
                0.1f, -0.1f,
                Float.NaN, Float.NaN,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                0.2f, -0.2f,
                Float.NaN, 0.3f,
                -0.3f, Float.POSITIVE_INFINITY
            )
            assertTrue(engine.processInterleavedFloat(buf, 6))
            for (i in buf.indices) {
                assertTrue("Non-finite output at index $i for eqEnabled=${state.eqEnabled}", buf[i].isFinite())
            }
            if (!state.eqEnabled) {
                assertEquals(0.0f, buf[2], 0.0f)
                assertEquals(0.0f, buf[3], 0.0f)
                assertEquals(0.0f, buf[4], 0.0f)
                assertEquals(0.0f, buf[5], 0.0f)
                assertEquals(0.0f, buf[8], 0.0f)
                assertEquals(0.0f, buf[11], 0.0f)
            }
            val recovery = generateStereoSine(64, sampleRate.toDouble(), 1000.0, 0.25f)
            assertTrue(engine.processInterleavedFloat(recovery, 64))
            for (i in recovery.indices) {
                assertTrue("Recovery sample non-finite at $i for eqEnabled=${state.eqEnabled}", recovery[i].isFinite())
            }
        }
    }

    @Test
    fun engine_allBandsBoostedPlusPositivePreampStayBoundedWithLimiterAndFiniteWithout() {
        val sampleRate = 48_000
        val maxBands = List(EqualizerSpec.BAND_COUNT) { EqualizerSpec.MAX_BAND_GAIN_DB }
        val baseExtreme = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            activePresetName = null,
            preampDb = EqualizerSpec.MAX_PREAMP_DB,
            bandsDb = maxBands
        )

        // With limiter enabled, every output sample stays strictly within ±CEILING_LINEAR.
        val limitedEngine = EqualizerDspEngine()
        assertTrue(limitedEngine.configure(sampleRate, 2))
        limitedEngine.updateState(baseExtreme.copy(limiterEnabled = true))
        limitedEngine.reset()

        val hotInput = FloatArray(1024 * 2) { idx ->
            val frame = idx / 2
            (0.95 * sin(2.0 * PI * 1000.0 * frame / sampleRate)).toFloat()
        }
        assertTrue(limitedEngine.processInterleavedFloat(hotInput, 1024))
        val ceiling = SoftKneeLimiter.CEILING_LINEAR.toFloat()
        for (i in hotInput.indices) {
            assertTrue("Non-finite limited output at $i", hotInput[i].isFinite())
            assertTrue("Limited sample ${hotInput[i]} exceeded ceiling $ceiling at $i", abs(hotInput[i]) <= ceiling + 1e-6f)
        }

        // With limiter disabled, output exceeds 0 dBFS cleanly without NaN/Inf.
        val unlimitedEngine = EqualizerDspEngine()
        assertTrue(unlimitedEngine.configure(sampleRate, 2))
        unlimitedEngine.updateState(baseExtreme.copy(limiterEnabled = false))
        unlimitedEngine.reset()

        val unlimitedInput = FloatArray(1024 * 2) { idx ->
            val frame = idx / 2
            (0.5 * sin(2.0 * PI * 1000.0 * frame / sampleRate)).toFloat()
        }
        assertTrue(unlimitedEngine.processInterleavedFloat(unlimitedInput, 1024))
        var maxPeak = 0.0f
        for (i in unlimitedInput.indices) {
            assertTrue("Non-finite unlimited output at $i", unlimitedInput[i].isFinite())
            val peak = abs(unlimitedInput[i])
            if (peak > maxPeak) maxPeak = peak
        }
        assertTrue("Expected boosted multi-band output to exceed unity ($maxPeak)", maxPeak > 1.0f)
    }

    @Test
    fun engine_smallHalfDbParameterStepSmoothlyConvergesWithoutOvershoot() {
        val sampleRate = 48_000
        val bandIndex = 5 // 1 kHz
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false)
        val stepped = AudioProcessingOperations.setBandGain(base, bandIndex, 0.5f)

        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        engine.updateState(base)
        engine.reset()
        engine.updateState(stepped)

        val block = FloatArray(32 * 2)
        var prevDb = 0.0
        repeat(150) { blockIdx ->
            for (f in 0 until 32) {
                val frame = blockIdx * 32 + f
                val s = (0.25 * sin(2.0 * PI * 1000.0 * frame / sampleRate)).toFloat()
                block[f * 2] = s
                block[f * 2 + 1] = s
            }
            assertTrue(engine.processInterleavedFloat(block, 32))
            val db = engine.currentBandGainDb(bandIndex)
            assertTrue("Gain moved backward at block $blockIdx: $db < $prevDb", db >= prevDb - 1e-12)
            assertTrue("Gain overshot 0.5 dB target at block $blockIdx: $db", db <= 0.5 + 1e-12)
            assertTrue("Unstable coefficients during 0.5 dB step at block $blockIdx", engine.bandCoefficients(bandIndex).isFiniteAndStable)
            for (f in 0 until 32) {
                assertEquals(block[f * 2], block[f * 2 + 1], 0.0f)
            }
            prevDb = db
        }
        assertEquals(0.5, engine.currentBandGainDb(bandIndex), 0.0)
        assertFalse(engine.isBandRamping(bandIndex))
    }

    // --- Deterministic signal helpers ---

    private fun generateMonoSine(frames: Int, sampleRateHz: Double, frequencyHz: Double, amplitude: Float): FloatArray =
        FloatArray(frames) { frame ->
            (amplitude * sin(2.0 * PI * frequencyHz * frame / sampleRateHz)).toFloat()
        }

    private fun generateStereoSine(frames: Int, sampleRateHz: Double, frequencyHz: Double, amplitude: Float): FloatArray =
        FloatArray(frames * 2).also { buffer ->
            for (frame in 0 until frames) {
                val sample = (amplitude * sin(2.0 * PI * frequencyHz * frame / sampleRateHz)).toFloat()
                buffer[frame * 2] = sample
                buffer[frame * 2 + 1] = sample
            }
        }

    private fun rms(samples: FloatArray, start: Int, count: Int): Double {
        var sumSq = 0.0
        for (i in start until start + count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / count.toDouble())
    }
}
