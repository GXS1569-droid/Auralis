package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingCodec
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.DynamicCompressorSpec
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.RoomReverbProcessor
import com.auralis.music.audio.dsp.RoomReverbSpec
import com.auralis.music.audio.dsp.SoftKneeLimiter
import com.auralis.music.audio.dsp.SpatialStereoSpec
import com.auralis.music.playback.KeyValueStore
import com.auralis.music.ui.screens.RoomReverbUiMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Stage 3 Task 6B.3 (Parts 1 & 2):
 * - [RoomReverbProcessor] DSP behavior: bypass, dry-only, wet tail generation, room-size decay,
 *   damping attenuation, stereo width decorrelation, mono handling, stability, sample-rate reuse,
 *   smoothing, reset/flush, and non-finite input safety.
 * - [RoomReverbSpec] normalization and [AudioProcessingOperations] stage independence.
 * - [AudioProcessingCodec] / [AudioProcessingStore] persistence and 4-way v1 backward compatibility.
 * - [EqualizerDspEngine] 5-stage pipeline integration (EQ -> Spatial Stereo -> Compressor -> Reverb -> Limiter).
 * - [RoomReverbUiMath] snapping and formatting helpers.
 */
class RoomReverbTest {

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
    fun disabledReverbLeavesAudioUntouchedAndReportsBypassed() {
        val processor = RoomReverbProcessor()
        processor.setTargets(
            enabled = false,
            roomSize = 0.9,
            damping = 0.1,
            wetLevel = 1.0,
            dryLevel = 0.0,
            stereoWidth = 1.0
        )
        processor.configure(sampleRateHz = 48000, channelCount = 2)
        assertTrue(processor.isFullyBypassed())

        val buf = floatArrayOf(0.8f, -0.6f, 0.3f, 0.7f, -0.2f, -0.9f)
        val expected = buf.copyOf()
        processor.processBlockInPlace(buf, 0, 3)

        for (i in buf.indices) {
            assertEquals(expected[i], buf[i], 0.0f)
        }
    }

    @Test
    fun dryOnlyConfigurationPassesDrySignalThroughAccurately() {
        val processor = RoomReverbProcessor()
        processor.setTargets(
            enabled = true,
            roomSize = 0.7,
            damping = 0.3,
            wetLevel = 0.0,
            dryLevel = 1.0,
            stereoWidth = 0.85
        )
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val buf = floatArrayOf(0.9f, -0.4f, 0.25f, 0.5f, -0.75f, 0.1f)
        val expected = buf.copyOf()
        processor.processBlockInPlace(buf, 0, 3)

        for (i in buf.indices) {
            assertEquals(expected[i], buf[i], 1e-6f)
        }

        // Verify dry scaling at 0.5
        processor.setTargets(true, 0.7, 0.3, 0.0, 0.5, 0.85)
        processor.reset()
        val halfBuf = floatArrayOf(0.8f, -0.4f)
        processor.processBlockInPlace(halfBuf, 0, 1)
        assertEquals(0.4f, halfBuf[0], 1e-6f)
        assertEquals(-0.2f, halfBuf[1], 1e-6f)
    }

    @Test
    fun wetSignalGeneratesNonZeroDecayTailAfterImpulse() {
        val processor = RoomReverbProcessor()
        processor.setTargets(true, roomSize = 0.6, damping = 0.3, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 0.85)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val frames = 9600 // 200 ms at 48 kHz
        val buf = FloatArray(frames * 2)
        buf[0] = 1.0f
        buf[1] = 1.0f
        processor.processBlockInPlace(buf, 0, frames)

        val tailRms = rms(buf, startFrame = 1200, endFrame = frames, channels = 2)
        assertTrue("Expected finite non-zero reverb tail RMS, got $tailRms", tailRms.isFinite() && tailRms > 1e-3)
    }

