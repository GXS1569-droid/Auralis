package com.auralis.music.audio.visualization

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pure-Kotlin unweighted **sample-based RMS and sample-peak** level meter.
 *
 * **Scope note:** This meter does **not** implement ITU-R BS.1770 K-weighting, gated LUFS
 * loudness integration, or oversampled inter-sample true-peak detection. It accurately
 * measures linear stereo RMS energy and instantaneous sample peak from the PCM stream.
 */
class LoudnessMeter {
    private var smoothedRms: Double = 0.0
    private var smoothedPeak: Double = 0.0
    private var peakHold: Double = 0.0
    private var peakHoldRemainingSec: Double = 0.0
    private var lastReading: LoudnessReading = LoudnessReading.SILENT

    val currentReading: LoudnessReading
        get() = lastReading

    /**
     * Measures RMS energy and sample peak over [frameCount] stereo (or duplicated mono) frames,
     * applying distinct attack/release ballistics and peak-hold decay.
     *
     * For stereo signals, RMS computes `sqrt(sum(L² + R²) / (2 * N))` and peak computes
     * `max(|L|, |R|)` so out-of-phase or hard-panned signals never read falsely silent.
     */
    fun update(
        left: FloatArray,
        right: FloatArray,
        frameCount: Int,
        channelCount: Int = 2,
        dtSec: Double = 1.0 / 30.0
    ): LoudnessReading {
        val count = minOf(frameCount, left.size, right.size)
        if (count <= 0) {
            return decayOnly(dtSec)
        }

        val safeDt = if (dtSec.isFinite() && dtSec > 0.0) dtSec else (1.0 / 30.0)
        var sumSquares = 0.0
        var blockPeak = 0.0

        if (channelCount <= 1) {
            for (i in 0 until count) {
                val raw = left[i]
                val s = if (raw.isFinite()) raw.toDouble() else 0.0
                val a = abs(s)
                if (a > blockPeak) blockPeak = a
                sumSquares += s * s
            }
            val blockRms = sqrt(sumSquares / count.toDouble())
            return applyBallistics(blockRms, blockPeak, safeDt)
        } else {
            for (i in 0 until count) {
                val rawL = left[i]
                val rawR = right[i]
                val l = if (rawL.isFinite()) rawL.toDouble() else 0.0
                val r = if (rawR.isFinite()) rawR.toDouble() else 0.0
                val aL = abs(l)
                val aR = abs(r)
                val p = if (aL > aR) aL else aR
                if (p > blockPeak) blockPeak = p
                sumSquares += l * l + r * r
            }
            val blockRms = sqrt(sumSquares / (2.0 * count.toDouble()))
            return applyBallistics(blockRms, blockPeak, safeDt)
        }
    }

    /**
     * Smoothly decays RMS, peak, and peak-hold levels toward silence when playback pauses or idles.
     */
    fun decayOnly(dtSec: Double): LoudnessReading {
        val safeDt = if (dtSec.isFinite() && dtSec > 0.0) dtSec else (1.0 / 30.0)
        return applyBallistics(blockRms = 0.0, blockPeak = 0.0, dtSec = safeDt)
    }

    fun hasVisibleEnergy(): Boolean =
        smoothedRms > LoudnessMeterSpec.SILENCE_LINEAR_EPSILON ||
            smoothedPeak > LoudnessMeterSpec.SILENCE_LINEAR_EPSILON ||
            peakHold > LoudnessMeterSpec.SILENCE_LINEAR_EPSILON

    fun reset() {
        smoothedRms = 0.0
        smoothedPeak = 0.0
        peakHold = 0.0
        peakHoldRemainingSec = 0.0
        lastReading = LoudnessReading.SILENT
    }

