package com.auralis.music

import com.auralis.music.audio.dsp.AudioProcessingCodec
import com.auralis.music.audio.dsp.AudioProcessingOperations
import com.auralis.music.audio.dsp.AudioProcessingSharedPreferencesStore
import com.auralis.music.audio.dsp.AudioProcessingState
import com.auralis.music.audio.dsp.AudioProcessingStore
import com.auralis.music.audio.dsp.CrossfadeSettingsSpec
import com.auralis.music.audio.dsp.DynamicCompressorSpec
import com.auralis.music.audio.dsp.RoomReverbSpec
import com.auralis.music.audio.dsp.SpatialStereoSpec
import com.auralis.music.playback.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the retained non-EQ [AudioProcessingState] model, parameter normalizers,
 * schema v2 codec persistence, v1→v2 preference migration, and [AudioProcessingStore] recovery.
 */
class AudioProcessingModelsTest {

    private class CountingKeyValueStore : KeyValueStore {
        private val map = mutableMapOf<String, String>()
        var putCount: Int = 0
        var removeCount: Int = 0

        override fun getString(key: String): String? = map[key]

        override fun putString(key: String, value: String) {
            putCount++
            map[key] = value
        }

        override fun remove(key: String) {
            removeCount++
            map.remove(key)
        }
    }

    @Test
    fun defaultState_isSafeBypassedWithRetainedEffectDefaults() {
        val defaults = AudioProcessingState.DEFAULT
        assertEquals(0L, defaults.updatedAtEpochMs)
        assertFalse(defaults.spatialStereoEnabled)
        assertEquals(SpatialStereoSpec.DEFAULT_WIDTH, defaults.spatialStereoWidth, 0.0f)
        assertFalse(defaults.compressorEnabled)
        assertTrue(DynamicCompressorSpec.isAtDefaultParameters(defaults))
        assertFalse(defaults.reverbEnabled)
        assertTrue(RoomReverbSpec.isAtDefaultParameters(defaults))
        assertFalse(defaults.crossfadeEnabled)
        assertTrue(CrossfadeSettingsSpec.isAtDefaultParameters(defaults))
        assertFalse(defaults.hasActiveEffects)
        assertEquals("Bypassed", defaults.statusLabel)
        assertEquals("auralis_audio_processing", AudioProcessingSharedPreferencesStore.PREFS_NAME)
        assertEquals("audio_processing_v1", AudioProcessingStore.KEY_AUDIO_PROCESSING_STATE)
    }

    @Test
    fun statusLabel_andHasActiveEffectsReflectEnabledStagesOnly() {
        val spatialOnly = AudioProcessingOperations.setSpatialStereoEnabled(AudioProcessingState.DEFAULT, true, 1L)
        assertTrue(spatialOnly.hasActiveEffects)
        assertEquals("Spatial Stereo", spatialOnly.statusLabel)

        val compAndReverb = AudioProcessingOperations.setReverbEnabled(
            AudioProcessingOperations.setCompressorEnabled(AudioProcessingState.DEFAULT, true, 2L),
            true,
            3L
        )
        assertTrue(compAndReverb.hasActiveEffects)
        assertEquals("Compressor · Reverb", compAndReverb.statusLabel)

        val allThree = AudioProcessingOperations.setSpatialStereoEnabled(compAndReverb, true, 4L)
        assertEquals("Spatial Stereo · Compressor · Reverb", allThree.statusLabel)

        val crossfadeOnly = AudioProcessingOperations.setCrossfadeEnabled(AudioProcessingState.DEFAULT, true, 5L)
        assertFalse(crossfadeOnly.hasActiveEffects)
        assertEquals("Bypassed", crossfadeOnly.statusLabel)
    }

