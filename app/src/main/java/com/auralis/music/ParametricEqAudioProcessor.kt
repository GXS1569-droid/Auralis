package com.auralis.music

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.roundToInt

/** Twelve-band PCM parametric EQ with per-band gain, Q, filter type and bypass. */
@androidx.media3.common.util.UnstableApi
class ParametricEqAudioProcessor : BaseAudioProcessor() {
    private val defaultFrequencies = floatArrayOf(31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 6000f, 8000f, 12000f, 16000f)
    private var frequenciesHz = defaultFrequencies.copyOf()
    private var gainsDb = FloatArray(12)
    private var qValues = FloatArray(12) { 1f }
    private var filterTypes = Array(12) { TYPE_PEAKING }
    private var enabledBands = BooleanArray(12) { true }
    private var sampleRate = 0
    private var channelCount = 0
    private var isFloatPcm = false
    private var compressorStrength = 0f
    private var envelope = FloatArray(2)
    private var attackCoefficient = 0f
    private var releaseCoefficient = 0f
    private var filters: Array<Array<Biquad>> = emptyArray()

    @Synchronized
    fun setParameters(gains: FloatArray, qs: FloatArray, types: Array<String>, enabled: BooleanArray, compressor: Float = compressorStrength, frequencies: FloatArray = frequenciesHz) {
        gainsDb = FloatArray(12) { LibraryLogic.finiteClamped(gains.getOrElse(it) { 0f }, -12f, 12f, 0f) }
        qValues = FloatArray(12) { LibraryLogic.finiteClamped(qs.getOrElse(it) { 1f }, 0.2f, 10f, 1f) }
        filterTypes = Array(12) { types.getOrElse(it) { ParametricEqAudioProcessor.TYPE_PEAKING }.takeIf { type -> type in TYPES } ?: ParametricEqAudioProcessor.TYPE_PEAKING }
        enabledBands = BooleanArray(12) { enabled.getOrElse(it) { true } }
        compressorStrength = LibraryLogic.finiteClamped(compressor, 0f, 1f, 0f)
        frequenciesHz = FloatArray(12) { LibraryLogic.finiteClamped(frequencies.getOrElse(it) { defaultFrequencies[it] }, 20f, 20000f, defaultFrequencies[it]) }
        rebuildFilters()
    }

