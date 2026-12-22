package com.auralis.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.util.UnstableApi
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.media3.AuralisEqualizerAudioProcessor
import com.auralis.music.audio.media3.AudioPipelineTimingCodec
import com.auralis.music.audio.media3.AudioPipelineTimingEvent
import com.auralis.music.audio.media3.AudioPipelineTimingRingBuffer
import com.auralis.music.audio.media3.AudioProcessorTimingSnapshot
import com.auralis.music.audio.media3.AudioProcessorTimingThresholds
import com.auralis.music.audio.media3.AudioProcessorTimingTracker
import com.auralis.music.playback.PlaybackDiagnosticsRecorder
import com.auralis.music.playback.describeActiveDspConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for Stage 2 audio processor timing instrumentation.
 *
 * Scope note: These tests verify pure timing aggregation, threshold classification, reset
 * semantics, codec/ring-buffer invariants, and unconfigured/configured processor behavior on the
 * JVM. They do NOT reproduce or prove Android hardware audio underruns.
 */
@OptIn(UnstableApi::class)
class AudioProcessorTimingStatsTest {

    @Test
    fun thresholdClassification_enforcesConservativeInclusiveBoundaries() {
        val procThreshold = AudioProcessorTimingThresholds.LONG_PROCESSING_THRESHOLD_NS
        assertEquals(10_000_000L, procThreshold)
        assertFalse(AudioProcessorTimingThresholds.isLongProcessingCall(0L))
        assertFalse(AudioProcessorTimingThresholds.isLongProcessingCall(procThreshold - 1L))
        assertTrue(AudioProcessorTimingThresholds.isLongProcessingCall(procThreshold))
        assertTrue(AudioProcessorTimingThresholds.isLongProcessingCall(procThreshold + 1L))

        val gapThreshold = AudioProcessorTimingThresholds.LONG_INTERVAL_THRESHOLD_NS
        assertEquals(150_000_000L, gapThreshold)
        assertFalse(AudioProcessorTimingThresholds.isLongInterCallInterval(0L))
        assertFalse(AudioProcessorTimingThresholds.isLongInterCallInterval(gapThreshold - 1L))
        assertTrue(AudioProcessorTimingThresholds.isLongInterCallInterval(gapThreshold))
        assertTrue(AudioProcessorTimingThresholds.isLongInterCallInterval(gapThreshold + 1L))
    }

    @Test
    fun tracker_aggregatesBuffersFramesDurationsAndInterCallIntervalsSafely() {
        val tracker = AudioProcessorTimingTracker()

        // Non-positive frame counts are ignored.
        tracker.recordBufferProcessed(entryNanoTime = 1_000L, exitNanoTime = 2_000L, frameCount = 0)
        tracker.recordBufferProcessed(entryNanoTime = 3_000L, exitNanoTime = 4_000L, frameCount = -4)
        val empty = tracker.snapshot(
            isConfigured = true,
            sampleRateHz = 48_000,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_FLOAT
        )
        assertEquals(0L, empty.totalProcessedBuffers)
        assertEquals(0L, empty.totalProcessedFrames)

        // First buffer sets interval anchor without fabricating an inter-call gap.
        tracker.recordBufferProcessed(
            entryNanoTime = 100_000_000L,
            exitNanoTime = 101_500_000L, // 1.50 ms
            frameCount = 512
        )
        // Second buffer: 50 ms gap, 12 ms duration (long processing call).
        tracker.recordBufferProcessed(
            entryNanoTime = 150_000_000L,
            exitNanoTime = 162_000_000L, // 12.00 ms
            frameCount = 1024
        )
        // Third buffer: 200 ms gap (long inter-call interval), backward exit clamped to 0 ms.
        tracker.recordBufferProcessed(
            entryNanoTime = 350_000_000L,
            exitNanoTime = 349_000_000L, // backward delta clamped to 0
            frameCount = 256
        )

        val snap = tracker.snapshot(
            isConfigured = true,
            sampleRateHz = 48_000,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_FLOAT,
            capturedAtMonoNs = 400_000_000L
        )
        assertEquals(3L, snap.totalProcessedBuffers)
        assertEquals(3L, snap.intervalProcessedBuffers)
        assertEquals(1792L, snap.totalProcessedFrames)
        assertEquals(1792L, snap.intervalProcessedFrames)
        assertEquals(0L, snap.lastProcessingDurationNs)
        assertEquals(12_000_000L, snap.maxProcessingDurationNs)
        assertEquals(12_000_000L, snap.lifetimeMaxProcessingDurationNs)
        assertEquals(1L, snap.longProcessingCalls)
        assertEquals(1L, snap.lifetimeLongProcessingCalls)
        assertEquals(200_000_000L, snap.lastInterCallIntervalNs)
        assertEquals(200_000_000L, snap.maxInterCallIntervalNs)
        assertEquals(1L, snap.longIntervalCalls)
        assertEquals("48000Hz/2ch/PCM_FLOAT", snap.formatSummary)
        assertEquals(400_000_000L, snap.capturedAtMonoNs)
        assertEquals("12.00", AudioProcessorTimingSnapshot.formatNsAsMs(snap.maxProcessingDurationNs))
        assertEquals("1.05", AudioProcessorTimingSnapshot.formatNsAsMs(1_050_000L))
    }

