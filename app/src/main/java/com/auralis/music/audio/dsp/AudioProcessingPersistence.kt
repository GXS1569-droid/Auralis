package com.auralis.music.audio.dsp

import android.content.Context
import android.content.SharedPreferences
import com.auralis.music.playback.KeyValueStore

/**
 * Dedicated SharedPreferences adapter reusing [KeyValueStore] so audio-processing
 * settings stay isolated from playback snapshots and playlist records.
 *
 * Kept strictly separate from real-time audio callbacks and DSP processing code.
 */
class AudioProcessingSharedPreferencesStore(context: Context) : KeyValueStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        const val PREFS_NAME = "auralis_audio_processing"
    }
}

/**
 * Bijective, dependency-free length-prefixed serializer for [AudioProcessingState].
 * Follows the repository's `S<len>:<val>;` / `N;` field format so nullable preset names
 * and arbitrary strings round-trip safely without third-party serialization dependencies.
 *
 * Any missing, truncated, malformed, trailing, unknown-version, wrong-band-count,
 * or non-finite numeric payload is rejected (`null`), allowing callers to recover
 * safely to [AudioProcessingState.DEFAULT].
 */
object AudioProcessingCodec {
    private const val SCHEMA_VERSION = "1"
    private const val NULL_MARKER = "N"

    fun encode(state: AudioProcessingState): String {
        val normalized = AudioProcessingOperations.normalize(state)
        return buildString {
            appendField(SCHEMA_VERSION)
            appendField(normalized.eqEnabled.toString())
            appendField(normalized.limiterEnabled.toString())
            appendNullableField(normalized.activePresetName)
            appendField(normalized.preampDb.toString())
            appendField(normalized.bandsDb.size.toString())
            for (gainDb in normalized.bandsDb) {
                appendField(gainDb.toString())
            }
            val savedCustom = normalized.savedCustomSettings
            if (savedCustom == null) {
                append(NULL_MARKER)
                append(';')
            } else {
                appendField(CUSTOM_PRESENT_MARKER)
                appendField(savedCustom.preampDb.toString())
                appendField(savedCustom.bandsDb.size.toString())
                for (gainDb in savedCustom.bandsDb) {
                    appendField(gainDb.toString())
                }
            }
            appendField(normalized.updatedAtEpochMs.toString())
            appendField(normalized.spatialStereoEnabled.toString())
            appendField(normalized.spatialStereoWidth.toString())
            appendField(normalized.compressorEnabled.toString())
            appendField(normalized.compressorThresholdDb.toString())
            appendField(normalized.compressorRatio.toString())
            appendField(normalized.compressorAttackMs.toString())
            appendField(normalized.compressorReleaseMs.toString())
            appendField(normalized.compressorKneeDb.toString())
            appendField(normalized.compressorMakeupGainDb.toString())
            appendField(normalized.reverbEnabled.toString())
            appendField(normalized.reverbRoomSize.toString())
            appendField(normalized.reverbDamping.toString())
            appendField(normalized.reverbWetLevel.toString())
            appendField(normalized.reverbDryLevel.toString())
            appendField(normalized.reverbStereoWidth.toString())
            appendField(normalized.crossfadeEnabled.toString())
            appendField(normalized.crossfadeDurationSec.toString())
        }
    }

