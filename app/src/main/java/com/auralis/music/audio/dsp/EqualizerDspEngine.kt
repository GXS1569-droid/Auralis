package com.auralis.music.audio.dsp

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.exp

/**
 * Deterministic, memoryless, C1-continuous quadratic soft-knee sample-peak limiter.
 *
 * **Scope note:** This is a **sample-peak** limiter operating on individual PCM samples.
 * It does **not** perform oversampling or inter-sample true-peak detection/limiting.
 *
 * Transfer function for input sample `x` with magnitude `a = |x|`, knee threshold `T`,
 * ceiling `C`, and upper knee boundary `U = 2C - T` (`W = U - T = 2(C - T)`):
 * - Below knee (`a <= T`, `-3.0 dBFS`): `f(a) = a` (transparent, slope `1`).
 * - Soft-knee region (`T < a < U`): `f(a) = a - (a - T)^2 / (4 * (C - T))`
 *   - Value at `T+`: `T` (matches `f(T-)`).
 *   - Slope at `T+`: `1` (matches `f'(T-) = 1`).
 *   - Value at `U-`: `C` (matches `f(U+)`).
 *   - Slope at `U-`: `0` (matches `f'(U+) = 0`).
 * - Above upper knee (`a >= U`): `f(a) = C` (hard ceiling at `-0.5 dBFS`, slope `0`).
 * - Signed output: `y = sign(x) * f(|x|)` (exact odd symmetry; non-finite inputs map to `0.0`).
 *
 * Zero-allocation and lock-free; safe for real-time audio-thread execution.
 */
object SoftKneeLimiter {
    const val KNEE_THRESHOLD_DBFS: Double = -3.0
    const val CEILING_DBFS: Double = -0.5

    /** Linear amplitude corresponding to `-3.0 dBFS` (~`0.70794578`). */
    val KNEE_THRESHOLD_LINEAR: Double = RbjPeakingBiquad.dbToLinear(KNEE_THRESHOLD_DBFS)

    /** Linear amplitude corresponding to `-0.5 dBFS` (~`0.94406088`). */
    val CEILING_LINEAR: Double = RbjPeakingBiquad.dbToLinear(CEILING_DBFS)

    /** Upper boundary of the soft-knee region: `U = 2C - T` (~`1.18017597`, `+1.439 dBFS`). */
    val UPPER_KNEE_LINEAR: Double = 2.0 * CEILING_LINEAR - KNEE_THRESHOLD_LINEAR

    /** Precomputed quadratic coefficient `1 / (4 * (C - T))`. */
    private val KNEE_CURVATURE: Double = 1.0 / (4.0 * (CEILING_LINEAR - KNEE_THRESHOLD_LINEAR))

    /**
     * Applies the symmetric soft-knee sample-peak limiter to a single sample.
     * Returns `0.0` for non-finite inputs and never exceeds `±[CEILING_LINEAR]`.
     */
    fun processSample(sample: Double): Double {
        if (!sample.isFinite()) return 0.0
        val magnitude = abs(sample)
        val limitedMagnitude = when {
            magnitude <= KNEE_THRESHOLD_LINEAR -> magnitude
            magnitude >= UPPER_KNEE_LINEAR -> CEILING_LINEAR
            else -> {
                val excess = magnitude - KNEE_THRESHOLD_LINEAR
                val compressed = magnitude - excess * excess * KNEE_CURVATURE
                if (compressed > CEILING_LINEAR) CEILING_LINEAR else compressed
            }
        }
        return if (sample < 0.0) -limitedMagnitude else limitedMagnitude
    }

    /**
     * Convenience overload for Float samples returning a Float guaranteed within `±[CEILING_LINEAR]`.
     */
    fun processSample(sample: Float): Float = processSample(sample.toDouble()).toFloat()

    /**
     * Computes the analytical derivative `df/da` of the transfer curve for magnitude `a >= 0`.
     * Useful for verifying C1 slope continuity across both knee boundaries.
     */
    fun slopeAtMagnitude(magnitude: Double): Double {
        if (!magnitude.isFinite() || magnitude < 0.0) return 0.0
        return when {
            magnitude <= KNEE_THRESHOLD_LINEAR -> 1.0
            magnitude >= UPPER_KNEE_LINEAR -> 0.0
            else -> 1.0 - (magnitude - KNEE_THRESHOLD_LINEAR) / (2.0 * (CEILING_LINEAR - KNEE_THRESHOLD_LINEAR))
        }
    }
}