    @Test
    fun tracker_resetIntervalStatsPreservesLifetimeCountersAndClearsAnchor() {
        val tracker = AudioProcessorTimingTracker()
        tracker.recordBufferProcessed(
            entryNanoTime = 1_000_000L,
            exitNanoTime = 12_000_000L, // 11 ms (long)
            frameCount = 1000
        )
        tracker.recordBufferProcessed(
            entryNanoTime = 200_000_000L, // 199 ms gap (long)
            exitNanoTime = 201_000_000L,
            frameCount = 500
        )

        val beforeReset = tracker.snapshot(
            isConfigured = true,
            sampleRateHz = 44_100,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_16BIT
        )

        tracker.resetIntervalStats()

        // Previous snapshot must remain immutable and consistent.
        assertEquals(2L, beforeReset.intervalProcessedBuffers)
        assertEquals(1500L, beforeReset.intervalProcessedFrames)
        assertEquals(11_000_000L, beforeReset.maxProcessingDurationNs)
        assertEquals(1L, beforeReset.longIntervalCalls)

        val afterReset = tracker.snapshot(
            isConfigured = true,
            sampleRateHz = 44_100,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_16BIT
        )
        assertEquals(2L, afterReset.totalProcessedBuffers)
        assertEquals(1500L, afterReset.totalProcessedFrames)
        assertEquals(11_000_000L, afterReset.lifetimeMaxProcessingDurationNs)
        assertEquals(1L, afterReset.lifetimeLongProcessingCalls)

        assertEquals(0L, afterReset.intervalProcessedBuffers)
        assertEquals(0L, afterReset.intervalProcessedFrames)
        assertEquals(0L, afterReset.lastInterCallIntervalNs)
        assertEquals(0L, afterReset.maxInterCallIntervalNs)
        assertEquals(0L, afterReset.lastProcessingDurationNs)
        assertEquals(0L, afterReset.maxProcessingDurationNs)
        assertEquals(0L, afterReset.longProcessingCalls)
        assertEquals(0L, afterReset.longIntervalCalls)
        assertEquals(1L, afterReset.intervalResetCount)

        // First buffer after reset must NOT count the 10s gap as an inter-call interval.
        tracker.recordBufferProcessed(
            entryNanoTime = 10_200_000_000L,
            exitNanoTime = 10_201_000_000L,
            frameCount = 256
        )
        val afterFirst = tracker.snapshot(
            isConfigured = true,
            sampleRateHz = 44_100,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_16BIT
        )
        assertEquals(3L, afterFirst.totalProcessedBuffers)
        assertEquals(1L, afterFirst.intervalProcessedBuffers)
        assertEquals(0L, afterFirst.maxInterCallIntervalNs)
        assertEquals(0L, afterFirst.longIntervalCalls)

        // clearIntervalAnchor() skips pause/seek gaps without clearing interval counters.
        tracker.clearIntervalAnchor()
        tracker.recordBufferProcessed(
            entryNanoTime = 50_200_000_000L,
            exitNanoTime = 50_202_000_000L,
            frameCount = 256
        )
        val afterAnchorClear = tracker.snapshot(
            isConfigured = true,
            sampleRateHz = 44_100,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_16BIT
        )
        assertEquals(2L, afterAnchorClear.intervalProcessedBuffers)
        assertEquals(0L, afterAnchorClear.maxInterCallIntervalNs)
        assertEquals(2_000_000L, afterAnchorClear.maxProcessingDurationNs)
    }

