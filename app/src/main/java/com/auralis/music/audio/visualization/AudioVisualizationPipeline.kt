package com.auralis.music.audio.visualization

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates the non-blocking audio visualization pipeline:
 * - Audio thread (producer): writes post-DSP interleaved float samples into the bounded
 *   [VisualizationRingBuffer] via [AudioVisualizationTap] — zero locks, zero allocations, zero FFT.
 * - Analysis thread (consumer): invokes [processPendingAndPublish] at the configured cadence to
 *   drain samples, run [SpectrumAnalyzer], [WaveformSampler], and [LoudnessMeter], and publish
 *   an immutable [VisualizationFrame] via [AtomicReference].
 * - UI thread: reads [latestFrame] wait-free without ever touching mutable DSP or ring buffers.
 */
class AudioVisualizationPipeline(
    ringCapacityFrames: Int = VisualizationRingBuffer.DEFAULT_CAPACITY_FRAMES,
    fftSize: Int = SpectrumAnalyzerSpec.DEFAULT_FFT_SIZE
) : AudioVisualizationTap {

    val ringBuffer = VisualizationRingBuffer(ringCapacityFrames)
    private val spectrumAnalyzer = SpectrumAnalyzer(
        fftSize = fftSize,
        bandCount = SpectrumAnalyzerSpec.DEFAULT_BAND_COUNT
    )
    private val waveformSampler = WaveformSampler()
    private val loudnessMeter = LoudnessMeter()

    private val configRef = AtomicReference(VisualizationConfig.DEFAULT)
    private val latestFrameRef = AtomicReference(VisualizationFrame.EMPTY)
    private val sequenceCounter = AtomicLong(0L)

    // Pre-allocated consumer drain arrays (only touched on the analysis thread).
    private val drainLeft = FloatArray(ringBuffer.capacityFrames)
    private val drainRight = FloatArray(ringBuffer.capacityFrames)

    private var observedGeneration: Long = 0L
    private var lastAnalyzeTimestampMs: Long = 0L

    @Volatile
    private var attached: Boolean = true

    @Volatile
    private var released: Boolean = false

    @Volatile
    private var captureActive: Boolean = true

    val currentConfig: VisualizationConfig
        get() = configRef.get()

    val latestFrame: VisualizationFrame
        get() = latestFrameRef.get()

    val isReleased: Boolean
        get() = released

    fun updateConfig(newConfig: VisualizationConfig) {
        configRef.set(newConfig.normalized())
    }

    override fun onFormatConfigured(sampleRateHz: Int, channelCount: Int) {
        if (released) return
        ringBuffer.onFormatConfigured(sampleRateHz, channelCount)
    }

    fun setCaptureActive(active: Boolean) {
        if (released) return
        captureActive = active
    }

    override fun onSamplesProcessed(
        interleavedFloat: FloatArray,
        frameCount: Int,
        offset: Int,
        channelCount: Int
    ) {
        if (released || !captureActive || !configRef.get().enabled) return
        ringBuffer.writeInterleavedFloat(
            buffer = interleavedFloat,
            frameCount = frameCount,
            offset = offset,
            channels = channelCount
        )
    }

    override fun onFlush() {
        if (released) return
        ringBuffer.markDiscontinuity()
    }

    override fun onReset() {
        if (released) return
        ringBuffer.markInactive()
    }

    /**
     * Drains pending audio frames (outside the audio callback), updates all three analyzers,
     * and publishes an immutable [VisualizationFrame]. Returns `true` if further decay/updates
     * are still visually changing while idle/paused.
     */
    fun processPendingAndPublish(
        nowMs: Long,
        isPlaying: Boolean
    ): VisualizationFrame {
        if (released) {
            return VisualizationFrame.EMPTY
        }

        val config = configRef.get()
        if (!config.enabled) {
            ringBuffer.discardPending()
            resetAnalyzers()
            val frame = VisualizationFrame(
                sequence = sequenceCounter.incrementAndGet(),
                timestampMs = nowMs,
                sampleRateHz = ringBuffer.sampleRateHz,
                channelCount = ringBuffer.channelCount,
                isAttached = attached,
                isPlaying = isPlaying,
                hasSignal = false,
                spectrumBands = List(config.spectrumBandCount) { 0.0f },
                spectrumBandFrequenciesHz = spectrumAnalyzer.bandCenterFrequenciesHz(),
                waveformMin = List(config.waveformResolution) { 0.0f },
                waveformMax = List(config.waveformResolution) { 0.0f },
                loudness = LoudnessReading.SILENT,
                droppedFrameCount = ringBuffer.droppedFrameCount
            )
            latestFrameRef.set(frame)
            lastAnalyzeTimestampMs = nowMs
            return frame
        }

        val dtSec = if (lastAnalyzeTimestampMs > 0L && nowMs > lastAnalyzeTimestampMs) {
            ((nowMs - lastAnalyzeTimestampMs).toDouble() / 1000.0).coerceIn(0.004, 0.25)
        } else {
            config.refreshRate.intervalMs.toDouble() / 1000.0
        }
        lastAnalyzeTimestampMs = nowMs

        val currentGen = ringBuffer.currentGeneration
        if (currentGen != observedGeneration) {
            observedGeneration = currentGen
            ringBuffer.discardUpToWatermark()
            resetAnalyzers()
        }

        val sampleRate = ringBuffer.sampleRateHz
        val channels = ringBuffer.channelCount
        spectrumAnalyzer.configure(sampleRateHz = sampleRate, bandCount = config.spectrumBandCount)

        val drained = if (ringBuffer.isFormatActive && sampleRate > 0) {
            ringBuffer.drainInto(drainLeft, drainRight)
        } else {
            ringBuffer.discardPending()
            0
        }

        val spectrumBands: List<Float>
        val loudness: LoudnessReading
        if (drained > 0) {
            if (channels <= 1) {
                spectrumAnalyzer.pushMonoSamples(drainLeft, drained)
                waveformSampler.pushMonoSamples(drainLeft, drained)
            } else {
                spectrumAnalyzer.pushStereoSamples(drainLeft, drainRight, drained)
                waveformSampler.pushStereoSamples(drainLeft, drainRight, drained)
            }
            spectrumBands = spectrumAnalyzer.analyze(
                sensitivityDb = config.sensitivityDb,
                dtSec = dtSec
            )
            loudness = loudnessMeter.update(
                left = drainLeft,
                right = drainRight,
                frameCount = drained,
                channelCount = channels,
                dtSec = dtSec
            )
        } else {
            spectrumBands = spectrumAnalyzer.decayOnly(dtSec)
            loudness = loudnessMeter.decayOnly(dtSec)
        }

        val (waveMin, waveMax) = waveformSampler.snapshot(config.waveformResolution)
        val hasSignal = drained > 0 || spectrumAnalyzer.hasVisibleEnergy() || loudnessMeter.hasVisibleEnergy()

        val frame = VisualizationFrame(
            sequence = sequenceCounter.incrementAndGet(),
            timestampMs = nowMs,
            sampleRateHz = sampleRate,
            channelCount = channels,
            isAttached = attached && ringBuffer.isFormatActive && sampleRate > 0,
            isPlaying = isPlaying,
            hasSignal = hasSignal,
            spectrumBands = spectrumBands,
            spectrumBandFrequenciesHz = spectrumAnalyzer.bandCenterFrequenciesHz(),
            waveformMin = waveMin,
            waveformMax = waveMax,
            loudness = loudness,
            droppedFrameCount = ringBuffer.droppedFrameCount
        )
        latestFrameRef.set(frame)
        return frame
    }

    /**
     * Returns true when analyzers still hold non-zero energy that should continue decaying cleanly
     * even after playback pauses or stops emitting new PCM frames.
     */
    fun needsDecayTick(): Boolean =
        !released && (spectrumAnalyzer.hasVisibleEnergy() || loudnessMeter.hasVisibleEnergy())

    /**
     * Resets all analyzer histories and publishes an empty snapshot.
     */
    fun reset() {
        ringBuffer.markDiscontinuity()
        ringBuffer.discardPending()
        observedGeneration = ringBuffer.currentGeneration
        resetAnalyzers()
        lastAnalyzeTimestampMs = 0L
        latestFrameRef.set(VisualizationFrame.EMPTY)
    }

    /**
     * Releases the pipeline permanently and clears published visualization state.
     */
    fun release() {
        if (released) return
        released = true
        attached = false
        ringBuffer.markInactive()
        ringBuffer.discardPending()
        resetAnalyzers()
        lastAnalyzeTimestampMs = 0L
        latestFrameRef.set(VisualizationFrame.EMPTY)
    }

    private fun resetAnalyzers() {
        spectrumAnalyzer.reset()
        waveformSampler.reset()
        loudnessMeter.reset()
    }
}

