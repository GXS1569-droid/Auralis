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
    val updatedAtEpochMs: Long = 0L
) {
    val isCustom: Boolean
        get() = activePresetName == null

    val hasSavedCustom: Boolean
        get() = savedCustomSettings != null

    val displayPresetLabel: String
        get() = activePresetName ?: EqualizerPresets.CUSTOM_LABEL

    val peakEstimatedGainDb: Float
        get() = preampDb + (bandsDb.maxOrNull() ?: 0.0f)

    val hasHeadroomWarning: Boolean
        get() = eqEnabled && peakEstimatedGainDb > 0.0f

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
            savedCustomSettings == other.savedCustomSettings

    companion object {
        val DEFAULT: AudioProcessingState = AudioProcessingState()
    }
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
            updatedAtEpochMs = normalizedTimestamp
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
