package com.auralis.music.audio.visualization

import kotlin.math.roundToInt

/**
 * Display refresh cadence options for real-time audio visualization analysis.
 * Only takes effect while playback is active and an Audio Lab consumer is attached.
 */
enum class VisualizationRefreshRate(
    val label: String,
    val fps: Int,
    val intervalMs: Long
) {
    Battery(label = "15 fps", fps = 15, intervalMs = 66L),
    Balanced(label = "30 fps", fps = 30, intervalMs = 33L),
    Smooth(label = "60 fps", fps = 60, intervalMs = 16L)
}

/**
 * Authoritative specification constants for AURALIS's windowed FFT spectrum analyzer.
 */
object SpectrumAnalyzerSpec {
    const val DEFAULT_FFT_SIZE: Int = 1024
    const val MIN_FFT_SIZE: Int = 256
    const val MAX_FFT_SIZE: Int = 4096

    const val DEFAULT_BAND_COUNT: Int = 32
    const val MIN_BAND_COUNT: Int = 8
    const val MAX_BAND_COUNT: Int = 64

    const val MIN_FREQUENCY_HZ: Double = 20.0
    const val MAX_FREQUENCY_HZ: Double = 20_000.0
    const val NYQUIST_SAFETY_FRACTION: Double = 0.48

    const val NOISE_FLOOR_DBFS: Double = -80.0
    const val CEILING_DBFS: Double = 0.0

    const val MIN_SENSITIVITY_DB: Float = -18.0f
    const val MAX_SENSITIVITY_DB: Float = 18.0f
    const val DEFAULT_SENSITIVITY_DB: Float = 0.0f
    const val SENSITIVITY_STEP_DB: Float = 1.0f

    const val DEFAULT_ATTACK_TAU_SEC: Double = 0.015
    const val DEFAULT_RELEASE_TAU_SEC: Double = 0.140
    const val SILENCE_SNAP_EPSILON: Float = 0.002f

    fun normalizeSensitivityDb(rawDb: Float): Float {
        if (!rawDb.isFinite()) return DEFAULT_SENSITIVITY_DB
        val clamped = rawDb.coerceIn(MIN_SENSITIVITY_DB, MAX_SENSITIVITY_DB)
        val snapped = (clamped / SENSITIVITY_STEP_DB).roundToInt() * SENSITIVITY_STEP_DB
        return if (snapped == 0.0f) 0.0f else snapped.coerceIn(MIN_SENSITIVITY_DB, MAX_SENSITIVITY_DB)
    }

    fun normalizeBandCount(rawCount: Int): Int =
        rawCount.coerceIn(MIN_BAND_COUNT, MAX_BAND_COUNT)

    fun normalizeFftSize(rawSize: Int): Int {
        val clamped = rawSize.coerceIn(MIN_FFT_SIZE, MAX_FFT_SIZE)
        var size = MIN_FFT_SIZE
        while (size < clamped && size < MAX_FFT_SIZE) {
            size = size shl 1
        }
        return size
    }
}

/**
 * Authoritative specification constants for AURALIS's bounded rolling waveform envelope view.
 */
object WaveformSpec {
    /** Fixed number of circular envelope buckets retained (~2.7 s at 48 kHz with 256 frames/bucket). */
    const val DEFAULT_HISTORY_BUCKETS: Int = 512

    /** Incoming PCM frames aggregated into one min/max envelope bucket. */
    const val DEFAULT_FRAMES_PER_BUCKET: Int = 256

    const val DEFAULT_RESOLUTION: Int = 128
    const val MIN_RESOLUTION: Int = 16
    const val MAX_RESOLUTION: Int = 512

    fun normalizeResolution(raw: Int): Int = raw.coerceIn(MIN_RESOLUTION, MAX_RESOLUTION)
}

/**
 * Authoritative specification constants for AURALIS's sample-based RMS & sample-peak meter.
 *
 * **Measurement scope:** This meter reports unweighted **sample-based RMS** and **sample-peak**
 * levels in dBFS. It is **not** a standards-compliant ITU-R BS.1770 K-weighted LUFS meter or
 * an oversampled inter-sample true-peak meter.
 */
object LoudnessMeterSpec {
    const val FLOOR_DBFS: Double = -90.0
    const val DISPLAY_FLOOR_DBFS: Double = -60.0
    const val DISPLAY_CEILING_DBFS: Double = 0.0
    const val MAX_REPORTED_DBFS: Double = 6.0

    const val RMS_ATTACK_TAU_SEC: Double = 0.025
    const val RMS_RELEASE_TAU_SEC: Double = 0.300
    const val PEAK_RELEASE_TAU_SEC: Double = 0.250
    const val PEAK_HOLD_DURATION_SEC: Double = 1.5
    const val PEAK_HOLD_DECAY_DB_PER_SEC: Double = 12.0

