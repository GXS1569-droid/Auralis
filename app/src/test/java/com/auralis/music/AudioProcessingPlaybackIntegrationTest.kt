package com.auralis.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.util.UnstableApi
import com.auralis.music.audio.dsp.AudioEffectsDspEngine
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.media3.AuralisAudioEffectsProcessor
import com.auralis.music.audio.visualization.AudioVisualizationTap
import com.auralis.music.playback.AudioProcessingCoordinator
import com.auralis.music.playback.AudioProcessingRuntimeSnapshot
import com.auralis.music.playback.AudioProcessingSessionContract
import com.auralis.music.playback.KeyValueStore
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM integration and contract tests for the retained non-EQ audio-effects pipeline:
 * - Single [AuralisAudioEffectsProcessor] registration without duplicate DSP engines
 * - Persisted schema v2 load and legacy v1→v2 migration before first configure
 * - Non-blocking state updates and independent Spatial Stereo / Compressor / Reverb stages
 * - Neutral passthrough preserving finite PCM samples and sanitizing non-finite inputs
 * - PCM_FLOAT and PCM_16BIT encoding, partial frames, chunk boundary parity, and dual-deck mirror parity
 * - Unsupported format bypass, flush (seek), reset, release isolation, and visualization tap delivery
 * - MediaSession custom-command and snapshot validation contract (without EQ band masks)
 */
@OptIn(UnstableApi::class)
class AudioProcessingPlaybackIntegrationTest {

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

    private class RecordingVisualizationTap : AudioVisualizationTap {
        var configuredCount: Int = 0
        var lastSampleRateHz: Int = 0
        var lastChannelCount: Int = 0
        var totalFramesObserved: Long = 0L
        var flushCount: Int = 0
        var resetCount: Int = 0

        override fun onFormatConfigured(sampleRateHz: Int, channelCount: Int) {
            configuredCount++
            lastSampleRateHz = sampleRateHz
            lastChannelCount = channelCount
        }

        override fun onSamplesProcessed(
            interleavedFloat: FloatArray,
            frameCount: Int,
            offset: Int,
            channelCount: Int
        ) {
            totalFramesObserved += frameCount.toLong()
        }

        override fun onFlush() {
            flushCount++
        }

        override fun onReset() {
            resetCount++
        }
    }

    @Test
    fun coordinator_createsAndRegistersExactlyOneProcessorWithoutDuplicates() {
        val store = AudioProcessingStore(InMemoryKeyValueStore())
        var factoryCalls = 0
        val coordinator = AudioProcessingCoordinator(
            store = store,
            processorFactory = {
                factoryCalls++
                AuralisAudioEffectsProcessor()
            }
        )

        coordinator.initializeAndPublishInitialState()
        val firstArray = coordinator.audioProcessors()
        val secondArray = coordinator.audioProcessors()

        assertEquals(1, factoryCalls)
        assertEquals(1, firstArray.size)
        assertEquals(1, secondArray.size)
        assertSame(firstArray[0], secondArray[0])
        assertSame(coordinator.currentProcessor(), firstArray[0])

        // Mutating the returned array copy must not affect subsequent registrations.
        firstArray[0] = AuralisAudioEffectsProcessor()
        val thirdArray = coordinator.audioProcessors()
        assertEquals(1, factoryCalls)
        assertSame(coordinator.currentProcessor(), thirdArray[0])

        coordinator.updateState(
            AudioProcessingOperations.setSpatialStereoEnabled(AudioProcessingState.DEFAULT, true, nowEpochMs = 50L)
        )
        assertEquals(1, factoryCalls)
        coordinator.release()
    }

