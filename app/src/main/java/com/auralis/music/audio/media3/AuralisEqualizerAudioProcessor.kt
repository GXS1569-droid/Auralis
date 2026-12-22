package com.auralis.music.audio.media3

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.EqualizerDspEngine
import com.auralis.music.audio.dsp.EqualizerSpec
import com.auralis.music.audio.visualization.AudioVisualizationTap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Media3 [BaseAudioProcessor] bridge connecting ExoPlayer's PCM audio pipeline to the
 * pure-Kotlin [EqualizerDspEngine].
 *
 * Supported formats:
 * - Encodings: [C.ENCODING_PCM_FLOAT] (32-bit float, direct Float processing) and
 *   [C.ENCODING_PCM_16BIT] (16-bit signed linear PCM, safely converted to/from Float with
 *   explicit range clamping and non-finite guards).
 * - Channels: mono (`1`) and stereo (`2`).
 * - Sample rates: any positive sample rate (`> 0 Hz`). Frequencies at or above `0.45 * fs`
 *   are safely bypassed inside [EqualizerDspEngine] and reflected in [currentBypassedBandMask].
 * - Unsupported encodings (e.g., 24-bit, 32-bit int, compressed) or channel counts (`> 2`)
 *   return [AudioFormat.NOT_SET] from [onConfigure] so Media3 cleanly skips this processor.
 *
 * Lifecycle & state guarantees:
 * - Stays active for all supported formats (even while EQ is bypassed) so mid-stream EQ,
 *   Spatial Stereo, Dynamic Compressor, and Room Reverb enable/bypass transitions crossfade
 *   smoothly without flushing `AudioSink` and so the independent soft-knee limiter keeps
 *   protecting output when enabled.
 * - [onFlush] and [onReset] clear DSP delay-line/envelope/reverb-tail state without discarding
 *   published EQ, Spatial Stereo, Dynamic Compressor, Room Reverb, or limiter settings.
 * - Does not access Android UI or persistence APIs.
 *
 * Real-time behavior:
 * - Uses a pre-allocated reusable [FloatArray] chunk buffer (`DEFAULT_SCRATCH_FRAMES` frames)
 *   and Media3's reusable [replaceOutputBuffer] — zero per-chunk array allocations, no locks,
 *   no logging, no I/O, and no coroutine/UI operations in [queueInput].
 * - Parameter updates flow wait-free via [EqualizerDspEngine.updateState]'s `AtomicReference`.
 * - Indexed reads advance `inputBuffer.position()` strictly by consumed whole-frame bytes
 *   without altering `inputBuffer`'s backing bytes, limit, or byte order.
 */