    @Test
    fun largerRoomSizeProducesLongerDecayTailThanSmallerRoom() {
        val frames = 24000 // 500 ms at 48 kHz

        val small = RoomReverbProcessor()
        small.setTargets(true, roomSize = 0.1, damping = 0.3, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 0.85)
        small.configure(sampleRateHz = 48000, channelCount = 2)
        val smallBuf = FloatArray(frames * 2)
        smallBuf[0] = 1.0f
        smallBuf[1] = 1.0f
        small.processBlockInPlace(smallBuf, 0, frames)

        val large = RoomReverbProcessor()
        large.setTargets(true, roomSize = 0.9, damping = 0.3, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 0.85)
        large.configure(sampleRateHz = 48000, channelCount = 2)
        val largeBuf = FloatArray(frames * 2)
        largeBuf[0] = 1.0f
        largeBuf[1] = 1.0f
        large.processBlockInPlace(largeBuf, 0, frames)

        val smallLateRms = rms(smallBuf, startFrame = 14400, endFrame = frames, channels = 2)
        val largeLateRms = rms(largeBuf, startFrame = 14400, endFrame = frames, channels = 2)
        assertTrue(
            "Expected large room late tail ($largeLateRms) to exceed small room ($smallLateRms)",
            largeLateRms > smallLateRms * 3.0
        )
    }

    @Test
    fun higherDampingAttenuatesHighFrequencyTailFasterThanLowDamping() {
        val sr = 48000
        val driveFrames = 4800 // 100 ms of 8 kHz tone
        val tailFrames = 9600 // 200 ms of silence
        val totalFrames = driveFrames + tailFrames

        fun runWithDamping(damping: Double): Double {
            val processor = RoomReverbProcessor()
            processor.setTargets(true, roomSize = 0.7, damping = damping, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 0.85)
            processor.configure(sampleRateHz = sr, channelCount = 2)
            val buf = FloatArray(totalFrames * 2)
            for (f in 0 until driveFrames) {
                val s = 0.7f * sin(2.0 * PI * 8000.0 * f / sr.toDouble()).toFloat()
                buf[f * 2] = s
                buf[f * 2 + 1] = s
            }
            processor.processBlockInPlace(buf, 0, totalFrames)
            return rms(buf, startFrame = driveFrames + 2400, endFrame = totalFrames, channels = 2)
        }

        val brightRms = runWithDamping(damping = 0.0)
        val dampedRms = runWithDamping(damping = 1.0)
        assertTrue(
            "Expected damped HF tail ($dampedRms) to decay faster than bright HF tail ($brightRms)",
            dampedRms < brightRms * 0.5
        )
    }

    @Test
    fun stereoWidthScalesWetTailFromMonoToDecorrelatedStereo() {
        val frames = 9600

        // Width 0.0 -> exact mono wet tail even from a hard-panned impulse
        val monoTail = RoomReverbProcessor()
        monoTail.setTargets(true, roomSize = 0.65, damping = 0.3, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 0.0)
        monoTail.configure(sampleRateHz = 48000, channelCount = 2)
        val monoBuf = FloatArray(frames * 2)
        monoBuf[0] = 1.0f // hard-panned left impulse
        monoTail.processBlockInPlace(monoBuf, 0, frames)
        for (f in 0 until frames) {
            assertEquals("Expected mono wet tail L == R at frame=$f", monoBuf[f * 2], monoBuf[f * 2 + 1], 1e-6f)
        }

        // Width 1.0 -> decorrelated L and R wet tails
        val wideTail = RoomReverbProcessor()
        wideTail.setTargets(true, roomSize = 0.65, damping = 0.3, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 1.0)
        wideTail.configure(sampleRateHz = 48000, channelCount = 2)
        val wideBuf = FloatArray(frames * 2)
        wideBuf[0] = 1.0f
        wideTail.processBlockInPlace(wideBuf, 0, frames)
        var maxChannelDiff = 0.0f
        for (f in 0 until frames) {
            val diff = abs(wideBuf[f * 2] - wideBuf[f * 2 + 1])
            if (diff > maxChannelDiff) maxChannelDiff = diff
        }
        assertTrue("Expected decorrelated stereo wet tail, maxDiff=$maxChannelDiff", maxChannelDiff > 1e-3f)
    }