    @Test
    fun normalization_clampsRangesSanitizesNonFiniteAndCanonicalizesNegativeZero() {
        val unnormalized = AudioProcessingState(
            updatedAtEpochMs = -500L,
            spatialStereoEnabled = true,
            spatialStereoWidth = Float.NaN,
            compressorEnabled = true,
            compressorThresholdDb = -120.0f,
            compressorRatio = 50.0f,
            compressorAttackMs = -1.0f,
            compressorReleaseMs = Float.POSITIVE_INFINITY,
            compressorKneeDb = -0.0f,
            compressorMakeupGainDb = 30.0f,
            reverbEnabled = true,
            reverbRoomSize = 2.0f,
            reverbDamping = -0.5f,
            reverbWetLevel = Float.NEGATIVE_INFINITY,
            reverbDryLevel = Float.NaN,
            reverbStereoWidth = 1.5f,
            crossfadeEnabled = true,
            crossfadeDurationSec = 99.0f
        )

        val normalized = AudioProcessingOperations.normalize(unnormalized)
        assertEquals(0L, normalized.updatedAtEpochMs)
        assertEquals(SpatialStereoSpec.DEFAULT_WIDTH, normalized.spatialStereoWidth, 0.0f)
        assertEquals(DynamicCompressorSpec.MIN_THRESHOLD_DBFS, normalized.compressorThresholdDb, 0.0f)
        assertEquals(DynamicCompressorSpec.MAX_RATIO, normalized.compressorRatio, 0.0f)
        assertEquals(DynamicCompressorSpec.MIN_ATTACK_MS, normalized.compressorAttackMs, 0.0f)
        assertEquals(DynamicCompressorSpec.DEFAULT_RELEASE_MS, normalized.compressorReleaseMs, 0.0f)
        assertEquals(0.0f.toRawBits(), normalized.compressorKneeDb.toRawBits())
        assertEquals(DynamicCompressorSpec.MAX_MAKEUP_GAIN_DB, normalized.compressorMakeupGainDb, 0.0f)
        assertEquals(RoomReverbSpec.MAX_ROOM_SIZE, normalized.reverbRoomSize, 0.0f)
        assertEquals(0.0f.toRawBits(), normalized.reverbDamping.toRawBits())
        assertEquals(RoomReverbSpec.DEFAULT_WET_LEVEL, normalized.reverbWetLevel, 0.0f)
        assertEquals(RoomReverbSpec.DEFAULT_DRY_LEVEL, normalized.reverbDryLevel, 0.0f)
        assertEquals(RoomReverbSpec.MAX_STEREO_WIDTH, normalized.reverbStereoWidth, 0.0f)
        assertEquals(CrossfadeSettingsSpec.MAX_DURATION_SEC, normalized.crossfadeDurationSec, 0.0f)
    }

    @Test
    fun hasSameSettingsAs_ignoresTimestampButDetectsAnyEffectOrCrossfadeChange() {
        val base = AudioProcessingState(
            updatedAtEpochMs = 100L,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.3f,
            compressorEnabled = true,
            reverbEnabled = false,
            crossfadeEnabled = true,
            crossfadeDurationSec = 6.0f
        )
        assertTrue(base.hasSameSettingsAs(base.copy(updatedAtEpochMs = 9999L)))
        assertFalse(base.hasSameSettingsAs(base.copy(spatialStereoWidth = 1.4f)))
        assertFalse(base.hasSameSettingsAs(base.copy(compressorThresholdDb = -24.0f)))
        assertFalse(base.hasSameSettingsAs(base.copy(reverbEnabled = true)))
        assertFalse(base.hasSameSettingsAs(base.copy(crossfadeDurationSec = 5.0f)))
    }

