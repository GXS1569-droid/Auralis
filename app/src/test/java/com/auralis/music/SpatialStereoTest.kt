package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingCodec
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.SoftKneeLimiter
import com.auralis.music.audio.dsp.SpatialStereoProcessor
import com.auralis.music.audio.dsp.SpatialStereoSpec
import com.auralis.music.playback.KeyValueStore
import com.auralis.music.ui.screens.SpatialStereoUiMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for Stage 3 Task 6B.1:
 * - [SpatialStereoProcessor] Mid/Side DSP math, mono compatibility, stability, smoothing, reset/flush
 * - [SpatialStereoSpec] normalization and [AudioProcessingOperations] stage independence
 * - [AudioProcessingCodec] / [AudioProcessingStore] persistence and v1 backward compatibility
 * - [EqualizerDspEngine] EQ -> Spatial Stereo -> SoftKneeLimiter integration
 * - [SpatialStereoUiMath] snapping and formatting helpers
 */
class SpatialStereoTest {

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
    fun neutralWidthProducesExactStereoAndMonoPassthrough() {
        val processor = SpatialStereoProcessor()
        processor.setTargets(enabled = true, width = 1.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val stereo = floatArrayOf(0.8f, -0.3f, -0.5f, 0.25f, 0.0f, 0.9f, -0.95f, -0.1f)
        val expected = stereo.copyOf()
        processor.processBlockInPlace(stereo, sampleCursor = 0, blockFrames = stereo.size / 2)

        for (i in stereo.indices) {
            assertEquals(expected[i], stereo[i], 0.0f)
        }

        processor.configure(sampleRateHz = 48000, channelCount = 1)
        val mono = floatArrayOf(0.6f, -0.4f, 0.2f, -0.8f)
        val expectedMono = mono.copyOf()
        processor.processBlockInPlace(mono, sampleCursor = 0, blockFrames = mono.size)
        for (i in mono.indices) {
            assertEquals(expectedMono[i], mono[i], 0.0f)
        }
    }

    @Test
    fun zeroWidthFoldsStereoDownToExactMono() {
        val processor = SpatialStereoProcessor()
        processor.setTargets(enabled = true, width = 0.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val stereo = floatArrayOf(0.8f, 0.2f, -0.6f, 0.4f, 1.0f, -1.0f)
        val expectedMono = floatArrayOf(0.5f, -0.1f, 0.0f)
        processor.processBlockInPlace(stereo, sampleCursor = 0, blockFrames = 3)

        for (frame in 0 until 3) {
            val l = stereo[frame * 2]
            val r = stereo[frame * 2 + 1]
            assertEquals(expectedMono[frame], l, 1e-6f)
            assertEquals(expectedMono[frame], r, 1e-6f)
        }
    }

    @Test
    fun monoSumRemainsInPhaseAndScaledAcrossAllWidths() {
        val widths = listOf(0.0, 0.5, 1.0, 1.5, 2.0)
        for (width in widths) {
            val processor = SpatialStereoProcessor()
            processor.setTargets(enabled = true, width = width)
            processor.configure(sampleRateHz = 48000, channelCount = 2)

            val input = floatArrayOf(0.75f, 0.15f, -0.4f, 0.8f, 0.6f, 0.6f)
            val original = input.copyOf()
            processor.processBlockInPlace(input, sampleCursor = 0, blockFrames = 3)

            val mGain = SpatialStereoProcessor.midGainForWidth(width)
            for (frame in 0 until 3) {
                val origMid = 0.5 * (original[frame * 2] + original[frame * 2 + 1])
                val outMid = 0.5 * (input[frame * 2] + input[frame * 2 + 1])
                assertEquals(origMid * mGain, outMid, 1e-6)
            }
        }
    }

    @Test
    fun stereoWidthNarrowsAndWidensSideToMidRatioCleanly() {
        val baseL = 0.8f
        val baseR = 0.2f
        val baseRatio = abs(baseL - baseR) / abs(baseL + baseR)

        fun ratioForWidth(width: Double): Double {
            val processor = SpatialStereoProcessor()
            processor.setTargets(enabled = true, width = width)
            processor.configure(sampleRateHz = 48000, channelCount = 2)
            val buf = floatArrayOf(baseL, baseR)
            processor.processBlockInPlace(buf, 0, 1)
            val mid = abs(buf[0] + buf[1]).toDouble()
            val side = abs(buf[0] - buf[1]).toDouble()
            return side / mid
        }

        val narrow = ratioForWidth(0.5)
        val neutral = ratioForWidth(1.0)
        val wide15 = ratioForWidth(1.5)
        val wide20 = ratioForWidth(2.0)

        assertTrue(narrow < neutral)
        assertEquals(baseRatio.toDouble(), neutral, 1e-5)
        assertTrue(wide15 > neutral)
        assertTrue(wide20 > wide15)
        assertEquals(baseRatio * 2.0, wide20, 1e-5)
    }

    @Test
    fun monoStreamPassesThroughUnchangedEvenWhenWideningEnabled() {
        val engine = EqualizerDspEngine()
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = false,
                limiterEnabled = false,
                spatialStereoEnabled = true,
                spatialStereoWidth = 2.0f
            )
        )
        assertTrue(engine.configure(sampleRateHz = 48000, channelCount = 1))

        val mono = FloatArray(128) { i -> 0.5f * sin(2.0 * PI * 440.0 * i / 48000.0).toFloat() }
        val expected = mono.copyOf()
        assertTrue(engine.processInterleavedFloat(mono, frameCount = mono.size))

        for (i in mono.indices) {
            assertEquals(expected[i], mono[i], 0.0f)
        }
    }

