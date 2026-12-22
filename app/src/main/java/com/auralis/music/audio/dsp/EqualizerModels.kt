package com.auralis.music.audio.dsp

/**
 * Immutable metadata describing one band of AURALIS's 12-band graphic equalizer.
 */
data class EqualizerBandSpec(
    val index: Int,
    val centerFrequencyHz: Int,
    val label: String,
    val qFactor: Double
)

/**
 * Immutable definition of one built-in equalizer preset curve.
 */
data class EqualizerPreset(
    val name: String,
    val preampDb: Float,
    val bandsDb: List<Float>
)

/**
 * Recoverable custom equalizer curve and preamp captured whenever the user edits
 * a band or preamp, or switches away from Custom to a named preset / Reset to Flat.
 */
data class CustomEqualizerSettings(
    val preampDb: Float = EqualizerSpec.DEFAULT_PREAMP_DB,
    val bandsDb: List<Float> = EqualizerSpec.FLAT_BANDS_DB
)

/**
 * Framework-independent equalizer and audio-processing preference state.
 *
 * Stage 3 Milestone 1 processing semantics:
 * - **EQ bypass (`eqEnabled == false`)**: The 12-band EQ filter bank and EQ preamp gain
 *   are not applied to audio output. Bypassing EQ MUST NOT silently modify, reset, or
 *   discard [bandsDb], [preampDb], [activePresetName], [savedCustomSettings], or [limiterEnabled].
 * - **Limiter independence (`limiterEnabled`)**: Controls the independent [SoftKneeLimiter]
 *   stage implemented in `EqualizerDspEngine.kt` (C1-continuous quadratic soft-knee,
 *   `-3.0 dBFS` threshold, `-0.5 dBFS` ceiling), running post-EQ/post-preamp and remaining
 *   active when [eqEnabled] is `false`. Toggling [eqEnabled] MUST NOT silently disable or alter
 *   [limiterEnabled], and toggling [limiterEnabled] MUST NOT alter EQ settings.
 *   **Limitation:** [SoftKneeLimiter] is a memoryless **sample-peak** limiter operating on
 *   individual PCM samples; it does not perform oversampling or inter-sample true-peak limiting.
 * - **Custom state (`activePresetName == null`)**: A `null` preset name indicates the user's
 *   active curve is `Custom`. [savedCustomSettings] remains `null` until a custom curve is
 *   established, after which it preserves the latest custom curve across preset switches and
 *   resets so "Restore Custom" can recover it deterministically.
 */
