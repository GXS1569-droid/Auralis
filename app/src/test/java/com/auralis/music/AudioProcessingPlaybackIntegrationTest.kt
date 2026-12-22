package com.auralis.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.util.UnstableApi
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.CustomEqualizerSettings
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.dsp.EqualizerPresets
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.audio.dsp.RbjPeakingBiquad
import com.auralis.music.audio.dsp.SoftKneeLimiter
import com.auralis.music.audio.media3.AuralisEqualizerAudioProcessor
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
 * JVM integration and contract tests for Stage 3 Task 4 Part 2:
 * - Single processor registration and no duplicate DSP engine creation
 * - Initial persisted state load & publication before playback begins
 * - Non-blocking state updates reaching the processor & persistence
 * - Independent EQ bypass and limiter behavior across Float and 16-bit PCM
 * - Unsupported format fallback and dynamic format changes
 * - Flush (seek), reset (stop/restart), and release lifecycle isolation
 * - MediaSession custom command / extras validation contract
 *
 * Scope note: These tests execute on the local JVM without an Android device, AudioTrack,
 * or live ExoPlayer/MediaSessionService runtime. Real audio output playback, audio focus,
 * route changes, and Media3 1.11.1 compilation remain CI/device verification items.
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

    @Test
    fun coordinator_createsAndRegistersExactlyOneProcessorWithoutDuplicates() {
        val store = AudioProcessingStore(InMemoryKeyValueStore())
        var factoryCalls = 0
        val coordinator = AudioProcessingCoordinator(
            store = store,
            processorFactory = {
                factoryCalls++
                AuralisEqualizerAudioProcessor()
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
        firstArray[0] = AuralisEqualizerAudioProcessor()
        val thirdArray = coordinator.audioProcessors()
        assertEquals(1, factoryCalls)
        assertSame(coordinator.currentProcessor(), thirdArray[0])

        coordinator.updateState(
            AudioProcessingOperations.setEqEnabled(AudioProcessingState.DEFAULT, true, nowEpochMs = 50L)
        )
        assertEquals(1, factoryCalls)
        coordinator.release()
    }

    @Test
    fun coordinator_loadsAndPublishesPersistedStateBeforeFirstConfigure() {
        val backing = InMemoryKeyValueStore()
        val store = AudioProcessingStore(backing)
        val savedCustom = CustomEqualizerSettings(
            preampDb = -2.0f,
            bandsDb = listOf(1.0f, 2.0f, 0.0f, -1.0f, 0.0f, 1.5f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f)
        )
        val persisted = AudioProcessingOperations.setEqEnabled(
            AudioProcessingState.DEFAULT.copy(
                limiterEnabled = false,
                activePresetName = null,
                preampDb = -6.0f,
                bandsDb = EqualizerSpec.FLAT_BANDS_DB,
                savedCustomSettings = savedCustom,
                updatedAtEpochMs = 100L
            ),
            enabled = true,
            nowEpochMs = 100L
        )
        assertTrue(store.save(persisted))

        val dspEngine = EqualizerDspEngine()
        val coordinator = AudioProcessingCoordinator(
            store = store,
            processorFactory = { AuralisEqualizerAudioProcessor(dspEngine = dspEngine) }
        )

        val loaded = coordinator.initializeAndPublishInitialState()
        assertEquals(persisted, loaded)

        // State must be visible in the DSP engine before configure() runs.
        assertTrue(dspEngine.isEqEnabled)
        assertFalse(dspEngine.isLimiterEnabled)
        assertEquals(-6.0, dspEngine.currentSnapshot().preampDb, 0.0)

        // Calling initialize again must not overwrite subsequent live updates.
        val updated = loaded.copy(preampDb = -3.0f, updatedAtEpochMs = 200L)
        assertTrue(coordinator.updateState(updated))
        assertEquals(updated, coordinator.initializeAndPublishInitialState())

        // First audio frame processed after configure must use the latest published state.
        val processor = coordinator.currentProcessor()
        val format = AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT)
        assertEquals(format, processor.configure(format))
        processor.flush(StreamMetadata.DEFAULT)

        val input = floatBufferOf(0.4f, -0.4f, 0.2f, -0.2f)
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        val expectedGain = RbjPeakingBiquad.dbToLinear(-3.0)
        assertEquals((0.4 * expectedGain).toFloat(), output.getFloat(), 1e-5f)
        assertEquals((-0.4 * expectedGain).toFloat(), output.getFloat(), 1e-5f)
        coordinator.release()
    }

    @Test
    fun coordinator_forwardsUpdatesPersistsStateAndKeepsLimiterIndependentOfEqBypass() {
        val backing = InMemoryKeyValueStore()
        val store = AudioProcessingStore(backing)
        val dspEngine = EqualizerDspEngine()
        val coordinator = AudioProcessingCoordinator(
            store = store,
            processorFactory = { AuralisEqualizerAudioProcessor(dspEngine = dspEngine) }
        )
        coordinator.initializeAndPublishInitialState()

        val processor = coordinator.currentProcessor()
        val floatFormat = AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT)
        assertEquals(floatFormat, processor.configure(floatFormat))
        processor.flush(StreamMetadata.DEFAULT)

        // EQ bypassed + limiter enabled: hot peaks limited, quiet samples untouched, preset preserved.
        val bassBypassLimiterOn = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT,
            EqualizerPresets.BASS_BOOST_NAME,
            nowEpochMs = 10L
        ).copy(eqEnabled = false, limiterEnabled = true)
        assertTrue(coordinator.updateState(bassBypassLimiterOn))
        assertEquals(bassBypassLimiterOn, store.load())
        assertEquals(EqualizerPresets.BASS_BOOST.bandsDb, dspEngine.currentSnapshot().bandsDbCopy())
        assertEquals(EqualizerPresets.BASS_BOOST.preampDb.toDouble(), dspEngine.currentSnapshot().preampDb, 0.0)

        processor.queueInput(floatBufferOf(0.3f, 1.5f, -1.5f))
        val limitedOut = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(0.3f, limitedOut.getFloat(), 1e-6f)
        assertEquals(SoftKneeLimiter.CEILING_LINEAR.toFloat(), limitedOut.getFloat(), 1e-6f)
        assertEquals(-SoftKneeLimiter.CEILING_LINEAR.toFloat(), limitedOut.getFloat(), 1e-6f)

        // EQ bypassed + limiter disabled: hot peaks pass through untouched, EQ stays preserved.
        val bassBypassLimiterOff = bassBypassLimiterOn.copy(limiterEnabled = false, updatedAtEpochMs = 20L)
        assertTrue(coordinator.updateState(bassBypassLimiterOff))
        assertEquals(bassBypassLimiterOff, store.load())
        assertEquals(EqualizerPresets.BASS_BOOST.bandsDb, dspEngine.currentSnapshot().bandsDbCopy())

        processor.flush(StreamMetadata.DEFAULT)
        processor.queueInput(floatBufferOf(0.3f, 1.5f, -1.5f))
        val unlimitedOut = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(0.3f, unlimitedOut.getFloat(), 1e-6f)
        assertEquals(1.5f, unlimitedOut.getFloat(), 1e-6f)
        assertEquals(-1.5f, unlimitedOut.getFloat(), 1e-6f)
        coordinator.release()
    }

    @Test
    fun processor_supportsFloatAndPcm16AndUpdatesSnapshotOnFormatChange() {
        val store = AudioProcessingStore(InMemoryKeyValueStore())
        val coordinator = AudioProcessingCoordinator(store = store)
        coordinator.initializeAndPublishInitialState()
        val processor = coordinator.currentProcessor()

        // 48 kHz stereo float PCM: all 12 bands supported (0 bypassed)
        val stereo48kFloat = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(stereo48kFloat, processor.configure(stereo48kFloat))
        processor.flush(StreamMetadata.DEFAULT)

        val snap48k = coordinator.runtimeSnapshot()
        assertTrue(snap48k.isProcessorActive)
        assertEquals(48_000, snap48k.sampleRateHz)
        assertEquals(0, snap48k.bypassedBandMask)
        assertTrue(snap48k.bypassedBandIndices.isEmpty())

        // Switch to 32 kHz mono 16-bit PCM: band 11 (16 kHz) exceeds 0.45 * 32000 and must be bypassed.
        val mono32kPcm16 = AudioFormat(32_000, 1, C.ENCODING_PCM_16BIT)
        assertEquals(mono32kPcm16, processor.configure(mono32kPcm16))
        processor.flush(StreamMetadata.DEFAULT)

        val snap32k = coordinator.runtimeSnapshot()
        assertTrue(snap32k.isProcessorActive)
        assertEquals(32_000, snap32k.sampleRateHz)
        assertEquals(1 shl 11, snap32k.bypassedBandMask)
        assertEquals(listOf(11), snap32k.bypassedBandIndices)
        assertTrue(snap32k.isBandBypassed(11))
        assertFalse(snap32k.isBandBypassed(10))

        // 16-bit PCM with EQ bypassed and limiter ON produces valid clamped short samples.
        assertTrue(coordinator.updateState(AudioProcessingState.DEFAULT.copy(eqEnabled = false, limiterEnabled = true)))
        processor.flush(StreamMetadata.DEFAULT)
        val pcm16Input = pcm16BufferOf(0, 16_384, -16_384, 32_767, -32_768)
        processor.queueInput(pcm16Input)
        val pcm16Output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(10, pcm16Output.remaining())
        assertEquals(0.toShort(), pcm16Output.getShort())
        assertEquals(16_384.toShort(), pcm16Output.getShort())
        assertEquals((-16_384).toShort(), pcm16Output.getShort())
        val limitedPos = pcm16Output.getShort().toInt()
        val limitedNeg = pcm16Output.getShort().toInt()
        assertTrue(limitedPos in 29_000..32_767)
        assertTrue(limitedNeg in -32_768..-29_000)
        coordinator.release()
    }

    @Test
    fun processor_unsupportedFormatsBypassCleanlyAndClearActiveSnapshot() {
        val store = AudioProcessingStore(InMemoryKeyValueStore())
        val coordinator = AudioProcessingCoordinator(store = store)
        coordinator.initializeAndPublishInitialState()
        val processor = coordinator.currentProcessor()

        // Start in a valid format first to verify transitions to unsupported formats clear state.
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
            assertEquals(AudioProcessingSessionContract.ALL_BANDS_MASK, snap.bypassedBandMask)
        }
        coordinator.release()
    }

    @Test
    fun lifecycle_flushRetainsSettingsClearsDelayLinesAndReleaseIsolatesInstances() {
        val storeA = AudioProcessingStore(InMemoryKeyValueStore())
        val coordinatorA = AudioProcessingCoordinator(store = storeA)
        val boosted = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
            bandIndex = 5, // 1 kHz
            gainDb = 12.0f,
            nowEpochMs = 100L
        )
        assertTrue(coordinatorA.updateState(boosted))

        val processorA = coordinatorA.currentProcessor()
        val format = AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT)
        assertEquals(format, processorA.configure(format))
        processorA.flush(StreamMetadata.DEFAULT)

        // Excite the peaking filter with an impulse to create ringing tail in delay lines.
        val impulse = FloatArray(64)
        impulse[0] = 0.5f
        processorA.queueInput(floatBufferOf(*impulse))
        val ringOut = processorA.output.order(ByteOrder.nativeOrder())
        val ringSamples = FloatArray(ringOut.remaining() / 4) { ringOut.getFloat() }
        assertTrue(ringSamples.drop(1).any { abs(it) > 1e-4f })

        // Flush simulates seek: delay lines must clear while settings remain active.
        processorA.flush(StreamMetadata.DEFAULT)
        processorA.queueInput(floatBufferOf(*FloatArray(64)))
        val afterFlushOut = processorA.output.order(ByteOrder.nativeOrder())
        val afterFlushSamples = FloatArray(afterFlushOut.remaining() / 4) { afterFlushOut.getFloat() }
        assertTrue(afterFlushSamples.all { it == 0.0f })
        assertTrue(processorA.isEqEnabled)
        assertTrue(processorA.isFormatSupportedAndActive)

        // Reset clears active format while retaining published settings for next configure().
        processorA.reset()
        assertFalse(processorA.isFormatSupportedAndActive)
        assertEquals(0, processorA.currentSampleRateHz)
        assertTrue(processorA.isEqEnabled)

        // Reconfigure on restart immediately picks up the retained boosted curve.
        assertEquals(format, processorA.configure(format))
        processorA.flush(StreamMetadata.DEFAULT)
        val sine = FloatArray(512) { frame -> (0.2 * sin(2.0 * PI * 1000.0 * frame / 48_000.0)).toFloat() }
        processorA.queueInput(floatBufferOf(*sine))
        val restartedOut = processorA.output.order(ByteOrder.nativeOrder())
        val restartedPeak = FloatArray(restartedOut.remaining() / 4) { abs(restartedOut.getFloat()) }.maxOrNull() ?: 0.0f
        assertTrue("Expected +12 dB boost to persist across reset/reconfigure", restartedPeak > 0.4f)

        // A second independent coordinator/player instance must not inherit instance A's state.
        val coordinatorB = AudioProcessingCoordinator(store = AudioProcessingStore(InMemoryKeyValueStore()))
        coordinatorB.initializeAndPublishInitialState()
        assertNotSame(processorA, coordinatorB.currentProcessor())
        assertFalse(coordinatorB.currentProcessor().isEqEnabled)
        assertTrue(coordinatorB.currentProcessor().isLimiterEnabled)
        assertEquals(AudioProcessingState.DEFAULT, coordinatorB.currentAudioProcessingState())

        // Release is idempotent, clears active telemetry, and blocks further mutations/access.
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
        assertTrue("Expected IllegalStateException when requesting processors after release", accessFailed)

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
            eqEnabled = true,
            limiterEnabled = false,
            activePresetName = null,
            preampDb = -3.5f,
            bandsDb = EqualizerPresets.VOCAL.bandsDb,
            savedCustomSettings = CustomEqualizerSettings(
                preampDb = -1.5f,
                bandsDb = EqualizerPresets.ACOUSTIC.bandsDb
            ),
            updatedAtEpochMs = 1_700_000_000_000L
        )
        val encoded = AudioProcessingSessionContract.encodeStatePayload(state)
        assertEquals(state, AudioProcessingSessionContract.decodeAndValidateStatePayload(encoded))

        // Invalid payloads must be rejected cleanly.
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(null))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(""))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload("corrupt"))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(encoded.dropLast(4)))
        assertNull(AudioProcessingSessionContract.decodeAndValidateStatePayload(encoded + "S1:x;"))

        // Valid active snapshot masks out-of-range bits above 12 bands.
        val validSnapshot = AudioProcessingSessionContract.validateAndDecodeSnapshot(
            encodedState = encoded,
            isProcessorActive = true,
            sampleRateHz = 32_000,
            bypassedBandMask = (1 shl 11) or (1 shl 20)
        )
        assertNotNull(validSnapshot)
        assertTrue(validSnapshot!!.isProcessorActive)
        assertEquals(32_000, validSnapshot.sampleRateHz)
        assertEquals(1 shl 11, validSnapshot.bypassedBandMask)
        assertEquals(listOf(11), validSnapshot.bypassedBandIndices)

        // Invalid sample rate forces inactive status and all-bands mask.
        val invalidRateSnapshot = AudioProcessingSessionContract.validateAndDecodeSnapshot(
            encodedState = encoded,
            isProcessorActive = true,
            sampleRateHz = -48_000,
            bypassedBandMask = 0
        )
        assertNotNull(invalidRateSnapshot)
        assertFalse(invalidRateSnapshot!!.isProcessorActive)
        assertEquals(0, invalidRateSnapshot.sampleRateHz)
        assertEquals(AudioProcessingSessionContract.ALL_BANDS_MASK, invalidRateSnapshot.bypassedBandMask)

        // Inactive flag forces zero sample rate and all-bands mask even if non-zero passed.
        val inactiveSnapshot = AudioProcessingSessionContract.validateAndDecodeSnapshot(
            encodedState = encoded,
            isProcessorActive = false,
            sampleRateHz = 48_000,
            bypassedBandMask = 0
        )
        assertNotNull(inactiveSnapshot)
        assertFalse(inactiveSnapshot!!.isProcessorActive)
        assertEquals(0, inactiveSnapshot.sampleRateHz)
        assertEquals(AudioProcessingSessionContract.ALL_BANDS_MASK, inactiveSnapshot.bypassedBandMask)
        assertEquals(AudioProcessingRuntimeSnapshot.DEFAULT.bypassedBandMask, inactiveSnapshot.bypassedBandMask)

        // Corrupt state payload rejects the entire snapshot.
        assertNull(
            AudioProcessingSessionContract.validateAndDecodeSnapshot(
                encodedState = "bad",
                isProcessorActive = true,
                sampleRateHz = 48_000,
                bypassedBandMask = 0
            )
        )
    }

    @Test
    fun processor_pcm16RoundingBoundsAndPartialFramesPreserveBufferContracts() {
        val processor = AuralisEqualizerAudioProcessor()
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(format, processor.configure(format))
        processor.updateProcessingState(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                preampDb = 6.0f
            )
        )
        processor.flush(StreamMetadata.DEFAULT)

        // Two complete stereo frames (8 bytes) plus 3 trailing partial-frame bytes.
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

        // Only whole frames (8 bytes) are consumed; trailing partial frame remains intact.
        assertEquals(8, input.position())
        assertEquals(3, input.remaining())
        assertEquals(originalLimit, input.limit())
        assertEquals(originalOrder, input.order())

        val output = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(8, output.remaining())
        // +6 dB preamp clips full-scale extremes safely to Short.MIN_VALUE / Short.MAX_VALUE.
        assertEquals(Short.MIN_VALUE, output.getShort())
        assertEquals(Short.MAX_VALUE, output.getShort())
        // Small values (+1 / -1) scale accurately (~2x) and keep exact opposite symmetry.
        val posSmall = output.getShort().toInt()
        val negSmall = output.getShort().toInt()
        assertEquals(2, posSmall)
        assertEquals(-2, negSmall)

        // Trailing partial frame alone produces no output and leaves position untouched.
        processor.queueInput(input)
        assertEquals(8, input.position())
        assertEquals(3, input.remaining())
        processor.reset()
    }

    @Test
    fun processor_chunkBoundarySplittingMatchesContinuousProcessingWithBufferReuse() {
        val state = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
            EqualizerPresets.BASS_BOOST_NAME
        )
        val chunkedProcessor = AuralisEqualizerAudioProcessor(scratchCapacityFrames = 64)
        val singleChunkProcessor = AuralisEqualizerAudioProcessor(scratchCapacityFrames = 512)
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
            val freq = if (idx % 2 == 0) 62.0 else 1000.0
            (0.25 * sin(2.0 * PI * freq * frame / 48_000.0)).toFloat()
        }

        // Process repeatedly to exercise Media3 reusable output buffer and scratch buffer reuse.
        repeat(3) {
            val chunkedIn = floatBufferOf(*samples)
            val singleIn = floatBufferOf(*samples)
            chunkedProcessor.queueInput(chunkedIn)
            singleChunkProcessor.queueInput(singleIn)
            val chunkedOut = chunkedProcessor.output.order(ByteOrder.nativeOrder())
            val singleOut = singleChunkProcessor.output.order(ByteOrder.nativeOrder())
            assertEquals(samples.size * 4, chunkedOut.remaining())
            assertEquals(singleOut.remaining(), chunkedOut.remaining())
            for (i in samples.indices) {
                assertEquals(
                    "Chunk boundary mismatch at sample $i",
                    singleOut.getFloat(),
                    chunkedOut.getFloat(),
                    0.0f
                )
            }
        }
        chunkedProcessor.reset()
        singleChunkProcessor.reset()
    }

    @Test
    fun processor_dualDeckMirrorStateProducesConsistentOutputForCrossfade() {
        val state = AudioProcessingOperations.applyPreset(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = true,
                preampDb = -2.0f
            ),
            EqualizerPresets.BASS_BOOST_NAME
        )
        val primaryDeck = AuralisEqualizerAudioProcessor()
        val outgoingDeck = AuralisEqualizerAudioProcessor()

        // Mirror CrossfadePlaybackCoordinator behavior: identical immutable state on separate engines.
        primaryDeck.updateProcessingState(state)
        outgoingDeck.updateProcessingState(state)

        val floatFormat = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(floatFormat, primaryDeck.configure(floatFormat))
        assertEquals(floatFormat, outgoingDeck.configure(floatFormat))
        primaryDeck.flush(StreamMetadata.DEFAULT)
        outgoingDeck.flush(StreamMetadata.DEFAULT)

        val frames = 192
        val floatSamples = FloatArray(frames * 2) { idx ->
            val frame = idx / 2
            (0.3 * sin(2.0 * PI * 125.0 * frame / 48_000.0)).toFloat()
        }
        primaryDeck.queueInput(floatBufferOf(*floatSamples))
        outgoingDeck.queueInput(floatBufferOf(*floatSamples))
        val primaryOut = primaryDeck.output.order(ByteOrder.nativeOrder())
        val outgoingOut = outgoingDeck.output.order(ByteOrder.nativeOrder())
        assertEquals(primaryOut.remaining(), outgoingOut.remaining())
        for (i in floatSamples.indices) {
            assertEquals("Float deck mismatch at $i", primaryOut.getFloat(), outgoingOut.getFloat(), 0.0f)
        }

        // Verify PCM16 parity as well.
        val pcm16Format = AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        assertEquals(pcm16Format, primaryDeck.configure(pcm16Format))
        assertEquals(pcm16Format, outgoingDeck.configure(pcm16Format))
        primaryDeck.flush(StreamMetadata.DEFAULT)
        outgoingDeck.flush(StreamMetadata.DEFAULT)

        val pcm16Samples = ShortArray(frames * 2) { idx ->
            val frame = idx / 2
            (10_000.0 * sin(2.0 * PI * 250.0 * frame / 44_100.0)).toInt().toShort()
        }
        primaryDeck.queueInput(pcm16BufferOf(*pcm16Samples))
        outgoingDeck.queueInput(pcm16BufferOf(*pcm16Samples))
        val primaryPcm = primaryDeck.output.order(ByteOrder.nativeOrder())
        val outgoingPcm = outgoingDeck.output.order(ByteOrder.nativeOrder())
        assertEquals(primaryPcm.remaining(), outgoingPcm.remaining())
        for (i in pcm16Samples.indices) {
            assertEquals("PCM16 deck mismatch at $i", primaryPcm.getShort(), outgoingPcm.getShort())
        }

        primaryDeck.reset()
        outgoingDeck.reset()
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
