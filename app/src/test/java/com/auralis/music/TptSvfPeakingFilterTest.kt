package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.BiquadCoefficients
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.audio.dsp.RbjPeakingBiquad
import com.auralis.music.audio.dsp.SoftKneeLimiter
import com.auralis.music.audio.dsp.TptSvfPeakingFilter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused Stage 1 unit tests verifying [TptSvfPeakingFilter] and [EqualizerDspEngine]
 * continuous per-frame gain-domain smoothing, RBJ transfer-function equivalence,
 * transition stability, stereo isolation, sample-rate coverage, and stress behavior.
 */
class TptSvfPeakingFilterTest {

    // --- Static response & RBJ equivalence ---

    @Test
    fun tptSvf_flatResponsePassesSamplesBitExact() {
        val filter = TptSvfPeakingFilter(maxChannels = 2)
        assertTrue(filter.configure(48_000.0, 1000.0, 1.41))
        assertTrue(filter.isUnity)
        assertTrue(filter.isPassivityStable)
        assertEquals(0.0, filter.coeffM1, 0.0)
        assertEquals(BiquadCoefficients.IDENTITY, filter.equivalentBiquadCoefficients())

        val samples = doubleArrayOf(-0.95, -0.33, 0.0, 0.41, 0.88)
        for (sample in samples) {
            assertEquals(sample, filter.processSampleAtCurrentCoefficients(0, sample), 0.0)
            assertEquals(sample, filter.processSampleAtCurrentCoefficients(1, sample), 0.0)
        }
        assertEquals(0.0, filter.processSampleAtCurrentCoefficients(0, Double.NaN), 0.0)
        assertEquals(0.0, filter.processSampleAtCurrentCoefficients(0, Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, filter.processSampleAtCurrentCoefficients(0, Double.NEGATIVE_INFINITY), 0.0)
    }

    @Test
    fun tptSvf_matchesRbjPeakingMagnitudeAndPhaseAcrossBandsGainsAndSampleRates() {
        val sampleRates = listOf(44_100.0, 48_000.0, 96_000.0)
        val representativeBands = listOf(0, 2, 5, 7, 10, 11) // 31, 125, 1k, 4k, 12k, 16k Hz
        val gains = listOf(-12.0, -6.0, 6.0, 12.0)

        for (sr in sampleRates) {
            for (bandIdx in representativeBands) {
                val spec = EqualizerSpec.BAND_SPECS[bandIdx]
                val fc = spec.centerFrequencyHz.toDouble()
                if (!RbjPeakingBiquad.isFrequencySupported(fc, sr)) continue

                for (gainDb in gains) {
                    val svf = TptSvfPeakingFilter(maxChannels = 1)
                    assertTrue(svf.configure(sr, fc, spec.qFactor))
                    svf.setGainImmediateDb(gainDb)
                    assertTrue(svf.isPassivityStable)

                    val ref = RbjPeakingBiquad.computeCoefficients(sr, fc, spec.qFactor, gainDb)
                    assertNotNull(ref)

                    // Probe center frequency, one octave below (when valid), and one octave above (when below Nyquist).
                    val probeFreqs = buildList {
                        add(fc)
                        if (fc * 0.5 > 10.0) add(fc * 0.5)
                        if (fc * 2.0 < sr * 0.45) add(fc * 2.0)
                    }
                    for (probeHz in probeFreqs) {
                        val expectedDb = ref!!.magnitudeDbAt(probeHz, sr)
                        val measuredDb = measureFilterGainDb(svf, sr, probeHz)
                        assertEquals(
                            "Mismatch sr=$sr band=${spec.label} fc=$fc probe=$probeHz gain=$gainDb",
                            expectedDb,
                            measuredDb,
                            0.05
                        )
                    }
                }
            }
        }
    }

    @Test
    fun tptSvf_matchesAllSevenPresetsAndOverlappingBassResponse() {
        val sampleRate = 48_000
        val probeFreqs = doubleArrayOf(31.0, 63.0, 125.0, 500.0, 1000.0, 4000.0, 12_000.0)

        // All 7 built-in presets match independent RBJ cascade response.
        for (preset in EqualizerPresets.ALL) {
            val state = AudioProcessingOperations.applyPreset(
                AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
                preset.name
            )
            val refCoeffs = EqualizerSpec.BAND_SPECS.mapIndexedNotNull { idx, spec ->
                RbjPeakingBiquad.computeCoefficients(
                    sampleRate.toDouble(),
                    spec.centerFrequencyHz.toDouble(),
                    spec.qFactor,
                    state.bandsDb[idx].toDouble()
                )
            }
            for (freq in probeFreqs) {
                var expectedDb = state.preampDb.toDouble()
                for (c in refCoeffs) expectedDb += c.magnitudeDbAt(freq, sampleRate.toDouble())
                val measuredDb = measureEngineGainDb(state, sampleRate, freq)
                assertEquals(
                    "Preset '${preset.name}' mismatch at $freq Hz",
                    expectedDb,
                    measuredDb,
                    0.15
                )
            }
        }

        // Multiple overlapping bass boosts stack accurately with no unintended volume boost or sag.
        val bassBands = List(EqualizerSpec.BAND_COUNT) { idx ->
            when (idx) {
                0 -> 6.0f
                1 -> 6.0f
                2 -> 3.0f
                else -> 0.0f
            }
        }
        val overlappingBass = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            limiterEnabled = false,
            activePresetName = null,
            preampDb = -6.0f,
            bandsDb = bassBands
        )
        val bassRef = EqualizerSpec.BAND_SPECS.mapIndexedNotNull { idx, spec ->
            RbjPeakingBiquad.computeCoefficients(
                sampleRate.toDouble(),
                spec.centerFrequencyHz.toDouble(),
                spec.qFactor,
                bassBands[idx].toDouble()
            )
        }
        var expectedAt63 = -6.0
        for (c in bassRef) expectedAt63 += c.magnitudeDbAt(63.0, sampleRate.toDouble())
        val measuredAt63 = measureEngineGainDb(overlappingBass, sampleRate, 63.0)
        assertEquals(expectedAt63, measuredAt63, 0.15)
    }