    @Test
    fun snapshotAndCodec_normalizeInvalidFormatRoundTripAndBoundEvents() {
        val tracker = AudioProcessorTimingTracker()
        val unconfigured = tracker.snapshot(
            isConfigured = false,
            sampleRateHz = 48_000,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_FLOAT
        )
        assertFalse(unconfigured.isConfigured)
        assertEquals(0, unconfigured.sampleRateHz)
        assertEquals(0, unconfigured.channelCount)
        assertEquals(AudioProcessorTimingSnapshot.ENCODING_INVALID, unconfigured.encodingCode)
        assertEquals("UNCONFIGURED", unconfigured.formatSummary)

        val validSnapshot = AudioProcessorTimingSnapshot(
            totalProcessedBuffers = 12L,
            totalProcessedFrames = 49_152L,
            lifetimeMaxProcessingDurationNs = 3_400_000L,
            lifetimeLongProcessingCalls = 1L,
            intervalProcessedBuffers = 10L,
            intervalProcessedFrames = 40_960L,
            lastInterCallIntervalNs = 85_000_000L,
            maxInterCallIntervalNs = 160_000_000L,
            lastProcessingDurationNs = 900_000L,
            maxProcessingDurationNs = 3_400_000L,
            longProcessingCalls = 1L,
            longIntervalCalls = 1L,
            intervalResetCount = 2L,
            isConfigured = true,
            sampleRateHz = 48_000,
            channelCount = 2,
            encodingCode = AudioProcessorTimingSnapshot.ENCODING_PCM_FLOAT,
            capturedAtMonoNs = 999_999L
        )
        assertEquals(validSnapshot, AudioPipelineTimingCodec.decodeSnapshot(AudioPipelineTimingCodec.encodeSnapshot(validSnapshot)))
        assertNull(AudioPipelineTimingCodec.decodeSnapshot(null))
        assertNull(AudioPipelineTimingCodec.decodeSnapshot(""))
        assertNull(AudioPipelineTimingCodec.decodeSnapshot("broken:payload"))

        val ring = AudioPipelineTimingRingBuffer(maxEntries = 2)
        repeat(3) { idx ->
            ring.record(
                trigger = "SCREEN_OFF+$idx",
                timestampEpochMs = 1_000L + idx,
                monotonicNs = 5_000L + idx,
                audioSessionId = "42",
                playbackState = "STATE_READY",
                playWhenReady = true,
                isPlaying = true,
                suppressionReason = "NONE",
                dspConfigSummary = describeActiveDspConfig(AudioProcessingState.DEFAULT),
                timing = validSnapshot
            )
        }
        val buffered = ring.snapshot()
        assertEquals(2, buffered.size)
        assertEquals(listOf(2L, 3L), buffered.map(AudioPipelineTimingEvent::sequence))
        assertEquals(buffered, AudioPipelineTimingCodec.decodeEvents(AudioPipelineTimingCodec.encodeEvents(buffered)))
        assertTrue(AudioPipelineTimingCodec.decodeEvents("corrupt").isEmpty())

        val recorder = PlaybackDiagnosticsRecorder()
        val updated = recorder.updatePipelineTiming(
            processorTiming = validSnapshot,
            screenTimingSnapshots = buffered
        )
        assertEquals(validSnapshot, updated.processorTiming)
        assertEquals(buffered, updated.screenTimingSnapshots)
    }