    @Test
    fun codec_roundTripsSchemaV2AndRejectsMalformedPayloads() {
        val state = AudioProcessingState(
            updatedAtEpochMs = 1_700_000_123_456L,
            spatialStereoEnabled = true,
            spatialStereoWidth = 1.55f,
            compressorEnabled = true,
            compressorThresholdDb = -24.5f,
            compressorRatio = 4.0f,
            compressorAttackMs = 5.0f,
            compressorReleaseMs = 200.0f,
            compressorKneeDb = 8.0f,
            compressorMakeupGainDb = 3.5f,
            reverbEnabled = true,
            reverbRoomSize = 0.68f,
            reverbDamping = 0.42f,
            reverbWetLevel = 0.34f,
            reverbDryLevel = 0.91f,
            reverbStereoWidth = 0.78f,
            crossfadeEnabled = true,
            crossfadeDurationSec = 5.5f
        )
        val encoded = AudioProcessingCodec.encode(state)
        assertTrue(encoded.startsWith("S1:2;"))
        assertEquals(state, AudioProcessingCodec.decode(encoded))

        assertNull(AudioProcessingCodec.decode(null))
        assertNull(AudioProcessingCodec.decode(""))
        assertNull(AudioProcessingCodec.decode("garbage"))
        assertNull(AudioProcessingCodec.decode(encoded.dropLast(5)))
        assertNull(AudioProcessingCodec.decode(encoded + "S1:x;"))

        // Unknown schema version ("3") rejected cleanly
        val unknownVersion = encoded.replaceFirst("S1:2;", "S1:3;")
        assertNull(AudioProcessingCodec.decode(unknownVersion))

        // Invalid numeric values rejected
        assertNull(AudioProcessingCodec.decode(encoded.replaceFirst("S4:1.55;", "S3:NaN;")))
        assertNull(AudioProcessingCodec.decode(encoded.replaceFirst("S4:1.55;", "S8:Infinity;")))
        assertNull(AudioProcessingCodec.decode(encoded.replaceFirst("S4:1.55;", "S9:-Infinity;")))
        assertNull(AudioProcessingCodec.decode(encoded.replaceFirst("S4:1.55;", "S3:abc;")))
    }

    @Test
    fun codec_migratesLegacyV1PrefixesAndRejectsCorruptLegacyV1() {
        val v1Base = buildLegacyV1Base(
            includeSavedCustom = true,
            updatedAtEpochMs = 4242L
        )
        // 1. Base v1 only (no optional tails)
        val decodedBase = AudioProcessingCodec.decode(v1Base)
        assertNotNull(decodedBase)
        assertEquals(4242L, decodedBase!!.updatedAtEpochMs)
        assertFalse(decodedBase.spatialStereoEnabled)
        assertFalse(decodedBase.compressorEnabled)
        assertFalse(decodedBase.reverbEnabled)
        assertFalse(decodedBase.crossfadeEnabled)

        // 2. v1 + spatial tail
        val v1Spatial = v1Base + "S4:true;S4:1.45;"
        val decodedSpatial = AudioProcessingCodec.decode(v1Spatial)
        assertNotNull(decodedSpatial)
        assertTrue(decodedSpatial!!.spatialStereoEnabled)
        assertEquals(1.45f, decodedSpatial.spatialStereoWidth, 0.0f)
        assertFalse(decodedSpatial.compressorEnabled)

        // 3. v1 + spatial + compressor tail
        val v1Comp = v1Spatial + "S4:true;S5:-22.0;S3:4.0;S3:8.0;S5:180.0;S3:6.0;S3:2.0;"
        val decodedComp = AudioProcessingCodec.decode(v1Comp)
        assertNotNull(decodedComp)
        assertTrue(decodedComp!!.compressorEnabled)
        assertEquals(-22.0f, decodedComp.compressorThresholdDb, 0.0f)
        assertEquals(4.0f, decodedComp.compressorRatio, 0.0f)
        assertFalse(decodedComp.reverbEnabled)

        // 4. v1 + spatial + compressor + reverb tail
        val v1Reverb = v1Comp + "S4:true;S4:0.65;S4:0.35;S4:0.28;S4:0.92;S4:0.80;"
        val decodedReverb = AudioProcessingCodec.decode(v1Reverb)
        assertNotNull(decodedReverb)
        assertTrue(decodedReverb!!.reverbEnabled)
        assertEquals(0.65f, decodedReverb.reverbRoomSize, 0.0f)
        assertEquals(0.35f, decodedReverb.reverbDamping, 0.0f)
        assertFalse(decodedReverb.crossfadeEnabled)

        // 5. v1 + spatial + compressor + reverb + crossfade tail
        val v1Full = v1Reverb + "S4:true;S3:6.5;"
        val decodedFull = AudioProcessingCodec.decode(v1Full)
        assertNotNull(decodedFull)
        assertTrue(decodedFull!!.crossfadeEnabled)
        assertEquals(6.5f, decodedFull.crossfadeDurationSec, 0.0f)
        // Re-encoding emits schema v2 and preserves all retained fields
        val reEncoded = AudioProcessingCodec.encode(decodedFull)
        assertTrue(reEncoded.startsWith("S1:2;"))
        assertEquals(decodedFull, AudioProcessingCodec.decode(reEncoded))

        // Corrupt legacy v1 payloads are rejected
        val wrongBandCount = buildString {
            appendField("1")
            appendField("false")
            appendField("true")
            appendField("Flat")
            appendField("0.0")
            appendField("10")
            repeat(10) { appendField("0.0") }
            append("N;")
            appendField("0")
        }
        assertNull(AudioProcessingCodec.decode(wrongBandCount))

        val wrongCustomBandCount = buildString {
            appendField("1")
            appendField("true")
            appendField("true")
            append("N;")
            appendField("0.0")
            appendField("12")
            repeat(12) { appendField("0.0") }
            appendField("1")
            appendField("0.0")
            appendField("11")
            repeat(11) { appendField("0.0") }
            appendField("0")
        }
        assertNull(AudioProcessingCodec.decode(wrongCustomBandCount))

        assertNull(AudioProcessingCodec.decode(v1Full + "S1:x;"))
        assertNull(AudioProcessingCodec.decode(v1Base.replaceFirst("S1:1;S4:true;", "S1:1;S3:NaN;")))
    }