    // --- Transition behavior ---

    @Test
    fun tptSvf_zeroToPositivePositiveToZeroAndPositiveToNegativeCrossContinuously() {
        val sr = 48_000.0
        val fc = 1000.0
        val q = 1.41
        val alpha = 1.0 - exp(-1.0 / (sr * EqualizerDspEngine.DEFAULT_SMOOTHING_TAU_SECONDS))
        val amp = 0.2
        val naturalMaxSlope = amp * (2.0 * PI * fc / sr)

        val filter = TptSvfPeakingFilter(maxChannels = 2)
        assertTrue(filter.configure(sr, fc, q))

        var frame = 0
        var prev = 0.0
        var havePrev = false
        val phases = doubleArrayOf(9.0, 0.0, 12.0, -12.0, 0.0)
        for (targetDb in phases) {
            filter.setTargetGainDb(targetDb)
            repeat(4800) {
                filter.advanceFrame(alpha)
                assertTrue("Unstable SVF state at frame $frame", filter.isPassivityStable)
                val x = amp * sin(2.0 * PI * fc * frame / sr)
                val yL = filter.processSampleAtCurrentCoefficients(0, x)
                val yR = filter.processSampleAtCurrentCoefficients(1, x)
                assertTrue(yL.isFinite() && yR.isFinite())
                assertEquals("Stereo mismatch at frame $frame", yL, yR, 0.0)
                if (havePrev) {
                    val slope = abs(yL - prev)
                    assertTrue(
                        "Unexpected transition discontinuity at frame $frame target=$targetDb: slope=$slope",
                        slope < naturalMaxSlope * 6.0
                    )
                }
                prev = yL
                havePrev = true
                frame++
            }
            assertEquals(targetDb, filter.currentGainDb, 0.0)
            assertFalse(filter.isSmoothing)
        }
        assertTrue(filter.isUnity)
    }

    @Test
    fun tptSvf_unchangedTargetDoesNotRestartOrPerturbActiveSmoothing() {
        val sr = 48_000.0
        val alpha = 1.0 - exp(-1.0 / (sr * EqualizerDspEngine.DEFAULT_SMOOTHING_TAU_SECONDS))
        val filter = TptSvfPeakingFilter(maxChannels = 1)
        assertTrue(filter.configure(sr, 1000.0, 1.41))
        filter.setTargetGainDb(12.0)

        repeat(240) {
            filter.advanceFrame(alpha)
        }
        val midGain = filter.currentGainDb
        val midM1 = filter.coeffM1
        assertTrue(midGain > 0.0 && midGain < 12.0)
        assertTrue(filter.isSmoothing)

        // Re-submitting the identical target mid-transition must be a complete no-op.
        filter.setTargetGainDb(12.0)
        assertEquals(midGain, filter.currentGainDb, 0.0)
        assertEquals(midM1, filter.coeffM1, 0.0)
        assertTrue(filter.isSmoothing)

        // Compare progression against a clean uninterrupted reference filter.
        val ref = TptSvfPeakingFilter(maxChannels = 1)
        assertTrue(ref.configure(sr, 1000.0, 1.41))
        ref.setTargetGainDb(12.0)
        repeat(240) { ref.advanceFrame(alpha) }

        repeat(480) {
            filter.advanceFrame(alpha)
            ref.advanceFrame(alpha)
            assertEquals(ref.currentGainDb, filter.currentGainDb, 0.0)
            assertEquals(ref.coeffM1, filter.coeffM1, 0.0)
        }
    }