    /** Digital full-scale sample-peak threshold (`~-0.009 dBFS`). */
    const val CLIP_THRESHOLD_LINEAR: Float = 0.999f

    /** Linear floor corresponding to `-90 dBFS`. */
    const val SILENCE_LINEAR_EPSILON: Double = 0.00003162277660168379
}

/**
 * Immutable user-facing visualization configuration shared between the analysis pipeline and UI.
 */
data class VisualizationConfig(
    val enabled: Boolean = true,
    val sensitivityDb: Float = SpectrumAnalyzerSpec.DEFAULT_SENSITIVITY_DB,
    val refreshRate: VisualizationRefreshRate = VisualizationRefreshRate.Balanced,
    val spectrumBandCount: Int = SpectrumAnalyzerSpec.DEFAULT_BAND_COUNT,
    val waveformResolution: Int = WaveformSpec.DEFAULT_RESOLUTION
) {
    fun normalized(): VisualizationConfig = copy(
        sensitivityDb = SpectrumAnalyzerSpec.normalizeSensitivityDb(sensitivityDb),
        spectrumBandCount = SpectrumAnalyzerSpec.normalizeBandCount(spectrumBandCount),
        waveformResolution = WaveformSpec.normalizeResolution(waveformResolution)
    )

    fun isAtDefaults(): Boolean =
        enabled == DEFAULT.enabled &&
            sensitivityDb == DEFAULT.sensitivityDb &&
            refreshRate == DEFAULT.refreshRate &&
            spectrumBandCount == DEFAULT.spectrumBandCount &&
            waveformResolution == DEFAULT.waveformResolution

    companion object {
        val DEFAULT: VisualizationConfig = VisualizationConfig()
    }
}

/**
 * Immutable snapshot of unweighted sample-based RMS and sample-peak levels.
 *
 * **Note:** Not calibrated LUFS / ITU-R BS.1770 loudness or inter-sample true-peak.
 */
data class LoudnessReading(
    val rmsLinear: Float = 0.0f,
    val rmsDb: Float = LoudnessMeterSpec.FLOOR_DBFS.toFloat(),
    val peakLinear: Float = 0.0f,
    val peakDb: Float = LoudnessMeterSpec.FLOOR_DBFS.toFloat(),
    val peakHoldLinear: Float = 0.0f,
    val peakHoldDb: Float = LoudnessMeterSpec.FLOOR_DBFS.toFloat(),
    val rmsNormalized: Float = 0.0f,
    val peakNormalized: Float = 0.0f,
    val peakHoldNormalized: Float = 0.0f,
    val isClipping: Boolean = false,
    val isSilent: Boolean = true
) {
    companion object {
        val SILENT: LoudnessReading = LoudnessReading()
    }
}

/**
 * Immutable UI-safe visualization snapshot emitted off the real-time audio thread.
 * Contains read-only lists so UI rendering can never access mutable analyzer or ring buffers.
 */
data class VisualizationFrame(
    val sequence: Long = 0L,
    val timestampMs: Long = 0L,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    val isAttached: Boolean = false,
    val isPlaying: Boolean = false,
    val hasSignal: Boolean = false,
    val spectrumBands: List<Float> = EMPTY_SPECTRUM,
    val spectrumBandFrequenciesHz: List<Float> = EMPTY_SPECTRUM,
    val waveformMin: List<Float> = EMPTY_WAVEFORM,
    val waveformMax: List<Float> = EMPTY_WAVEFORM,
    val loudness: LoudnessReading = LoudnessReading.SILENT,
    val droppedFrameCount: Long = 0L
) {
    companion object {
        val EMPTY_SPECTRUM: List<Float> = List(SpectrumAnalyzerSpec.DEFAULT_BAND_COUNT) { 0.0f }
        val EMPTY_WAVEFORM: List<Float> = List(WaveformSpec.DEFAULT_RESOLUTION) { 0.0f }
        val EMPTY: VisualizationFrame = VisualizationFrame()
    }
}

/**
 * Non-blocking, zero-allocation tap invoked from `AuralisEqualizerAudioProcessor` immediately
 * after DSP processing completes. Implementations must never lock, allocate, log, or run FFTs.
 */
interface AudioVisualizationTap {
    fun onFormatConfigured(sampleRateHz: Int, channelCount: Int)

    fun onSamplesProcessed(
        interleavedFloat: FloatArray,
        frameCount: Int,
        offset: Int,
        channelCount: Int
    )

    fun onFlush()

    fun onReset()
}