    @Test
    fun store_recoversFromCorruptDataAndAvoidsUnnecessaryWrites() {
        val backing = CountingKeyValueStore()
        val store = AudioProcessingStore(backing)

        assertNull(store.loadOrNull())
        assertEquals(AudioProcessingState.DEFAULT, store.load())

        val configured = AudioProcessingOperations.setReverbEnabled(
            AudioProcessingOperations.setSpatialStereoWidth(
                AudioProcessingOperations.setSpatialStereoEnabled(
                    AudioProcessingState.DEFAULT,
                    enabled = true,
                    nowEpochMs = 500L
                ),
                width = 1.35f,
                nowEpochMs = 505L
            ),
            enabled = true,
            nowEpochMs = 510L
        )
        assertTrue(store.save(configured))
        assertEquals(1, backing.putCount)

        // Saving identical payload skips redundant disk write
        assertFalse(store.save(configured))
        assertEquals(1, backing.putCount)
        assertEquals(configured, store.load())

        // Corrupt persisted string recovers safely to DEFAULT without throwing
        backing.putString(AudioProcessingStore.KEY_AUDIO_PROCESSING_STATE, "corrupt-payload")
        assertNull(store.loadOrNull())
        assertEquals(AudioProcessingState.DEFAULT, store.load())

        store.clear()
        assertEquals(1, backing.removeCount)
        assertNull(store.loadOrNull())
    }

    private fun buildLegacyV1Base(
        includeSavedCustom: Boolean,
        updatedAtEpochMs: Long
    ): String = buildString {
        appendField("1")
        appendField("true")
        appendField("true")
        if (includeSavedCustom) {
            append("N;")
        } else {
            appendField("Flat")
        }
        appendField("-2.5")
        appendField("12")
        repeat(12) { appendField("0.5") }
        if (includeSavedCustom) {
            appendField("1")
            appendField("-1.0")
            appendField("12")
            repeat(12) { appendField("-0.5") }
        } else {
            append("N;")
        }
        appendField(updatedAtEpochMs.toString())
    }

    private fun StringBuilder.appendField(value: String) {
        append('S')
        append(value.length)
        append(':')
        append(value)
        append(';')
    }
}