    @Test
    fun coordinator_loadsPersistedV2AndMigratesLegacyV1BeforeFirstConfigure() {
        val backing = InMemoryKeyValueStore()
        val legacyV1 = buildString {
            appendField("1")
            appendField("true")
            appendField("true")
            appendField("Vocal")
            appendField("-3.5")
            appendField("12")
            repeat(12) { appendField("1.0") }
            append("N;")
            appendField("1234")
            appendField("true")   // spatialStereoEnabled
            appendField("0.0")    // spatialStereoWidth (mono fold-down)
            appendField("true")   // compressorEnabled
            appendField("-20.0")  // compressorThresholdDb
            appendField("4.0")    // compressorRatio
            appendField("5.0")    // compressorAttackMs
            appendField("150.0")  // compressorReleaseMs
            appendField("6.0")    // compressorKneeDb
            appendField("0.0")    // compressorMakeupGainDb
        }
        backing.putString(AudioProcessingStore.KEY_AUDIO_PROCESSING_STATE, legacyV1)

        val dspEngine = AudioEffectsDspEngine()
        val tap = RecordingVisualizationTap()
        val coordinator = AudioProcessingCoordinator(
            store = AudioProcessingStore(backing),
            processorFactory = { AuralisAudioEffectsProcessor(dspEngine = dspEngine, visualizationTap = tap) }
        )

        val loaded = coordinator.initializeAndPublishInitialState()
        assertEquals(1234L, loaded.updatedAtEpochMs)
        assertTrue(loaded.spatialStereoEnabled)
        assertEquals(0.0f, loaded.spatialStereoWidth, 0.0f)
        assertTrue(loaded.compressorEnabled)
        assertFalse(loaded.reverbEnabled)
        assertTrue(dspEngine.isSpatialStereoEnabled)
        assertTrue(dspEngine.isCompressorEnabled)

        val processor = coordinator.currentProcessor()
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(format, processor.configure(format))
        processor.flush(StreamMetadata.DEFAULT)

        processor.queueInput(floatBufferOf(0.8f, 0.2f, -0.6f, 0.4f))
        val output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(16, output.remaining())
        // Mono fold-down guarantees L == R on every frame
        assertEquals(output.getFloat(), output.getFloat(), 1e-5f)
        assertEquals(output.getFloat(), output.getFloat(), 1e-5f)
        assertEquals(2L, tap.totalFramesObserved)
        coordinator.release()
    }