    @Test
    fun monoInputGeneratesFiniteDecayTailAndRespectsWetDryMix() {
        val processor = RoomReverbProcessor()
        processor.setTargets(true, roomSize = 0.6, damping = 0.35, wetLevel = 0.6, dryLevel = 0.8, stereoWidth = 1.0)
        processor.configure(sampleRateHz = 48000, channelCount = 1)

        val frames = 9600
        val mono = FloatArray(frames)
        mono[0] = 1.0f
        processor.processBlockInPlace(mono, 0, frames)

        // Frame 0 reflects dry level before earliest comb delay returns
        assertEquals(0.8f, mono[0], 1e-5f)
        val tailRms = rms(mono, startFrame = 1200, endFrame = frames, channels = 1)
        assertTrue("Expected non-zero finite mono reverb tail, got $tailRms", tailRms.isFinite() && tailRms > 1e-3)
        for (sample in mono) {
            assertTrue("Non-finite mono sample", sample.isFinite())
        }
    }

    @Test
    fun parameterNormalizationClampsSanitizesAndPreservesStageIndependence() {
        assertEquals(0.0f.toRawBits(), RoomReverbSpec.normalizeRoomSize(-0.5f).toRawBits())
        assertEquals(1.0f, RoomReverbSpec.normalizeRoomSize(1.5f), 0.0f)
        assertEquals(RoomReverbSpec.DEFAULT_ROOM_SIZE, RoomReverbSpec.normalizeRoomSize(Float.NaN), 0.0f)

        assertEquals(0.0f.toRawBits(), RoomReverbSpec.normalizeDamping(-0.0f).toRawBits())
        assertEquals(1.0f, RoomReverbSpec.normalizeDamping(2.0f), 0.0f)
        assertEquals(RoomReverbSpec.DEFAULT_DAMPING, RoomReverbSpec.normalizeDamping(Float.POSITIVE_INFINITY), 0.0f)

        assertEquals(RoomReverbSpec.DEFAULT_WET_LEVEL, RoomReverbSpec.normalizeWetLevel(Float.NEGATIVE_INFINITY), 0.0f)
        assertEquals(RoomReverbSpec.DEFAULT_DRY_LEVEL, RoomReverbSpec.normalizeDryLevel(Float.NaN), 0.0f)
        assertEquals(RoomReverbSpec.DEFAULT_STEREO_WIDTH, RoomReverbSpec.normalizeStereoWidth(Float.NaN), 0.0f)

        val base = AudioProcessingState.DEFAULT.copy(
            eqEnabled = true,
            limiterEnabled = false,
            activePresetName = EqualizerPresets.STUDIO_NAME,
            preampDb = EqualizerPresets.STUDIO.preampDb,
            bandsDb = EqualizerPresets.STUDIO.bandsDb,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.4f,
            compressorEnabled = true,
            compressorThresholdDb = -24.0f
        )
        var s = AudioProcessingOperations.setReverbEnabled(base, true, 10L)
        s = AudioProcessingOperations.setReverbRoomSize(s, 0.72f, 11L)
        s = AudioProcessingOperations.setReverbDamping(s, 0.55f, 12L)
        s = AudioProcessingOperations.setReverbWetLevel(s, 0.35f, 13L)
        s = AudioProcessingOperations.setReverbDryLevel(s, 0.90f, 14L)
        s = AudioProcessingOperations.setReverbStereoWidth(s, 0.60f, 15L)

        assertTrue(s.eqEnabled)
        assertFalse(s.limiterEnabled)
        assertTrue(s.spatialStereoEnabled)
        assertEquals(1.4f, s.spatialStereoWidth, 0.0f)
        assertTrue(s.compressorEnabled)
        assertEquals(-24.0f, s.compressorThresholdDb, 0.0f)
        assertEquals(EqualizerPresets.STUDIO_NAME, s.activePresetName)
        assertFalse(RoomReverbSpec.isAtDefaultParameters(s))

        val reset = AudioProcessingOperations.resetReverbDefaults(s, 20L)
        assertTrue(reset.reverbEnabled)
        assertTrue(RoomReverbSpec.isAtDefaultParameters(reset))
        assertEquals(1.4f, reset.spatialStereoWidth, 0.0f)
        assertEquals(-24.0f, reset.compressorThresholdDb, 0.0f)
    }

