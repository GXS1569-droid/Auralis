package com.auralis.music.audio.dsp

/**
 * Framework-independent audio-effects and playback-transition preference state.
 *
 * Retains only the active non-EQ processing stages:
 * - **Spatial Stereo** ([spatialStereoEnabled], [spatialStereoWidth]): Mid/Side width matrix.
 * - **Dynamic Compressor** ([compressorEnabled] and tuning parameters): stereo-linked soft-knee
 *   feed-forward compressor.
 * - **Room Reverb** ([reverbEnabled] and tuning parameters): algorithmic Schroeder/Freeverb-derived
 *   room ambience.
 * - **Crossfade** ([crossfadeEnabled], [crossfadeDurationSec]): dual-player overlapping transition.
 */
data class AudioProcessingState(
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
    /** True when at least one real-time PCM audio effect is enabled. */
    val hasActiveEffects: Boolean
        get() = spatialStereoEnabled || compressorEnabled || reverbEnabled

    /** Concise human-readable summary of active real-time audio effects. */
    val statusLabel: String
        get() = buildList {
            if (spatialStereoEnabled) add("Spatial Stereo")
            if (compressorEnabled) add("Compressor")
            if (reverbEnabled) add("Reverb")
        }.takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: "Bypassed"

    fun hasSameSettingsAs(other: AudioProcessingState): Boolean =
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
 * Pure, deterministic, immutable state transitions for [AudioProcessingState].
 * Free of Android framework dependencies so every rule is testable on the JVM.
 */
object AudioProcessingOperations {

    /**
     * Produces a fully validated and normalized snapshot:
     * - Guarantees finite, clamped parameters for Spatial Stereo, Dynamic Compressor,
     *   Room Reverb, and Crossfade.
     * - Canonicalizes `-0.0f` to `0.0f`.
     * - Clamps [AudioProcessingState.updatedAtEpochMs] to `>= 0L`.
     */
    fun normalize(state: AudioProcessingState): AudioProcessingState = AudioProcessingState(
        updatedAtEpochMs = state.updatedAtEpochMs.coerceAtLeast(0L),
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

    /**
     * Enables or disables the independent Mid/Side Spatial Stereo stage without altering
     * other effects or the saved stereo width.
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
     * without altering other effects or [AudioProcessingState.spatialStereoEnabled].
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
     * [AudioProcessingState.spatialStereoEnabled] and all other settings.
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
     * Enables or disables the independent Dynamic Compressor without altering Spatial Stereo,
     * Room Reverb, Crossfade, or saved compressor parameters.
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
     * [AudioProcessingState.compressorEnabled] and all other DSP settings.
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
     * Enables or disables the independent Room Reverb without altering Spatial Stereo,
     * Dynamic Compressor, Crossfade, or saved reverb parameters.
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
}