data class AudioProcessingState(
    val eqEnabled: Boolean = false,
    val limiterEnabled: Boolean = true,
    val activePresetName: String? = EqualizerPresets.FLAT_NAME,
    val preampDb: Float = EqualizerSpec.DEFAULT_PREAMP_DB,
    val bandsDb: List<Float> = EqualizerSpec.FLAT_BANDS_DB,
    val savedCustomSettings: CustomEqualizerSettings? = null,
    val updatedAtEpochMs: Long = 0L,
    val spatialStereoEnabled: Boolean = SpatialStereoSpec.DEFAULT_ENABLED,
    val spatialStereoWidth: Float = SpatialStereoSpec.DEFAULT_WIDTH,
    val compressorEnabled: Boolean = DynamicCompressorSpec.DEFAULT_ENABLED,
    val compressorThresholdDb: Float = DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS,
    val compressorRatio: Float = DynamicCompressorSpec.DEFAULT_RATIO,
    val compressorAttackMs: Float = DynamicCompressorSpec.DEFAULT_ATTACK_MS,
    val compressorReleaseMs: Float = DynamicCompressorSpec.DEFAULT_RELEASE_MS,
    val compressorKneeDb: Float = DynamicCompressorSpec.DEFAULT_KNEE_DB,
    val compressorMakeupGainDb: Float = DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB,
    val reverbEnabled: Boolean = RoomReverbSpec.DEFAULT_ENABLED,
    val reverbRoomSize: Float = RoomReverbSpec.DEFAULT_ROOM_SIZE,
    val reverbDamping: Float = RoomReverbSpec.DEFAULT_DAMPING,
    val reverbWetLevel: Float = RoomReverbSpec.DEFAULT_WET_LEVEL,
    val reverbDryLevel: Float = RoomReverbSpec.DEFAULT_DRY_LEVEL,
    val reverbStereoWidth: Float = RoomReverbSpec.DEFAULT_STEREO_WIDTH,
    val crossfadeEnabled: Boolean = CrossfadeSettingsSpec.DEFAULT_ENABLED,
    val crossfadeDurationSec: Float = CrossfadeSettingsSpec.DEFAULT_DURATION_SEC
) {
    val isCustom: Boolean
        get() = activePresetName == null

    val hasSavedCustom: Boolean
        get() = savedCustomSettings != null

    val displayPresetLabel: String
        get() = activePresetName ?: EqualizerPresets.CUSTOM_LABEL

    /**
     * Sample-rate-less peak gain accessor. Returns `0.0f` when EQ is bypassed (matching
     * `EqualizerDspEngine`) and `null` when EQ is active because combined EQ headroom
     * depends on the active playback sample rate and Nyquist-bypassed bands.
     *
     * Use [estimateEqResponse] with the runtime sample rate for the combined response estimate.
     */
    val peakEstimatedGainDb: Float?
        get() = if (eqEnabled) null else 0.0f

    /**
     * Sample-rate-less headroom warning flag. Always `false` without an active sample rate;
     * use [estimateEqResponse]`.hasHeadroomWarning` for combined EQ headroom warnings.
     */
    val hasHeadroomWarning: Boolean
        get() = false

    /**
     * Computes the static combined EQ-plus-preamp frequency-response estimate using
     * AURALIS's actual RBJ peaking coefficients for [sampleRateHz] and [bypassedBandMask].
     */
    fun estimateEqResponse(
        sampleRateHz: Int,
        isProcessorActive: Boolean = sampleRateHz > 0,
        bypassedBandMask: Int = 0
    ): EqualizerResponseEstimate = EqualizerResponseCalculator.estimateForRuntime(
        state = this,
        isProcessorActive = isProcessorActive,
        sampleRateHz = sampleRateHz,
        bypassedBandMask = bypassedBandMask
    )

    val statusLabel: String
        get() = when {
            eqEnabled && limiterEnabled -> "Active ($displayPresetLabel)"
            eqEnabled -> "Active ($displayPresetLabel, limiter off)"
            limiterEnabled -> "EQ bypassed · Limiter on"
            else -> "Inactive"
        }

    fun hasSameSettingsAs(other: AudioProcessingState): Boolean =
        eqEnabled == other.eqEnabled &&
            limiterEnabled == other.limiterEnabled &&
            activePresetName == other.activePresetName &&
            preampDb == other.preampDb &&
            bandsDb == other.bandsDb &&
            savedCustomSettings == other.savedCustomSettings &&
            spatialStereoEnabled == other.spatialStereoEnabled &&
            spatialStereoWidth == other.spatialStereoWidth &&
            compressorEnabled == other.compressorEnabled &&
            compressorThresholdDb == other.compressorThresholdDb &&
            compressorRatio == other.compressorRatio &&
            compressorAttackMs == other.compressorAttackMs &&
            compressorReleaseMs == other.compressorReleaseMs &&
            compressorKneeDb == other.compressorKneeDb &&
            compressorMakeupGainDb == other.compressorMakeupGainDb &&
            reverbEnabled == other.reverbEnabled &&
            reverbRoomSize == other.reverbRoomSize &&
            reverbDamping == other.reverbDamping &&
            reverbWetLevel == other.reverbWetLevel &&
            reverbDryLevel == other.reverbDryLevel &&
            reverbStereoWidth == other.reverbStereoWidth &&
            crossfadeEnabled == other.crossfadeEnabled &&
            crossfadeDurationSec == other.crossfadeDurationSec

    companion object {
        val DEFAULT: AudioProcessingState = AudioProcessingState()
    }
}

/**
 * Authoritative specification constants for AURALIS's Mid/Side Spatial Stereo processor.
 */
object SpatialStereoSpec {
    const val DEFAULT_ENABLED: Boolean = false

    const val MIN_WIDTH: Float = 0.0f
    const val DEFAULT_WIDTH: Float = 1.0f
    const val MAX_WIDTH: Float = 2.0f
    const val WIDTH_STEP: Float = 0.05f

    /**
     * Normalizes stereo width to `[MIN_WIDTH, MAX_WIDTH]`.
     * Non-finite values collapse safely to [DEFAULT_WIDTH] (`1.0f`, exact neutral passthrough),
     * and `-0.0f` is canonicalized to `0.0f`.
     */
    fun normalizeWidth(rawWidth: Float): Float {
        if (!rawWidth.isFinite()) return DEFAULT_WIDTH
        val clamped = rawWidth.coerceIn(MIN_WIDTH, MAX_WIDTH)
        return if (clamped == 0.0f) 0.0f else clamped
    }

    /**
     * Strictly validates an external stereo-width input (for IPC commands or deserializers).
     * Returns `null` when [rawWidth] is `NaN` or infinite; otherwise clamps to `[MIN_WIDTH, MAX_WIDTH]`.
     */
    fun validateWidthOrNull(rawWidth: Float): Float? {
        if (!rawWidth.isFinite()) return null
        return normalizeWidth(rawWidth)
    }
}

/**
 * Authoritative specification constants and normalizers for AURALIS's stereo-linked
 * feed-forward Dynamic Compressor.
 */
object DynamicCompressorSpec {
    const val DEFAULT_ENABLED: Boolean = false

    const val MIN_THRESHOLD_DBFS: Float = -60.0f
    const val MAX_THRESHOLD_DBFS: Float = 0.0f
    const val DEFAULT_THRESHOLD_DBFS: Float = -18.0f
    const val THRESHOLD_STEP_DB: Float = 0.5f

    const val MIN_RATIO: Float = 1.0f
    const val MAX_RATIO: Float = 20.0f
    const val DEFAULT_RATIO: Float = 2.0f
    const val RATIO_STEP: Float = 0.5f

    const val MIN_ATTACK_MS: Float = 0.1f
    const val MAX_ATTACK_MS: Float = 100.0f
    const val DEFAULT_ATTACK_MS: Float = 10.0f

