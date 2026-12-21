package com.auralis.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.util.UnstableApi
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.media3.AuralisEqualizerAudioProcessor
import com.auralis.music.audio.visualization.AudioVisualizationTap
import com.auralis.music.playback.AudioProcessingCoordinator
import com.auralis.music.playback.CrossfadeConfig
import com.auralis.music.playback.CrossfadeCurve
import com.auralis.music.playback.CrossfadePhase
import com.auralis.music.playback.CrossfadeStateMachine
import com.auralis.music.playback.KeyValueStore
import com.auralis.music.playback.PlaybackQueueLogic
import com.auralis.music.playback.PlaybackTransitionPolicy
import com.auralis.music.playback.RepeatModeOption
import com.auralis.music.playback.TrackTransitionMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM and Media3 AudioProcessor lifecycle tests for Stage 3 Gapless Playback (Parts 1 & 2):
 * - Explicit precedence between native Media3 gapless playback and overlapping crossfade.
 * - DSP state continuity across compatible same-format transitions (EQ, compressor, reverb).
 * - Proper DSP and visualization-tap resets on sample-rate changes, channel-layout changes,
 *   unsupported formats, explicit seek flushes, and stop/destroy resets.
 * - Single AudioProcessor reuse, zero inserted silence, short chunks, error recovery, and
 *   crossfade cancellation/fallback.
 */
@OptIn(UnstableApi::class)
class GaplessPlaybackTest {

    private class InMemoryKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private class RecordingVisualizationTap : AudioVisualizationTap {
        var formatConfiguredCount: Int = 0
        var lastSampleRateHz: Int = 0
        var lastChannelCount: Int = 0
        var flushCount: Int = 0
        var resetCount: Int = 0
        var totalFramesObserved: Long = 0L

        override fun onFormatConfigured(sampleRateHz: Int, channelCount: Int) {
            formatConfiguredCount++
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
    fun transitionPolicy_enforcesStrictGaplessAndCrossfadePrecedence() {
        val disabled = CrossfadeConfig(enabled = false, durationMs = 4_000L, curve = CrossfadeCurve.EqualPower)
        val enabled = CrossfadeConfig(enabled = true, durationMs = 4_000L, curve = CrossfadeCurve.EqualPower)

        // Paused or end-of-queue yields None
        assertEquals(
            TrackTransitionMode.None,
            PlaybackTransitionPolicy.resolveAutoTransition(
                crossfadeConfig = enabled,
                isPlaying = false,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 178_000L,
                outgoingDurationMs = 180_000L
            ).mode
        )
        assertEquals(
            TrackTransitionMode.None,
            PlaybackTransitionPolicy.resolveAutoTransition(
                crossfadeConfig = enabled,
                isPlaying = true,
                hasNextTrack = false,
                repeatOneEnabled = false,
                outgoingPositionMs = 178_000L,
                outgoingDurationMs = 180_000L
            ).mode
        )

        // Crossfade disabled always selects native Gapless
        assertEquals(
            TrackTransitionMode.Gapless,
            PlaybackTransitionPolicy.resolveAutoTransition(
                crossfadeConfig = disabled,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 178_000L,
                outgoingDurationMs = 180_000L
            ).mode
        )

        // Repeat One always selects seamless native Gapless loop even with crossfade enabled
        assertEquals(
            TrackTransitionMode.Gapless,
            PlaybackTransitionPolicy.resolveAutoTransition(
                crossfadeConfig = enabled,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = true,
                outgoingPositionMs = 178_000L,
                outgoingDurationMs = 180_000L
            ).mode
        )

        // Short outgoing or incoming track falls back cleanly to Gapless
        assertEquals(
            TrackTransitionMode.Gapless,
            PlaybackTransitionPolicy.resolveAutoTransition(
                crossfadeConfig = enabled,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 1_500L,
                outgoingDurationMs = 2_200L,
                incomingDurationMs = 180_000L
            ).mode
        )
        assertEquals(
            TrackTransitionMode.Gapless,
            PlaybackTransitionPolicy.resolveAutoTransition(
                crossfadeConfig = enabled,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 178_000L,
                outgoingDurationMs = 180_000L,
                incomingDurationMs = 2_000L
            ).mode
        )

        // Outside trigger window stays in Gapless mode until entering overlap window
        assertEquals(
            TrackTransitionMode.Gapless,
            PlaybackTransitionPolicy.resolveAutoTransition(
                crossfadeConfig = enabled,
                isPlaying = true,
                hasNextTrack = true,
                repeatOneEnabled = false,
                outgoingPositionMs = 100_000L,
                outgoingDurationMs = 180_000L
            ).mode
        )

        // Eligible inside overlap window selects Crossfade with bounded duration
        val crossfadeDecision = PlaybackTransitionPolicy.resolveAutoTransition(
            crossfadeConfig = enabled,
            isPlaying = true,
            hasNextTrack = true,
            repeatOneEnabled = false,
            outgoingPositionMs = 177_000L,
            outgoingDurationMs = 180_000L,
            incomingDurationMs = 200_000L
        )
        assertEquals(TrackTransitionMode.Crossfade, crossfadeDecision.mode)
        assertEquals(4_000L, crossfadeDecision.effectiveCrossfadeDurationMs)
    }

    @Test
    fun shouldPreserveDspState_onlyMatchesIdenticalValidFormat() {
        assertTrue(PlaybackTransitionPolicy.shouldPreserveDspState(true, 48_000, 2, 48_000, 2))
        assertTrue(PlaybackTransitionPolicy.shouldPreserveDspState(true, 44_100, 1, 44_100, 1))
        assertFalse(PlaybackTransitionPolicy.shouldPreserveDspState(false, 48_000, 2, 48_000, 2))
        assertFalse(PlaybackTransitionPolicy.shouldPreserveDspState(true, 48_000, 2, 44_100, 2))
        assertFalse(PlaybackTransitionPolicy.shouldPreserveDspState(true, 48_000, 2, 48_000, 1))
        assertFalse(PlaybackTransitionPolicy.shouldPreserveDspState(true, 48_000, 1, 48_000, 2))
        assertFalse(PlaybackTransitionPolicy.shouldPreserveDspState(true, 0, 2, 48_000, 2))
        assertFalse(PlaybackTransitionPolicy.shouldPreserveDspState(true, 48_000, 3, 48_000, 3))
    }

    @Test
    fun dspEngine_sameFormatReconfigurePreservesDelayLinesAndReverbTailAndPicksUpNewState() {
        val engine = EqualizerDspEngine()
        assertTrue(engine.configure(sampleRateHz = 48_000, channelCount = 2))

        val initialState = AudioProcessingOperations.setBandGain(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                reverbEnabled = true,
                reverbWetLevel = 0.5f,
                reverbDryLevel = 1.0f
            ),
            bandIndex = 5, // 1 kHz
            gainDb = 9.0f
        )
        engine.updateState(initialState)
        engine.reset()

        // Excite EQ + reverb with an impulse
        val impulse = FloatArray(128)
        impulse[0] = 0.6f
        impulse[1] = 0.6f
        assertTrue(engine.processInterleavedFloat(impulse, frameCount = 64))

        // Same-format reconfigure (simulating consecutive compatible track handoff)
        val updatedState = AudioProcessingOperations.setPreampDb(initialState, preampDb = -2.0f)
        engine.updateState(updatedState)
        assertTrue(engine.configure(sampleRateHz = 48_000, channelCount = 2))
        assertEquals(-2.0, engine.currentSnapshot().preampDb, 0.0)

        // Tail must remain non-zero immediately after same-format configure
        val tail = FloatArray(128)
        assertTrue(engine.processInterleavedFloat(tail, frameCount = 64))
        assertTrue(
            "Compatible same-format reconfigure must preserve EQ/reverb tail",
            tail.any { abs(it) > 1e-4f }
        )

        // Different sample rate must clear residual delay lines cleanly
        assertTrue(engine.configure(sampleRateHz = 44_100, channelCount = 2))
        val afterRateChange = FloatArray(128)
        assertTrue(engine.processInterleavedFloat(afterRateChange, frameCount = 64))
        assertTrue(afterRateChange.all { it == 0.0f })
    }