    @Test
    fun parameterNormalizationClampsAndHandlesNonFiniteAndNegativeZero() {
        assertEquals(0.0f, SpatialStereoSpec.normalizeWidth(-0.5f), 0.0f)
        assertEquals(0.0f.toRawBits(), SpatialStereoSpec.normalizeWidth(-0.0f).toRawBits())
        assertEquals(2.0f, SpatialStereoSpec.normalizeWidth(3.7f), 0.0f)
        assertEquals(1.0f, SpatialStereoSpec.normalizeWidth(Float.NaN), 0.0f)
        assertEquals(1.0f, SpatialStereoSpec.normalizeWidth(Float.POSITIVE_INFINITY), 0.0f)
        assertEquals(1.0f, SpatialStereoSpec.normalizeWidth(Float.NEGATIVE_INFINITY), 0.0f)

        assertNull(SpatialStereoSpec.validateWidthOrNull(Float.NaN))
        assertNull(SpatialStereoSpec.validateWidthOrNull(Float.POSITIVE_INFINITY))
        assertEquals(2.0f, SpatialStereoSpec.validateWidthOrNull(4.0f))

        val state = AudioProcessingOperations.setSpatialStereoWidth(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                activePresetName = EqualizerPresets.VOCAL_NAME,
                preampDb = EqualizerPresets.VOCAL.preampDb,
                bandsDb = EqualizerPresets.VOCAL.bandsDb
            ),
            width = 1.6f,
            nowEpochMs = 42L
        )
        assertEquals(1.6f, state.spatialStereoWidth, 0.0f)
        assertFalse(state.spatialStereoEnabled)
        assertTrue(state.eqEnabled)
        assertFalse(state.limiterEnabled)
        assertEquals(EqualizerPresets.VOCAL_NAME, state.activePresetName)

        val enabled = AudioProcessingOperations.setSpatialStereoEnabled(state, true, 50L)
        assertTrue(enabled.spatialStereoEnabled)
        assertEquals(1.6f, enabled.spatialStereoWidth, 0.0f)