@OptIn(UnstableApi::class)
class AuralisEqualizerAudioProcessor(
    private val dspEngine: EqualizerDspEngine = EqualizerDspEngine(),
    scratchCapacityFrames: Int = DEFAULT_SCRATCH_FRAMES,
    private val visualizationTap: AudioVisualizationTap? = null,
    private val onLifecycleEvent: ((event: String, detail: String) -> Unit)? = null
) : BaseAudioProcessor() {

    private val chunkCapacityFrames: Int = scratchCapacityFrames.coerceAtLeast(MIN_SCRATCH_FRAMES)
    private var scratchSamples: FloatArray = EMPTY_FLOAT_ARRAY
    private val timingTracker = AudioProcessorTimingTracker()

    @Volatile
    private var activeEncoding: Int = C.ENCODING_INVALID

    @Volatile
    private var activeChannelCount: Int = 0
    private var activeBytesPerFrame: Int = 0

    @Volatile
    private var activeSampleRateHz: Int = 0

    @Volatile
    private var activeBypassedBandMask: Int = ALL_BANDS_MASK

    @Volatile
    private var processorConfigured: Boolean = false

    /** Live sample rate in Hz of the currently configured stream, or `0` when inactive. */
    val currentSampleRateHz: Int
        get() = activeSampleRateHz

    /** Live Nyquist-bypass bitmask reported by [EqualizerDspEngine] for the current format. */
    val currentBypassedBandMask: Int
        get() = activeBypassedBandMask

    /** True when configured with a supported PCM format and channel layout. */
    val isFormatSupportedAndActive: Boolean
        get() = processorConfigured

    /** True when the latest published DSP snapshot enables the 12-band EQ + preamp stage. */
    val isEqEnabled: Boolean
        get() = dspEngine.isEqEnabled

    /** True when the latest published DSP snapshot enables the independent soft-knee limiter. */
    val isLimiterEnabled: Boolean
        get() = dspEngine.isLimiterEnabled

    /** True when the latest published DSP snapshot enables the independent Spatial Stereo stage. */
    val isSpatialStereoEnabled: Boolean
        get() = dspEngine.isSpatialStereoEnabled

    /** Latest published Spatial Stereo width parameter in `[0.0, 2.0]` (neutral `1.0`). */
    val spatialStereoWidth: Float
        get() = dspEngine.spatialStereoWidth

    /** True when the latest published DSP snapshot enables the independent Dynamic Compressor stage. */
    val isCompressorEnabled: Boolean
        get() = dspEngine.isCompressorEnabled

    /** True when the latest published DSP snapshot enables the independent Room Reverb stage. */
    val isReverbEnabled: Boolean
        get() = dspEngine.isReverbEnabled

    /**
     * Publishes updated EQ/limiter settings to [dspEngine] without blocking the audio thread.
     * Safe to invoke from the main/service thread.
     */
    fun updateProcessingState(state: AudioProcessingState) {
        dspEngine.updateState(state)
    }

    /**
     * Returns a thread-safe, immutable timing and format snapshot without blocking the audio thread.
     */
    fun timingSnapshot(): AudioProcessorTimingSnapshot {
        val configured = processorConfigured
        val sampleRate = activeSampleRateHz
        val channels = activeChannelCount
        val encodingCode = when {
            !configured -> AudioProcessorTimingSnapshot.ENCODING_INVALID
            activeEncoding == C.ENCODING_PCM_FLOAT -> AudioProcessorTimingSnapshot.ENCODING_PCM_FLOAT
            activeEncoding == C.ENCODING_PCM_16BIT -> AudioProcessorTimingSnapshot.ENCODING_PCM_16BIT
            else -> activeEncoding
        }
        return timingTracker.snapshot(
            isConfigured = configured,
            sampleRateHz = sampleRate,
            channelCount = channels,
            encodingCode = encodingCode,
            capturedAtMonoNs = System.nanoTime()
        )
    }

    /**
     * Resets interval timing statistics safely from the control/service thread.
     * Lifetime buffer/frame counters and lifetime max/long-call counters are preserved.
     */
    fun resetTimingIntervalStats() {
        timingTracker.resetIntervalStats()
    }

    /**
     * Validates [inputAudioFormat], configures [dspEngine], and preserves the exact input format
     * on output. Returns [AudioFormat.NOT_SET] for unsupported encodings, channel counts, or
     * sample rates so Media3 skips this processor gracefully.
     */
    @Throws(AudioProcessor.UnhandledAudioFormatException::class)
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        onLifecycleEvent?.invoke(
            "configureRequested",
            "sampleRate=${inputAudioFormat.sampleRate},channels=${inputAudioFormat.channelCount},encoding=${inputAudioFormat.encoding}"
        )
        val encoding = inputAudioFormat.encoding
        val isSupportedEncoding =
            encoding == C.ENCODING_PCM_FLOAT || encoding == C.ENCODING_PCM_16BIT

        val sampleRate = inputAudioFormat.sampleRate
        val channels = inputAudioFormat.channelCount
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_FLOAT -> BYTES_PER_FLOAT
            C.ENCODING_PCM_16BIT -> BYTES_PER_SHORT
            else -> 0
        }
        val expectedBytesPerFrame = channels * bytesPerSample

        if (
            !isSupportedEncoding ||
            sampleRate <= 0 ||
            channels !in EqualizerDspEngine.MIN_SUPPORTED_CHANNELS..EqualizerDspEngine.MAX_SUPPORTED_CHANNELS ||
            expectedBytesPerFrame <= 0 ||
            (inputAudioFormat.bytesPerFrame > 0 && inputAudioFormat.bytesPerFrame != expectedBytesPerFrame)
        ) {
            clearActiveFormatState()
            return AudioFormat.NOT_SET
        }

        if (!dspEngine.configure(sampleRateHz = sampleRate, channelCount = channels)) {
            clearActiveFormatState()
            return AudioFormat.NOT_SET
        }

        val requiredScratchSamples = chunkCapacityFrames * channels
        if (scratchSamples.size < requiredScratchSamples) {
            scratchSamples = FloatArray(requiredScratchSamples)
        }

        val formatChanged =
            !processorConfigured ||
                activeSampleRateHz != sampleRate ||
                activeChannelCount != channels

        activeEncoding = encoding
        activeChannelCount = channels
        activeBytesPerFrame = expectedBytesPerFrame
        activeSampleRateHz = sampleRate
        activeBypassedBandMask = dspEngine.bypassedBandMask
        processorConfigured = true
        onLifecycleEvent?.invoke(
            "configured",
            "sampleRate=${sampleRate},channels=${channels},encoding=${encoding},formatChanged=${formatChanged}"
        )
        if (formatChanged) {
            visualizationTap?.onFormatConfigured(sampleRateHz = sampleRate, channelCount = channels)
        }

        return inputAudioFormat
    }

    /**
     * Processes complete interleaved PCM frames from [inputBuffer] into Media3's reusable
     * output buffer in chunked blocks without allocating per-block arrays or mutating
     * [inputBuffer] contents, limit, or byte order.
     */
    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!processorConfigured) {
            return
        }
        val bytesPerFrame = activeBytesPerFrame
        val channels = activeChannelCount
        val encoding = activeEncoding
        if (bytesPerFrame <= 0 || channels <= 0) {
            return
        }

        val remainingBytes = inputBuffer.remaining()
        if (remainingBytes < bytesPerFrame) {
            return
        }

        val totalFrames = remainingBytes / bytesPerFrame
        val bytesToProcess = totalFrames * bytesPerFrame
        val startPosition = inputBuffer.position()
        val entryNanoTime = System.nanoTime()

        val outputBuffer = replaceOutputBuffer(bytesToProcess)
        outputBuffer.order(ByteOrder.nativeOrder())

        val scratch = scratchSamples
        var framesRemaining = totalFrames
        var readPosition = startPosition

        when (encoding) {
            C.ENCODING_PCM_FLOAT -> {
                while (framesRemaining > 0) {
                    val chunkFrames = if (framesRemaining < chunkCapacityFrames) {
                        framesRemaining
                    } else {
                        chunkCapacityFrames
                    }
                    val chunkSamples = chunkFrames * channels

                    for (i in 0 until chunkSamples) {
                        val raw = inputBuffer.getFloat(readPosition)
                        scratch[i] = if (raw.isFinite()) raw else 0.0f
                        readPosition += BYTES_PER_FLOAT
                    }

                    dspEngine.processInterleavedFloat(scratch, chunkFrames, offset = 0)
                    visualizationTap?.onSamplesProcessed(
                        interleavedFloat = scratch,
                        frameCount = chunkFrames,
                        offset = 0,
                        channelCount = channels
                    )

                    for (i in 0 until chunkSamples) {
                        val processed = scratch[i]
                        outputBuffer.putFloat(if (processed.isFinite()) processed else 0.0f)
                    }

                    framesRemaining -= chunkFrames
                }
            }

            C.ENCODING_PCM_16BIT -> {
                while (framesRemaining > 0) {
                    val chunkFrames = if (framesRemaining < chunkCapacityFrames) {
                        framesRemaining
                    } else {
                        chunkCapacityFrames
                    }
                    val chunkSamples = chunkFrames * channels

                    for (i in 0 until chunkSamples) {
                        scratch[i] = inputBuffer.getShort(readPosition).toFloat() * PCM16_TO_FLOAT
                        readPosition += BYTES_PER_SHORT
                    }

                    dspEngine.processInterleavedFloat(scratch, chunkFrames, offset = 0)
                    visualizationTap?.onSamplesProcessed(
                        interleavedFloat = scratch,
                        frameCount = chunkFrames,
                        offset = 0,
                        channelCount = channels
                    )

                    for (i in 0 until chunkSamples) {
                        outputBuffer.putShort(floatToPcm16(scratch[i]))
                    }

                    framesRemaining -= chunkFrames
                }
            }

            else -> {
                return
            }
        }

        inputBuffer.position(startPosition + bytesToProcess)
        outputBuffer.flip()
        timingTracker.recordBufferProcessed(
            entryNanoTime = entryNanoTime,
            exitNanoTime = System.nanoTime(),
            frameCount = totalFrames
        )
    }

    /**
     * Clears DSP filter delay lines and settles smoothed parameters on seek or stream flush,
     * preserving the user's published EQ and limiter settings.
     */
    override fun onFlush(streamMetadata: StreamMetadata) {
        timingTracker.clearIntervalAnchor()
        onLifecycleEvent?.invoke(
            "flush",
            "sampleRate=${activeSampleRateHz},channels=${activeChannelCount},encoding=${activeEncoding}"
        )
        dspEngine.flush()
        visualizationTap?.onFlush()
    }

    /**
     * Releases format-bound scratch storage and clears DSP delay lines without discarding
     * the user's published EQ and limiter settings snapshot.
     */
    override fun onReset() {
        timingTracker.clearIntervalAnchor()
        onLifecycleEvent?.invoke(
            "reset",
            "sampleRate=${activeSampleRateHz},channels=${activeChannelCount},encoding=${activeEncoding}"
        )
        dspEngine.reset()
        clearActiveFormatState()
        scratchSamples = EMPTY_FLOAT_ARRAY
    }

    private fun clearActiveFormatState() {
        activeEncoding = C.ENCODING_INVALID
        activeChannelCount = 0
        activeBytesPerFrame = 0
        activeSampleRateHz = 0
        activeBypassedBandMask = ALL_BANDS_MASK
        processorConfigured = false
        visualizationTap?.onReset()
    }

    private fun floatToPcm16(sample: Float): Short {
        if (!sample.isFinite()) return 0
        val clamped = sample.coerceIn(-1.0f, 1.0f)
        val scaled = (clamped * FLOAT_TO_PCM16_SCALE)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        return scaled.toShort()
    }

    companion object {
        const val DEFAULT_SCRATCH_FRAMES: Int = 4096
        const val MIN_SCRATCH_FRAMES: Int = EqualizerDspEngine.DEFAULT_CONTROL_BLOCK_FRAMES

        private const val BYTES_PER_SHORT: Int = 2
        private const val BYTES_PER_FLOAT: Int = 4
        private const val FLOAT_TO_PCM16_SCALE: Float = 32768.0f
        private const val PCM16_TO_FLOAT: Float = 1.0f / FLOAT_TO_PCM16_SCALE

        private const val ALL_BANDS_MASK: Int = (1 shl EqualizerSpec.BAND_COUNT) - 1
        private val EMPTY_FLOAT_ARRAY: FloatArray = FloatArray(0)
    }
}