    private fun applyBallistics(blockRms: Double, blockPeak: Double, dtSec: Double): LoudnessReading {
        val rmsAlpha = if (blockRms > smoothedRms) {
            coeff(dtSec, LoudnessMeterSpec.RMS_ATTACK_TAU_SEC)
        } else {
            coeff(dtSec, LoudnessMeterSpec.RMS_RELEASE_TAU_SEC)
        }
        smoothedRms += (blockRms - smoothedRms) * rmsAlpha
        if (!smoothedRms.isFinite() || smoothedRms < LoudnessMeterSpec.SILENCE_LINEAR_EPSILON) {
            smoothedRms = 0.0
        }

        // Peak has instant attack so transients are never missed.
        if (blockPeak >= smoothedPeak) {
            smoothedPeak = blockPeak
        } else {
            val peakRelease = coeff(dtSec, LoudnessMeterSpec.PEAK_RELEASE_TAU_SEC)
            smoothedPeak += (blockPeak - smoothedPeak) * peakRelease
        }
        if (!smoothedPeak.isFinite() || smoothedPeak < LoudnessMeterSpec.SILENCE_LINEAR_EPSILON) {
            smoothedPeak = 0.0
        }

        // Peak-hold latch and constant-dB/s decay.
        if (blockPeak >= peakHold && blockPeak > LoudnessMeterSpec.SILENCE_LINEAR_EPSILON) {
            peakHold = blockPeak
            peakHoldRemainingSec = LoudnessMeterSpec.PEAK_HOLD_DURATION_SEC
        } else if (peakHold > 0.0) {
            if (peakHoldRemainingSec > 0.0) {
                peakHoldRemainingSec = (peakHoldRemainingSec - dtSec).coerceAtLeast(0.0)
            } else {
                val holdDb = linearToDb(peakHold) - LoudnessMeterSpec.PEAK_HOLD_DECAY_DB_PER_SEC * dtSec
                if (holdDb <= LoudnessMeterSpec.FLOOR_DBFS) {
                    peakHold = 0.0
                } else {
                    peakHold = dbToLinear(holdDb)
                }
            }
        }
        if (!peakHold.isFinite() || peakHold < LoudnessMeterSpec.SILENCE_LINEAR_EPSILON) {
            peakHold = 0.0
        }

        val rmsDb = linearToDb(smoothedRms)
        val peakDb = linearToDb(smoothedPeak)
        val peakHoldDb = linearToDb(peakHold)

        val reading = LoudnessReading(
            rmsLinear = smoothedRms.toFloat(),
            rmsDb = rmsDb.toFloat(),
            peakLinear = smoothedPeak.toFloat(),
            peakDb = peakDb.toFloat(),
            peakHoldLinear = peakHold.toFloat(),
            peakHoldDb = peakHoldDb.toFloat(),
            rmsNormalized = normalizeDb(rmsDb),
            peakNormalized = normalizeDb(peakDb),
            peakHoldNormalized = normalizeDb(peakHoldDb),
            isClipping = blockPeak >= LoudnessMeterSpec.CLIP_THRESHOLD_LINEAR.toDouble(),
            isSilent = smoothedRms == 0.0 && smoothedPeak == 0.0 && peakHold == 0.0
        )
        lastReading = reading
        return reading
    }

    private fun coeff(dtSec: Double, tauSec: Double): Double {
        if (tauSec <= 0.0) return 1.0
        val alpha = 1.0 - exp(-dtSec / tauSec)
        return if (alpha.isFinite()) alpha.coerceIn(0.0, 1.0) else 1.0
    }

    companion object {
        fun linearToDb(linear: Double): Double {
            if (!linear.isFinite() || linear <= LoudnessMeterSpec.SILENCE_LINEAR_EPSILON) {
                return LoudnessMeterSpec.FLOOR_DBFS
            }
            val db = 20.0 * log10(linear)
            return db.coerceIn(LoudnessMeterSpec.FLOOR_DBFS, LoudnessMeterSpec.MAX_REPORTED_DBFS)
        }

        fun dbToLinear(db: Double): Double {
            if (!db.isFinite() || db <= LoudnessMeterSpec.FLOOR_DBFS) return 0.0
            return Math.pow(10.0, db / 20.0)
        }

        fun normalizeDb(db: Double): Float {
            if (!db.isFinite()) return 0.0f
            val range = LoudnessMeterSpec.DISPLAY_CEILING_DBFS - LoudnessMeterSpec.DISPLAY_FLOOR_DBFS
            if (range <= 0.0) return 0.0f
            return ((db - LoudnessMeterSpec.DISPLAY_FLOOR_DBFS) / range).toFloat().coerceIn(0.0f, 1.0f)
        }
    }
}