    fun decode(encoded: String?): AudioProcessingState? {
        if (encoded.isNullOrEmpty()) return null
        return try {
            val reader = FieldReader(encoded)
            val version = reader.readRequired()
            if (version != SCHEMA_VERSION) return null

            val eqEnabled = reader.readRequired().toBooleanStrictOrNull() ?: return null
            val limiterEnabled = reader.readRequired().toBooleanStrictOrNull() ?: return null
            val rawPresetName = reader.readNullable()
            val preampDb = reader.readRequired().toFiniteFloatOrNull() ?: return null
            val bandCount = reader.readRequired().toIntOrNull() ?: return null
            if (bandCount != EqualizerSpec.BAND_COUNT) return null

            val bandsDb = buildList(bandCount) {
                repeat(bandCount) {
                    val gainDb = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    add(gainDb)
                }
            }

            val savedCustomMarker = reader.readNullable()
            val savedCustomSettings = when (savedCustomMarker) {
                null -> null
                CUSTOM_PRESENT_MARKER -> {
                    val customPreampDb = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    val customBandCount = reader.readRequired().toIntOrNull() ?: return null
                    if (customBandCount != EqualizerSpec.BAND_COUNT) return null

                    val customBandsDb = buildList(customBandCount) {
                        repeat(customBandCount) {
                            val gainDb = reader.readRequired().toFiniteFloatOrNull() ?: return null
                            add(gainDb)
                        }
                    }

                    CustomEqualizerSettings(
                        preampDb = EqualizerSpec.normalizePreampDb(customPreampDb),
                        bandsDb = EqualizerSpec.normalizeBands(customBandsDb)
                    )
                }
                else -> return null
            }

            val updatedAtEpochMs = reader.readRequired().toLongOrNull() ?: return null
            if (updatedAtEpochMs < 0L) return null

            // Backward-compatible optional tails for Spatial Stereo (Task 6B.1),
            // Dynamic Compressor (Task 6B.2), Room Reverb (Task 6B.3), and Crossfade (Task 6B.4).
            val spatialStereoEnabled: Boolean
            val spatialStereoWidth: Float
            val compressorEnabled: Boolean
            val compressorThresholdDb: Float
            val compressorRatio: Float
            val compressorAttackMs: Float
            val compressorReleaseMs: Float
            val compressorKneeDb: Float
            val compressorMakeupGainDb: Float
            val reverbEnabled: Boolean
            val reverbRoomSize: Float
            val reverbDamping: Float
            val reverbWetLevel: Float
            val reverbDryLevel: Float
            val reverbStereoWidth: Float
            val crossfadeEnabled: Boolean
            val crossfadeDurationSec: Float

            if (reader.isAtEnd()) {
                spatialStereoEnabled = SpatialStereoSpec.DEFAULT_ENABLED
                spatialStereoWidth = SpatialStereoSpec.DEFAULT_WIDTH
                compressorEnabled = DynamicCompressorSpec.DEFAULT_ENABLED
                compressorThresholdDb = DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS
                compressorRatio = DynamicCompressorSpec.DEFAULT_RATIO
                compressorAttackMs = DynamicCompressorSpec.DEFAULT_ATTACK_MS
                compressorReleaseMs = DynamicCompressorSpec.DEFAULT_RELEASE_MS
                compressorKneeDb = DynamicCompressorSpec.DEFAULT_KNEE_DB
                compressorMakeupGainDb = DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB
                reverbEnabled = RoomReverbSpec.DEFAULT_ENABLED
                reverbRoomSize = RoomReverbSpec.DEFAULT_ROOM_SIZE
                reverbDamping = RoomReverbSpec.DEFAULT_DAMPING
                reverbWetLevel = RoomReverbSpec.DEFAULT_WET_LEVEL
                reverbDryLevel = RoomReverbSpec.DEFAULT_DRY_LEVEL
                reverbStereoWidth = RoomReverbSpec.DEFAULT_STEREO_WIDTH
                crossfadeEnabled = CrossfadeSettingsSpec.DEFAULT_ENABLED
                crossfadeDurationSec = CrossfadeSettingsSpec.DEFAULT_DURATION_SEC
            } else {
                spatialStereoEnabled = reader.readRequired().toBooleanStrictOrNull() ?: return null
                spatialStereoWidth = reader.readRequired().toFiniteFloatOrNull() ?: return null
                if (reader.isAtEnd()) {
                    compressorEnabled = DynamicCompressorSpec.DEFAULT_ENABLED
                    compressorThresholdDb = DynamicCompressorSpec.DEFAULT_THRESHOLD_DBFS
                    compressorRatio = DynamicCompressorSpec.DEFAULT_RATIO
                    compressorAttackMs = DynamicCompressorSpec.DEFAULT_ATTACK_MS
                    compressorReleaseMs = DynamicCompressorSpec.DEFAULT_RELEASE_MS
                    compressorKneeDb = DynamicCompressorSpec.DEFAULT_KNEE_DB
                    compressorMakeupGainDb = DynamicCompressorSpec.DEFAULT_MAKEUP_GAIN_DB
                    reverbEnabled = RoomReverbSpec.DEFAULT_ENABLED
                    reverbRoomSize = RoomReverbSpec.DEFAULT_ROOM_SIZE
                    reverbDamping = RoomReverbSpec.DEFAULT_DAMPING
                    reverbWetLevel = RoomReverbSpec.DEFAULT_WET_LEVEL
                    reverbDryLevel = RoomReverbSpec.DEFAULT_DRY_LEVEL
                    reverbStereoWidth = RoomReverbSpec.DEFAULT_STEREO_WIDTH
                    crossfadeEnabled = CrossfadeSettingsSpec.DEFAULT_ENABLED
                    crossfadeDurationSec = CrossfadeSettingsSpec.DEFAULT_DURATION_SEC
                } else {
                    compressorEnabled = reader.readRequired().toBooleanStrictOrNull() ?: return null
                    compressorThresholdDb = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    compressorRatio = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    compressorAttackMs = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    compressorReleaseMs = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    compressorKneeDb = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    compressorMakeupGainDb = reader.readRequired().toFiniteFloatOrNull() ?: return null
                    if (reader.isAtEnd()) {
                        reverbEnabled = RoomReverbSpec.DEFAULT_ENABLED
                        reverbRoomSize = RoomReverbSpec.DEFAULT_ROOM_SIZE
                        reverbDamping = RoomReverbSpec.DEFAULT_DAMPING
                        reverbWetLevel = RoomReverbSpec.DEFAULT_WET_LEVEL
                        reverbDryLevel = RoomReverbSpec.DEFAULT_DRY_LEVEL
                        reverbStereoWidth = RoomReverbSpec.DEFAULT_STEREO_WIDTH
                        crossfadeEnabled = CrossfadeSettingsSpec.DEFAULT_ENABLED
                        crossfadeDurationSec = CrossfadeSettingsSpec.DEFAULT_DURATION_SEC
                    } else {
                        reverbEnabled = reader.readRequired().toBooleanStrictOrNull() ?: return null
                        reverbRoomSize = reader.readRequired().toFiniteFloatOrNull() ?: return null
                        reverbDamping = reader.readRequired().toFiniteFloatOrNull() ?: return null
                        reverbWetLevel = reader.readRequired().toFiniteFloatOrNull() ?: return null
                        reverbDryLevel = reader.readRequired().toFiniteFloatOrNull() ?: return null
                        reverbStereoWidth = reader.readRequired().toFiniteFloatOrNull() ?: return null
                        if (reader.isAtEnd()) {
                            crossfadeEnabled = CrossfadeSettingsSpec.DEFAULT_ENABLED
                            crossfadeDurationSec = CrossfadeSettingsSpec.DEFAULT_DURATION_SEC
                        } else {
                            crossfadeEnabled = reader.readRequired().toBooleanStrictOrNull() ?: return null
                            crossfadeDurationSec = reader.readRequired().toFiniteFloatOrNull() ?: return null
                        }
                    }
                }
            }

            if (!reader.isAtEnd()) return null

            AudioProcessingOperations.normalize(
                AudioProcessingState(
                    eqEnabled = eqEnabled,
                    limiterEnabled = limiterEnabled,
                    activePresetName = rawPresetName,
                    preampDb = preampDb,
                    bandsDb = bandsDb,
                    savedCustomSettings = savedCustomSettings,
                    updatedAtEpochMs = updatedAtEpochMs,
                    spatialStereoEnabled = spatialStereoEnabled,
                    spatialStereoWidth = spatialStereoWidth,
                    compressorEnabled = compressorEnabled,
                    compressorThresholdDb = compressorThresholdDb,
                    compressorRatio = compressorRatio,
                    compressorAttackMs = compressorAttackMs,
                    compressorReleaseMs = compressorReleaseMs,
                    compressorKneeDb = compressorKneeDb,
                    compressorMakeupGainDb = compressorMakeupGainDb,
                    reverbEnabled = reverbEnabled,
                    reverbRoomSize = reverbRoomSize,
                    reverbDamping = reverbDamping,
                    reverbWetLevel = reverbWetLevel,
                    reverbDryLevel = reverbDryLevel,
                    reverbStereoWidth = reverbStereoWidth,
                    crossfadeEnabled = crossfadeEnabled,
                    crossfadeDurationSec = crossfadeDurationSec
                )
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun String.toFiniteFloatOrNull(): Float? {
        val parsed = toFloatOrNull() ?: return null
        return if (parsed.isFinite()) parsed else null
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }

    private fun StringBuilder.appendNullableField(value: String?) {
        if (value == null) {
            append(NULL_MARKER)
            append(';')
        } else {
            appendField(value)
        }
    }

    private class FieldReader(private val input: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos == input.length

        fun readRequired(): String =
            readNullable() ?: throw IllegalArgumentException("Unexpected null field")

        fun readNullable(): String? {
            if (pos >= input.length) throw IllegalArgumentException("Unexpected end of payload")
            return when (input[pos]) {
                'N' -> {
                    pos++
                    expectSemicolon()
                    null
                }
                'S' -> {
                    pos++
                    val colonIndex = input.indexOf(':', pos)
                    if (colonIndex < 0) throw IllegalArgumentException("Missing length delimiter")
                    val length = input.substring(pos, colonIndex).toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid field length")
                    if (length < 0) throw IllegalArgumentException("Negative field length")
                    val start = colonIndex + 1
                    val end = start + length
                    if (end > input.length) throw IllegalArgumentException("Truncated field")
                    val value = input.substring(start, end)
                    pos = end
                    expectSemicolon()
                    value
                }
                else -> throw IllegalArgumentException("Unknown field marker")
            }
        }

        private fun expectSemicolon() {
            if (pos >= input.length || input[pos] != ';') {
                throw IllegalArgumentException("Missing field terminator")
            }
            pos++
        }
    }

    private const val CUSTOM_PRESENT_MARKER = "1"
}

/**
 * Persistence facade for [AudioProcessingState] backed by [KeyValueStore].
 * Avoids redundant disk writes when the encoded payload has not changed.
 */
class AudioProcessingStore(private val store: KeyValueStore) {
    /**
     * Loads the persisted state, falling back safely to [AudioProcessingState.DEFAULT]
     * when the key is missing or contains corrupt/unsupported data.
     */
    fun load(): AudioProcessingState =
        loadOrNull() ?: AudioProcessingState.DEFAULT

    /**
     * Returns the decoded state if a valid payload is stored, or `null` otherwise.
     */
    fun loadOrNull(): AudioProcessingState? =
        AudioProcessingCodec.decode(store.getString(KEY_AUDIO_PROCESSING_STATE))

    /**
     * Normalizes and persists [state] only if the serialized payload differs from
     * the currently stored value. Returns `true` when a write occurred.
     */
    fun save(state: AudioProcessingState): Boolean {
        val encoded = AudioProcessingCodec.encode(state)
        if (encoded == store.getString(KEY_AUDIO_PROCESSING_STATE)) {
            return false
        }
        store.putString(KEY_AUDIO_PROCESSING_STATE, encoded)
        return true
    }

    fun clear() {
        store.remove(KEY_AUDIO_PROCESSING_STATE)
    }

    companion object {
        const val KEY_AUDIO_PROCESSING_STATE = "audio_processing_v1"
    }
}