/**
 * Lightweight in-process bridge connecting the single active [AuralisPlaybackService]'s
 * [AudioVisualizationPipeline] to foreground UI screens without Binder IPC Bundle churn.
 *
 * When [activeConsumerCount] is `0`, the service stops its off-audio-thread FFT scheduler
 * completely so visualization costs zero CPU while Audio Lab is closed or backgrounded.
 */
object AudioVisualizationHub {
    private val pipelineRef = AtomicReference<AudioVisualizationPipeline?>(null)
    private val configRef = AtomicReference(VisualizationConfig.DEFAULT)
    private val consumerCount = AtomicInteger(0)

    @Volatile
    private var consumerChangedListener: ((Int) -> Unit)? = null

    val activeConsumerCount: Int
        get() = consumerCount.get().coerceAtLeast(0)

    val isAttached: Boolean
        get() = pipelineRef.get()?.let { !it.isReleased } ?: false

    fun attach(
        pipeline: AudioVisualizationPipeline,
        onConsumerCountChanged: ((Int) -> Unit)? = null
    ) {
        pipeline.updateConfig(configRef.get())
        consumerChangedListener = onConsumerCountChanged
        pipelineRef.set(pipeline)
        onConsumerCountChanged?.invoke(activeConsumerCount)
    }

    fun detach(pipeline: AudioVisualizationPipeline) {
        if (pipelineRef.compareAndSet(pipeline, null)) {
            consumerChangedListener = null
        }
    }

    fun acquireConsumer(): Int {
        val count = consumerCount.incrementAndGet()
        consumerChangedListener?.invoke(count)
        return count
    }

    fun releaseConsumer(): Int {
        val updated = consumerCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        consumerChangedListener?.invoke(updated)
        return updated
    }

    fun currentConfig(): VisualizationConfig = configRef.get()

    fun updateConfig(config: VisualizationConfig) {
        val normalized = config.normalized()
        configRef.set(normalized)
        pipelineRef.get()?.updateConfig(normalized)
        // Re-notify scheduler in case enabled/refreshRate changed while a consumer is attached.
        consumerChangedListener?.invoke(activeConsumerCount)
    }

    fun latestFrame(): VisualizationFrame =
        pipelineRef.get()?.latestFrame ?: VisualizationFrame.EMPTY

    /** Testing / cleanup helper resetting hub state between isolated JVM unit tests. */
    internal fun resetForTesting() {
        pipelineRef.set(null)
        consumerChangedListener = null
        consumerCount.set(0)
        configRef.set(VisualizationConfig.DEFAULT)
    }
}