    const val MIN_RELEASE_MS: Float = 10.0f
    const val MAX_RELEASE_MS: Float = 1000.0f
    const val DEFAULT_RELEASE_MS: Float = 120.0f

    const val MIN_KNEE_DB: Float = 0.0f
    const val MAX_KNEE_DB: Float = 24.0f
    const val DEFAULT_KNEE_DB: Float = 6.0f
    const val KNEE_STEP_DB: Float = 0.5f

    const val MIN_MAKEUP_GAIN_DB: Float = 0.0f
    const val MAX_MAKEUP_GAIN_DB: Float = 18.0f
    const val DEFAULT_MAKEUP_GAIN_DB: Float = 0.0f
    const val MAKEUP_GAIN_STEP_DB: Float = 0.5f

    fun normalizeThresholdDb(rawDb: Float): Float =
        normalizeRange(rawDb, MIN_THRESHOLD_DBFS, MAX_THRESHOLD_DBFS, DEFAULT_THRESHOLD_DBFS)

    fun normalizeRatio(rawRatio: Float): Float =
        normalizeRange(rawRatio, MIN_RATIO, MAX_RATIO, DEFAULT_RATIO)

    fun normalizeAttackMs(rawMs: Float): Float =
        normalizeRange(rawMs, MIN_ATTACK_MS, MAX_ATTACK_MS, DEFAULT_ATTACK_MS)

    fun normalizeReleaseMs(rawMs: Float): Float =
        normalizeRange(rawMs, MIN_RELEASE_MS, MAX_RELEASE_MS, DEFAULT_RELEASE_MS)

    fun normalizeKneeDb(rawDb: Float): Float =
        normalizeRange(rawDb, MIN_KNEE_DB, MAX_KNEE_DB, DEFAULT_KNEE_DB)

    fun normalizeMakeupGainDb(rawDb: Float): Float =
        normalizeRange(rawDb, MIN_MAKEUP_GAIN_DB, MAX_MAKEUP_GAIN_DB, DEFAULT_MAKEUP_GAIN_DB)

    fun isAtDefaultParameters(state: AudioProcessingState): Boolean =
        state.compressorThresholdDb == DEFAULT_THRESHOLD_DBFS &&
            state.compressorRatio == DEFAULT_RATIO &&
            state.compressorAttackMs == DEFAULT_ATTACK_MS &&
            state.compressorReleaseMs == DEFAULT_RELEASE_MS &&
            state.compressorKneeDb == DEFAULT_KNEE_DB &&
            state.compressorMakeupGainDb == DEFAULT_MAKEUP_GAIN_DB

    private fun normalizeRange(raw: Float, min: Float, max: Float, fallback: Float): Float {
        if (!raw.isFinite()) return fallback
        val clamped = raw.coerceIn(min, max)
        return if (clamped == 0.0f) 0.0f else clamped
    }
}

/**
 * Authoritative specification constants and normalizers for AURALIS's stereo algorithmic
 * Room Reverb processor.
 */
object RoomReverbSpec {
    const val DEFAULT_ENABLED: Boolean = false

    const val MIN_ROOM_SIZE: Float = 0.0f
    const val MAX_ROOM_SIZE: Float = 1.0f
    const val DEFAULT_ROOM_SIZE: Float = 0.45f

    const val MIN_DAMPING: Float = 0.0f
    const val MAX_DAMPING: Float = 1.0f
    const val DEFAULT_DAMPING: Float = 0.40f

    const val MIN_WET_LEVEL: Float = 0.0f
    const val MAX_WET_LEVEL: Float = 1.0f
    const val DEFAULT_WET_LEVEL: Float = 0.25f

    const val MIN_DRY_LEVEL: Float = 0.0f
    const val MAX_DRY_LEVEL: Float = 1.0f
    const val DEFAULT_DRY_LEVEL: Float = 1.0f

    const val MIN_STEREO_WIDTH: Float = 0.0f
    const val MAX_STEREO_WIDTH: Float = 1.0f
    const val DEFAULT_STEREO_WIDTH: Float = 0.85f

    const val PARAM_STEP: Float = 0.01f

    fun normalizeRoomSize(raw: Float): Float =
        normalizeUnit(raw, DEFAULT_ROOM_SIZE)

    fun normalizeDamping(raw: Float): Float =
        normalizeUnit(raw, DEFAULT_DAMPING)

    fun normalizeWetLevel(raw: Float): Float =
        normalizeUnit(raw, DEFAULT_WET_LEVEL)

    fun normalizeDryLevel(raw: Float): Float =
        normalizeUnit(raw, DEFAULT_DRY_LEVEL)

    fun normalizeStereoWidth(raw: Float): Float =
        normalizeUnit(raw, DEFAULT_STEREO_WIDTH)

    fun isAtDefaultParameters(state: AudioProcessingState): Boolean =
        state.reverbRoomSize == DEFAULT_ROOM_SIZE &&
            state.reverbDamping == DEFAULT_DAMPING &&
            state.reverbWetLevel == DEFAULT_WET_LEVEL &&
            state.reverbDryLevel == DEFAULT_DRY_LEVEL &&
            state.reverbStereoWidth == DEFAULT_STEREO_WIDTH