    @Test
    fun processor_handlesUnconfiguredUnsupportedResetAndConfiguredPcmSafely() {
        val processor = AuralisEqualizerAudioProcessor()

        // Unconfigured processor returns clean unconfigured snapshot and ignores queueInput().
        val initial = processor.timingSnapshot()
        assertFalse(initial.isConfigured)
        assertEquals(0, initial.sampleRateHz)
        assertEquals(0, initial.channelCount)
        assertEquals(0L, initial.totalProcessedBuffers)
        assertEquals("UNCONFIGURED", initial.formatSummary)

        val rawFloat = ByteBuffer.allocateDirect(16)
            .order(ByteOrder.nativeOrder())
            .apply {
                putFloat(0.25f)
                putFloat(-0.25f)
                putFloat(0.5f)
                putFloat(-0.5f)
                flip()
            }
        processor.queueInput(rawFloat)
        assertEquals(0L, processor.timingSnapshot().totalProcessedBuffers)

        // Unsupported format (e.g., 24-bit PCM / invalid encoding) stays unconfigured cleanly.
        val unsupported = AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT)
        assertEquals(AudioFormat.NOT_SET, processor.configure(unsupported))
        assertFalse(processor.timingSnapshot().isConfigured)

        // Supported Float PCM processes unchanged audio and updates timing counters.
        val floatFormat = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(floatFormat, processor.configure(floatFormat))
        processor.flush(StreamMetadata.DEFAULT)
        rawFloat.rewind()
        processor.queueInput(rawFloat)
        val out = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(0.25f, out.getFloat(), 1e-6f)
        assertEquals(-0.25f, out.getFloat(), 1e-6f)

        val afterProcess = processor.timingSnapshot()
        assertTrue(afterProcess.isConfigured)
        assertEquals(48_000, afterProcess.sampleRateHz)
        assertEquals(2, afterProcess.channelCount)
        assertEquals("PCM_FLOAT", afterProcess.encodingLabel)
        assertEquals(1L, afterProcess.totalProcessedBuffers)
        assertEquals(2L, afterProcess.totalProcessedFrames)

        // Interval reset clears interval counts without clearing lifetime counts.
        processor.resetTimingIntervalStats()
        val afterResetStats = processor.timingSnapshot()
        assertEquals(1L, afterResetStats.totalProcessedBuffers)
        assertEquals(0L, afterResetStats.intervalProcessedBuffers)
        assertEquals(1L, afterResetStats.intervalResetCount)

        // Processor reset clears active format metadata while preserving lifetime counts.
        processor.reset()
        val afterProcessorReset = processor.timingSnapshot()
        assertFalse(afterProcessorReset.isConfigured)
        assertEquals(0, afterProcessorReset.sampleRateHz)
        assertEquals(0, afterProcessorReset.channelCount)
        assertEquals(1L, afterProcessorReset.totalProcessedBuffers)
    }

    @Test
    fun describeActiveDspConfig_reportsNonSensitiveFlagsOnly() {
        val summary = describeActiveDspConfig(
            AudioProcessingState.DEFAULT.copy(
                eqEnabled = true,
                limiterEnabled = false,
                spatialStereoEnabled = true,
                compressorEnabled = false,
                reverbEnabled = true,
                crossfadeEnabled = false
            )
        )
        assertNotNull(summary)
        assertEquals("eq=on,lim=off,sp=on,comp=off,rev=on,cf=off", summary)
    }
}