    @Test
    fun processor_neutralPassthroughPreservesFiniteSamplesAndSanitizesNonFinite() {
        val tap = RecordingVisualizationTap()
        val processor = AuralisAudioEffectsProcessor(visualizationTap = tap)
        val floatFormat = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(floatFormat, processor.configure(floatFormat))
        processor.flush(StreamMetadata.DEFAULT)

        val input = floatBufferOf(0.25f, -0.5f, Float.NaN, 0.75f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        processor.queueInput(input)
        val out = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(24, out.remaining())
        assertEquals(0.25f, out.getFloat(), 0.0f)
        assertEquals(-0.5f, out.getFloat(), 0.0f)
        assertEquals(0.0f, out.getFloat(), 0.0f)
        assertEquals(0.75f, out.getFloat(), 0.0f)
        assertEquals(0.0f, out.getFloat(), 0.0f)
        assertEquals(0.0f, out.getFloat(), 0.0f)
        assertEquals(3L, tap.totalFramesObserved)
        processor.reset()
    }

    @Test
    fun processor_supportsFloatAndPcm16AndUpdatesSnapshotOnFormatChange() {
        val store = AudioProcessingStore(InMemoryKeyValueStore())
        val coordinator = AudioProcessingCoordinator(store = store)
        coordinator.initializeAndPublishInitialState()
        val processor = coordinator.currentProcessor()

        val stereo48kFloat = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(stereo48kFloat, processor.configure(stereo48kFloat))
        val snap48k = coordinator.runtimeSnapshot()
        assertTrue(snap48k.isProcessorActive)
        assertEquals(48_000, snap48k.sampleRateHz)

        val mono32kPcm16 = AudioFormat(32_000, 1, C.ENCODING_PCM_16BIT)
        assertEquals(mono32kPcm16, processor.configure(mono32kPcm16))
        val snap32k = coordinator.runtimeSnapshot()
        assertTrue(snap32k.isProcessorActive)
        assertEquals(32_000, snap32k.sampleRateHz)

        processor.flush(StreamMetadata.DEFAULT)
        processor.queueInput(pcm16BufferOf(0, 16_384, -16_384, 32_767, -32_768))
        val pcm16Output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(10, pcm16Output.remaining())
        assertEquals(0.toShort(), pcm16Output.getShort())
        assertEquals(16_384.toShort(), pcm16Output.getShort())
        assertEquals((-16_384).toShort(), pcm16Output.getShort())
        assertEquals(32_767.toShort(), pcm16Output.getShort())
        assertEquals((-32_768).toShort(), pcm16Output.getShort())
        coordinator.release()
    }

    @Test
    fun processor_unsupportedFormatsBypassCleanlyAndClearActiveSnapshot() {
        val coordinator = AudioProcessingCoordinator(store = AudioProcessingStore(InMemoryKeyValueStore()))
        coordinator.initializeAndPublishInitialState()
        val processor = coordinator.currentProcessor()

        val valid = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(valid, processor.configure(valid))
        assertTrue(coordinator.runtimeSnapshot().isProcessorActive)

        val unsupportedFormats = listOf(
            AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT),
            AudioFormat(48_000, 2, C.ENCODING_PCM_32BIT),
            AudioFormat(48_000, 2, C.ENCODING_AC3),
            AudioFormat(48_000, 2, C.ENCODING_INVALID),
            AudioFormat(48_000, 0, C.ENCODING_PCM_FLOAT),
            AudioFormat(48_000, 3, C.ENCODING_PCM_FLOAT),
            AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT),
            AudioFormat(0, 2, C.ENCODING_PCM_FLOAT),
            AudioFormat(-48_000, 2, C.ENCODING_PCM_FLOAT)
        )