    private fun normalizeUnit(raw: Float, fallback: Float): Float {
        if (!raw.isFinite()) return fallback
        val clamped = raw.coerceIn(0.0f, 1.0f)
        return if (clamped == 0.0f) 0.0f else clamped
    }
}

/**
 * Authoritative specification constants and normalizers for AURALIS's dual-player
 * overlapping crossfade settings. Mirrors `CrossfadeSpec` millisecond bounds in seconds.
 */
object CrossfadeSettingsSpec {
    const val DEFAULT_ENABLED: Boolean = false

    const val MIN_DURATION_SEC: Float = 1.0f
    const val MAX_DURATION_SEC: Float = 12.0f
    const val DEFAULT_DURATION_SEC: Float = 4.0f
    const val DURATION_STEP_SEC: Float = 0.5f

    fun normalizeDurationSec(rawSec: Float): Float {
        if (!rawSec.isFinite()) return DEFAULT_DURATION_SEC
        val clamped = rawSec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC)
        return if (clamped == 0.0f) 0.0f else clamped
    }

    fun isAtDefaultParameters(state: AudioProcessingState): Boolean =
        state.crossfadeDurationSec == DEFAULT_DURATION_SEC
}

/**
 * Authoritative specification constants for AURALIS's 12-band graphic equalizer.
 */
object EqualizerSpec {
    const val BAND_COUNT: Int = 12

    const val MIN_BAND_GAIN_DB: Float = -12.0f
    const val MAX_BAND_GAIN_DB: Float = 12.0f
    const val DEFAULT_BAND_GAIN_DB: Float = 0.0f
    const val GAIN_STEP_DB: Float = 0.5f

    const val MIN_PREAMP_DB: Float = -12.0f
    const val MAX_PREAMP_DB: Float = 6.0f
    const val DEFAULT_PREAMP_DB: Float = 0.0f

    val BAND_SPECS: List<EqualizerBandSpec> = listOf(
        EqualizerBandSpec(index = 0, centerFrequencyHz = 31, label = "31", qFactor = 1.41),
        EqualizerBandSpec(index = 1, centerFrequencyHz = 63, label = "63", qFactor = 1.41),
        EqualizerBandSpec(index = 2, centerFrequencyHz = 125, label = "125", qFactor = 1.41),
        EqualizerBandSpec(index = 3, centerFrequencyHz = 250, label = "250", qFactor = 1.41),
        EqualizerBandSpec(index = 4, centerFrequencyHz = 500, label = "500", qFactor = 1.41),
        EqualizerBandSpec(index = 5, centerFrequencyHz = 1000, label = "1k", qFactor = 1.41),
        EqualizerBandSpec(index = 6, centerFrequencyHz = 2000, label = "2k", qFactor = 1.41),
        EqualizerBandSpec(index = 7, centerFrequencyHz = 4000, label = "4k", qFactor = 1.80),
        EqualizerBandSpec(index = 8, centerFrequencyHz = 6000, label = "6k", qFactor = 2.87),
        EqualizerBandSpec(index = 9, centerFrequencyHz = 8000, label = "8k", qFactor = 2.87),
        EqualizerBandSpec(index = 10, centerFrequencyHz = 12000, label = "12k", qFactor = 2.87),
        EqualizerBandSpec(index = 11, centerFrequencyHz = 16000, label = "16k", qFactor = 2.87)
    )

    val BAND_FREQUENCIES_HZ: List<Int> = BAND_SPECS.map { it.centerFrequencyHz }

    val BAND_LABELS: List<String> = BAND_SPECS.map { it.label }

    val FLAT_BANDS_DB: List<Float> = List(BAND_COUNT) { DEFAULT_BAND_GAIN_DB }

    fun isValidBandIndex(index: Int): Boolean = index in 0 until BAND_COUNT

    /**
     * Normalizes a band gain to `[MIN_BAND_GAIN_DB, MAX_BAND_GAIN_DB]`.
     * Non-finite values (`NaN`, `+Infinity`, `-Infinity`) safely collapse to `0.0f`
     * to avoid introducing unintended gain spikes, and `-0.0f` is canonicalized to `0.0f`.
     */
    fun normalizeBandGain(rawDb: Float): Float =
        normalizeGain(rawDb, MIN_BAND_GAIN_DB, MAX_BAND_GAIN_DB, DEFAULT_BAND_GAIN_DB)

    /**
     * Normalizes a preamp gain to `[MIN_PREAMP_DB, MAX_PREAMP_DB]`.
     * Non-finite values (`NaN`, `+Infinity`, `-Infinity`) safely collapse to `0.0f`
     * and `-0.0f` is canonicalized to `0.0f`.
     */
    fun normalizePreampDb(rawDb: Float): Float =
        normalizeGain(rawDb, MIN_PREAMP_DB, MAX_PREAMP_DB, DEFAULT_PREAMP_DB)

    /**
     * Ensures a band list always has exactly [BAND_COUNT] normalized finite values.
     * Missing entries are padded with [DEFAULT_BAND_GAIN_DB]; extra entries are truncated.
     */
    fun normalizeBands(rawBands: List<Float>): List<Float> =
        List(BAND_COUNT) { index ->
            val raw = rawBands.getOrNull(index) ?: DEFAULT_BAND_GAIN_DB
            normalizeBandGain(raw)
        }