    @Synchronized
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) return AudioProcessor.AudioFormat.NOT_SET
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        isFloatPcm = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        envelope = FloatArray(channelCount)
        attackCoefficient = kotlin.math.exp(-1.0 / (sampleRate * 0.008)).toFloat()
        releaseCoefficient = kotlin.math.exp(-1.0 / (sampleRate * 0.12)).toFloat()
        rebuildFilters()
        return inputAudioFormat
    }

    private var visualizer = FloatArray(VISUALIZER_BANDS)
    private val visualizerSums = DoubleArray(VISUALIZER_BANDS)
    private val visualizerCounts = IntArray(VISUALIZER_BANDS)

    @Synchronized
    fun visualizerLevels(): FloatArray = visualizer.copyOf()

    @Synchronized
    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0 || channelCount <= 0) return
        val bytesPerSample = if (isFloatPcm) 4 else 2
        val bytesPerFrame = bytesPerSample * channelCount
        val frameCount = LibraryLogic.completePcmFrameCount(bytes, bytesPerFrame)
        val output = replaceOutputBuffer(bytes)
        if (frameCount == 0) {
            // Preserve a short/incomplete frame rather than leaving the input unconsumed.
            output.put(inputBuffer)
            output.flip()
            return
        }
        visualizerSums.fill(0.0)
        visualizerCounts.fill(0)
        var frame = 0
        while (frame < frameCount) {
            var framePower = 0.0
            for (channel in 0 until channelCount) {
                var value = LibraryLogic.finitePcmSample(
                    if (isFloatPcm) inputBuffer.getFloat() else inputBuffer.getShort().toFloat() / 32768f
                )
                framePower += value.toDouble() * value.toDouble()
                for (band in filters.indices) value = filters[band][channel].process(value)
                if (compressorStrength > 0f) {
                    val magnitude = abs(value)
                    val coefficient = if (magnitude > envelope[channel]) attackCoefficient else releaseCoefficient
                    envelope[channel] = coefficient * envelope[channel] + (1f - coefficient) * magnitude
                    val levelDb = 20f * log10(envelope[channel].coerceAtLeast(0.000001f).toDouble()).toFloat()
                    val thresholdDb = -18f
                    val ratio = 1f + 5f * compressorStrength
                    if (levelDb > thresholdDb) {
                        val compressedDb = thresholdDb + (levelDb - thresholdDb) / ratio
                        value *= 10.0.pow((compressedDb - levelDb) / 20.0).toFloat()
                    }
                }
                // A corrupt float sample or unstable intermediate must not poison filter state
                // or leak NaN/Infinity into the downstream audio sink.
                value = LibraryLogic.finitePcmSample(value).coerceIn(-1f, 1f)
                if (isFloatPcm) output.putFloat(value)
                else output.putShort((value * 32767f).roundToInt().toShort())
            }
            val bucket = LibraryLogic.visualizerBucket(frame, frameCount, VISUALIZER_BANDS)
            visualizerSums[bucket] += framePower / channelCount
            visualizerCounts[bucket]++
            frame++
        }
        // A malformed or partial trailing frame is copied unchanged; never read past it.
        if (inputBuffer.hasRemaining()) output.put(inputBuffer)
        for (index in visualizer.indices) {
            val measured = if (visualizerCounts[index] == 0) 0f
                else kotlin.math.sqrt(visualizerSums[index] / visualizerCounts[index]).toFloat().coerceIn(0f, 1f)
            visualizer[index] = maxOf(measured, visualizer[index] * 0.72f)
        }
        output.flip()
    }

    @Synchronized
    private fun rebuildFilters() {
        if (sampleRate <= 0 || channelCount <= 0) return
        filters = Array(12) { band ->
            val safeFrequency = frequenciesHz[band].coerceAtMost(sampleRate * 0.45f)
            Array(channelCount) {
                if (enabledBands[band]) Biquad.create(sampleRate.toFloat(), safeFrequency, gainsDb[band], qValues[band], filterTypes[band])
                else Biquad.IDENTITY
            }
        }
    }

    @Synchronized
    override fun onFlush() {
        envelope.fill(0f)
        rebuildFilters()
    }

    @Synchronized
    override fun onReset() {
        sampleRate = 0
        channelCount = 0
        envelope = FloatArray(2)
        filters = emptyArray()
        visualizer.fill(0f)
    }

    companion object {
        const val VISUALIZER_BANDS = 24
        const val TYPE_PEAKING = "PEAKING"
        const val TYPE_LOW_SHELF = "LOW_SHELF"
        const val TYPE_HIGH_SHELF = "HIGH_SHELF"
        const val TYPE_LOW_PASS = "LOW_PASS"
        const val TYPE_BAND_PASS = "BAND_PASS"
        const val TYPE_NOTCH = "NOTCH"
        val TYPES = setOf(ParametricEqAudioProcessor.TYPE_PEAKING, ParametricEqAudioProcessor.TYPE_LOW_SHELF, ParametricEqAudioProcessor.TYPE_HIGH_SHELF, ParametricEqAudioProcessor.TYPE_LOW_PASS, ParametricEqAudioProcessor.TYPE_BAND_PASS, ParametricEqAudioProcessor.TYPE_NOTCH)
    }

    private class Biquad(
        private val b0: Float, private val b1: Float, private val b2: Float,
        private val a1: Float, private val a2: Float
    ) {
        private var z1 = 0f
        private var z2 = 0f

        fun process(input: Float): Float {
            val output = b0 * input + z1
            z1 = b1 * input - a1 * output + z2
            z2 = b2 * input - a2 * output
            return output
        }

        companion object {
            val IDENTITY = Biquad(1f, 0f, 0f, 0f, 0f)

            fun create(sampleRate: Float, frequency: Float, gainDb: Float, q: Float, type: String): Biquad {
                val f = frequency.coerceIn(10f, sampleRate * 0.45f)
                val w = (2.0 * PI * f / sampleRate).toFloat()
                val c = cos(w.toDouble()).toFloat()
                val sn = sin(w.toDouble()).toFloat()
                val safeQ = q.coerceIn(0.2f, 10f)
                val alpha = sn / (2f * safeQ)
                val a = 10.0.pow(gainDb / 40.0).toFloat()
                val beta = 2f * sqrt(a.toDouble()).toFloat() * alpha
                val raw = when (type) {
                    ParametricEqAudioProcessor.TYPE_LOW_PASS -> floatArrayOf((1f-c)/2f, 1f-c, (1f-c)/2f, 1f+alpha, -2f*c, 1f-alpha)
                    ParametricEqAudioProcessor.TYPE_BAND_PASS -> floatArrayOf(alpha, 0f, -alpha, 1f+alpha, -2f*c, 1f-alpha)
                    ParametricEqAudioProcessor.TYPE_NOTCH -> floatArrayOf(1f, -2f*c, 1f, 1f+alpha, -2f*c, 1f-alpha)
                    ParametricEqAudioProcessor.TYPE_LOW_SHELF -> floatArrayOf(
                        a*((a+1f)-(a-1f)*c+beta), 2f*a*((a-1f)-(a+1f)*c), a*((a+1f)-(a-1f)*c-beta),
                        (a+1f)+(a-1f)*c+beta, -2f*((a-1f)+(a+1f)*c), (a+1f)+(a-1f)*c-beta
                    )
                    ParametricEqAudioProcessor.TYPE_HIGH_SHELF -> floatArrayOf(
                        a*((a+1f)+(a-1f)*c+beta), -2f*a*((a-1f)+(a+1f)*c), a*((a+1f)+(a-1f)*c-beta),
                        (a+1f)-(a-1f)*c+beta, 2f*((a-1f)-(a+1f)*c), (a+1f)-(a-1f)*c-beta
                    )
                    else -> floatArrayOf(1f+alpha*a, -2f*c, 1f-alpha*a, 1f+alpha/a, -2f*c, 1f-alpha/a)
                }
                val norm = raw[3]
                return Biquad(raw[0]/norm, raw[1]/norm, raw[2]/norm, raw[4]/norm, raw[5]/norm)
            }
        }
    }
}