    @Test
    fun audioProcessor_reusesSingleInstancePreservesStateAcrossSameFormatAndEncodingSwitch() {
        val tap = RecordingVisualizationTap()
        val coordinator = AudioProcessingCoordinator(
            store = AudioProcessingStore(InMemoryKeyValueStore()),
            processorFactory = { AuralisEqualizerAudioProcessor(visualizationTap = tap) }
        )
        coordinator.initializeAndPublishInitialState()
        coordinator.updateState(
            AudioProcessingOperations.setBandGain(
                AudioProcessingState.DEFAULT.copy(eqEnabled = true, limiterEnabled = false),
                bandIndex = 5,
                gainDb = 12.0f
            )
        )

        val processor = coordinator.audioProcessors().single() as AuralisEqualizerAudioProcessor
        assertSame(processor, coordinator.audioProcessors().single())

        // Track 1: 48 kHz stereo PCM float
        val float48k = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(float48k, processor.configure(float48k))
        assertEquals(1, tap.formatConfiguredCount)
        processor.flush(StreamMetadata.DEFAULT)

        val impulse = FloatArray(64)
        impulse[0] = 0.5f
        impulse[1] = 0.5f
        processor.queueInput(floatBufferOf(*impulse))
        val out1 = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(64 * 4, out1.remaining()) // zero inserted or dropped bytes

        // Track 2: compatible 48 kHz stereo PCM float -> DSP tail & tap continuity preserved
        assertEquals(float48k, processor.configure(float48k))
        assertEquals(1, tap.formatConfiguredCount)
        processor.queueInput(floatBufferOf(*FloatArray(64)))
        val out2 = processor.output.order(ByteOrder.nativeOrder())
        val tailSamples = FloatArray(out2.remaining() / 4) { out2.getFloat() }
        assertTrue(tailSamples.any { abs(it) > 1e-4f })

        // Track 3: same 48 kHz stereo switched to PCM_16BIT -> still no tap reset
        val pcm16_48k = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(pcm16_48k, processor.configure(pcm16_48k))
        assertEquals(1, tap.formatConfiguredCount)
        processor.queueInput(pcm16BufferOf(0, 0, 1000, -1000))
        assertEquals(8, processor.output.remaining())

        // Track 4: mono 44.1 kHz change -> tap reconfigured and DSP reset cleanly
        val mono44k = AudioFormat(44_100, 1, C.ENCODING_PCM_FLOAT)
        assertEquals(mono44k, processor.configure(mono44k))
        assertEquals(2, tap.formatConfiguredCount)
        assertEquals(44_100, tap.lastSampleRateHz)
        assertEquals(1, tap.lastChannelCount)

        processor.queueInput(floatBufferOf(*FloatArray(32)))
        val afterFormatChange = processor.output.order(ByteOrder.nativeOrder())
        val zeroSamples = FloatArray(afterFormatChange.remaining() / 4) { afterFormatChange.getFloat() }
        assertTrue(zeroSamples.all { it == 0.0f })

        coordinator.release()
    }