    @Test
    fun engine_rapidPresetSwitchingAndSimultaneousAllBandChangesStaySmoothAndStable() {
        val sampleRate = 48_000
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false)
        engine.updateState(base)
        engine.reset()

        val block = FloatArray(32 * 2)
        var frameIdx = 0
        var prevSample = 0.0
        var havePrev = false
        val amp = 0.2

        // Cycle rapidly through every preset at 64-frame intervals (faster than 10 ms tau).
        for (preset in EqualizerPresets.ALL) {
            engine.updateState(AudioProcessingOperations.applyPreset(base, preset.name))
            repeat(2) {
                for (f in 0 until 32) {
                    val s = (amp * sin(2.0 * PI * 250.0 * frameIdx / sampleRate) +
                        amp * 0.5 * sin(2.0 * PI * 3000.0 * frameIdx / sampleRate)).toFloat()
                    block[f * 2] = s
                    block[f * 2 + 1] = s
                    frameIdx++
                }
                assertTrue(engine.processInterleavedFloat(block, 32))
                for (band in 0 until EqualizerSpec.BAND_COUNT) {
                    assertTrue(engine.isBandPassivityStable(band))
                    assertFalse(engine.isBandRamping(band))
                }
                for (f in 0 until 32) {
                    val l = block[f * 2].toDouble()
                    val r = block[f * 2 + 1].toDouble()
                    assertTrue("Non-finite output during preset '${preset.name}'", l.isFinite() && r.isFinite())
                    assertEquals("Stereo mismatch during preset '${preset.name}'", l, r, 0.0)
                    if (havePrev) {
                        assertTrue("Discontinuity during preset '${preset.name}': ${abs(l - prevSample)}", abs(l - prevSample) < 1.5)
                    }
                    prevSample = l
                    havePrev = true
                }
            }
        }