/**
 * Immutable DSP parameter snapshot handed off from control/UI threads to the audio thread
 * via [AtomicReference]. Defensive internal copying ensures no mutable array is ever shared
 * or exposed to callers.
 */
class DspParameterSnapshot private constructor(
    val version: Long,
    val eqEnabled: Boolean,
    val limiterEnabled: Boolean,
    val preampDb: Double,
    private val bandsDb: DoubleArray,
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
    val bandCount: Int
        get() = EqualizerSpec.BAND_COUNT

    /**
     * Returns the target gain in decibels for [bandIndex], or `0.0` if out of range.
     */
    fun bandGainDb(bandIndex: Int): Double =
        if (EqualizerSpec.isValidBandIndex(bandIndex)) bandsDb[bandIndex] else 0.0

    /**
     * Returns a fresh immutable-size copy of the 12 band gains as floats.
     */
    fun bandsDbCopy(): List<Float> =
        List(EqualizerSpec.BAND_COUNT) { index -> bandsDb[index].toFloat() }

    companion object {
        fun fromState(version: Long, state: AudioProcessingState): DspParameterSnapshot {
            val normalized = AudioProcessingOperations.normalize(state)
            val copiedBands = DoubleArray(EqualizerSpec.BAND_COUNT) { index ->
                normalized.bandsDb[index].toDouble()
            }
            return DspParameterSnapshot(
                version = version,
                eqEnabled = normalized.eqEnabled,
                limiterEnabled = normalized.limiterEnabled,
                preampDb = normalized.preampDb.toDouble(),
                bandsDb = copiedBands,
                spatialStereoEnabled = normalized.spatialStereoEnabled,
                spatialStereoWidth = normalized.spatialStereoWidth.toDouble(),
                compressorEnabled = normalized.compressorEnabled,
                compressorThresholdDb = normalized.compressorThresholdDb.toDouble(),
                compressorRatio = normalized.compressorRatio.toDouble(),
                compressorAttackMs = normalized.compressorAttackMs.toDouble(),
                compressorReleaseMs = normalized.compressorReleaseMs.toDouble(),
                compressorKneeDb = normalized.compressorKneeDb.toDouble(),
                compressorMakeupGainDb = normalized.compressorMakeupGainDb.toDouble(),
                reverbEnabled = normalized.reverbEnabled,
                reverbRoomSize = normalized.reverbRoomSize.toDouble(),
                reverbDamping = normalized.reverbDamping.toDouble(),
                reverbWetLevel = normalized.reverbWetLevel.toDouble(),
                reverbDryLevel = normalized.reverbDryLevel.toDouble(),
                reverbStereoWidth = normalized.reverbStereoWidth.toDouble()
            )
        }
    }
}

/**
 * Real-time pure-Kotlin 12-band cascaded graphic equalizer DSP engine for interleaved Float PCM.
 *
 * Architecture & Stage 3 Part 1 guarantees:
 * - **Zero allocations / zero locks in audio path**: [processInterleavedFloat] uses only
 *   pre-allocated primitive arrays, a wait-free [AtomicReference] snapshot read, and scalar math.
 *   No collections, synchronized blocks, I/O, logging, coroutine, or UI operations run on the audio thread.
 * - **Exact spec reuse**: Band center frequencies, Q factors, band count, and gain bounds come
 *   exclusively from [EqualizerSpec].
 * - **Channel isolation**: Supports mono (`1`) and stereo (`2`) with independent per-channel
 *   biquad delay lines across all 12 cascaded bands.
 * - **Continuous per-frame TPT SVF smoothing**: Parameter updates are picked up wait-free at
 *   block boundaries (`controlBlockFrames`, default `32` frames) and smoothed continuously on
 *   every audio frame with a one-pole exponential ramp (`τ = 10 ms` default) directly in the
 *   gain domain on 12 cascaded [TptSvfPeakingFilter] stages. This eliminates block-boundary
 *   slope kinks, coefficient-interpolation warping, ramp-restart state machines, and per-block
 *   trigonometric recomputation while preserving the exact RBJ peaking response.
 * - **EQ bypass semantics**: When `eqEnabled == false`, the engine smoothly crossfades `wetMix`
 *   to `0.0` and bypasses both preamp gain and the 12-band filter bank without modifying saved
 *   settings or [isLimiterEnabled].
 * - **Limiter independence**: [isLimiterEnabled] controls [SoftKneeLimiter] as a separate
 *   post-EQ/post-preamp sample-peak stage (not true-peak). Bypassing EQ does not bypass the
 *   limiter, and disabling the limiter restores unlimited EQ output (sanitizing only non-finite values).
 * - **Thread safety contract**:
 *   - [updateState] and [currentSnapshot] are lock-free and safe to call from any thread.
 *   - [configure], [reset], [flush], and [processInterleavedFloat] must be invoked sequentially
 *     on the owning audio/playback thread.
 */