    @Test
    fun nonFiniteInputsNeverCorruptReverbStateOrOutput() {
        val processor = RoomReverbProcessor()
        processor.setTargets(true, roomSize = 0.85, damping = 0.25, wetLevel = 0.8, dryLevel = 1.0, stereoWidth = 0.9)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val buf = floatArrayOf(
            0.8f, -0.8f,
            Float.NaN, 0.5f,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            0.4f, -0.4f
        )
        processor.processBlockInPlace(buf, 0, buf.size / 2)
        for (sample in buf) {
            assertTrue("Non-finite output after bad input: $sample", sample.isFinite())
        }

        val followUp = FloatArray(1024) { if (it == 0) 0.5f else 0.0f }
        processor.processBlockInPlace(followUp, 0, 512)
        for (sample in followUp) {
            assertTrue("State corrupted by earlier non-finite input", sample.isFinite())
        }
    }

    @Test
    fun sustainedFullScaleSignalAndDcRemainBoundedAtMaxRoomSize() {
        assertTrue(RoomReverbProcessor.feedbackForRoomSize(1.0) < 1.0)

        val sr = 48000
        val processor = RoomReverbProcessor()
        processor.setTargets(true, roomSize = 1.0, damping = 0.0, wetLevel = 1.0, dryLevel = 1.0, stereoWidth = 1.0)
        processor.configure(sampleRateHz = sr, channelCount = 2)

        val blockFrames = 256
        val block = FloatArray(blockFrames * 2)
        // 2 seconds of full-scale sine
        repeat((sr * 2) / blockFrames) { blockIndex ->
            for (f in 0 until blockFrames) {
                val n = blockIndex * blockFrames + f
                val v = sin(2.0 * PI * 440.0 * n / sr.toDouble()).toFloat()
                block[f * 2] = v
                block[f * 2 + 1] = -v
            }
            processor.processBlockInPlace(block, 0, blockFrames)
            for (sample in block) {
                assertTrue("Non-finite output under max feedback", sample.isFinite())
                assertTrue("Feedback instability detected: $sample", abs(sample) < 8.0f)
            }
        }

        // 2 seconds of constant DC input -> DC blocker prevents runaway accumulation
        processor.reset()
        processor.setTargets(true, roomSize = 1.0, damping = 0.0, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 1.0)
        processor.snapToTargets()
        repeat((sr * 2) / blockFrames) {
            for (i in block.indices) block[i] = 1.0f
            processor.processBlockInPlace(block, 0, blockFrames)
            for (sample in block) {
                assertTrue("Non-finite DC output", sample.isFinite())
                assertTrue("DC runaway detected: $sample", abs(sample) < 8.0f)
            }
        }
        val finalDcWetRms = rms(block, startFrame = 0, endFrame = blockFrames, channels = 2)
        assertTrue("Expected DC blocker to settle wet output near zero, got $finalDcWetRms", finalDcWetRms < 0.05)
    }

    @Test
    fun sampleRateChangesStayStableAndReuseDelayBuffers() {
        val processor = RoomReverbProcessor()
        processor.setTargets(true, roomSize = 0.65, damping = 0.35, wetLevel = 0.8, dryLevel = 0.0, stereoWidth = 0.85)

        val rates = listOf(44100, 96000, 48000)
        for (sr in rates) {
            processor.configure(sampleRateHz = sr, channelCount = 2)
            assertEquals(sr, processor.activeSampleRateHz)

            // Confirm stale tail from previous rate was cleared
            val silenceCheck = FloatArray(1024)
            processor.processBlockInPlace(silenceCheck, 0, 512)
            assertEquals(0.0, rms(silenceCheck, 0, 512, 2), 1e-9)

            // Confirm fresh impulse produces finite wet tail at new sample rate
            val frames = sr / 5 // 200 ms
            val buf = FloatArray(frames * 2)
            buf[0] = 1.0f
            buf[1] = 1.0f
            processor.processBlockInPlace(buf, 0, frames)
            val tailRms = rms(buf, startFrame = frames / 4, endFrame = frames, channels = 2)
            assertTrue("Expected non-zero finite tail at $sr Hz, got $tailRms", tailRms.isFinite() && tailRms > 1e-4)
        }
    }