        // Flip all 12 bands simultaneously to +12 dB then -12 dB.
        val allPlus = base.copy(activePresetName = null, bandsDb = List(EqualizerSpec.BAND_COUNT) { 12.0f })
        val allMinus = base.copy(activePresetName = null, bandsDb = List(EqualizerSpec.BAND_COUNT) { -12.0f })
        for (state in listOf(allPlus, allMinus)) {
            engine.updateState(state)
            repeat(20) {
                for (f in 0 until 32) {
                    val s = (0.15 * sin(2.0 * PI * 1000.0 * frameIdx / sampleRate)).toFloat()
                    block[f * 2] = s
                    block[f * 2 + 1] = s
                    frameIdx++
                }
                assertTrue(engine.processInterleavedFloat(block, 32))
                for (band in 0 until EqualizerSpec.BAND_COUNT) {
                    assertTrue(engine.isBandPassivityStable(band))
                }
                for (f in 0 until 32) {
                    assertTrue(block[f * 2].isFinite())
                    assertEquals(block[f * 2], block[f * 2 + 1], 0.0f)
                }
            }
        }
    }

    @Test
    fun engine_midFadeEnableReversalAndPreampMovementRemainContinuous() {
        val sampleRate = 48_000
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRate, 2))
        val activeState = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
            EqualizerPresets.ELECTRONIC_NAME
        )
        engine.updateState(activeState)
        engine.reset()

        val warmup = generateStereoSine(2400, sampleRate.toDouble(), 125.0, 0.2f)
        assertTrue(engine.processInterleavedFloat(warmup, 2400))

        // Begin disable fade-out, reverse back to enabled before wetMix reaches 0, and adjust preamp.
        var frameIdx = 2400
        val block = FloatArray(32 * 2)
        var prev = warmup[warmup.size - 2].toDouble()
        for (step in 0 until 120) {
            when (step) {
                0 -> engine.updateState(activeState.copy(eqEnabled = false))
                4 -> engine.updateState(activeState.copy(eqEnabled = true, activePresetName = null, preampDb = -9.0f))
                20 -> engine.updateState(activeState.copy(eqEnabled = true, activePresetName = null, preampDb = 3.0f))
            }
            for (f in 0 until 32) {
                val s = (0.2 * sin(2.0 * PI * 125.0 * frameIdx / sampleRate)).toFloat()
                block[f * 2] = s
                block[f * 2 + 1] = s
                frameIdx++
            }
            assertTrue(engine.processInterleavedFloat(block, 32))
            for (f in 0 until 32) {
                val l = block[f * 2].toDouble()
                assertTrue(l.isFinite())
                assertEquals(l, block[f * 2 + 1].toDouble(), 0.0)
                assertTrue("Discontinuity at step=$step frame=$f: ${abs(l - prev)}", abs(l - prev) < 0.5)
                prev = l
            }
        }
    }

    // --- Stereo isolation & channel independence ---

    @Test
    fun tptSvf_keepsLeftAndRightStatesIsolatedAndMatchesMono() {
        val sr = 48_000.0
        val alpha = 1.0 - exp(-1.0 / (sr * EqualizerDspEngine.DEFAULT_SMOOTHING_TAU_SECONDS))
        val stereo = TptSvfPeakingFilter(maxChannels = 2)
        val mono = TptSvfPeakingFilter(maxChannels = 1)
        assertTrue(stereo.configure(sr, 63.0, 1.41))
        assertTrue(mono.configure(sr, 63.0, 1.41))
        stereo.setTargetGainDb(12.0)
        mono.setTargetGainDb(12.0)

        for (frame in 0 until 2048) {
            stereo.advanceFrame(alpha)
            mono.advanceFrame(alpha)
            val x = 0.25 * sin(2.0 * PI * 63.0 * frame / sr)
            val monoOut = mono.processSampleAtCurrentCoefficients(0, x)
            val stereoL = stereo.processSampleAtCurrentCoefficients(0, x)
            val stereoR = stereo.processSampleAtCurrentCoefficients(1, 0.0)
            assertEquals("Stereo L diverged from mono at frame $frame", monoOut, stereoL, 0.0)
            assertEquals("Stereo R leaked energy at frame $frame", 0.0, stereoR, 0.0)
        }
    }

    // --- Sample rates & extreme valid Q/gain stress ---

    @Test
    fun engine_supportsAllStandardRatesAndLongDurationContinuousModulationStress() {
        val rates = intArrayOf(8_000, 16_000, 22_050, 32_000, 44_100, 48_000, 88_200, 96_000, 192_000)
        val base = AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = true)

        for (sr in rates) {
            val engine = EqualizerDspEngine()
            assertTrue("configure failed at $sr Hz", engine.configure(sr, 2))
            engine.updateState(base.copy(activePresetName = null, bandsDb = List(EqualizerSpec.BAND_COUNT) { 12.0f }))
            engine.reset()
            val buf = generateStereoSine(256, sr.toDouble(), minOf(1000.0, sr * 0.2), 0.5f)
            assertTrue(engine.processInterleavedFloat(buf, 256))
            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                assertTrue("Passivity failed at $sr Hz band $band", engine.isBandPassivityStable(band))
                val supported = RbjPeakingBiquad.isFrequencySupported(
                    EqualizerSpec.BAND_SPECS[band].centerFrequencyHz.toDouble(),
                    sr.toDouble()
                )
                assertEquals(!supported, engine.isBandNyquistBypassed(band))
            }
            for (s in buf) {
                assertTrue("Non-finite output at $sr Hz", s.isFinite())
                assertTrue("Limiter ceiling exceeded at $sr Hz", abs(s.toDouble()) <= SoftKneeLimiter.CEILING_LINEAR + 1e-6)
            }
        }

        // Extreme valid low-fc / high-fs stress: 31 Hz @ 192 kHz with rapid +/-12 dB oscillation.
        val extremeSvf = TptSvfPeakingFilter(maxChannels = 2)
        assertTrue(extremeSvf.configure(192_000.0, 31.0, 1.41))
        val extremeAlpha = 1.0 - exp(-1.0 / (192_000.0 * 0.010))
        for (i in 0 until 48_000) {
            if (i % 128 == 0) {
                extremeSvf.setTargetGainDb(if ((i / 128) % 2 == 0) 12.0 else -12.0)
            }
            extremeSvf.advanceFrame(extremeAlpha)
            assertTrue(extremeSvf.isPassivityStable)
            val s = 0.25 * sin(2.0 * PI * 31.0 * i / 192_000.0)
            val l = extremeSvf.processSampleAtCurrentCoefficients(0, s)
            val r = extremeSvf.processSampleAtCurrentCoefficients(1, s)
            assertTrue(l.isFinite() && r.isFinite())
            assertTrue("Extreme output overflow: $l", abs(l) < 10.0)
            assertEquals(l, r, 0.0)
        }

        // Long-duration stress: 10 seconds at 48 kHz with continuous slider updates every 512 frames.
        val longEngine = EqualizerDspEngine()
        assertTrue(longEngine.configure(48_000, 2))
        val chunkFrames = 512
        val chunk = FloatArray(chunkFrames * 2)
        val totalChunks = (48_000 * 10) / chunkFrames
        for (c in 0 until totalChunks) {
            val gainDb = (12.0 * sin(2.0 * PI * c / 40.0)).toFloat()
            val updated = AudioProcessingOperations.setBandGain(
                base,
                bandIndex = c % EqualizerSpec.BAND_COUNT,
                gainDb = gainDb
            )
            longEngine.updateState(updated)
            for (f in 0 until chunkFrames) {
                val idx = c * chunkFrames + f
                val s = (0.3 * sin(2.0 * PI * 100.0 * idx / 48_000.0) +
                    0.2 * cos(2.0 * PI * 4000.0 * idx / 48_000.0)).toFloat()
                chunk[f * 2] = s
                chunk[f * 2 + 1] = -s
            }
            assertTrue(longEngine.processInterleavedFloat(chunk, chunkFrames))
            for (sample in chunk) {
                assertTrue(sample.isFinite())
                assertTrue(abs(sample.toDouble()) <= SoftKneeLimiter.CEILING_LINEAR + 1e-6)
            }
        }
    }

    // --- Helpers ---

    private fun measureFilterGainDb(
        filter: TptSvfPeakingFilter,
        sampleRateHz: Double,
        frequencyHz: Double
    ): Double {
        filter.reset()
        val warmupFrames = max((sampleRateHz * 0.5).roundToInt(), (20.0 * sampleRateHz / frequencyHz).roundToInt())
        val cycles = max(16, (0.2 * frequencyHz).roundToInt())
        val measureFrames = (cycles * sampleRateHz / frequencyHz).roundToInt()
        val amp = 0.25

        var frame = 0
        repeat(warmupFrames) {
            val x = amp * sin(2.0 * PI * frequencyHz * frame / sampleRateHz)
            filter.processSampleAtCurrentCoefficients(0, x)
            frame++
        }
        var sumInSq = 0.0
        var sumOutSq = 0.0
        repeat(measureFrames) {
            val x = amp * sin(2.0 * PI * frequencyHz * frame / sampleRateHz)
            val y = filter.processSampleAtCurrentCoefficients(0, x)
            sumInSq += x * x
            sumOutSq += y * y
            frame++
        }
        return 20.0 * log10(sqrt(sumOutSq / measureFrames) / sqrt(sumInSq / measureFrames))
    }

    private fun measureEngineGainDb(
        state: AudioProcessingState,
        sampleRateHz: Int,
        frequencyHz: Double
    ): Double {
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRateHz, 1))
        engine.updateState(state)
        engine.reset()

        val warmupFrames = max(sampleRateHz / 2, (20.0 * sampleRateHz / frequencyHz).roundToInt())
        val cycles = max(16, (0.2 * frequencyHz).roundToInt())
        val measureFrames = (cycles * sampleRateHz / frequencyHz).roundToInt()
        val totalFrames = warmupFrames + measureFrames
        val dry = FloatArray(totalFrames) { frame ->
            (0.2 * sin(2.0 * PI * frequencyHz * frame / sampleRateHz)).toFloat()
        }
        val wet = dry.copyOf()
        assertTrue(engine.processInterleavedFloat(wet, totalFrames))

        var drySq = 0.0
        var wetSq = 0.0
        for (i in warmupFrames until totalFrames) {
            val d = dry[i].toDouble()
            val w = wet[i].toDouble()
            drySq += d * d
            wetSq += w * w
        }
        return 20.0 * log10(sqrt(wetSq / measureFrames) / sqrt(drySq / measureFrames))
    }

    private fun generateStereoSine(
        frames: Int,
        sampleRateHz: Double,
        frequencyHz: Double,
        amplitude: Float
    ): FloatArray = FloatArray(frames * 2).also { buffer ->
        for (frame in 0 until frames) {
            val sample = (amplitude * sin(2.0 * PI * frequencyHz * frame / sampleRateHz)).toFloat()
            buffer[frame * 2] = sample
            buffer[frame * 2 + 1] = sample
        }
    }
}
