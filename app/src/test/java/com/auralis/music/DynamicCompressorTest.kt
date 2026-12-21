package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingCodec
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.DynamicCompressorProcessor
import com.auralis.music.audio.dsp.DynamicCompressorSpec
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.SoftKneeLimiter
import com.auralis.music.audio.dsp.SpatialStereoSpec
import com.auralis.music.playback.KeyValueStore
import com.auralis.music.ui.screens.CompressorUiMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Stage 3 Task 6B.2:
 * - [DynamicCompressorProcessor] gain computer, soft-knee continuity, attack/release envelope,
 *   stereo linking, mono handling, makeup gain, smoothing, reset/flush, non-finite safety, and
 *   multi-sample-rate numerical stability.
 * - [DynamicCompressorSpec] normalization and [AudioProcessingOperations] stage independence.
 * - [AudioProcessingCodec] / [AudioProcessingStore] persistence and 3-way v1 backward compatibility.
 * - [EqualizerDspEngine] 4-stage pipeline integration (EQ -> Spatial Stereo -> Compressor -> Limiter).
 * - [CompressorUiMath] snapping, logarithmic time-slider round-trips, and formatting helpers.
 */
class DynamicCompressorTest {

    private class InMemoryKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        var putCount: Int = 0

        override fun getString(key: String): String? = map[key]

        override fun putString(key: String, value: String) {
            putCount++
            map[key] = value
        }