        for (unsupported in unsupportedFormats) {
            assertEquals("Expected bypass for $unsupported", AudioFormat.NOT_SET, processor.configure(unsupported))
            assertFalse(processor.isActive())
            val snap = coordinator.runtimeSnapshot()
            assertFalse(snap.isProcessorActive)
            assertEquals(0, snap.sampleRateHz)
        }
        coordinator.release()
    }

    @Test
    fun lifecycle_flushClearsReverbTailAndReleaseIsolatesInstances() {
        val coordinatorA = AudioProcessingCoordinator(store = AudioProcessingStore(InMemoryKeyValueStore()))
        val reverbState = AudioProcessingState.DEFAULT.copy(
            reverbEnabled = true,
            reverbRoomSize = 0.7f,
            reverbWetLevel = 0.8f,
            reverbDryLevel = 0.0f
        )
        assertTrue(coordinatorA.updateState(reverbState))

        val processorA = coordinatorA.currentProcessor()
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(format, processorA.configure(format))
        processorA.flush(StreamMetadata.DEFAULT)

        val impulse = FloatArray(4096)
        impulse[0] = 0.6f
        impulse[1] = 0.6f
        processorA.queueInput(floatBufferOf(*impulse))
        val wetOut = processorA.output.order(ByteOrder.nativeOrder())
        val wetSamples = FloatArray(wetOut.remaining() / 4) { wetOut.getFloat() }
        assertTrue(wetSamples.any { abs(it) > 1e-4f })

        // Flush clears reverb tail while keeping reverb enabled
        processorA.flush(StreamMetadata.DEFAULT)
        processorA.queueInput(floatBufferOf(*FloatArray(4096)))
        val afterFlush = processorA.output.order(ByteOrder.nativeOrder())
        val afterFlushSamples = FloatArray(afterFlush.remaining() / 4) { afterFlush.getFloat() }
        assertTrue(afterFlushSamples.all { it == 0.0f })
        assertTrue(processorA.isReverbEnabled)
        assertTrue(processorA.isFormatSupportedAndActive)

        // Reset clears active format while retaining settings
        processorA.reset()
        assertFalse(processorA.isFormatSupportedAndActive)
        assertEquals(0, processorA.currentSampleRateHz)
        assertTrue(processorA.isReverbEnabled)

        // Second coordinator is fully isolated
        val coordinatorB = AudioProcessingCoordinator(store = AudioProcessingStore(InMemoryKeyValueStore()))
        coordinatorB.initializeAndPublishInitialState()
        assertNotSame(processorA, coordinatorB.currentProcessor())
        assertFalse(coordinatorB.currentProcessor().isReverbEnabled)
        assertEquals(AudioProcessingState.DEFAULT, coordinatorB.currentAudioProcessingState())

        // Release is idempotent and blocks subsequent access
        coordinatorA.release()
        coordinatorA.release()
        assertFalse(coordinatorA.runtimeSnapshot().isProcessorActive)
        assertEquals(0, coordinatorA.runtimeSnapshot().sampleRateHz)
        assertFalse(coordinatorA.updateState(AudioProcessingState.DEFAULT))

        var accessFailed = false
        try {
            coordinatorA.audioProcessors()
        } catch (_: IllegalStateException) {
            accessFailed = true
        }
        assertTrue("Expected IllegalStateException after release", accessFailed)
        coordinatorB.release()
    }

    @Test
    fun sessionContract_validatesCommandsPayloadsAndRuntimeSnapshots() {
        assertTrue(AudioProcessingSessionContract.isAllowedAction(AudioProcessingSessionContract.ACTION_GET_STATE))
        assertTrue(AudioProcessingSessionContract.isAllowedAction(AudioProcessingSessionContract.ACTION_UPDATE_STATE))
        assertFalse(AudioProcessingSessionContract.isAllowedAction(null))
        assertFalse(AudioProcessingSessionContract.isAllowedAction(""))
        assertFalse(AudioProcessingSessionContract.isAllowedAction("com.example.UNKNOWN"))

        val state = AudioProcessingState(
            updatedAtEpochMs = 1_700_000_000_000L,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.4f,
            compressorEnabled = true,
            reverbEnabled = true,
            crossfadeEnabled = true,
            crossfadeDurationSec = 5.0f
        )
        val encoded = AudioProcessingSessionContract.encodeStatePayload(state)
        assertEquals(state, AudioProcessingSessionContract.decodeAndValidateStatePayload(encoded))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(null))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(""))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload("corrupt"))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(encoded.dropLast(4)))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(encoded + "S1:x;"))

        val validSnapshot = AudioProcessingSessionContract.validateAndDecodeSnapshot(
            encodedState = encoded,
            isProcessorActive = true,
            sampleRateHz = 48_000
        )
        assertNotNull(validSnapshot)
        assertTrue(validSnapshot!!.isProcessorActive)
        assertEquals(48_000, validSnapshot.sampleRateHz)

        val invalidRateSnapshot = AudioProcessingSessionContract.validateAndDecodeSnapshot(
            encodedState = encoded,
            isProcessorActive = true,
            sampleRateHz = -48_000
        )
        assertNotNull(invalidRateSnapshot)
        assertFalse(invalidRateSnapshot!!.isProcessorActive)
        assertEquals(0, invalidRateSnapshot.sampleRateHz)

        val inactiveSnapshot = AudioProcessingSessionContract.validateAndDecodeSnapshot(
            encodedState = encoded,
            isProcessorActive = false,
            sampleRateHz = 48_000
        )
        assertNotNull(inactiveSnapshot)
        assertFalse(inactiveSnapshot!!.isProcessorActive)
        assertEquals(0, inactiveSnapshot.sampleRateHz)
        assertEquals(AudioProcessingRuntimeSnapshot.DEFAULT.isProcessorActive, inactiveSnapshot.isProcessorActive)

        assertNull(
            AudioProcessingSessionContract.validateAndDecodeSnapshot(
                encodedState = "bad",
                isProcessorActive = true,
                sampleRateHz = 48_000
            )
        )
    }

    @Test
    fun processor_pcm16PartialFramesAndBoundsPreserveBufferContracts() {
        val processor = AuralisAudioEffectsProcessor()
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(format, processor.configure(format))
        processor.updateProcessingState(
            AudioProcessingState.DEFAULT.copy(
                compressorEnabled = true,
                compressorRatio = 1.0f,
                compressorMakeupGainDb = 6.0f
            )
        )
        processor.flush(StreamMetadata.DEFAULT)

        val input = ByteBuffer.allocateDirect(11).order(ByteOrder.nativeOrder())
        input.putShort(-32_768)
        input.putShort(32_767)
        input.putShort(1)
        input.putShort(-1)
        input.put(0x11)
        input.put(0x22)
        input.put(0x33)
        input.flip()
        val originalLimit = input.limit()
        val originalOrder = input.order()

        processor.queueInput(input)
        assertEquals(8, input.position())
        assertEquals(3, input.remaining())
        assertEquals(originalLimit, input.limit())
        assertEquals(originalOrder, input.order())

        val output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(8, output.remaining())
        assertEquals(Short.MIN_VALUE, output.getShort())
        assertEquals(Short.MAX_VALUE, output.getShort())
        assertEquals(2, output.getShort().toInt())
        assertEquals(-2, output.getShort().toInt())

        processor.queueInput(input)
        assertEquals(8, input.position())
        assertEquals(3, input.remaining())
        processor.reset()
    }

    @Test
    fun processor_chunkBoundarySplittingAndDualDeckMirrorMatchContinuously() {
        val state = AudioProcessingState.DEFAULT.copy(
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.4f,
            compressorEnabled = true,
            compressorThresholdDb = -20.0f,
            compressorRatio = 3.0f,
            reverbEnabled = true,
            reverbRoomSize = 0.5f,
            reverbWetLevel = 0.3f,
            reverbDryLevel = 0.9f
        )
        val chunkedProcessor = AuralisAudioEffectsProcessor(scratchCapacityFrames = 64)
        val singleChunkProcessor = AuralisAudioEffectsProcessor(scratchCapacityFrames = 512)
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)

        assertEquals(format, chunkedProcessor.configure(format))
        assertEquals(format, singleChunkProcessor.configure(format))
        chunkedProcessor.updateProcessingState(state)
        singleChunkProcessor.updateProcessingState(state)
        chunkedProcessor.flush(StreamMetadata.DEFAULT)
        singleChunkProcessor.flush(StreamMetadata.DEFAULT)

        val frames = 256
        val samples = FloatArray(frames * 2) { idx ->
            val frame = idx / 2
            val freq = if (idx % 2 == 0) 220.0 else 440.0
            (0.3 * sin(2.0 * PI * freq * frame / 48_000.0)).toFloat()
        }

        repeat(2) {
            chunkedProcessor.queueInput(floatBufferOf(*samples))
            singleChunkProcessor.queueInput(floatBufferOf(*samples))
            val chunkedOut = chunkedProcessor.output.order(ByteOrder.nativeOrder())
            val singleOut = singleChunkProcessor.output.order(ByteOrder.nativeOrder())
            assertEquals(samples.size * 4, chunkedOut.remaining())
            assertEquals(singleOut.remaining(), chunkedOut.remaining())
            for (i in samples.indices) {
                assertEquals("Mismatch at sample $i", singleOut.getFloat(), chunkedOut.getFloat(), 0.0f)
            }
        }
        chunkedProcessor.reset()
        singleChunkProcessor.reset()
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }

    private fun floatBufferOf(vararg samples: Float): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.nativeOrder())
        for (sample in samples) {
            buffer.putFloat(sample)
        }
        buffer.flip()
        return buffer
    }

    private fun pcm16BufferOf(vararg samples: Short): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        for (sample in samples) {
            buffer.putShort(sample)
        }
        buffer.flip()
        return buffer
    }
}