    /**
     * Strictly validates an external band-gain input (for IPC commands or deserializers).
     * Returns `null` when [rawDb] is `NaN` or infinite; otherwise clamps to the allowed range.
     */
    fun validateBandGainOrNull(rawDb: Float): Float? {
        if (!rawDb.isFinite()) return null
        return normalizeBandGain(rawDb)
    }

    /**
     * Strictly validates an external preamp input (for IPC commands or deserializers).
     * Returns `null` when [rawDb] is `NaN` or infinite; otherwise clamps to the allowed range.
     */
    fun validatePreampOrNull(rawDb: Float): Float? {
        if (!rawDb.isFinite()) return null
        return normalizePreampDb(rawDb)
    }

    private fun normalizeGain(
        rawDb: Float,
        minDb: Float,
        maxDb: Float,
        fallbackDb: Float
    ): Float {
        if (!rawDb.isFinite()) return fallbackDb
        val clamped = rawDb.coerceIn(minDb, maxDb)
        return if (clamped == 0.0f) 0.0f else clamped
    }
}

/**
 * The seven built-in equalizer presets preserving exact names from the AURALIS UI spec.
 */
object EqualizerPresets {
    const val FLAT_NAME: String = "Flat"
    const val ACOUSTIC_NAME: String = "Acoustic"
    const val BASS_BOOST_NAME: String = "Bass Boost"
    const val VOCAL_NAME: String = "Vocal"
    const val ELECTRONIC_NAME: String = "Electronic"
    const val LATE_NIGHT_NAME: String = "Late Night"
    const val STUDIO_NAME: String = "Studio"

    const val CUSTOM_LABEL: String = "Custom"

    val FLAT: EqualizerPreset = EqualizerPreset(
        name = FLAT_NAME,
        preampDb = 0.0f,
        bandsDb = listOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f)
    )

    val ACOUSTIC: EqualizerPreset = EqualizerPreset(
        name = ACOUSTIC_NAME,
        preampDb = -2.0f,
        bandsDb = listOf(2.0f, 2.0f, 1.5f, 0.5f, 0.0f, 0.5f, 1.5f, 2.0f, 2.0f, 1.5f, 1.5f, 1.0f)
    )

    val BASS_BOOST: EqualizerPreset = EqualizerPreset(
        name = BASS_BOOST_NAME,
        preampDb = -5.0f,
        bandsDb = listOf(5.5f, 5.0f, 4.0f, 2.0f, 0.0f, -0.5f, -0.5f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f)
    )

    val VOCAL: EqualizerPreset = EqualizerPreset(
        name = VOCAL_NAME,
        preampDb = -3.5f,
        bandsDb = listOf(-3.0f, -2.5f, -1.5f, -0.5f, 1.5f, 3.5f, 4.0f, 3.0f, 1.5f, 0.5f, 0.0f, -0.5f)
    )

    val ELECTRONIC: EqualizerPreset = EqualizerPreset(
        name = ELECTRONIC_NAME,
        preampDb = -4.0f,
        bandsDb = listOf(4.5f, 4.0f, 2.5f, 0.0f, -1.5f, -1.0f, 0.5f, 2.0f, 2.5f, 3.0f, 3.5f, 2.5f)
    )

    val LATE_NIGHT: EqualizerPreset = EqualizerPreset(
        name = LATE_NIGHT_NAME,
        preampDb = -2.0f,
        bandsDb = listOf(2.5f, 2.0f, 1.5f, 1.0f, 0.5f, 0.0f, -0.5f, -1.5f, -2.5f, -3.0f, -3.5f, -4.0f)
    )

    val STUDIO: EqualizerPreset = EqualizerPreset(
        name = STUDIO_NAME,
        preampDb = -1.5f,
        bandsDb = listOf(0.5f, 0.5f, 0.0f, -0.5f, -0.5f, 0.0f, 0.5f, 1.0f, 1.0f, 1.0f, 1.5f, 1.0f)
    )

    val ALL: List<EqualizerPreset> = listOf(
        FLAT,
        ACOUSTIC,
        BASS_BOOST,
        VOCAL,
        ELECTRONIC,
        LATE_NIGHT,
        STUDIO
    )

    val ALL_NAMES: List<String> = ALL.map { it.name }

    private val byName: Map<String, EqualizerPreset> = ALL.associateBy { it.name }

    fun findByName(name: String?): EqualizerPreset? =
        if (name == null) null else byName[name]
}

/**
 * Pure, deterministic, immutable state transitions for [AudioProcessingState].
 * Free of Android framework dependencies so every rule is testable on the JVM.
 */
object AudioProcessingOperations {

