package com.auralis.music.audio.dsp

import java.util.concurrent.atomic.AtomicReference
import kotlin.math.pow

/**
 * Pure-Kotlin, zero-allocation (during audio processing), lock-free audio effects chain
 * connecting AURALIS's retained real-time DSP processors in fixed order:
 * 1. [SpatialStereoProcessor] (Mid/Side width matrix, stereo only)
 * 2. [DynamicCompressorProcessor] (stereo-linked soft-knee feed-forward compressor)
 * 3. [RoomReverbProcessor] (Schroeder/Freeverb-derived room ambience)
 *
 * When all three effects are disabled and fully settled, [processInterleavedFloat] acts as
 * a neutral passthrough that leaves finite PCM samples bit-exact unchanged while sanitizing
 * any non-finite (`NaN` / `±Infinity`) samples to `0.0f`.
 *
 * Thread safety:
 * - [updateState] may be called concurrently from any control/UI/service thread via a
 *   wait-free [AtomicReference] publication.
 * - [configure], [flush], [reset], and [processInterleavedFloat] are owned sequentially by
 *   the audio rendering thread.
 */
class AudioEffectsDspEngine(
    controlBlockFrames: Int = DEFAULT_CONTROL_BLOCK_FRAMES,
    smoothingTauSeconds: Double = DEFAULT_SMOOTHING_TAU_SECONDS
) {
    private val blockFramesLimit: Int = controlBlockFrames.coerceAtLeast(1)

    private val spatialStereo = SpatialStereoProcessor(
        controlBlockFrames = blockFramesLimit,
        smoothingTauSeconds = smoothingTauSeconds
    )
    private val dynamicCompressor = DynamicCompressorProcessor(
        controlBlockFrames = blockFramesLimit,
        smoothingTauSeconds = smoothingTauSeconds
    )
    private val roomReverb = RoomReverbProcessor(
        controlBlockFrames = blockFramesLimit,
        smoothingTauSeconds = smoothingTauSeconds
    )

    private val publishedSnapshot = AtomicReference(DspParameterSnapshot.DEFAULT)
    private var appliedSnapshot: DspParameterSnapshot = DspParameterSnapshot.DEFAULT

    private var configuredSampleRateHz: Int = 0
    private var configuredChannelCount: Int = 0

    /** Live configured sample rate in Hz, or `0` when unconfigured. */
    val activeSampleRateHz: Int
        get() = configuredSampleRateHz

    /** Live configured channel count (`1` or `2`), or `0` when unconfigured. */
    val activeChannelCount: Int
        get() = configuredChannelCount

    /** True when the latest published snapshot enables Spatial Stereo. */
    val isSpatialStereoEnabled: Boolean
        get() = publishedSnapshot.get().spatialStereoEnabled

    /** Latest published Spatial Stereo width in `[0.0, 2.0]`. */
    val spatialStereoWidth: Float
        get() = publishedSnapshot.get().spatialStereoWidth.toFloat()

    /** True when the latest published snapshot enables the Dynamic Compressor. */
    val isCompressorEnabled: Boolean
        get() = publishedSnapshot.get().compressorEnabled

    /** True when the latest published snapshot enables Room Reverb. */
    val isReverbEnabled: Boolean
        get() = publishedSnapshot.get().reverbEnabled

    /** Most recent stereo-linked compressor gain-reduction value in dB (`<= 0.0`). */
    val currentCompressorGainReductionDb: Double
        get() = dynamicCompressor.currentGainReductionDb

    /**
     * Publishes an updated [AudioProcessingState] snapshot to the audio thread without locks.
     */
    fun updateState(state: AudioProcessingState) {
        val normalized = AudioProcessingOperations.normalize(state)
        publishedSnapshot.set(DspParameterSnapshot.fromState(normalized))
    }

    /**
     * Configures the retained DSP stages for [sampleRateHz] and [channelCount] (`1` or `2`).
     * Returns `false` if the format is unsupported.
     */
    fun configure(sampleRateHz: Int, channelCount: Int): Boolean {
        if (
            sampleRateHz <= 0 ||
            channelCount !in MIN_SUPPORTED_CHANNELS..MAX_SUPPORTED_CHANNELS
        ) {
            configuredSampleRateHz = 0
            configuredChannelCount = 0
            spatialStereo.configure(0, 0)
            dynamicCompressor.configure(0, 0)
            roomReverb.configure(0, 0)
            return false
        }

        val formatChanged =
            configuredSampleRateHz != sampleRateHz ||
                configuredChannelCount != channelCount

        configuredSampleRateHz = sampleRateHz
        configuredChannelCount = channelCount

        val latest = publishedSnapshot.get()
        appliedSnapshot = latest
        applySnapshotTargets(latest)

        if (formatChanged) {
            spatialStereo.configure(sampleRateHz, channelCount)
            dynamicCompressor.configure(sampleRateHz, channelCount)
            roomReverb.configure(sampleRateHz, channelCount)
        }
        return true
    }

    /**
     * Clears transient envelope and reverb-tail state on seek/flush discontinuities while
     * preserving the published effect settings.
     */
    fun flush() {
        val latest = publishedSnapshot.get()
        appliedSnapshot = latest
        applySnapshotTargets(latest)
        spatialStereo.flush()
        dynamicCompressor.flush()
        roomReverb.flush()
    }

    /**
     * Clears transient state on full processor reset while preserving published effect settings.
     */
    fun reset() {
        val latest = publishedSnapshot.get()
        appliedSnapshot = latest
        applySnapshotTargets(latest)
        spatialStereo.reset()
        dynamicCompressor.reset()
        roomReverb.reset()
    }

    /**
     * Processes [frameCount] interleaved Float32 PCM frames starting at [offset] in place.
     *
     * Runs Spatial Stereo -> Dynamic Compressor -> Room Reverb in fixed control blocks.
     * Performs zero allocations and acquires no locks.
     * Returns `true` when frames were processed, or `false` if unconfigured or bounds are invalid.
     */
    fun processInterleavedFloat(
        buffer: FloatArray,
        frameCount: Int,
        offset: Int = 0
    ): Boolean {
        if (frameCount <= 0) return true
        if (offset < 0) return false
        val channels = configuredChannelCount
        if (configuredSampleRateHz <= 0 || channels !in MIN_SUPPORTED_CHANNELS..MAX_SUPPORTED_CHANNELS) {
            return false
        }

        val totalSamples = frameCount.toLong() * channels.toLong()
        val endOffset = offset.toLong() + totalSamples
        if (endOffset > buffer.size.toLong()) return false

        val latest = publishedSnapshot.get()
        if (latest !== appliedSnapshot) {
            appliedSnapshot = latest
            applySnapshotTargets(latest)
        }

        val endIndex = endOffset.toInt()
        if (
            spatialStereo.isFullyBypassed() &&
            dynamicCompressor.isFullyBypassed() &&
            roomReverb.isFullyBypassed()
        ) {
            sanitizeNonFinite(buffer, offset, endIndex)
            return true
        }

        var framesRemaining = frameCount
        var sampleCursor = offset
        while (framesRemaining > 0) {
            val blockFrames = if (framesRemaining < blockFramesLimit) {
                framesRemaining
            } else {
                blockFramesLimit
            }

            spatialStereo.processBlockInPlace(buffer, sampleCursor, blockFrames)
            dynamicCompressor.processBlockInPlace(buffer, sampleCursor, blockFrames)
            roomReverb.processBlockInPlace(buffer, sampleCursor, blockFrames)

            sampleCursor += blockFrames * channels
            framesRemaining -= blockFrames
        }

        sanitizeNonFinite(buffer, offset, endIndex)
        return true
    }

    private fun applySnapshotTargets(snapshot: DspParameterSnapshot) {
        spatialStereo.setTargets(
            enabled = snapshot.spatialStereoEnabled,
            width = snapshot.spatialStereoWidth
        )
        dynamicCompressor.setTargets(
            enabled = snapshot.compressorEnabled,
            thresholdDb = snapshot.compressorThresholdDb,
            ratio = snapshot.compressorRatio,
            attackMs = snapshot.compressorAttackMs,
            releaseMs = snapshot.compressorReleaseMs,
            kneeDb = snapshot.compressorKneeDb,
            makeupGainDb = snapshot.compressorMakeupGainDb
        )
        roomReverb.setTargets(
            enabled = snapshot.reverbEnabled,
            roomSize = snapshot.reverbRoomSize,
            damping = snapshot.reverbDamping,
            wetLevel = snapshot.reverbWetLevel,
            dryLevel = snapshot.reverbDryLevel,
            stereoWidth = snapshot.reverbStereoWidth
        )
    }

    private fun sanitizeNonFinite(buffer: FloatArray, start: Int, end: Int) {
        var i = start
        while (i < end) {
            if (!buffer[i].isFinite()) {
                buffer[i] = 0.0f
            }
            i++
        }
    }

    private data class DspParameterSnapshot(
        val spatialStereoEnabled: Boolean,
        val spatialStereoWidth: Double,
        val compressorEnabled: Boolean,
        val compressorThresholdDb: Double,
        val compressorRatio: Double,
        val compressorAttackMs: Double,
        val compressorReleaseMs: Double,
        val compressorKneeDb: Double,
        val compressorMakeupGainDb: Double,
        val reverbEnabled: Boolean,
        val reverbRoomSize: Double,
        val reverbDamping: Double,
        val reverbWetLevel: Double,
        val reverbDryLevel: Double,
        val reverbStereoWidth: Double
    ) {
        companion object {
            val DEFAULT: DspParameterSnapshot = fromState(AudioProcessingState.DEFAULT)

            fun fromState(state: AudioProcessingState): DspParameterSnapshot =
                DspParameterSnapshot(
                    spatialStereoEnabled = state.spatialStereoEnabled,
                    spatialStereoWidth = state.spatialStereoWidth.toDouble(),
                    compressorEnabled = state.compressorEnabled,
                    compressorThresholdDb = state.compressorThresholdDb.toDouble(),
                    compressorRatio = state.compressorRatio.toDouble(),
                    compressorAttackMs = state.compressorAttackMs.toDouble(),
                    compressorReleaseMs = state.compressorReleaseMs.toDouble(),
                    compressorKneeDb = state.compressorKneeDb.toDouble(),
                    compressorMakeupGainDb = state.compressorMakeupGainDb.toDouble(),
                    reverbEnabled = state.reverbEnabled,
                    reverbRoomSize = state.reverbRoomSize.toDouble(),
                    reverbDamping = state.reverbDamping.toDouble(),
                    reverbWetLevel = state.reverbWetLevel.toDouble(),
                    reverbDryLevel = state.reverbDryLevel.toDouble(),
                    reverbStereoWidth = state.reverbStereoWidth.toDouble()
                )
        }
    }

    companion object {
        const val MIN_SUPPORTED_CHANNELS: Int = 1
        const val MAX_SUPPORTED_CHANNELS: Int = 2
        const val DEFAULT_CONTROL_BLOCK_FRAMES: Int = 32
        const val DEFAULT_SMOOTHING_TAU_SECONDS: Double = 0.010

        /** Converts a decibel gain value to linear amplitude safely. */
        fun dbToLinear(db: Double): Double {
            if (!db.isFinite()) return 1.0
            if (db == 0.0) return 1.0
            val linear = 10.0.pow(db / 20.0)
            return if (linear.isFinite()) linear else 1.0
        }
    }
}