        val reset = AudioProcessingOperations.resetSpatialStereoWidth(enabled, 60L)
        assertTrue(reset.spatialStereoEnabled)
        assertEquals(1.0f, reset.spatialStereoWidth, 0.0f)
        assertEquals(EqualizerPresets.VOCAL.bandsDb, reset.bandsDb)
    }

    @Test
    fun disabledStateLeavesStereoAudioUntouched() {
        val processor = SpatialStereoProcessor()
        processor.setTargets(enabled = false, width = 2.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)
        assertTrue(processor.isFullyBypassed())

        val buf = floatArrayOf(0.9f, -0.7f, 0.3f, 0.8f, -0.2f, -0.9f)
        val expected = buf.copyOf()
        processor.processBlockInPlace(buf, 0, 3)

        for (i in buf.indices) {
            assertEquals(expected[i], buf[i], 0.0f)
        }
    }

    @Test
    fun extremeAndNonFiniteInputsNeverClipOrProduceNonFiniteOutputs() {
        val widths = listOf(0.0, 0.5, 1.0, 1.5, 2.0)
        val cases = floatArrayOf(
            1.0f, 0.0f,     // hard-panned left
            0.0f, -1.0f,    // hard-panned right
            1.0f, -1.0f,    // full-scale anti-phase
            1.0f, 1.0f,     // full-scale mono
            -1.0f, -1.0f,   // negative full-scale mono
            Float.NaN, 0.5f,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY
        )

        for (width in widths) {
            val processor = SpatialStereoProcessor()
            processor.setTargets(enabled = true, width = width)
            processor.configure(sampleRateHz = 48000, channelCount = 2)

            val buf = cases.copyOf()
            processor.processBlockInPlace(buf, 0, buf.size / 2)

            for (sample in buf) {
                assertTrue("Output must be finite for width=$width", sample.isFinite())
                assertTrue("Output must not exceed unity for width=$width: $sample", abs(sample) <= 1.0f + 1e-6f)
            }
        }
    }

    @Test
    fun midStreamWidthAndEnableTransitionsRampSmoothly() {
        val processor = SpatialStereoProcessor(controlBlockFrames = 32, smoothingTauSeconds = 0.010)
        processor.setTargets(enabled = true, width = 1.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        processor.setTargets(enabled = true, width = 2.0)
        val frame = floatArrayOf(0.6f, 0.6f) // pure mono: output L == R == 0.6 * mGain
        val firstBlock = FloatArray(64) { if (it % 2 == 0) 0.6f else 0.6f }
        processor.processBlockInPlace(firstBlock, 0, 32)

        // First frame must be close to neutral (0.6), not jumped instantly to 0.3
        assertTrue(firstBlock[0] > 0.55f)
        // End of block must have started ramping toward 0.3
        assertTrue(firstBlock[62] < firstBlock[0])

        // After enough blocks (~100 ms), width converges cleanly to 2.0 (mono amplitude 0.3)
        val settle = FloatArray(9600) { frame[it % 2] }
        repeat(150) { block ->
            processor.processBlockInPlace(settle, block * 64, 32)
        }
        assertEquals(2.0, processor.smoothedWidth, 0.01)
        assertEquals(0.3f, settle[settle.size - 2], 0.01f)

        // Toggling off ramps mix smoothly toward 0.0
        processor.setTargets(enabled = false, width = 2.0)
        val fadeOff = FloatArray(64) { 0.6f }
        processor.processBlockInPlace(fadeOff, 0, 32)
        assertTrue(processor.smoothedMix < 1.0 && processor.smoothedMix > 0.0)
    }

    @Test
    fun resetAndFlushSnapSmoothingToTargetsWhilePreservingSettings() {
        val processor = SpatialStereoProcessor(controlBlockFrames = 32, smoothingTauSeconds = 0.010)
        processor.setTargets(enabled = true, width = 1.0)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        processor.setTargets(enabled = true, width = 0.0)
        assertEquals(1.0, processor.smoothedWidth, 1e-9)

        processor.flush()
        assertEquals(0.0, processor.smoothedWidth, 1e-9)
        assertEquals(1.0, processor.smoothedMix, 1e-9)

        processor.setTargets(enabled = false, width = 1.8)
        processor.reset()
        assertEquals(1.8, processor.smoothedWidth, 1e-9)
        assertEquals(0.0, processor.smoothedMix, 1e-9)
    }

    @Test
    fun codecPersistsSpatialFieldsAndDecodesLegacyV1PayloadsBackwardCompatibly() {
        val spatialState = AudioProcessingState(
            eqEnabled = true,
            limiterEnabled = false,
            activePresetName = EqualizerPresets.STUDIO_NAME,
            preampDb = EqualizerPresets.STUDIO.preampDb,
            bandsDb = EqualizerPresets.STUDIO.bandsDb,
            savedCustomSettings = null,
            updatedAtEpochMs = 123456L,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.65f
        )
        val encoded = AudioProcessingCodec.encode(spatialState)
        assertEquals(spatialState, AudioProcessingCodec.decode(encoded))

        // Build legacy v1 payload lacking the two trailing Spatial Stereo fields
        val legacyV1 = buildString {
            appendField("1")
            appendField("true")
            appendField("true")
            appendField(EqualizerPresets.ACOUSTIC_NAME)
            appendField(EqualizerPresets.ACOUSTIC.preampDb.toString())
            appendField("12")
            for (g in EqualizerPresets.ACOUSTIC.bandsDb) appendField(g.toString())
            append("N;")
            appendField("999")
        }
        val decodedLegacy = AudioProcessingCodec.decode(legacyV1)
        assertNotNull(decodedLegacy)
        assertFalse(decodedLegacy!!.spatialStereoEnabled)
        assertEquals(SpatialStereoSpec.DEFAULT_WIDTH, decodedLegacy.spatialStereoWidth, 0.0f)
        assertEquals(EqualizerPresets.ACOUSTIC_NAME, decodedLegacy.activePresetName)
        assertEquals(999L, decodedLegacy.updatedAtEpochMs)

        // Reject partial spatial tail (only boolean present) and non-finite width
        assertNull(AudioProcessingCodec.decode(legacyV1 + "S4:true;"))
        assertNull(AudioProcessingCodec.decode(legacyV1 + "S4:true;S3:NaN;"))
        assertNull(AudioProcessingCodec.decode(legacyV1 + "S5:maybe;S3:1.0;"))
        assertNull(AudioProcessingCodec.decode(encoded + "S1:x;"))

        val backing = InMemoryKeyValueStore()
        val store = AudioProcessingStore(backing)
        assertTrue(store.save(spatialState))
        assertEquals(1, backing.putCount)
        assertFalse(store.save(spatialState))
        assertEquals(1, backing.putCount)
        assertEquals(spatialState, store.load())
    }

    @Test
    fun equalizerDspEngineProcessesSpatialStereoIndependentlyOfEqBypassAndLimiter() {
        // Case 1: EQ bypassed, Spatial Stereo enabled (mono fold-down), Limiter off
        val engine = EqualizerDspEngine()
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = false,
                limiterEnabled = false,
                preampDb = -6.0f,
                bandsDb = List(12) { 6.0f },
                spatialStereoEnabled = true,
                spatialStereoWidth = 0.0f
            )
        )
        assertTrue(engine.configure(sampleRateHz = 48000, channelCount = 2))
        val stereoBypassEq = floatArrayOf(0.8f, 0.2f, -0.6f, 0.4f)
        assertTrue(engine.processInterleavedFloat(stereoBypassEq, frameCount = 2))
        assertEquals(0.5f, stereoBypassEq[0], 1e-5f)
        assertEquals(0.5f, stereoBypassEq[1], 1e-5f)
        assertEquals(-0.1f, stereoBypassEq[2], 1e-5f)
        assertEquals(-0.1f, stereoBypassEq[3], 1e-5f)

        // Case 2: EQ active (+6 dB preamp), Spatial Stereo enabled (width 0.0), Limiter active
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = true,
                preampDb = 6.0f,
                spatialStereoEnabled = true,
                spatialStereoWidth = 0.0f
            )
        )
        engine.reset()
        val hotStereo = floatArrayOf(0.9f, 0.7f, -0.9f, -0.7f)
        assertTrue(engine.processInterleavedFloat(hotStereo, frameCount = 2))
        val ceiling = SoftKneeLimiter.CEILING_LINEAR.toFloat()
        assertEquals(hotStereo[0], hotStereo[1], 1e-5f)
        assertTrue(abs(hotStereo[0]) <= ceiling + 1e-5f)
        assertTrue(abs(hotStereo[2]) <= ceiling + 1e-5f)
    }

    @Test
    fun uiMathSnapsFormatsAndIdentifiesNeutralWidthAccurately() {
        assertEquals(1.0f, SpatialStereoUiMath.snapWidthToStep(1.01f), 1e-5f)
        assertEquals(0.0f, SpatialStereoUiMath.snapWidthToStep(-0.2f), 0.0f)
        assertEquals(2.0f, SpatialStereoUiMath.snapWidthToStep(2.5f), 0.0f)
        assertEquals(1.0f, SpatialStereoUiMath.snapWidthToStep(Float.NaN), 0.0f)
        assertEquals(1.35f, SpatialStereoUiMath.snapWidthToStep(1.34f), 1e-5f)

        assertTrue(SpatialStereoUiMath.isNeutralWidth(1.0f))
        assertFalse(SpatialStereoUiMath.isNeutralWidth(1.05f))

        assertEquals("0% (Mono)", SpatialStereoUiMath.formatWidthPercent(0.0f))
        assertEquals("100% (Neutral)", SpatialStereoUiMath.formatWidthPercent(1.0f))
        assertEquals("150%", SpatialStereoUiMath.formatWidthPercent(1.5f))

        assertEquals("0 percent, mono fold-down", SpatialStereoUiMath.accessibilityLabel(0.0f))
        assertEquals("100 percent, neutral stereo", SpatialStereoUiMath.accessibilityLabel(1.0f))
        assertEquals("60 percent, narrowed stereo", SpatialStereoUiMath.accessibilityLabel(0.6f))
        assertEquals("175 percent, widened stereo", SpatialStereoUiMath.accessibilityLabel(1.75f))
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }
}