    @Test
    fun resetAndFlushClearDecayTailAndSnapSmoothedParameters() {
        val processor = RoomReverbProcessor(controlBlockFrames = 32, smoothingTauSeconds = 0.010)
        processor.setTargets(true, roomSize = 0.85, damping = 0.2, wetLevel = 1.0, dryLevel = 0.0, stereoWidth = 0.9)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        val excite = FloatArray(4096) { if (it < 2) 1.0f else 0.0f }
        processor.processBlockInPlace(excite, 0, 2048)

        processor.setTargets(true, roomSize = 0.3, damping = 0.8, wetLevel = 0.4, dryLevel = 0.7, stereoWidth = 0.2)
        processor.flush()
        assertEquals(0.3, processor.smoothedRoomSize, 1e-9)
        assertEquals(0.8, processor.smoothedDamping, 1e-9)
        assertEquals(0.4, processor.smoothedWetLevel, 1e-9)
        assertEquals(0.7, processor.smoothedDryLevel, 1e-9)
        assertEquals(0.2, processor.smoothedStereoWidth, 1e-9)

        val silenceAfterFlush = FloatArray(4096)
        processor.processBlockInPlace(silenceAfterFlush, 0, 2048)
        assertEquals(0.0, rms(silenceAfterFlush, 0, 2048, 2), 1e-9)

        // Repeat excitation and test reset()
        val excite2 = FloatArray(4096) { if (it < 2) 1.0f else 0.0f }
        processor.processBlockInPlace(excite2, 0, 2048)
        processor.setTargets(false, roomSize = 0.5, damping = 0.5, wetLevel = 0.2, dryLevel = 1.0, stereoWidth = 0.6)
        processor.reset()
        assertEquals(0.0, processor.smoothedMix, 1e-9)
        assertEquals(0.5, processor.smoothedRoomSize, 1e-9)
    }

    @Test
    fun liveParameterAndBypassChangesRampSmoothly() {
        val processor = RoomReverbProcessor(controlBlockFrames = 32, smoothingTauSeconds = 0.010)
        processor.setTargets(true, roomSize = 0.2, damping = 0.2, wetLevel = 0.1, dryLevel = 1.0, stereoWidth = 0.2)
        processor.configure(sampleRateHz = 48000, channelCount = 2)

        processor.setTargets(true, roomSize = 0.9, damping = 0.8, wetLevel = 0.9, dryLevel = 0.2, stereoWidth = 1.0)
        processor.processBlockInPlace(FloatArray(64) { 0.25f }, 0, 32)

        assertTrue(processor.smoothedRoomSize > 0.2 && processor.smoothedRoomSize < 0.9)
        assertTrue(processor.smoothedDamping > 0.2 && processor.smoothedDamping < 0.8)
        assertTrue(processor.smoothedWetLevel > 0.1 && processor.smoothedWetLevel < 0.9)
        assertTrue(processor.smoothedDryLevel < 1.0 && processor.smoothedDryLevel > 0.2)
        assertTrue(processor.smoothedStereoWidth > 0.2 && processor.smoothedStereoWidth < 1.0)

        processor.setTargets(false, roomSize = 0.9, damping = 0.8, wetLevel = 0.9, dryLevel = 0.2, stereoWidth = 1.0)
        processor.processBlockInPlace(FloatArray(64) { 0.25f }, 0, 32)
        assertTrue(processor.smoothedMix > 0.0 && processor.smoothedMix < 1.0)
    }