    /**
     * Produces a fully validated and normalized snapshot:
     * - Guarantees exactly 12 finite, clamped band gains.
     * - Guarantees a finite, clamped preamp gain.
     * - Canonicalizes `-0.0f` to `0.0f`.
     * - Normalizes unknown non-null preset names to `null` (Custom) without discarding curves.
     * - Normalizes [AudioProcessingState.savedCustomSettings] if present.
     * - Clamps [AudioProcessingState.updatedAtEpochMs] to `>= 0L`.
     */
    fun normalize(state: AudioProcessingState): AudioProcessingState {
        val normalizedBands = EqualizerSpec.normalizeBands(state.bandsDb)
        val normalizedPreamp = EqualizerSpec.normalizePreampDb(state.preampDb)
        val normalizedPresetName = state.activePresetName?.takeIf {
            EqualizerPresets.findByName(it) != null
        }
        val normalizedCustom = state.savedCustomSettings?.let { custom ->
            CustomEqualizerSettings(
                preampDb = EqualizerSpec.normalizePreampDb(custom.preampDb),
                bandsDb = EqualizerSpec.normalizeBands(custom.bandsDb)
            )
        }
        val normalizedTimestamp = state.updatedAtEpochMs.coerceAtLeast(0L)

        return AudioProcessingState(
            eqEnabled = state.eqEnabled,
            limiterEnabled = state.limiterEnabled,
            activePresetName = normalizedPresetName,
            preampDb = normalizedPreamp,
            bandsDb = normalizedBands,
            savedCustomSettings = normalizedCustom,
            updatedAtEpochMs = normalizedTimestamp,
            spatialStereoEnabled = state.spatialStereoEnabled,
            spatialStereoWidth = SpatialStereoSpec.normalizeWidth(state.spatialStereoWidth),
            compressorEnabled = state.compressorEnabled,
            compressorThresholdDb = DynamicCompressorSpec.normalizeThresholdDb(state.compressorThresholdDb),
            compressorRatio = DynamicCompressorSpec.normalizeRatio(state.compressorRatio),
            compressorAttackMs = DynamicCompressorSpec.normalizeAttackMs(state.compressorAttackMs),
            compressorReleaseMs = DynamicCompressorSpec.normalizeReleaseMs(state.compressorReleaseMs),
            compressorKneeDb = DynamicCompressorSpec.normalizeKneeDb(state.compressorKneeDb),
            compressorMakeupGainDb = DynamicCompressorSpec.normalizeMakeupGainDb(state.compressorMakeupGainDb),
            reverbEnabled = state.reverbEnabled,
            reverbRoomSize = RoomReverbSpec.normalizeRoomSize(state.reverbRoomSize),
            reverbDamping = RoomReverbSpec.normalizeDamping(state.reverbDamping),
            reverbWetLevel = RoomReverbSpec.normalizeWetLevel(state.reverbWetLevel),
            reverbDryLevel = RoomReverbSpec.normalizeDryLevel(state.reverbDryLevel),
            reverbStereoWidth = RoomReverbSpec.normalizeStereoWidth(state.reverbStereoWidth),
            crossfadeEnabled = state.crossfadeEnabled,
            crossfadeDurationSec = CrossfadeSettingsSpec.normalizeDurationSec(state.crossfadeDurationSec)
        )
    }

