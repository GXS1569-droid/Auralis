package com.auralis.music

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Twelve-band peaking graphic EQ applied to decoded PCM before it reaches AudioTrack.
 * The processor intentionally preserves frame count and channel layout.
 */
@androidx.media3.common.util.UnstableApi
class GraphicEqAudioProcessor : BaseAudioProcessor() {
    private val frequencies = floatArrayOf(31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 6000f, 8000f, 12000f, 16000f)
    @Volatile private var gainsDb = FloatArray(12)
    private var sampleRate = 0
    private var channelCount = 0
    private var isFloatPcm = false
    private var filters: Array<Array<Biquad>> = emptyArray()

    @Synchronized
    fun setGains(values: FloatArray) {
        gainsDb = FloatArray(12) { index -> values.getOrElse(index) { 0f }.coerceIn(-12f, 12f) }
        rebuildFilters()
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) return AudioProcessor.AudioFormat.NOT_SET

        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        isFloatPcm = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        rebuildFilters()
        return inputAudioFormat
    }

    @Synchronized
    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0 || channelCount <= 0) return
        val output = replaceOutputBuffer(bytes)
        while (inputBuffer.hasRemaining()) {
            for (channel in 0 until channelCount) {
                if (isFloatPcm) {
                    val input = inputBuffer.float
                    var value = input
                    for (band in filters.indices) value = filters[band][channel].process(value)
                    output.putFloat(value.coerceIn(-1f, 1f))
                } else {
                    val input = inputBuffer.short.toFloat() / 32768f
                    var value = input
                    for (band in filters.indices) value = filters[band][channel].process(value)
                    output.putShort((value.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                }
            }
        }
        output.flip()
    }

    @Synchronized
    private fun rebuildFilters() {
        if (sampleRate <= 0 || channelCount <= 0) return
        filters = Array(frequencies.size) { band ->
            val safeFrequency = frequencies[band].coerceAtMost(sampleRate * 0.45f)
            Array(channelCount) {
                Biquad.peaking(sampleRate.toFloat(), safeFrequency, gainsDb[band], 1.0f)
            }
        }
    }

    override fun onReset() {
        sampleRate = 0
        channelCount = 0
        filters = emptyArray()
    }

    private class Biquad(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float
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
            fun peaking(sampleRate: Float, frequency: Float, gainDb: Float, q: Float): Biquad {
                val safeFrequency = frequency.coerceIn(10f, sampleRate * 0.45f)
                val omega = (2.0 * PI * safeFrequency / sampleRate).toFloat()
                val cosine = cos(omega)
                val alpha = sin(omega) / (2f * q.coerceAtLeast(0.1f))
                val amplitude = 10.0.pow(gainDb / 40.0).toFloat()
                val a0 = 1f + alpha / amplitude
                val b0 = (1f + alpha * amplitude) / a0
                val b1 = (-2f * cosine) / a0
                val b2 = (1f - alpha * amplitude) / a0
                val a1 = (-2f * cosine) / a0
                val a2 = (1f - alpha / amplitude) / a0
                return Biquad(b0, b1, b2, a1, a2)
            }
        }
    }
}