    @Test
    fun codecPersistsReverbFieldsAndDecodesAllFourV1PayloadShapes() {
        val fullState = AudioProcessingState(
            eqEnabled = true,
            limiterEnabled = true,
            activePresetName = EqualizerPresets.VOCAL_NAME,
            preampDb = EqualizerPresets.VOCAL.preampDb,
            bandsDb = EqualizerPresets.VOCAL.bandsDb,
            savedCustomSettings = null,
            updatedAtEpochMs = 888000L,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.45f,
            compressorEnabled = true,
            compressorThresholdDb = -20.0f,
            compressorRatio = 3.5f,
            compressorAttackMs = 5.0f,
            compressorReleaseMs = 150.0f,
            compressorKneeDb = 8.0f,
            compressorMakeupGainDb = 2.5f,
            reverbEnabled = true,
            reverbRoomSize = 0.62f,
            reverbDamping = 0.48f,
            reverbWetLevel = 0.31f,
            reverbDryLevel = 0.92f,
            reverbStereoWidth = 0.77f
        )
        val encoded = AudioProcessingCodec.encode(fullState)
        assertEquals(fullState, AudioProcessingCodec.decode(encoded))

        // 1. Legacy v1 (ends after updatedAtEpochMs)
        val legacyV1 = buildString {
            appendField("1")
            appendField("true")
            appendField("false")
            appendField(EqualizerPresets.ACOUSTIC_NAME)
            appendField(EqualizerPresets.ACOUSTIC.preampDb.toString())
            appendField("12")
            for (g in EqualizerPresets.ACOUSTIC.bandsDb) appendField(g.toString())
            append("N;")
            appendField("42")
        }
        val decodedLegacy = AudioProcessingCodec.decode(legacyV1)
        assertNotNull(decodedLegacy)
        assertFalse(decodedLegacy!!.spatialStereoEnabled)
        assertEquals(SpatialStereoSpec.DEFAULT_WIDTH, decodedLegacy.spatialStereoWidth, 0.0f)
        assertFalse(decodedLegacy.compressorEnabled)
        assertTrue(DynamicCompressorSpec.isAtDefaultParameters(decodedLegacy))
        assertFalse(decodedLegacy.reverbEnabled)
        assertTrue(RoomReverbSpec.isAtDefaultParameters(decodedLegacy))

        // 2. Spatial-era v1 (ends after spatialStereoWidth)
        val spatialEraV1 = legacyV1 + "S4:true;S4:1.30;"
        val decodedSpatial = AudioProcessingCodec.decode(spatialEraV1)
        assertNotNull(decodedSpatial)
        assertTrue(decodedSpatial!!.spatialStereoEnabled)
        assertEquals(1.30f, decodedSpatial.spatialStereoWidth, 0.0f)
        assertFalse(decodedSpatial.compressorEnabled)
        assertFalse(decodedSpatial.reverbEnabled)
        assertTrue(RoomReverbSpec.isAtDefaultParameters(decodedSpatial))

        // 3. Compressor-era v1 (ends after compressorMakeupGainDb)
        val compressorEraV1 = spatialEraV1 + "S4:true;S5:-22.0;S3:4.0;S3:8.0;S5:180.0;S3:6.0;S3:2.0;"
        val decodedComp = AudioProcessingCodec.decode(compressorEraV1)
        assertNotNull(decodedComp)
        assertTrue(decodedComp!!.compressorEnabled)
        assertEquals(-22.0f, decodedComp.compressorThresholdDb, 0.0f)
        assertEquals(4.0f, decodedComp.compressorRatio, 0.0f)
        assertFalse(decodedComp.reverbEnabled)
        assertTrue(RoomReverbSpec.isAtDefaultParameters(decodedComp))

        // Reject partial/corrupt reverb tails and trailing garbage
        assertNull(AudioProcessingCodec.decode(compressorEraV1 + "S4:true;"))
        assertNull(AudioProcessingCodec.decode(compressorEraV1 + "S4:true;S4:0.50;S4:0.40;"))
        assertNull(AudioProcessingCodec.decode(compressorEraV1 + "S4:true;S4:0.50;S4:0.40;S4:0.25;S3:1.0;"))
        assertNull(AudioProcessingCodec.decode(compressorEraV1 + "S4:true;S3:NaN;S4:0.40;S4:0.25;S3:1.0;S4:0.85;"))
        assertNull(AudioProcessingCodec.decode(compressorEraV1 + "S3:yes;S4:0.50;S4:0.40;S4:0.25;S3:1.0;S4:0.85;"))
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
    fun equalizerDspEngineRunsFiveStagePipelineIndependentlyAndRespectsLimiterCeiling() {
        val engine = EqualizerDspEngine()

        // Case 1: EQ bypassed, Spatial off, Compressor off, Reverb active, Limiter off
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = false,
                limiterEnabled = false,
                spatialStereoEnabled = false,
                compressorEnabled = false,
                reverbEnabled = true,
                reverbRoomSize = 0.65f,
                reverbDamping = 0.3f,
                reverbWetLevel = 0.9f,
                reverbDryLevel = 0.0f,
                reverbStereoWidth = 0.85f
            )
        )
        assertTrue(engine.configure(sampleRateHz = 48000, channelCount = 2))
        val frames = 9600
        val reverbOnlyBuf = FloatArray(frames * 2)
        reverbOnlyBuf[0] = 1.0f
        reverbOnlyBuf[1] = 1.0f
        assertTrue(engine.processInterleavedFloat(reverbOnlyBuf, frameCount = frames))
        assertTrue(rms(reverbOnlyBuf, startFrame = 1200, endFrame = frames, channels = 2) > 1e-3)