    @Test
    fun audioProcessor_handlesShortChunksUnsupportedFormatRecoverySeekFlushAndRelease() {
        val tap = RecordingVisualizationTap()
        val processor = AuralisEqualizerAudioProcessor(visualizationTap = tap)
        val valid = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(valid, processor.configure(valid))
        assertEquals(1, tap.formatConfiguredCount)

        // Short single-frame chunk passes through with exact byte count (no artificial delay/padding)
        val oneFrame = floatBufferOf(0.25f, -0.25f)
        processor.queueInput(oneFrame)
        val out = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(8, out.remaining())
        assertEquals(0.25f, out.getFloat(), 1e-6f)
        assertEquals(-0.25f, out.getFloat(), 1e-6f)

        // Seek flush notifies tap cleanly while keeping format configured
        processor.flush(StreamMetadata.DEFAULT)
        assertEquals(1, tap.flushCount)
        assertTrue(processor.isFormatSupportedAndActive)

        // Unsupported format returns NOT_SET and clears active state
        val unsupported = AudioFormat(48_000, 6, C.ENCODING_PCM_FLOAT)
        assertEquals(AudioFormat.NOT_SET, processor.configure(unsupported))
        assertFalse(processor.isFormatSupportedAndActive)
        assertTrue(tap.resetCount >= 1)

        // Recovering to valid format re-arms processor and tap cleanly
        assertEquals(valid, processor.configure(valid))
        assertTrue(processor.isFormatSupportedAndActive)
        assertEquals(2, tap.formatConfiguredCount)

        // Reset clears format state cleanly
        processor.reset()
        assertFalse(processor.isFormatSupportedAndActive)
        assertEquals(0, processor.currentSampleRateHz)
    }

    @Test
    fun crossfadeCancellationAndFallbackRestoreGaplessQueueContinuity() {
        val sm = CrossfadeStateMachine(CrossfadeConfig(enabled = true, durationMs = 4_000L))
        val id = sm.beginPrepare("track-1", 1, "track-2", 4_000L, nowMs = 0L)
        assertTrue(id > 0L)
        assertEquals(CrossfadePhase.PREPARING_OUTGOING, sm.phase)

        // Simulate playback error / user seek / timeout fallback cancelling crossfade
        assertTrue(sm.cancel())
        assertEquals(CrossfadePhase.IDLE, sm.phase)
        assertFalse(sm.isTransitionActive)

        // With crossfade disabled after fallback, policy selects native Gapless
        sm.updateConfig(CrossfadeConfig(enabled = false, durationMs = 4_000L))
        val fallbackDecision = PlaybackTransitionPolicy.resolveAutoTransition(
            crossfadeConfig = sm.config,
            isPlaying = true,
            hasNextTrack = true,
            repeatOneEnabled = false,
            outgoingPositionMs = 178_000L,
            outgoingDurationMs = 180_000L
        )
        assertEquals(TrackTransitionMode.Gapless, fallbackDecision.mode)

        // Queue helper preserves manual skip-next order and wrap semantics across Repeat All / Off / One
        // (automatic single-track looping is enforced by ExoPlayer REPEAT_MODE_ONE & PlaybackTransitionPolicy)
        assertEquals(1, PlaybackQueueLogic.nextIndex(0, queueSize = 3, repeatMode = RepeatModeOption.Off))
        assertEquals(0, PlaybackQueueLogic.nextIndex(2, queueSize = 3, repeatMode = RepeatModeOption.All))
        assertNullOrExpected(PlaybackQueueLogic.nextIndex(2, queueSize = 3, repeatMode = RepeatModeOption.Off))
        assertEquals(2, PlaybackQueueLogic.nextIndex(1, queueSize = 3, repeatMode = RepeatModeOption.One))
        assertNullOrExpected(PlaybackQueueLogic.nextIndex(2, queueSize = 3, repeatMode = RepeatModeOption.One))
    }

    private fun assertNullOrExpected(value: Int?) {
        assertEquals(null, value)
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