class EqualizerDspEngine(
    controlBlockFrames: Int = DEFAULT_CONTROL_BLOCK_FRAMES,
    smoothingTauSeconds: Double = DEFAULT_SMOOTHING_TAU_SECONDS
) {
    val controlBlockFrames: Int = controlBlockFrames.coerceAtLeast(1)

    private val smoothingTauSec: Double =
        if (smoothingTauSeconds.isFinite() && smoothingTauSeconds > 0.0) {
            smoothingTauSeconds
        } else {
            DEFAULT_SMOOTHING_TAU_SECONDS
        }

    private val versionCounter = AtomicLong(0L)
    private val snapshotRef = AtomicReference(
        DspParameterSnapshot.fromState(
            version = 0L,
            state = AudioProcessingState.DEFAULT
        )
    )

    // Pre-allocated filter bank: 12 cascaded TPT SVF peaking filters, each holding independent L/R integrator state.
    private val filters: Array<TptSvfPeakingFilter> = Array(EqualizerSpec.BAND_COUNT) {
        TptSvfPeakingFilter(maxChannels = MAX_SUPPORTED_CHANNELS)
    }

    // Independent Mid/Side Spatial Stereo stage applied after EQ and before Dynamic Compressor.
    private val spatialStereoProcessor: SpatialStereoProcessor = SpatialStereoProcessor(
        controlBlockFrames = this.controlBlockFrames,
        smoothingTauSeconds = smoothingTauSec
    )

    // Independent stereo-linked Dynamic Compressor applied after Spatial Stereo and before Room Reverb.
    private val compressorProcessor: DynamicCompressorProcessor = DynamicCompressorProcessor(
        controlBlockFrames = this.controlBlockFrames,
        smoothingTauSeconds = smoothingTauSec
    )

    // Independent algorithmic Room Reverb applied after Dynamic Compressor (so dry dynamics are
    // controlled without pumping the reverb decay tail) and before SoftKneeLimiter (so summed
    // dry + wet output remains bounded by the sample-peak ceiling).
    private val roomReverbProcessor: RoomReverbProcessor = RoomReverbProcessor(
        controlBlockFrames = this.controlBlockFrames,
        smoothingTauSeconds = smoothingTauSec
    )

    // Pre-allocated primitive arrays mirroring EqualizerSpec (never exposed to callers).
    private val bandFrequenciesHz: DoubleArray = DoubleArray(EqualizerSpec.BAND_COUNT) { index ->
        EqualizerSpec.BAND_SPECS[index].centerFrequencyHz.toDouble()
    }
    private val bandQFactors: DoubleArray = DoubleArray(EqualizerSpec.BAND_COUNT) { index ->
        EqualizerSpec.BAND_SPECS[index].qFactor
    }

    private val targetBandsDb: DoubleArray = DoubleArray(EqualizerSpec.BAND_COUNT)
    private val currentBandsDb: DoubleArray = DoubleArray(EqualizerSpec.BAND_COUNT)
    private val appliedBandsDb: DoubleArray = DoubleArray(EqualizerSpec.BAND_COUNT) { Double.NaN }

    private var appliedSnapshot: DspParameterSnapshot? = null

    private var configuredSampleRateHz: Int = 0
    private var configuredChannelCount: Int = 0
    private var configured: Boolean = false
    private var currentBypassedBandMask: Int = ALL_BANDS_MASK
    private var frameAlpha: Double = 1.0

    private var targetPreampDb: Double = 0.0
    private var currentPreampDb: Double = 0.0
    private var appliedPreampDb: Double = Double.NaN
    private var currentPreampLinear: Double = 1.0

    private var targetWetMix: Double = 0.0
    private var currentWetMix: Double = 0.0
    private var currentLimiterEnabled: Boolean = AudioProcessingState.DEFAULT.limiterEnabled

    /** Current configured sample rate in Hz, or `0` when unconfigured. */
    val sampleRateHz: Int
        get() = configuredSampleRateHz

    /** Current configured channel count (`1` or `2`), or `0` when unconfigured. */
    val channelCount: Int
        get() = configuredChannelCount

    /** True when the engine is configured with a valid sample rate and channel count. */
    val isConfigured: Boolean
        get() = configured

    /**
     * Bitmask identifying bands bypassed due to the Nyquist guard or invalid configuration.
     * Bit `i` is `1` when band `i` is bypassed.
     */
    val bypassedBandMask: Int
        get() = currentBypassedBandMask

    /** True if the latest published snapshot enables the EQ bank (bands + preamp). */
    val isEqEnabled: Boolean
        get() = snapshotRef.get().eqEnabled

    /**
     * True if the latest published snapshot enables the independent limiter stage preference.
     * Always independent of [isEqEnabled].
     */
    val isLimiterEnabled: Boolean
        get() = snapshotRef.get().limiterEnabled

    /** True if the latest published snapshot enables the independent Spatial Stereo stage. */
    val isSpatialStereoEnabled: Boolean
        get() = snapshotRef.get().spatialStereoEnabled

    /** Latest published Spatial Stereo width parameter in `[0.0, 2.0]` (neutral `1.0`). */
    val spatialStereoWidth: Float
        get() = snapshotRef.get().spatialStereoWidth.toFloat()

    /** True if the latest published snapshot enables the independent Dynamic Compressor stage. */
    val isCompressorEnabled: Boolean
        get() = snapshotRef.get().compressorEnabled

    /** True if the latest published snapshot enables the independent Room Reverb stage. */
    val isReverbEnabled: Boolean
        get() = snapshotRef.get().reverbEnabled

    /**
     * Configures the engine for [sampleRateHz] and [channelCount] (`1` for mono, `2` for stereo).
     *
     * Invalid configurations reset the engine to unconfigured state and return `false` without throwing.
     * Valid configurations reset filter delay lines, recompute the Nyquist bypass mask and smoothing
     * constant, and snap smoothed parameters to the latest published snapshot for click-free startup.
     */
    fun configure(sampleRateHz: Int, channelCount: Int): Boolean {
        if (sampleRateHz <= 0 || channelCount !in MIN_SUPPORTED_CHANNELS..MAX_SUPPORTED_CHANNELS) {
            configuredSampleRateHz = 0
            configuredChannelCount = 0
            configured = false
            currentBypassedBandMask = ALL_BANDS_MASK
            frameAlpha = 1.0
            resetFilterBankAndStates()
            spatialStereoProcessor.configure(sampleRateHz = 0, channelCount = 0)
            compressorProcessor.configure(sampleRateHz = 0, channelCount = 0)
            roomReverbProcessor.configure(sampleRateHz = 0, channelCount = 0)
            return false
        }

        // Preserve filter integrator states, compressor envelope, and reverb tail when consecutive
        // compatible tracks trigger reconfiguration with the exact same rate and channel layout.
        if (configured && configuredSampleRateHz == sampleRateHz && configuredChannelCount == channelCount) {
            pullSnapshotIfChanged()
            return true
        }

        configuredSampleRateHz = sampleRateHz
        configuredChannelCount = channelCount
        configured = true
        frameAlpha = computeFrameAlpha(sampleRateHz)
        currentBypassedBandMask = computeBypassedBandMask(sampleRateHz.toDouble())

        configureFilterBank(sampleRateHz.toDouble())
        resetFilterStates()
        pullSnapshotIfChanged()
        snapParametersToTargets()
        spatialStereoProcessor.configure(sampleRateHz = sampleRateHz, channelCount = channelCount)
        compressorProcessor.configure(sampleRateHz = sampleRateHz, channelCount = channelCount)
        roomReverbProcessor.configure(sampleRateHz = sampleRateHz, channelCount = channelCount)
        return true
    }

    /**
     * Publishes a normalized immutable snapshot of [state] for the audio thread to consume
     * at the next block boundary. Lock-free and safe to call from any thread.
     */
    fun updateState(state: AudioProcessingState) {
        val nextVersion = versionCounter.incrementAndGet()
        val snapshot = DspParameterSnapshot.fromState(version = nextVersion, state = state)
        snapshotRef.set(snapshot)
    }

    /**
     * Returns the latest published immutable parameter snapshot.
     * Never exposes internal mutable arrays.
     */
    fun currentSnapshot(): DspParameterSnapshot = snapshotRef.get()

    /**
     * Returns the engine's current smoothed gain in dB for [bandIndex], or `0.0` if out of range.
     */
    fun currentBandGainDb(bandIndex: Int): Double =
        if (EqualizerSpec.isValidBandIndex(bandIndex)) currentBandsDb[bandIndex] else 0.0

    /**
     * Returns true when [bandIndex] is currently bypassed due to the Nyquist guard or invalid format.
     */
    fun isBandNyquistBypassed(bandIndex: Int): Boolean =
        if (EqualizerSpec.isValidBandIndex(bandIndex)) {
            (currentBypassedBandMask and (1 shl bandIndex)) != 0
        } else {
            true
        }

    /** Returns an immutable snapshot of the equivalent RBJ coefficients for [bandIndex] (for diagnostics/tests). */
    internal fun bandCoefficients(bandIndex: Int): BiquadCoefficients =
        if (EqualizerSpec.isValidBandIndex(bandIndex)) {
            filters[bandIndex].equivalentBiquadCoefficients()
        } else {
            BiquadCoefficients.IDENTITY
        }

    /**
     * Always `false` for the TPT SVF engine: per-frame gain-domain updates never leave an
     * unfinished intra-block coefficient-interpolation ramp active at block boundaries.
     */
    @Suppress("UNUSED_PARAMETER")
    internal fun isBandRamping(bandIndex: Int): Boolean = false

    /** Returns true when [bandIndex] is currently smoothing toward its target gain (for diagnostics/tests). */
    internal fun isBandSmoothing(bandIndex: Int): Boolean =
        EqualizerSpec.isValidBandIndex(bandIndex) && filters[bandIndex].isSmoothing

    /** Returns true when [bandIndex] holds unconditionally passive, finite TPT SVF coefficients. */
    internal fun isBandPassivityStable(bandIndex: Int): Boolean =
        EqualizerSpec.isValidBandIndex(bandIndex) && filters[bandIndex].isPassivityStable

    /**
     * Clears all per-channel filter integrator states and snaps smoothed parameters to the latest
     * published snapshot while keeping the current sample rate and channel configuration.
     */
    fun reset() {
        resetFilterStates()
        spatialStereoProcessor.reset()
        compressorProcessor.reset()
        roomReverbProcessor.reset()
        if (!configured) {
            appliedSnapshot = null
            return
        }
        pullSnapshotIfChanged()
        snapParametersToTargets()
        spatialStereoProcessor.snapToTargets()
        compressorProcessor.snapToTargets()
        roomReverbProcessor.snapToTargets()
    }

    /**
     * Flushes filter delay lines and settles smoothed parameters to their latest targets.
     * Intended for stream discontinuity / seek boundaries.
     */
    fun flush() {
        reset()
    }

    /**
     * Processes [frameCount] interleaved Float PCM frames in place starting at [offset].
     *
     * Returns `false` (leaving [buffer] untouched) if the engine is unconfigured or if
     * [offset]/[frameCount] are invalid or exceed [buffer].
     *
     * Guarantees zero allocations, zero locks, and no `NaN`/infinite output samples.
     */
    fun processInterleavedFloat(
        buffer: FloatArray,
        frameCount: Int,
        offset: Int = 0
    ): Boolean {
        if (!configured || offset < 0 || frameCount < 0) return false
        if (frameCount == 0) return true

        val channels = configuredChannelCount
        val totalSamples = frameCount.toLong() * channels.toLong()
        if (offset.toLong() + totalSamples > buffer.size.toLong()) return false

        var framesRemaining = frameCount
        var sampleCursor = offset

        while (framesRemaining > 0) {
            val blockFrames = if (framesRemaining < controlBlockFrames) framesRemaining else controlBlockFrames

            // 1. Pick up any newly published snapshot at the block boundary (wait-free).
            pullSnapshotIfChanged()

            // 2. Capture block start wet mix for bypass transition handling.
            val wetStart = currentWetMix

            // Avoid feeding stale integrator energy or ramping from bypassed values when re-enabling EQ.
            if (wetStart == 0.0 && targetWetMix > 0.0) {
                resetFilterStates()
                snapGainsAndPreampToTargets()
            }

            // 3. Determine bypass / fade state for this block.
            // While EQ stays completely bypassed, skip per-frame smoothing work; while fading out
            // to bypass, freeze band gains and preamp so concurrent slider edits do not waste CPU.
            val stayingBypassed = wetStart == 0.0 && targetWetMix == 0.0
            val wetFadingOut = targetWetMix == 0.0 && wetStart > 0.0
            val wetStaticFull = wetStart == 1.0 && targetWetMix == 1.0
            val limiterActive = currentLimiterEnabled
            val alpha = frameAlpha

            // 4. Process samples in strict order:
            //    1) Preamp + 12-band EQ -> 2) Spatial Stereo -> 3) Dynamic Compressor
            //    -> 4) Room Reverb -> 5) SoftKneeLimiter.
            //    Reverb follows compression so quiet decay tails are not pumped, and precedes
            //    SoftKneeLimiter so dry + wet sums stay bounded by the sample-peak ceiling.
            val blockStartCursor = sampleCursor
            val blockSamples = blockFrames * channels
            val spatialActive = !spatialStereoProcessor.isFullyBypassed()
            val compressorActive = !compressorProcessor.isFullyBypassed()
            val reverbActive = !roomReverbProcessor.isFullyBypassed()
            val postEqActive = spatialActive || compressorActive || reverbActive

            if (stayingBypassed) {
                if (spatialActive) {
                    spatialStereoProcessor.processBlockInPlace(buffer, blockStartCursor, blockFrames)
                }
                if (compressorActive) {
                    compressorProcessor.processBlockInPlace(buffer, blockStartCursor, blockFrames)
                }
                if (reverbActive) {
                    roomReverbProcessor.processBlockInPlace(buffer, blockStartCursor, blockFrames)
                }
                if (limiterActive) {
                    for (i in 0 until blockSamples) {
                        val idx = blockStartCursor + i
                        val raw = buffer[idx]
                        val sample = if (raw.isFinite()) raw.toDouble() else 0.0
                        buffer[idx] = SoftKneeLimiter.processSample(sample).toFloat()
                    }
                } else {
                    for (i in 0 until blockSamples) {
                        val idx = blockStartCursor + i
                        val raw = buffer[idx]
                        if (!raw.isFinite()) {
                            buffer[idx] = 0.0f
                        }
                    }
                }
                sampleCursor += blockSamples
            } else {
                val activeBandMask = computeActiveBandMask()
                val anyBandActive = activeBandMask != 0
                var anyBandSmoothing = !wetFadingOut && hasPendingFilterSmoothing()
                for (frame in 0 until blockFrames) {
                    if (!wetStaticFull && currentWetMix != targetWetMix) {
                        currentWetMix = smoothValue(
                            current = currentWetMix,
                            target = targetWetMix,
                            alpha = alpha,
                            epsilon = WET_MIX_SNAP_EPSILON
                        )
                    }
                    if (!wetFadingOut) {
                        if (currentPreampDb != targetPreampDb) {
                            currentPreampDb = smoothValue(
                                current = currentPreampDb,
                                target = targetPreampDb,
                                alpha = alpha,
                                epsilon = GAIN_SNAP_EPSILON_DB
                            )
                            if (currentPreampDb != appliedPreampDb) {
                                appliedPreampDb = currentPreampDb
                                currentPreampLinear = RbjPeakingBiquad.dbToLinear(currentPreampDb)
                            }
                        }
                        if (anyBandSmoothing) {
                            var stillSmoothing = false
                            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                                if ((currentBypassedBandMask and (1 shl band)) == 0) {
                                    val filter = filters[band]
                                    if (filter.isSmoothing) {
                                        if (filter.advanceFrame(alpha, GAIN_SNAP_EPSILON_DB)) {
                                            val updatedGain = filter.currentGainDb
                                            currentBandsDb[band] = updatedGain
                                            appliedBandsDb[band] = updatedGain
                                        }
                                        if (filter.isSmoothing) {
                                            stillSmoothing = true
                                        }
                                    }
                                }
                            }
                            anyBandSmoothing = stillSmoothing
                        }
                    }

                    val wet = currentWetMix
                    val preamp = currentPreampLinear
                    val frameFullyWet = wet == 1.0

                    for (ch in 0 until channels) {
                        val idx = sampleCursor + ch
                        val raw = buffer[idx]
                        val dry = if (raw.isFinite()) raw.toDouble() else 0.0

                        var signal = dry * preamp
                        if (anyBandActive) {
                            for (band in 0 until EqualizerSpec.BAND_COUNT) {
                                if ((activeBandMask and (1 shl band)) != 0) {
                                    val filter = filters[band]
                                    if (!filter.isUnity) {
                                        signal = filter.processSampleAtCurrentCoefficients(ch, signal)
                                    }
                                }
                            }
                        }

                        val eqOut = if (frameFullyWet) {
                            signal
                        } else {
                            dry * (1.0 - wet) + signal * wet
                        }
                        val finalOut = if (!postEqActive && limiterActive) {
                            SoftKneeLimiter.processSample(eqOut)
                        } else {
                            eqOut
                        }
                        buffer[idx] = if (finalOut.isFinite()) finalOut.toFloat() else 0.0f
                    }

                    sampleCursor += channels
                }

                if (spatialActive) {
                    spatialStereoProcessor.processBlockInPlace(buffer, blockStartCursor, blockFrames)
                }
                if (compressorActive) {
                    compressorProcessor.processBlockInPlace(buffer, blockStartCursor, blockFrames)
                }
                if (reverbActive) {
                    roomReverbProcessor.processBlockInPlace(buffer, blockStartCursor, blockFrames)
                }
                if (postEqActive && limiterActive) {
                    for (i in 0 until blockSamples) {
                        val idx = blockStartCursor + i
                        val raw = buffer[idx]
                        val sample = if (raw.isFinite()) raw.toDouble() else 0.0
                        buffer[idx] = SoftKneeLimiter.processSample(sample).toFloat()
                    }
                }
            }

            // Clear integrator states once a bypass crossfade settles completely to zero.
            if (wetStart > 0.0 && currentWetMix == 0.0) {
                resetFilterStates()
            }

            framesRemaining -= blockFrames
        }

        return true
    }

    private fun pullSnapshotIfChanged() {
        val latest = snapshotRef.get()
        if (latest === appliedSnapshot) return
        appliedSnapshot = latest
        targetWetMix = if (latest.eqEnabled) 1.0 else 0.0
        targetPreampDb = latest.preampDb
        currentLimiterEnabled = latest.limiterEnabled
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            val targetGain = latest.bandGainDb(band)
            targetBandsDb[band] = targetGain
            if ((currentBypassedBandMask and (1 shl band)) != 0) {
                filters[band].setBypassed(true)
            } else {
                filters[band].setTargetGainDb(targetGain)
            }
        }
        spatialStereoProcessor.setTargets(
            enabled = latest.spatialStereoEnabled,
            width = latest.spatialStereoWidth
        )
        compressorProcessor.setTargets(
            enabled = latest.compressorEnabled,
            thresholdDb = latest.compressorThresholdDb,
            ratio = latest.compressorRatio,
            attackMs = latest.compressorAttackMs,
            releaseMs = latest.compressorReleaseMs,
            kneeDb = latest.compressorKneeDb,
            makeupGainDb = latest.compressorMakeupGainDb
        )
        roomReverbProcessor.setTargets(
            enabled = latest.reverbEnabled,
            roomSize = latest.reverbRoomSize,
            damping = latest.reverbDamping,
            wetLevel = latest.reverbWetLevel,
            dryLevel = latest.reverbDryLevel,
            stereoWidth = latest.reverbStereoWidth
        )
    }

    private fun hasPendingFilterSmoothing(): Boolean {
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            if ((currentBypassedBandMask and (1 shl band)) == 0 && filters[band].isSmoothing) {
                return true
            }
        }
        return false
    }

    private fun computeActiveBandMask(): Int {
        var mask = 0
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            val bit = 1 shl band
            if ((currentBypassedBandMask and bit) == 0 && !filters[band].isUnity) {
                mask = mask or bit
            }
        }
        return mask
    }

    private fun snapParametersToTargets() {
        currentWetMix = targetWetMix
        snapGainsAndPreampToTargets()
    }

    private fun snapGainsAndPreampToTargets() {
        currentPreampDb = targetPreampDb
        appliedPreampDb = currentPreampDb
        currentPreampLinear = RbjPeakingBiquad.dbToLinear(currentPreampDb)
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            val isBypassed = (currentBypassedBandMask and (1 shl band)) != 0
            val filter = filters[band]
            if (isBypassed) {
                filter.setBypassed(true)
                currentBandsDb[band] = 0.0
                appliedBandsDb[band] = 0.0
            } else {
                filter.setBypassed(false)
                filter.setTargetGainDb(targetBandsDb[band])
                filter.snapToTargetGain()
                val settled = filter.currentGainDb
                currentBandsDb[band] = settled
                appliedBandsDb[band] = settled
            }
        }
    }

    private fun configureFilterBank(sampleRateHz: Double) {
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            val isBypassed = (currentBypassedBandMask and (1 shl band)) != 0
            val filter = filters[band]
            if (isBypassed) {
                filter.configure(sampleRateHz = 0.0, centerFrequencyHz = 0.0, qFactor = 0.0)
                filter.setBypassed(true)
            } else {
                val ok = filter.configure(
                    sampleRateHz = sampleRateHz,
                    centerFrequencyHz = bandFrequenciesHz[band],
                    qFactor = bandQFactors[band]
                )
                filter.setBypassed(!ok)
            }
        }
    }

    private fun resetFilterBankAndStates() {
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            filters[band].setBypassed(true)
            filters[band].setGainImmediateDb(0.0)
            filters[band].reset()
            currentBandsDb[band] = 0.0
            appliedBandsDb[band] = Double.NaN
        }
        appliedPreampDb = Double.NaN
        currentPreampLinear = 1.0
    }

    private fun resetFilterStates() {
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            filters[band].reset()
        }
    }

    private fun computeFrameAlpha(sampleRateHz: Int): Double {
        if (sampleRateHz <= 0) return 1.0
        val alpha = 1.0 - exp(-1.0 / (sampleRateHz.toDouble() * smoothingTauSec))
        return if (alpha.isFinite()) alpha.coerceIn(0.0, 1.0) else 1.0
    }

    private fun computeBypassedBandMask(sampleRateHz: Double): Int {
        var mask = 0
        for (band in 0 until EqualizerSpec.BAND_COUNT) {
            if (!RbjPeakingBiquad.isFrequencySupported(bandFrequenciesHz[band], sampleRateHz)) {
                mask = mask or (1 shl band)
            }
        }
        return mask
    }

    private fun smoothValue(current: Double, target: Double, alpha: Double, epsilon: Double): Double {
        val diff = target - current
        if (abs(diff) <= epsilon) return target
        val next = current + diff * alpha
        return if (next.isFinite()) next else target
    }

    companion object {
        const val MIN_SUPPORTED_CHANNELS: Int = 1
        const val MAX_SUPPORTED_CHANNELS: Int = 2
        const val DEFAULT_CONTROL_BLOCK_FRAMES: Int = 32
        const val DEFAULT_SMOOTHING_TAU_SECONDS: Double = 0.010

        const val GAIN_SNAP_EPSILON_DB: Double = 0.005
        const val WET_MIX_SNAP_EPSILON: Double = 0.0005

        private const val ALL_BANDS_MASK: Int = (1 shl EqualizerSpec.BAND_COUNT) - 1
    }
}