        // Case 2: All 5 stages active -> EQ (+6 dB) -> Spatial -> Compressor -> Reverb -> SoftKneeLimiter
        engine.updateState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                preampDb = 6.0f,
                spatialStereoEnabled = true,
                spatialStereoWidth = 1.5f,
                compressorEnabled = true,
                compressorThresholdDb = -18.0f,
                compressorRatio = 3.0f,
                compressorAttackMs = 1.0f,
                compressorReleaseMs = 60.0f,
                compressorKneeDb = 6.0f,
                compressorMakeupGainDb = 12.0f,
                reverbEnabled = true,
                reverbRoomSize = 0.95f,
                reverbDamping = 0.1f,
                reverbWetLevel = 1.0f,
                reverbDryLevel = 1.0f,
                reverbStereoWidth = 1.0f,
                limiterEnabled = true
            )
        )
        engine.reset()
        val hotBuf = FloatArray(4800 * 2) { i ->
            0.9f * sin(2.0 * PI * 330.0 * (i / 2) / 48000.0).toFloat()
        }
        assertTrue(engine.processInterleavedFloat(hotBuf, frameCount = 4800))
        val ceiling = SoftKneeLimiter.CEILING_LINEAR.toFloat()
        for (sample in hotBuf) {
            assertTrue("Output must be finite", sample.isFinite())
            assertTrue("Limiter ceiling exceeded: $sample", abs(sample) <= ceiling + 1e-5f)
        }
    }

    @Test
    fun uiMathSnapsAndFormatsReverbParametersAccurately() {
        assertEquals(0.45f, RoomReverbUiMath.snapToStep(0.454f, 0.45f), 1e-5f)
        assertEquals(0.0f.toRawBits(), RoomReverbUiMath.snapToStep(-0.2f, 0.5f).toRawBits())
        assertEquals(1.0f, RoomReverbUiMath.snapToStep(1.8f, 0.5f), 0.0f)
        assertEquals(0.40f, RoomReverbUiMath.snapToStep(Float.NaN, 0.40f), 0.0f)

        assertEquals("0%", RoomReverbUiMath.formatPercent(0.0f))
        assertEquals("45%", RoomReverbUiMath.formatPercent(0.45f))
        assertEquals("85%", RoomReverbUiMath.formatPercent(0.85f))
        assertEquals("100%", RoomReverbUiMath.formatPercent(1.0f))

        assertEquals("25 percent", RoomReverbUiMath.accessibilityPercent(0.25f))
        assertEquals("0 percent, mono reverb tail", RoomReverbUiMath.accessibilityWidth(0.0f))
        assertEquals("100 percent, full stereo reverb tail", RoomReverbUiMath.accessibilityWidth(1.0f))
        assertEquals("60 percent stereo reverb width", RoomReverbUiMath.accessibilityWidth(0.6f))
    }

    private fun rms(buffer: FloatArray, startFrame: Int, endFrame: Int, channels: Int): Double {
        var sumSq = 0.0
        var count = 0
        for (frame in startFrame until endFrame) {
            val base = frame * channels
            for (ch in 0 until channels) {
                val s = buffer[base + ch].toDouble()
                sumSq += s * s
                count++
            }
        }
        return if (count > 0) sqrt(sumSq / count) else 0.0
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }
}
