package com.auralis.music.audio.visualization

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin real-time windowed Radix-2 Cooley–Tukey FFT spectrum analyzer.
 *
 * Designed to execute strictly **outside** the real-time audio callback:
 * - Pre-allocated window, bit-reversal table, twiddle tables, FFT scratch arrays, and band arrays
 *   ensure zero allocations per analysis update once configured.
 * - Uses a Hann window normalized for coherent sine amplitude (`2.0 / sum(w)`).
 * - Maps FFT bins onto logarithmically spaced display bands across
 *   `[20 Hz, min(20_000 Hz, 0.48 * sampleRateHz)]`, using linear interpolation when narrow
 *   low-frequency bands fall between bins and peak magnitude when multiple bins share a band.
 * - Applies gentle spatial neighbor smoothing (`[0.15, 0.70, 0.15]`), noise-floor clamping,
 *   configurable sensitivity in dB, and exponential attack/release ballistics.
 */
class SpectrumAnalyzer(
    fftSize: Int = SpectrumAnalyzerSpec.DEFAULT_FFT_SIZE,
    bandCount: Int = SpectrumAnalyzerSpec.DEFAULT_BAND_COUNT
) {
    val fftSize: Int = SpectrumAnalyzerSpec.normalizeFftSize(fftSize)
    private val halfSize: Int = this.fftSize / 2
    private val log2N: Int = Integer.numberOfTrailingZeros(this.fftSize)
    private val ringMask: Int = this.fftSize - 1

    private var activeBandCount: Int = SpectrumAnalyzerSpec.normalizeBandCount(bandCount)
    private var activeSampleRateHz: Int = 0
    private var framesWrittenTotal: Long = 0L
    private var timeRingPos: Int = 0

    // Pre-allocated FFT lookup tables (zero trig inside analyze()).
    private val hannWindow = DoubleArray(this.fftSize)
    private val windowNormFactor: Double
    private val bitRev = IntArray(this.fftSize)
    private val cosTable = DoubleArray(this.halfSize)
    private val sinTable = DoubleArray(this.halfSize)

    // Reusable analysis buffers.
    private val timeRing = FloatArray(this.fftSize)
    private val real = DoubleArray(this.fftSize)
    private val imag = DoubleArray(this.fftSize)
    private val magnitudes = DoubleArray(this.halfSize + 1)

    // Band mapping and smoothing state (resized only when bandCount changes).
    private var bandLowFreqHz = DoubleArray(activeBandCount)
    private var bandHighFreqHz = DoubleArray(activeBandCount)
    private var bandCenterFreqHz = FloatArray(activeBandCount)
    private var rawBands = FloatArray(activeBandCount)
    private var spatialBands = FloatArray(activeBandCount)
    private var smoothedBands = FloatArray(activeBandCount)

    private var lastSnapshotList: List<Float> = List(activeBandCount) { 0.0f }
    private var lastFrequencyList: List<Float> = List(activeBandCount) { 0.0f }
    private var bandFrequenciesDirty: Boolean = true

    val bandCount: Int
        get() = activeBandCount

    val sampleRateHz: Int
        get() = activeSampleRateHz

    init {
        var windowSum = 0.0
        val denom = (this.fftSize - 1).coerceAtLeast(1).toDouble()
        for (n in 0 until this.fftSize) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * n.toDouble() / denom))
            hannWindow[n] = w
            windowSum += w
        }
        windowNormFactor = if (windowSum > 0.0) 2.0 / windowSum else 0.0

        for (i in 0 until this.fftSize) {
            var rev = 0
            var x = i
            for (bit in 0 until log2N) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            bitRev[i] = rev
        }

        for (k in 0 until this.halfSize) {
            val angle = -2.0 * PI * k.toDouble() / this.fftSize.toDouble()
            cosTable[k] = cos(angle)
            sinTable[k] = sin(angle)
        }
    }

    /**
     * Configures sample rate and band count, recomputing logarithmic band edges and resetting
     * accumulated history so stale frequencies never bleed across formats.
     */
    fun configure(sampleRateHz: Int, bandCount: Int = activeBandCount) {
        val safeBands = SpectrumAnalyzerSpec.normalizeBandCount(bandCount)
        val bandCountChanged = safeBands != activeBandCount
        if (bandCountChanged) {
            activeBandCount = safeBands
            bandLowFreqHz = DoubleArray(safeBands)
            bandHighFreqHz = DoubleArray(safeBands)
            bandCenterFreqHz = FloatArray(safeBands)
            rawBands = FloatArray(safeBands)
            spatialBands = FloatArray(safeBands)
            smoothedBands = FloatArray(safeBands)
            lastSnapshotList = List(safeBands) { 0.0f }
            lastFrequencyList = List(safeBands) { 0.0f }
            bandFrequenciesDirty = true
        }

        if (sampleRateHz != activeSampleRateHz || bandCountChanged) {
            activeSampleRateHz = if (sampleRateHz > 0) sampleRateHz else 0
            recomputeLogBands()
            reset()
        }
    }

    /**
     * Clears time-domain window history and smoothed display magnitudes.
     */
    fun reset() {
        timeRing.fill(0.0f)
        real.fill(0.0)
        imag.fill(0.0)
        magnitudes.fill(0.0)
        rawBands.fill(0.0f)
        spatialBands.fill(0.0f)
        smoothedBands.fill(0.0f)
        timeRingPos = 0
        framesWrittenTotal = 0L
        lastSnapshotList = List(activeBandCount) { 0.0f }
    }

    /**
     * Pushes mono-downmixed frames into the bounded circular FFT input window.
     * Non-finite values are safely replaced with `0.0f`.
     */
    fun pushMonoSamples(mono: FloatArray, frameCount: Int, offset: Int = 0) {
        if (frameCount <= 0 || offset < 0) return
        val end = minOf(offset + frameCount, mono.size)
        var pos = timeRingPos
        for (i in offset until end) {
            val raw = mono[i]
            timeRing[pos] = if (raw.isFinite()) raw else 0.0f
            pos = (pos + 1) and ringMask
        }
        timeRingPos = pos
        framesWrittenTotal += (end - offset).coerceAtLeast(0).toLong()
    }

    /**
     * Pushes stereo (or duplicated mono) samples using `(L + R) * 0.5f` downmix.
     */
    fun pushStereoSamples(left: FloatArray, right: FloatArray, frameCount: Int) {
        val count = minOf(frameCount, left.size, right.size)
        if (count <= 0) return
        var pos = timeRingPos
        for (i in 0 until count) {
            val l = if (left[i].isFinite()) left[i] else 0.0f
            val r = if (right[i].isFinite()) right[i] else 0.0f
            timeRing[pos] = (l + r) * 0.5f
            pos = (pos + 1) and ringMask
        }
        timeRingPos = pos
        framesWrittenTotal += count.toLong()
    }

    /**
     * Runs the windowed FFT, aggregates logarithmic display bands, applies sensitivity/noise floor
     * mapping, spatial smoothing, and temporal attack/release ballistics.
     */
    fun analyze(
        sensitivityDb: Float = SpectrumAnalyzerSpec.DEFAULT_SENSITIVITY_DB,
        dtSec: Double = 1.0 / 30.0
    ): List<Float> {
        if (activeSampleRateHz <= 0 || framesWrittenTotal == 0L) {
            return decayOnly(dtSec)
        }

        val safeSensitivityDb = SpectrumAnalyzerSpec.normalizeSensitivityDb(sensitivityDb).toDouble()
        val safeDt = if (dtSec.isFinite() && dtSec > 0.0) dtSec else (1.0 / 30.0)

        // 1. Copy latest N frames in chronological order with Hann window applied.
        var readPos = timeRingPos
        for (n in 0 until fftSize) {
            val sample = timeRing[readPos].toDouble()
            real[n] = (if (sample.isFinite()) sample else 0.0) * hannWindow[n]
            imag[n] = 0.0
            readPos = (readPos + 1) and ringMask
        }

        // 2. Iterative in-place radix-2 Cooley–Tukey FFT.
        computeFftInPlace()

        // 3. Linear magnitude spectrum normalized by Hann coherent gain.
        for (k in 0..halfSize) {
            val re = real[k]
            val im = imag[k]
            val mag = sqrt(re * re + im * im) * windowNormFactor
            magnitudes[k] = if (mag.isFinite()) mag else 0.0
        }
        // DC and Nyquist bins have no mirrored negative-frequency partner.
        magnitudes[0] *= 0.5
        magnitudes[halfSize] *= 0.5

        // 4. Aggregate into log-spaced display bands with interpolation for narrow bass bands.
        val binResolutionHz = activeSampleRateHz.toDouble() / fftSize.toDouble()
        val floorDb = SpectrumAnalyzerSpec.NOISE_FLOOR_DBFS
        val rangeDb = SpectrumAnalyzerSpec.CEILING_DBFS - floorDb

        for (b in 0 until activeBandCount) {
            val lowBinF = (bandLowFreqHz[b] / binResolutionHz).coerceIn(0.0, halfSize.toDouble())
            val highBinF = (bandHighFreqHz[b] / binResolutionHz).coerceIn(lowBinF, halfSize.toDouble())
            val startIdx = lowBinF.toInt().coerceIn(0, halfSize)
            val endIdx = highBinF.toInt().coerceIn(startIdx, halfSize)

            var bandMag = 0.0
            if (startIdx == endIdx) {
                val centerBinF = 0.5 * (lowBinF + highBinF)
                val i0 = centerBinF.toInt().coerceIn(0, halfSize)
                val i1 = (i0 + 1).coerceAtMost(halfSize)
                val frac = (centerBinF - i0.toDouble()).coerceIn(0.0, 1.0)
                bandMag = magnitudes[i0] * (1.0 - frac) + magnitudes[i1] * frac
            } else {
                for (k in startIdx..endIdx) {
                    val m = magnitudes[k]
                    if (m > bandMag) bandMag = m
                }
            }

            val normalized = if (bandMag <= 1e-9) {
                0.0f
            } else {
                val db = 20.0 * log10(bandMag) + safeSensitivityDb
                ((db - floorDb) / rangeDb).toFloat().coerceIn(0.0f, 1.0f)
            }
            rawBands[b] = if (normalized.isFinite()) normalized else 0.0f
        }

        // 5. Subtle neighbor smoothing [0.15, 0.70, 0.15] preserving sharp tonal peaks.
        val lastIdx = activeBandCount - 1
        for (b in 0 until activeBandCount) {
            val leftVal = if (b > 0) rawBands[b - 1] else rawBands[b]
            val rightVal = if (b < lastIdx) rawBands[b + 1] else rawBands[b]
            val smoothed = leftVal * 0.15f + rawBands[b] * 0.70f + rightVal * 0.15f
            spatialBands[b] = smoothed.coerceIn(0.0f, 1.0f)
        }

        // 6. Temporal attack/release ballistics.
        val attackAlpha = coeff(safeDt, SpectrumAnalyzerSpec.DEFAULT_ATTACK_TAU_SEC)
        val releaseAlpha = coeff(safeDt, SpectrumAnalyzerSpec.DEFAULT_RELEASE_TAU_SEC)
        for (b in 0 until activeBandCount) {
            val target = spatialBands[b]
            val current = smoothedBands[b]
            val alpha = if (target > current) attackAlpha else releaseAlpha
            val next = current + (target - current) * alpha
            smoothedBands[b] = if (next < SpectrumAnalyzerSpec.SILENCE_SNAP_EPSILON && target == 0.0f) {
                0.0f
            } else if (next.isFinite()) {
                next.coerceIn(0.0f, 1.0f)
            } else {
                0.0f
            }
        }

        lastSnapshotList = ArrayList<Float>(activeBandCount).also { out ->
            for (b in 0 until activeBandCount) {
                out.add(smoothedBands[b])
            }
        }
        return lastSnapshotList
    }

    /**
     * Smoothly decays existing spectrum magnitudes toward zero when playback is paused/silent.
     */
    fun decayOnly(dtSec: Double): List<Float> {
        val safeDt = if (dtSec.isFinite() && dtSec > 0.0) dtSec else (1.0 / 30.0)
        val releaseAlpha = coeff(safeDt, SpectrumAnalyzerSpec.DEFAULT_RELEASE_TAU_SEC)
        var anyNonZero = false
        for (b in 0 until activeBandCount) {
            val current = smoothedBands[b]
            if (current <= 0.0f) continue
            val next = current * (1.0f - releaseAlpha)
            if (next < SpectrumAnalyzerSpec.SILENCE_SNAP_EPSILON) {
                smoothedBands[b] = 0.0f
            } else {
                smoothedBands[b] = next
                anyNonZero = true
            }
        }
        lastSnapshotList = ArrayList<Float>(activeBandCount).also { out ->
            for (b in 0 until activeBandCount) {
                out.add(if (anyNonZero) smoothedBands[b] else 0.0f)
            }
        }
        return lastSnapshotList
    }

    fun bandCenterFrequenciesHz(): List<Float> {
        if (bandFrequenciesDirty) {
            lastFrequencyList = ArrayList<Float>(activeBandCount).also { out ->
                for (b in 0 until activeBandCount) {
                    out.add(bandCenterFreqHz[b])
                }
            }
            bandFrequenciesDirty = false
        }
        return lastFrequencyList
    }

    fun hasVisibleEnergy(): Boolean {
        for (b in 0 until activeBandCount) {
            if (smoothedBands[b] > 0.0f) return true
        }
        return false
    }

    private fun computeFftInPlace() {
        // Bit-reversal permutation
        for (i in 0 until fftSize) {
            val j = bitRev[i]
            if (i < j) {
                val tmpR = real[i]
                real[i] = real[j]
                real[j] = tmpR
                val tmpI = imag[i]
                imag[i] = imag[j]
                imag[j] = tmpI
            }
        }

        // Butterfly stages
        var size = 2
        while (size <= fftSize) {
            val half = size ushr 1
            val tableStep = fftSize / size
            var start = 0
            while (start < fftSize) {
                var k = 0
                var tableIdx = 0
                while (k < half) {
                    val wr = cosTable[tableIdx]
                    val wi = sinTable[tableIdx]
                    val evenIdx = start + k
                    val oddIdx = evenIdx + half
                    val tr = wr * real[oddIdx] - wi * imag[oddIdx]
                    val ti = wr * imag[oddIdx] + wi * real[oddIdx]
                    real[oddIdx] = real[evenIdx] - tr
                    imag[oddIdx] = imag[evenIdx] - ti
                    real[evenIdx] += tr
                    imag[evenIdx] += ti
                    k++
                    tableIdx += tableStep
                }
                start += size
            }
            size = size shl 1
        }
    }

    private fun recomputeLogBands() {
        if (activeSampleRateHz <= 0) {
            bandLowFreqHz.fill(0.0)
            bandHighFreqHz.fill(0.0)
            bandCenterFreqHz.fill(0.0f)
            bandFrequenciesDirty = true
            return
        }
        val minFreq = SpectrumAnalyzerSpec.MIN_FREQUENCY_HZ
        val maxFreq = minOf(
            SpectrumAnalyzerSpec.MAX_FREQUENCY_HZ,
            activeSampleRateHz.toDouble() * SpectrumAnalyzerSpec.NYQUIST_SAFETY_FRACTION
        ).coerceAtLeast(minFreq + 10.0)

        val logRatio = ln(maxFreq / minFreq)
        for (b in 0 until activeBandCount) {
            val t0 = b.toDouble() / activeBandCount.toDouble()
            val t1 = (b + 1).toDouble() / activeBandCount.toDouble()
            val low = minFreq * exp(logRatio * t0)
            val high = minFreq * exp(logRatio * t1)
            bandLowFreqHz[b] = low
            bandHighFreqHz[b] = high
            bandCenterFreqHz[b] = (low * (high / low).pow(0.5)).toFloat()
        }
        bandFrequenciesDirty = true
    }

    private fun coeff(dtSec: Double, tauSec: Double): Float {
        if (tauSec <= 0.0) return 1.0f
        val alpha = 1.0 - exp(-dtSec / tauSec)
        return if (alpha.isFinite()) alpha.toFloat().coerceIn(0.0f, 1.0f) else 1.0f
    }
}