    /**
     * Enables or bypasses the EQ bank (bands + preamp) without altering saved band gains,
     * preamp gain, preset selection, saved custom curve, or the independent limiter preference.
     */
    fun setEqEnabled(
        state: AudioProcessingState,
        enabled: Boolean,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (normalized.eqEnabled == enabled) return normalized
        return normalized.copy(
            eqEnabled = enabled,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Updates the independent limiter stage preference without altering EQ bypass,
     * band gains, preamp gain, preset selection, or saved custom curve.
     */
    fun setLimiterEnabled(
        state: AudioProcessingState,
        enabled: Boolean,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (normalized.limiterEnabled == enabled) return normalized
        return normalized.copy(
            limiterEnabled = enabled,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Enables or disables the independent Mid/Side Spatial Stereo stage without altering EQ
     * settings, limiter preference, or the saved stereo width.
     */
    fun setSpatialStereoEnabled(
        state: AudioProcessingState,
        enabled: Boolean,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (normalized.spatialStereoEnabled == enabled) return normalized
        return normalized.copy(
            spatialStereoEnabled = enabled,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Updates the Spatial Stereo width parameter (normalized to `[0.0, 2.0]`, neutral `1.0`)
     * without altering EQ settings, limiter preference, or [AudioProcessingState.spatialStereoEnabled].
     */
    fun setSpatialStereoWidth(
        state: AudioProcessingState,
        width: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clampedWidth = SpatialStereoSpec.normalizeWidth(width)
        if (normalized.spatialStereoWidth == clampedWidth) return normalized
        return normalized.copy(
            spatialStereoWidth = clampedWidth,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Resets Spatial Stereo width to the neutral default (`1.0f`) while preserving
     * [AudioProcessingState.spatialStereoEnabled] and all EQ/limiter settings.
     */
    fun resetSpatialStereoWidth(
        state: AudioProcessingState,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState = setSpatialStereoWidth(
        state = state,
        width = SpatialStereoSpec.DEFAULT_WIDTH,
        nowEpochMs = nowEpochMs
    )

    /**
     * Enables or disables the independent Dynamic Compressor without altering EQ, Spatial Stereo,
     * limiter preference, or saved compressor parameters.
     */
    fun setCompressorEnabled(
        state: AudioProcessingState,
        enabled: Boolean,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (normalized.compressorEnabled == enabled) return normalized
        return normalized.copy(
            compressorEnabled = enabled,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setCompressorThresholdDb(
        state: AudioProcessingState,
        thresholdDb: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = DynamicCompressorSpec.normalizeThresholdDb(thresholdDb)
        if (normalized.compressorThresholdDb == clamped) return normalized
        return normalized.copy(
            compressorThresholdDb = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setCompressorRatio(
        state: AudioProcessingState,
        ratio: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = DynamicCompressorSpec.normalizeRatio(ratio)
        if (normalized.compressorRatio == clamped) return normalized
        return normalized.copy(
            compressorRatio = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setCompressorAttackMs(
        state: AudioProcessingState,
        attackMs: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = DynamicCompressorSpec.normalizeAttackMs(attackMs)
        if (normalized.compressorAttackMs == clamped) return normalized
        return normalized.copy(
            compressorAttackMs = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setCompressorReleaseMs(
        state: AudioProcessingState,
        releaseMs: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = DynamicCompressorSpec.normalizeReleaseMs(releaseMs)
        if (normalized.compressorReleaseMs == clamped) return normalized
        return normalized.copy(
            compressorReleaseMs = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setCompressorKneeDb(
        state: AudioProcessingState,
        kneeDb: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = DynamicCompressorSpec.normalizeKneeDb(kneeDb)
        if (normalized.compressorKneeDb == clamped) return normalized
        return normalized.copy(
            compressorKneeDb = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setCompressorMakeupGainDb(
        state: AudioProcessingState,
        makeupGainDb: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = DynamicCompressorSpec.normalizeMakeupGainDb(makeupGainDb)
        if (normalized.compressorMakeupGainDb == clamped) return normalized
        return normalized.copy(
            compressorMakeupGainDb = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Resets all six compressor tuning parameters to safe defaults while preserving
     * [AudioProcessingState.compressorEnabled] and all EQ, Spatial Stereo, and limiter settings.
     */
    fun resetCompressorDefaults(
        state: AudioProcessingState,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (DynamicCompressorSpec.isAtDefaultParameters(normalized)) return normalized
        return normalized.copy(
            compressorThresholdDb = DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS,
            compressorRatio = DynamicCompressorSpec.DEFAULT_RATIO,
            compressorAttackMs = DynamicCompressorSpec.DEFAULT_ATTACK_MS,
            compressorReleaseMs = DynamicCompressorSpec.DEFAULT_RELEASE_MS,
            compressorKneeDb = DynamicCompressorSpec.DEFAULT_KNEE_DB,
            compressorMakeupGainDb = DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Enables or disables the independent Room Reverb without altering EQ, Spatial Stereo,
     * Dynamic Compressor, limiter preference, or saved reverb parameters.
     */
    fun setReverbEnabled(
        state: AudioProcessingState,
        enabled: Boolean,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (normalized.reverbEnabled == enabled) return normalized
        return normalized.copy(
            reverbEnabled = enabled,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setReverbRoomSize(
        state: AudioProcessingState,
        roomSize: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = RoomReverbSpec.normalizeRoomSize(roomSize)
        if (normalized.reverbRoomSize == clamped) return normalized
        return normalized.copy(
            reverbRoomSize = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setReverbDamping(
        state: AudioProcessingState,
        damping: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = RoomReverbSpec.normalizeDamping(damping)
        if (normalized.reverbDamping == clamped) return normalized
        return normalized.copy(
            reverbDamping = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setReverbWetLevel(
        state: AudioProcessingState,
        wetLevel: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = RoomReverbSpec.normalizeWetLevel(wetLevel)
        if (normalized.reverbWetLevel == clamped) return normalized
        return normalized.copy(
            reverbWetLevel = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setReverbDryLevel(
        state: AudioProcessingState,
        dryLevel: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = RoomReverbSpec.normalizeDryLevel(dryLevel)
        if (normalized.reverbDryLevel == clamped) return normalized
        return normalized.copy(
            reverbDryLevel = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setReverbStereoWidth(
        state: AudioProcessingState,
        stereoWidth: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = RoomReverbSpec.normalizeStereoWidth(stereoWidth)
        if (normalized.reverbStereoWidth == clamped) return normalized
        return normalized.copy(
            reverbStereoWidth = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Resets all five Room Reverb tuning parameters to defaults while preserving
     * [AudioProcessingState.reverbEnabled] and all other DSP settings.
     */
    fun resetReverbDefaults(
        state: AudioProcessingState,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (RoomReverbSpec.isAtDefaultParameters(normalized)) return normalized
        return normalized.copy(
            reverbRoomSize = RoomReverbSpec.DEFAULT_ROOM_SIZE,
            reverbDamping = RoomReverbSpec.DEFAULT_DAMPING,
            reverbWetLevel = RoomReverbSpec.DEFAULT_WET_LEVEL,
            reverbDryLevel = RoomReverbSpec.DEFAULT_DRY_LEVEL,
            reverbStereoWidth = RoomReverbSpec.DEFAULT_STEREO_WIDTH,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Enables or disables overlapping crossfade playback without altering DSP settings
     * or the saved crossfade duration.
     */
    fun setCrossfadeEnabled(
        state: AudioProcessingState,
        enabled: Boolean,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (normalized.crossfadeEnabled == enabled) return normalized
        return normalized.copy(
            crossfadeEnabled = enabled,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    fun setCrossfadeDurationSec(
        state: AudioProcessingState,
        durationSec: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clamped = CrossfadeSettingsSpec.normalizeDurationSec(durationSec)
        if (normalized.crossfadeDurationSec == clamped) return normalized
        return normalized.copy(
            crossfadeDurationSec = clamped,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Resets crossfade duration to the default (`4.0 s`) while preserving
     * [AudioProcessingState.crossfadeEnabled] and all DSP settings.
     */
    fun resetCrossfadeDefaults(
        state: AudioProcessingState,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState = setCrossfadeDurationSec(
        state = state,
        durationSec = CrossfadeSettingsSpec.DEFAULT_DURATION_SEC,
        nowEpochMs = nowEpochMs
    )

    /**
     * Updates a single EQ band gain, marking the active curve as `Custom` (`activePresetName = null`)
     * and updating [AudioProcessingState.savedCustomSettings] so future preset switches preserve it.
     * Invalid band indices are safely ignored. Non-finite gains are safely normalized to `0.0f`.
     */
    fun setBandGain(
        state: AudioProcessingState,
        bandIndex: Int,
        gainDb: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        if (!EqualizerSpec.isValidBandIndex(bandIndex)) return normalized

        val clampedGain = EqualizerSpec.normalizeBandGain(gainDb)
        if (normalized.bandsDb[bandIndex] == clampedGain) return normalized

        val updatedBands = normalized.bandsDb.toMutableList().apply {
            this[bandIndex] = clampedGain
        }.toList()

        return normalized.copy(
            activePresetName = null,
            bandsDb = updatedBands,
            savedCustomSettings = CustomEqualizerSettings(
                preampDb = normalized.preampDb,
                bandsDb = updatedBands
            ),
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Updates the master EQ preamp gain, marking the active curve as `Custom`
     * (`activePresetName = null`) and updating [AudioProcessingState.savedCustomSettings].
     * Non-finite gains are safely normalized to `0.0f`.
     */
    fun setPreampDb(
        state: AudioProcessingState,
        preampDb: Float,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val clampedPreamp = EqualizerSpec.normalizePreampDb(preampDb)
        if (normalized.preampDb == clampedPreamp) return normalized

        return normalized.copy(
            activePresetName = null,
            preampDb = clampedPreamp,
            savedCustomSettings = CustomEqualizerSettings(
                preampDb = clampedPreamp,
                bandsDb = normalized.bandsDb
            ),
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Applies one of the seven built-in presets by exact name.
     * If the current state is `Custom`, its curve and preamp are snapshotted into
     * [AudioProcessingState.savedCustomSettings] before switching so custom tuning is never lost.
     * Unknown preset names return the normalized state unchanged.
     */
    fun applyPreset(
        state: AudioProcessingState,
        presetName: String,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val preset = EqualizerPresets.findByName(presetName) ?: return normalized

        val preservedCustom = snapshotCustomIfActive(normalized)
        val targetBands = EqualizerSpec.normalizeBands(preset.bandsDb)
        val targetPreamp = EqualizerSpec.normalizePreampDb(preset.preampDb)

        if (
            normalized.activePresetName == preset.name &&
            normalized.preampDb == targetPreamp &&
            normalized.bandsDb == targetBands &&
            normalized.savedCustomSettings == preservedCustom
        ) {
            return normalized
        }

        return normalized.copy(
            activePresetName = preset.name,
            preampDb = targetPreamp,
            bandsDb = targetBands,
            savedCustomSettings = preservedCustom,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Restores the previously saved custom curve and preamp, setting [AudioProcessingState.activePresetName]
     * to `null`. When no custom settings have been saved yet, returns the normalized state unchanged.
     */
    fun restoreCustom(
        state: AudioProcessingState,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState {
        val normalized = normalize(state)
        val saved = normalized.savedCustomSettings ?: return normalized

        if (
            normalized.activePresetName == null &&
            normalized.preampDb == saved.preampDb &&
            normalized.bandsDb == saved.bandsDb
        ) {
            return normalized
        }

        return normalized.copy(
            activePresetName = null,
            preampDb = saved.preampDb,
            bandsDb = saved.bandsDb,
            savedCustomSettings = saved,
            updatedAtEpochMs = nowEpochMs.coerceAtLeast(0L)
        )
    }

    /**
     * Resets the active curve to Flat (12 zero-dB bands and 0 dB preamp).
     * If the current state is `Custom`, it is snapshotted into
     * [AudioProcessingState.savedCustomSettings] first so it remains recoverable via [restoreCustom].
     * Preserves [AudioProcessingState.eqEnabled] and [AudioProcessingState.limiterEnabled].
     */
    fun resetToFlat(
        state: AudioProcessingState,
        nowEpochMs: Long = state.updatedAtEpochMs
    ): AudioProcessingState = applyPreset(
        state = state,
        presetName = EqualizerPresets.FLAT_NAME,
        nowEpochMs = nowEpochMs
    )

    private fun snapshotCustomIfActive(normalized: AudioProcessingState): CustomEqualizerSettings? =
        if (normalized.isCustom) {
            CustomEqualizerSettings(
                preampDb = normalized.preampDb,
                bandsDb = normalized.bandsDb
            )
        } else {
            normalized.savedCustomSettings
        }
}