        override fun remove(key: String) {
            map.remove(key)
        }
    }

    @Test
    fun unityRatioWithZeroMakeupProducesExactPassthrough() {
        val processor = DynamicCompressorProcessor()
        processor.setTargets(
            enabled = true,
            thresholdDb = -40.0,
            ratio = 1.0,
            attackMs = 0.1,
            releaseMs = 10.0,
            kneeDb = 12.0,
            makeupGainDb = 0.0
        )
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val stereo = floatArrayOf(0.95f, -0.8f, 0.25f, 0.6f, -1.0f, 1.0f, 0.0f, -0.15f)
        val expected = stereo.copyOf()
        processor.processBlockInPlace(stereo, sampleCursor = 0, blockFrames = stereo.size / 2)

        for (i in stereo.indices) {
            assertEquals(expected[i], stereo[i], 1e-6f)
        }
        assertEquals(0.0, processor.currentGainReductionDb, 1e-9)
    }

    @Test
    fun disabledCompressorLeavesAudioUntouchedAndReportsBypassed() {
        val processor = DynamicCompressorProcessor()
        processor.setTargets(
            enabled = false,
            thresholdDb = -30.0,
            ratio = 10.0,
            attackMs = 0.1,
            releaseMs = 20.0,
            kneeDb = 0.0,
            makeupGainDb = 12.0
        )
        processor.configure(sampleRateHz = 48000, channelCount = 2)
        assertTrue(processor.isFullyBypassed())

        val buf = floatArrayOf(0.9f, -0.7f, 0.3f, 0.8f)
        val expected = buf.copyOf()
        processor.processBlockInPlace(buf, 0, 2)

        for (i in buf.indices) {
            assertEquals(expected[i], buf[i], 0.0f)
        }
        assertEquals(0.0, processor.currentGainReductionDb, 1e-9)
    }

    @Test
    fun hardKneeCompressesAboveThresholdToExpectedSteadyStateGain() {
        val processor = DynamicCompressorProcessor()
        processor.setTargets(
            enabled = true,
            thresholdDb = -20.0,
            ratio = 4.0,
            attackMs = 0.1,
            releaseMs = 10.0,
            kneeDb = 0.0,
            makeupGainDb = 0.0
        )
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        // Full-scale DC signal (0 dBFS, +20 dB above threshold) at 4:1 -> -15.0 dB gain reduction.
        val frames = 2400 // 50 ms at 48 kHz (>> 0.1 ms attack)
        val buf = FloatArray(frames * 2) { 1.0f }
        processor.processBlockInPlace(buf, 0, frames)

        val expectedGain = 10.0.pow(-15.0 / 20.0).toFloat()
        assertEquals(-15.0, processor.currentGainReductionDb, 0.05)
        assertEquals(expectedGain, buf[buf.size - 2], 0.002f)
        assertEquals(expectedGain, buf[buf.size - 1], 0.002f)
    }

    @Test
    fun softKneeStaticCurveIsAccurateAndC1ContinuousAcrossBoundaries() {
        val thresholdDb = -20.0
        val ratio = 4.0
        val kneeDb = 12.0
        val slope = (1.0 / ratio) - 1.0 // -0.75
        val halfKnee = kneeDb * 0.5 // 6.0

        // Below knee: zero reduction
        assertEquals(0.0, DynamicCompressorProcessor.computeGainReductionDb(-30.0, thresholdDb, ratio, kneeDb), 1e-9)
        assertEquals(0.0, DynamicCompressorProcessor.computeGainReductionDb(-26.0, thresholdDb, ratio, kneeDb), 1e-9)

        // At threshold midpoint: slope * W / 8
        assertEquals(
            slope * kneeDb / 8.0,
            DynamicCompressorProcessor.computeGainReductionDb(thresholdDb, thresholdDb, ratio, kneeDb),
            1e-9
        )

        // Quarter-way inside knee (x = 3.0)
        assertEquals(
            slope * 9.0 / (2.0 * kneeDb),
            DynamicCompressorProcessor.computeGainReductionDb(thresholdDb - 3.0, thresholdDb, ratio, kneeDb),
            1e-9
        )

        // Above knee: exact linear compression slope * (inputDb - thresholdDb)
        assertEquals(
            slope * halfKnee,
            DynamicCompressorProcessor.computeGainReductionDb(thresholdDb + halfKnee, thresholdDb, ratio, kneeDb),
            1e-9
        )
        assertEquals(
            slope * 20.0,
            DynamicCompressorProcessor.computeGainReductionDb(0.0, thresholdDb, ratio, kneeDb),
            1e-9
        )

        // C0 and C1 continuity across lower and upper knee boundaries
        val eps = 1e-4
        val lowerBoundary = thresholdDb - halfKnee
        val lowerAtBoundary = DynamicCompressorProcessor.computeGainReductionDb(lowerBoundary, thresholdDb, ratio, kneeDb)
        val lowerLeft = DynamicCompressorProcessor.computeGainReductionDb(lowerBoundary - eps, thresholdDb, ratio, kneeDb)
        val lowerRight = DynamicCompressorProcessor.computeGainReductionDb(lowerBoundary + eps, thresholdDb, ratio, kneeDb)
        assertEquals(lowerLeft, lowerRight, 1e-6)
        assertEquals(0.0, (lowerAtBoundary - lowerLeft) / eps, 1e-4)
        assertEquals(0.0, (lowerRight - lowerAtBoundary) / eps, 1e-4)

        val upperBoundary = thresholdDb + halfKnee
        val upperAtBoundary = DynamicCompressorProcessor.computeGainReductionDb(upperBoundary, thresholdDb, ratio, kneeDb)
        val upperLeft = DynamicCompressorProcessor.computeGainReductionDb(upperBoundary - eps, thresholdDb, ratio, kneeDb)
        val upperRight = DynamicCompressorProcessor.computeGainReductionDb(upperBoundary + eps, thresholdDb, ratio, kneeDb)
        assertEquals(upperAtBoundary, upperLeft, 1e-4)
        assertEquals(upperAtBoundary, upperRight, 1e-4)
        // Across a 2*eps span with slope=-0.75, exact C1 change is |slope|*2*eps = 1.5e-4.
        assertEquals(slope * 2.0 * eps, upperRight - upperLeft, 1e-6)
        assertEquals(slope, (upperAtBoundary - upperLeft) / eps, 1e-4)
        assertEquals(slope, (upperRight - upperAtBoundary) / eps, 1e-4)

        // Monotonicity across knee
        var prev = 0.0
        for (input in -30..0) {
            val current = DynamicCompressorProcessor.computeGainReductionDb(input.toDouble(), thresholdDb, ratio, kneeDb)
            assertTrue("GR must be monotonically non-increasing at input=$input", current <= prev + 1e-12)
            prev = current
        }

        // Non-finite inputs return 0.0 safely
        assertEquals(0.0, DynamicCompressorProcessor.computeGainReductionDb(Double.NaN, thresholdDb, ratio, kneeDb), 0.0)
        assertEquals(0.0, DynamicCompressorProcessor.computeGainReductionDb(0.0, Double.POSITIVE_INFINITY, ratio, kneeDb), 0.0)
    }

    @Test
    fun fasterAttackAppliesMoreGainReductionSoonerThanSlowAttack() {
        val fast = DynamicCompressorProcessor()
        fast.setTargets(true, thresholdDb = -20.0, ratio = 6.0, attackMs = 1.0, releaseMs = 120.0, kneeDb = 0.0, makeupGainDb = 0.0)
        fast.configure(sampleRateHz = 48000, channelCount = 2)

        val slow = DynamicCompressorProcessor()
        slow.setTargets(true, thresholdDb = -20.0, ratio = 6.0, attackMs = 50.0, releaseMs = 120.0, kneeDb = 0.0, makeupGainDb = 0.0)
        slow.configure(sampleRateHz = 48000, channelCount = 2)

        val frames = 480 // 10 ms at 48 kHz
        val fastBuf = FloatArray(frames * 2) { 0.8f }
        val slowBuf = FloatArray(frames * 2) { 0.8f }
        fast.processBlockInPlace(fastBuf, 0, frames)
        slow.processBlockInPlace(slowBuf, 0, frames)

        assertTrue(
            "Fast attack (${fast.currentGainReductionDb} dB) should reduce more than slow attack (${slow.currentGainReductionDb} dB)",
            fast.currentGainReductionDb < slow.currentGainReductionDb - 3.0
        )
    }

    @Test
    fun fasterReleaseRecoversSoonerThanSlowRelease() {
        val fast = DynamicCompressorProcessor()
        fast.setTargets(true, thresholdDb = -20.0, ratio = 6.0, attackMs = 0.1, releaseMs = 15.0, kneeDb = 0.0, makeupGainDb = 0.0)
        fast.configure(sampleRateHz = 48000, channelCount = 2)

        val slow = DynamicCompressorProcessor()
        slow.setTargets(true, thresholdDb = -20.0, ratio = 6.0, attackMs = 0.1, releaseMs = 500.0, kneeDb = 0.0, makeupGainDb = 0.0)
        slow.configure(sampleRateHz = 48000, channelCount = 2)

        // Drive both into identical deep compression with 50 ms of full-scale signal.
        val driveFrames = 2400
        fast.processBlockInPlace(FloatArray(driveFrames * 2) { 1.0f }, 0, driveFrames)
        slow.processBlockInPlace(FloatArray(driveFrames * 2) { 1.0f }, 0, driveFrames)
        assertEquals(fast.currentGainReductionDb, slow.currentGainReductionDb, 0.05)

        // Feed 40 ms of silence and compare recovery.
        val releaseFrames = 1920
        fast.processBlockInPlace(FloatArray(releaseFrames * 2) { 0.0f }, 0, releaseFrames)
        slow.processBlockInPlace(FloatArray(releaseFrames * 2) { 0.0f }, 0, releaseFrames)

        assertTrue(
            "Fast release (${fast.currentGainReductionDb} dB) should recover closer to 0 dB than slow release (${slow.currentGainReductionDb} dB)",
            fast.currentGainReductionDb > slow.currentGainReductionDb + 5.0
        )
    }

    @Test
    fun stereoLinkingAppliesIdenticalGainReductionToPreserveImage() {
        val processor = DynamicCompressorProcessor()
        processor.setTargets(
            enabled = true,
            thresholdDb = -20.0,
            ratio = 4.0,
            attackMs = 0.1,
            releaseMs = 10.0,
            kneeDb = 0.0,
            makeupGainDb = 0.0
        )
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        // Left is loud (0.9, -0.9 dBFS); Right is quiet (0.09, -20.9 dBFS — below threshold).
        val frames = 1200
        val buf = FloatArray(frames * 2) { idx -> if (idx % 2 == 0) 0.9f else 0.09f }
        processor.processBlockInPlace(buf, 0, frames)

        val outL = buf[buf.size - 2]
        val outR = buf[buf.size - 1]
        assertTrue("Quiet right channel must be ducked by loud left channel", outR < 0.09f * 0.5f)
        assertEquals(10.0f, outL / outR, 1e-4f)
    }

    @Test
    fun monoChannelCompressesCorrectly() {
        val processor = DynamicCompressorProcessor()
        processor.setTargets(
            enabled = true,
            thresholdDb = -20.0,
            ratio = 4.0,
            attackMs = 0.1,
            releaseMs = 10.0,
            kneeDb = 0.0,
            makeupGainDb = 0.0
        )
        processor.configure(sampleRateHz = 48000, channelCount = 1)

        val frames = 2400
        val mono = FloatArray(frames) { 1.0f }
        processor.processBlockInPlace(mono, 0, frames)

        val expectedGain = 10.0.pow(-15.0 / 20.0).toFloat()
        assertEquals(expectedGain, mono.last(), 0.002f)
    }

    @Test
    fun makeupGainScalesOutputAccuratelyAtUnityRatio() {
        val processor = DynamicCompressorProcessor()
        processor.setTargets(
            enabled = true,
            thresholdDb = -18.0,
            ratio = 1.0,
            attackMs = 10.0,
            releaseMs = 120.0,
            kneeDb = 6.0,
            makeupGainDb = 6.0
        )
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val buf = floatArrayOf(0.25f, -0.25f, 0.1f, 0.2f)
        val expectedScale = 10.0.pow(6.0 / 20.0).toFloat()
        val expected = FloatArray(buf.size) { i -> buf[i] * expectedScale }
        processor.processBlockInPlace(buf, 0, 2)

        for (i in buf.indices) {
            assertEquals(expected[i], buf[i], 1e-5f)
        }
    }

    @Test
    fun parameterNormalizationClampsSanitizesAndPreservesStageIndependence() {
        assertEquals(-60.0f, DynamicCompressorSpec.normalizeThresholdDb(-90.0f), 0.0f)
        assertEquals(0.0f, DynamicCompressorSpec.normalizeThresholdDb(12.0f), 0.0f)
        assertEquals(0.0f.toRawBits(), DynamicCompressorSpec.normalizeThresholdDb(-0.0f).toRawBits())
        assertEquals(DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS, DynamicCompressorSpec.normalizeThresholdDb(Float.NaN), 0.0f)

        assertEquals(1.0f, DynamicCompressorSpec.normalizeRatio(0.2f), 0.0f)
        assertEquals(20.0f, DynamicCompressorSpec.normalizeRatio(50.0f), 0.0f)
        assertEquals(DynamicCompressorSpec.DEFAULT_RATIO, DynamicCompressorSpec.normalizeRatio(Float.POSITIVE_INFINITY), 0.0f)

        assertEquals(0.1f, DynamicCompressorSpec.normalizeAttackMs(0.01f), 0.0f)
        assertEquals(100.0f, DynamicCompressorSpec.normalizeAttackMs(500.0f), 0.0f)
        assertEquals(DynamicCompressorSpec.DEFAULT_ATTACK_MS, DynamicCompressorSpec.normalizeAttackMs(Float.NaN), 0.0f)

        assertEquals(10.0f, DynamicCompressorSpec.normalizeReleaseMs(1.0f), 0.0f)
        assertEquals(1000.0f, DynamicCompressorSpec.normalizeReleaseMs(5000.0f), 0.0f)
        assertEquals(DynamicCompressorSpec.DEFAULT_RELEASE_MS, DynamicCompressorSpec.normalizeReleaseMs(Float.NEGATIVE_INFINITY), 0.0f)

        assertEquals(0.0f.toRawBits(), DynamicCompressorSpec.normalizeKneeDb(-0.0f).toRawBits())
        assertEquals(24.0f, DynamicCompressorSpec.normalizeKneeDb(40.0f), 0.0f)

        assertEquals(0.0f.toRawBits(), DynamicCompressorSpec.normalizeMakeupGainDb(-5.0f).toRawBits())
        assertEquals(18.0f, DynamicCompressorSpec.normalizeMakeupGainDb(30.0f), 0.0f)

        val base = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            limiterEnabled = false,
            activePresetName = EqualizerPresets.BASS_BOOST_NAME,
            preampDb = EqualizerPresets.BASS_BOOST.preampDb,
            bandsDb = EqualizerPresets.BASS_BOOST.bandsDb,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.4f
        )
        var s = AudioProcessingOperations.setCompressorEnabled(base, true, 10L)
        s = AudioProcessingOperations.setCompressorThresholdDb(s, -24.0f, 11L)
        s = AudioProcessingOperations.setCompressorRatio(s, 4.5f, 12L)
        s = AudioProcessingOperations.setCompressorAttackMs(s, 5.0f, 13L)
        s = AudioProcessingOperations.setCompressorReleaseMs(s, 200.0f, 14L)
        s = AudioProcessingOperations.setCompressorKneeDb(s, 9.0f, 15L)
        s = AudioProcessingOperations.setCompressorMakeupGainDb(s, 3.5f, 16L)

        assertTrue(s.eqEnabled)
        assertFalse(s.limiterEnabled)
        assertTrue(s.spatialStereoEnabled)
        assertEquals(1.4f, s.spatialStereoWidth, 0.0f)
        assertEquals(EqualizerPresets.BASS_BOOST_NAME, s.activePresetName)
        assertFalse(DynamicCompressorSpec.isAtDefaultParameters(s))

        val reset = AudioProcessingOperations.resetCompressorDefaults(s, 20L)
        assertTrue(reset.compressorEnabled)
        assertTrue(DynamicCompressorSpec.isAtDefaultParameters(reset))
        assertEquals(1.4f, reset.spatialStereoWidth, 0.0f)
        assertEquals(EqualizerPresets.BASS_BOOST.bandsDb, reset.bandsDb)
    }

    @Test
    fun nonFiniteInputsNeverCorruptEnvelopeOrOutput() {
        val processor = DynamicCompressorProcessor()
        processor.setTargets(true, -20.0, 6.0, 1.0, 50.0, 6.0, 3.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val buf = floatArrayOf(
            0.9f, -0.9f,
            Float.NaN, 0.5f,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            0.4f, -0.4f
        )
        processor.processBlockInPlace(buf, 0, buf.size / 2)

        for (sample in buf) {
            assertTrue("Expected finite output, got $sample", sample.isFinite())
        }
        assertTrue(processor.currentGainReductionDb.isFinite())
        assertTrue(processor.currentGainReductionDb <= 0.0)
    }

    @Test
    fun remainsNumericallyStableAcrossCommonSampleRates() {
        val sampleRates = listOf(44100, 48000, 96000)
        for (sr in sampleRates) {
            val processor = DynamicCompressorProcessor()
            processor.setTargets(true, -18.0, 4.0, 5.0, 100.0, 6.0, 2.0)
            processor.configure(sampleRateHz = sr, channelCount = 2)

            val blockFrames = 32
            val block = FloatArray(blockFrames * 2)
            repeat(50) { blockIndex ->
                for (f in 0 until blockFrames) {
                    val sampleIdx = blockIndex * blockFrames + f
                    val v = 0.85f * sin(2.0 * PI * 440.0 * sampleIdx / sr.toDouble()).toFloat()
                    block[f * 2] = v
                    block[f * 2 + 1] = -v * 0.7f
                }
                processor.processBlockInPlace(block, 0, blockFrames)
                for (sample in block) {
                    assertTrue("Non-finite output at sr=$sr", sample.isFinite())
                    assertTrue("Unexpected explosion at sr=$sr: $sample", abs(sample) <= 2.0f)
                }
            }
            assertTrue("Expected active gain reduction at sr=$sr", processor.currentGainReductionDb < -0.5)
        }
    }

    @Test
    fun liveParameterAndBypassChangesRampSmoothly() {
        val processor = DynamicCompressorProcessor(controlBlockFrames = 32, smoothingTauSeconds = 0.010)
        processor.setTargets(true, thresholdDb = -18.0, ratio = 1.0, attackMs = 10.0, releaseMs = 120.0, kneeDb = 6.0, makeupGainDb = 0.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        processor.setTargets(true, thresholdDb = -30.0, ratio = 4.0, attackMs = 10.0, releaseMs = 120.0, kneeDb = 6.0, makeupGainDb = 6.0)
        val firstBlock = FloatArray(64) { 0.25f }
        processor.processBlockInPlace(firstBlock, 0, 32)

        assertTrue(processor.smoothedMakeupGainDb > 0.0 && processor.smoothedMakeupGainDb < 6.0)
        assertTrue(processor.smoothedThresholdDb < -18.0 && processor.smoothedThresholdDb > -30.0)
        assertTrue(processor.smoothedRatio > 1.0 && processor.smoothedRatio < 4.0)

        // Toggling off ramps mix smoothly rather than jumping straight to 0.0.
        processor.setTargets(false, thresholdDb = -30.0, ratio = 4.0, attackMs = 10.0, releaseMs = 120.0, kneeDb = 6.0, makeupGainDb = 6.0)
        processor.processBlockInPlace(FloatArray(64) { 0.25f }, 0, 32)
        assertTrue(processor.smoothedMix > 0.0 && processor.smoothedMix < 1.0)
    }

    @Test
    fun resetAndFlushClearEnvelopeAndSnapSmoothedParameters() {
        val processor = DynamicCompressorProcessor(controlBlockFrames = 32, smoothingTauSeconds = 0.010)
        processor.setTargets(true, thresholdDb = -24.0, ratio = 8.0, attackMs = 0.1, releaseMs = 500.0, kneeDb = 0.0, makeupGainDb = 0.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        processor.processBlockInPlace(FloatArray(2048) { 1.0f }, 0, 1024)
        assertTrue(processor.currentGainReductionDb < -10.0)

        processor.setTargets(true, thresholdDb = -12.0, ratio = 3.0, attackMs = 2.0, releaseMs = 80.0, kneeDb = 4.0, makeupGainDb = 4.0)
        processor.flush()
        assertEquals(0.0, processor.currentGainReductionDb, 1e-9)
        assertEquals(-12.0, processor.smoothedThresholdDb, 1e-9)
        assertEquals(3.0, processor.smoothedRatio, 1e-9)
        assertEquals(4.0, processor.smoothedMakeupGainDb, 1e-9)

        processor.processBlockInPlace(FloatArray(2048) { 1.0f }, 0, 1024)
        assertTrue(processor.currentGainReductionDb < -1.0)
        processor.setTargets(false, thresholdDb = -10.0, ratio = 2.0, attackMs = 5.0, releaseMs = 100.0, kneeDb = 6.0, makeupGainDb = 0.0)
        processor.reset()
        assertEquals(0.0, processor.currentGainReductionDb, 1e-9)
        assertEquals(0.0, processor.smoothedMix, 1e-9)
        assertEquals(-10.0, processor.smoothedThresholdDb, 1e-9)
    }

    @Test
    fun codecPersistsCompressorFieldsAndDecodesLegacyAndSpatialEraV1Payloads() {
        val fullState = AudioProcessingState(
            eqEnabled = true,
            limiterEnabled = true,
            activePresetName = EqualizerPresets.STUDIO_NAME,
            preampDb = EqualizerPresets.STUDIO.preampDb,
            bandsDb = EqualizerPresets.STUDIO.bandsDb,
            savedCustomSettings = null,
            updatedAtEpochMs = 555000L,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.55f,
            compressorEnabled = true,
            compressorThresholdDb = -22.5f,
            compressorRatio = 3.5f,
            compressorAttackMs = 4.2f,
            compressorReleaseMs = 180.0f,
            compressorKneeDb = 8.0f,
            compressorMakeupGainDb = 3.5f
        )
        val encoded = AudioProcessingCodec.encode(fullState)
        assertEquals(fullState, AudioProcessingCodec.decode(encoded))

        // Legacy v1 payload (ends after updatedAtEpochMs)
        val legacyV1 = buildString {
            appendField("1")
            appendField("true")
            appendField("false")
            appendField(EqualizerPresets.VOCAL_NAME)
            appendField(EqualizerPresets.VOCAL.preampDb.toString())
            appendField("12")
            for (g in EqualizerPresets.VOCAL.bandsDb) appendField(g.toString())
            append("N;")
            appendField("100")
        }
        val decodedLegacy = AudioProcessingCodec.decode(legacyV1)
        assertNotNull(decodedLegacy)
        assertFalse(decodedLegacy!!.spatialStereoEnabled)
        assertEquals(SpatialStereoSpec.DEFAULT_WIDTH, decodedLegacy.spatialStereoWidth, 0.0f)
        assertFalse(decodedLegacy.compressorEnabled)
        assertTrue(DynamicCompressorSpec.isAtDefaultParameters(decodedLegacy))

        // Spatial-era v1 payload (ends after spatialStereoWidth)
        val spatialEraV1 = legacyV1 + "S4:true;S4:1.35;"
        val decodedSpatialEra = AudioProcessingCodec.decode(spatialEraV1)
        assertNotNull(decodedSpatialEra)
        assertTrue(decodedSpatialEra!!.spatialStereoEnabled)
        assertEquals(1.35f, decodedSpatialEra.spatialStereoWidth, 0.0f)
        assertFalse(decodedSpatialEra.compressorEnabled)
        assertTrue(DynamicCompressorSpec.isAtDefaultParameters(decodedSpatialEra))

        // Reject partial/corrupt compressor tails and trailing garbage
        assertNull(AudioProcessingCodec.decode(spatialEraV1 + "S4:true;"))
        assertNull(AudioProcessingCodec.decode(spatialEraV1 + "S4:true;S3:NaN;S3:2.0;S4:10.0;S5:120.0;S3:6.0;S3:0.0;"))
        assertNull(AudioProcessingCodec.decode(spatialEraV1 + "S3:yes;S5:-18.0;S3:2.0;S4:10.0;S5:120.0;S3:6.0;S3:0.0;"))
        assertNull(AudioProcessingCodec.decode(encoded + "S1:x;"))

        // AudioProcessingStore avoids redundant writes
        val backing = InMemoryKeyValueStore()
        val store = AudioProcessingStore(backing)
        assertTrue(store.save(fullState))
        assertEquals(1, backing.putCount)
        assertFalse(store.save(fullState))
        assertEquals(1, backing.putCount)
        assertEquals(fullState, store.load())
    }

    @Test
    fun equalizerDspEngineRunsFullFourStagePipelineIndependentlyAndRespectsLimiterCeiling() {
        // Case 1: EQ bypassed, Spatial off, Compressor active, Limiter off
        val engine = EqualizerDspEngine()
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = false,
                limiterEnabled = false,
                spatialStereoEnabled = false,
                compressorEnabled = true,
                compressorThresholdDb = -20.0f,
                compressorRatio = 4.0f,
                compressorAttackMs = 0.1f,
                compressorReleaseMs = 10.0f,
                compressorKneeDb = 0.0f,
                compressorMakeupGainDb = 0.0f
            )
        )
        assertTrue(engine.configure(sampleRateHz = 48000, channelCount = 2))
        val frames = 2400
        val buf = FloatArray(frames * 2) { 1.0f }
        assertTrue(engine.processInterleavedFloat(buf, frameCount = frames))
        val expectedGain = 10.0.pow(-15.0 / 20.0).toFloat()
        assertEquals(expectedGain, buf[buf.size - 2], 0.002f)
        assertEquals(expectedGain, buf[buf.size - 1], 0.002f)

        // Case 2: All 4 stages active: EQ (+6 dB) -> Spatial (width 0.0 mono) -> Compressor (+18 dB makeup) -> SoftKneeLimiter
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                preampDb = 6.0f,
                spatialStereoEnabled = true,
                spatialStereoWidth = 0.0f,
                compressorEnabled = true,
                compressorThresholdDb = -18.0f,
                compressorRatio = 2.0f,
                compressorAttackMs = 0.1f,
                compressorReleaseMs = 10.0f,
                compressorKneeDb = 0.0f,
                compressorMakeupGainDb = 18.0f,
                limiterEnabled = true
            )
        )
        engine.reset()
        val hotStereo = floatArrayOf(0.9f, 0.3f, -0.9f, -0.3f, 0.8f, 0.6f, -0.8f, -0.6f)
        assertTrue(engine.processInterleavedFloat(hotStereo, frameCount = 4))
        val ceiling = SoftKneeLimiter.CEILING_LINEAR.toFloat()
        for (f in 0 until 4) {
            val l = hotStereo[f * 2]
            val r = hotStereo[f * 2 + 1]
            assertEquals("Spatial mono fold-down must keep L == R", l, r, 1e-5f)
            assertTrue("Limiter ceiling exceeded: $l", abs(l) <= ceiling + 1e-5f)
        }
    }

    @Test
    fun uiMathSnapsFormatsAndRoundTripsLogarithmicTimeSliders() {
        assertEquals(-18.0f, CompressorUiMath.snapToStep(-18.2f, -60f, 0f, 0.5f, -18f), 1e-5f)
        assertEquals(0.0f.toRawBits(), CompressorUiMath.snapToStep(-0.1f, -60f, 0f, 0.5f, -18f).toRawBits())
        assertEquals(20.0f, CompressorUiMath.snapToStep(25.0f, 1f, 20f, 0.5f, 2f), 0.0f)
        assertEquals(-18.0f, CompressorUiMath.snapToStep(Float.NaN, -60f, 0f, 0.5f, -18f), 0.0f)

        assertEquals(0.1f, CompressorUiMath.fractionToAttackMs(CompressorUiMath.attackMsToFraction(0.1f)), 0.01f)
        assertEquals(10.0f, CompressorUiMath.fractionToAttackMs(CompressorUiMath.attackMsToFraction(10.0f)), 0.2f)
        assertEquals(100.0f, CompressorUiMath.fractionToAttackMs(CompressorUiMath.attackMsToFraction(100.0f)), 0.1f)

        assertEquals(10.0f, CompressorUiMath.fractionToReleaseMs(CompressorUiMath.releaseMsToFraction(10.0f)), 0.1f)
        assertEquals(120.0f, CompressorUiMath.fractionToReleaseMs(CompressorUiMath.releaseMsToFraction(120.0f)), 1.0f)
        assertEquals(1000.0f, CompressorUiMath.fractionToReleaseMs(CompressorUiMath.releaseMsToFraction(1000.0f)), 1.0f)

        assertEquals("\u221218.0 dBFS", CompressorUiMath.formatDb(-18.0f))
        assertEquals("0.0 dBFS", CompressorUiMath.formatDb(0.0f))
        assertEquals("2.0:1", CompressorUiMath.formatRatio(2.0f))
        assertEquals("0.5 ms", CompressorUiMath.formatMs(0.5f))
        assertEquals("10 ms", CompressorUiMath.formatMs(10.0f))
        assertEquals("120 ms", CompressorUiMath.formatMs(120.0f))
        assertEquals("0.0 dB (Hard)", CompressorUiMath.formatKneeDb(0.0f))
        assertEquals("6.0 dB", CompressorUiMath.formatKneeDb(6.0f))
        assertEquals("0.0 dB", CompressorUiMath.formatMakeupDb(0.0f))
        assertEquals("+3.5 dB", CompressorUiMath.formatMakeupDb(3.5f))
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }
}
